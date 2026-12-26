package dev.pampa.pampanotes.core.quaderno.transcription

import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import java.io.File
import java.util.UUID
import kotlinx.serialization.Required
import kotlinx.serialization.Serializable

/**
 * Local to one account and device. Use a private, durable directory excluded from backup.
 * Orders must contain only opaque identifiers and non-sensitive engine settings.
 *
 * Stage before publishing. The store must commit the returned marker atomically with the
 * exact private generation of every note in the batch. Never copy it to a new generation,
 * an export, a replica or a backup. Confirm under the writer lock before another generation
 * can replace the proof. Finish recovery before allowing new writes or workers.
 */
class TranscriptionLedger internal constructor(directory: File, internal val owner: TranscriptionOwner, maxBytes: Int) {
  constructor(directory: File, owner: TranscriptionOwner) : this(directory, owner, TranscriptionLedgerFile.MAX_BYTES)

  private val file = TranscriptionLedgerFile(directory, owner, maxBytes)
  internal val scope get() = file.scope

  /** One complete operation per call. Repeating an outstanding operation returns its original marker. */
  fun stage(requests: List<PendingTranscription>): String? {
    if (requests.isEmpty()) return null
    val operation = requests.first().order.operationId
    val distinct = requests.distinct()
    require(distinct.all { it.order.operationId == operation })
    for (group in distinct.groupBy { it.noteId }.values) {
      require(group.all { it.generation == group.first().generation })
    }
    val staged = file.change { state ->
      val previous = state.batches.singleOrNull { it.operationId == operation }
      if (previous != null) {
        require(previous.requests.toSet() == distinct.toSet())
        state
      } else {
        val batch = TranscriptionLedgerBatch(UUID.randomUUID().toString(), distinct)
        state.copy(batches = state.batches + batch)
      }
    }
    return staged.batches.single { it.operationId == operation }.marker
  }

  /**
   * Live path. Supply the marker verified by the store on the entire committed batch and
   * its saved sources. An incomplete publication leaves the operation staged. Unrelated
   * running jobs must not be put into crash recovery here.
   */
  fun confirmPublished(marker: String, saved: List<TranscriptionSource>): TranscriptionQueue {
    val sources = saved.associateBy { it.document.info.id to it.recordingId }
    return file.change { state ->
      val batch = state.batches.singleOrNull { it.marker == marker } ?: return@change state
      val queue = state.queue.confirmBatch(batch, { marker }) { note, recording -> sources[note to recording] }
        ?: return@change state
      state.copy(queue = queue, batches = state.batches - batch)
    }.queue
  }

  fun read(): TranscriptionQueue = file.read().queue

  internal fun running(ticket: Ticket, expected: TranscriptionJob) = file.running(ticket, expected)

  internal fun requestExisting(
    order: TranscriptionOrder,
    sources: List<TranscriptionSource>,
    restartCancelled: Boolean = false,
    beforeWrite: (TranscriptionQueue, ConfirmedBatch) -> Unit = { _, _ -> },
  ): ConfirmedBatch {
    require(order.owner == owner && order.origin == Origin.TRANSCRIBE_ALL)
    val pending = sources.mapNotNull(order::prepare)
    lateinit var result: ConfirmedBatch
    file.change { state ->
      result = state.queue.confirm(order.operationId, pending, sources, restartCancelled)
      beforeWrite(state.queue, result)
      state.copy(queue = result.queue)
    }
    return result
  }

  /** Apply queue transitions to existing jobs, with no I/O. Add orders through publication only. */
  fun update(transform: (TranscriptionQueue) -> TranscriptionQueue): TranscriptionQueue =
    file.change { state ->
      val queue = transform(state.queue)
      require(queue.owner == state.queue.owner && queue.jobs.keys == state.queue.jobs.keys)
      for ((key, previous) in state.queue.jobs) {
        val job = queue.jobs.getValue(key)
        require(job.pending == previous.pending && job.attempt >= previous.attempt)
        require(!previous.finished || job == previous)
        for (pass in Pass.entries) {
          val from = previous.phase(pass)
          val to = job.phase(pass)
          require(!from.terminal || from == to)
          if (job.attempt == previous.attempt && from != to && !to.terminal) {
            require(when (from) {
              Phase.QUEUED, Phase.PAUSED -> to == Phase.FAILED
              Phase.RUNNING -> to == Phase.PAUSING || to == Phase.UNCERTAIN || to == Phase.FAILED
              Phase.PAUSING -> to == Phase.PAUSED || to == Phase.UNCERTAIN || to == Phase.FAILED
              Phase.CHECKING -> to == Phase.RUNNING || to == Phase.QUEUED || to == Phase.PAUSED ||
                to == Phase.UNCERTAIN || to == Phase.FAILED
              Phase.FAILED -> to == Phase.QUEUED
              else -> false
            })
          }
        }
      }
      state.copy(queue = queue)
    }.queue

  /** Without store proof, only recover already confirmed jobs. Leave staged requests unconfirmed. */
  fun recover(lookup: (noteId: String, recordingId: String) -> TranscriptionSource?): TranscriptionQueue =
    reconcile(null, lookup)

  /**
   * After the store has finished publishing or rolling back its transactions, read the
   * marker from the same committed snapshot as each source. A missing marker or note
   * is definitive. Throw on transient read errors to preserve the journal for a retry.
   */
  fun recover(
    publication: (document: NotebookDocument) -> String?,
    lookup: (noteId: String, recordingId: String) -> TranscriptionSource?,
  ): TranscriptionQueue = reconcile(publication, lookup)

  internal fun recoverStore(
    publication: (NotebookDocument) -> String?,
    lookup: (String, String) -> TranscriptionSource?,
    startup: Boolean,
    resultNote: String?,
  ): TranscriptionQueue = reconcile(publication, lookup, startup, resultNote, results = true)

  private fun reconcile(
    publication: ((NotebookDocument) -> String?)?,
    lookup: (String, String) -> TranscriptionSource?,
    interrupted: Boolean = true,
    resultNote: String? = null,
    results: Boolean = false,
  ): TranscriptionQueue {
    // Store callbacks may take document locks. Never call them under the ledger lock.
    val snapshot = file.read()
    val jobs = snapshot.queue.jobs.mapValues { (_, job) ->
      if (job.finished || !interrupted && job.pending.noteId != resultNote) return@mapValues job
      val source = lookup(job.pending.noteId, job.pending.recordingId)
      if (source == null || source.document.info.trashedAt != null || !job.matches(source)) {
        job.mapPhases { if (it.terminal) it else Phase.CANCELLED }
      } else {
        if (results && (job.local.active || job.pc.active)) {
          job.reconcilePublication(source, publication?.invoke(source.document))
        } else job.withReceipts(source)
      }
    }
    var queue = snapshot.queue.copy(jobs = jobs, openRequested = snapshot.queue.openRequested && jobs.values.any { !it.finished })
    if (interrupted) queue = queue.recoverInterrupted()
    if (publication != null) {
      for (batch in snapshot.batches) queue = queue.confirmBatch(batch, publication, lookup) ?: queue
    }
    return file.change { current ->
      if (current != snapshot) throw ConcurrentModificationException()
      current.copy(queue = queue, batches = if (publication == null) current.batches else emptyList())
    }.queue
  }

  private fun TranscriptionQueue.confirmBatch(
    batch: TranscriptionLedgerBatch,
    publication: (NotebookDocument) -> String?,
    lookup: (String, String) -> TranscriptionSource?,
  ): TranscriptionQueue? {
    val saved = batch.requests.mapNotNull { request ->
      val source = lookup(request.noteId, request.recordingId) ?: return null
      val document = source.document
      if (document.info.id != request.noteId || source.recordingId != request.recordingId ||
        document.revision != request.generation || publication(document) != batch.marker) return null
      source.takeIf { document.info.trashedAt == null }
    }
    return confirm(batch.operationId, batch.requests, saved).queue
  }
}

@Serializable
internal data class TranscriptionLedgerBatch(val marker: String, val requests: List<PendingTranscription>) {
  val operationId get() = requests.first().order.operationId
}

@Serializable
internal data class TranscriptionLedgerState(
  val queue: TranscriptionQueue,
  val batches: List<TranscriptionLedgerBatch> = emptyList(),
  @Required val version: Int = 1,
) {
  init {
    require(version == 1)
  }
}
