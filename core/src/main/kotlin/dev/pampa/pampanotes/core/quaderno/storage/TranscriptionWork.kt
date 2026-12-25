package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.text.isValidUtf16
import dev.pampa.pampanotes.core.quaderno.transcription.*

/** A persisted instruction for the caller. No editor text, transcript, file path or other
 * recording is passed to the decoder. A ticket is scoped to one attempt and one pass. */
data class TranscriptionStep(
  val action: Action,
  val ticket: Ticket? = null,
  val parts: List<RecordingPart> = emptyList(),
  val options: Map<String, String> = emptyMap(),
)

enum class TranscriptDelivery { APPLIED, COMPARE, ALREADY_SAVED, CANCELLED, REJECTED, DEFERRED }

/** Poll only confirmed orders. The caller must pass the current launch and power conditions. */
fun NotebookStore.nextTranscription(key: String, conditions: Conditions): TranscriptionStep {
  val defer = TranscriptionStep(Action.DEFER)
  if (conditions.migrating) return defer
  return onTranscription(key, conditions.owner, defer, TranscriptionStep(Action.CANCELLED), full = false,
    scheduling = true, pcRevoked = conditions.pc == PcAvailability.REVOKED) {
    it.next(conditions)
  }
}

/** Publish a result on a closed note. While the editor owns the note, the caller keeps the
 * result for a later attempt. Never acknowledge it to the provider on DEFERRED or an I/O error. */
fun NotebookStore.completeTranscription(
  ticket: Ticket,
  conditions: Conditions,
  version: RecordingVersion,
  editing: (noteId: String) -> Boolean,
): TranscriptDelivery {
  if (conditions.owner != ticket.owner || conditions.migrating) return TranscriptDelivery.DEFERRED
  return onTranscription(ticket.requestKey, ticket.owner, TranscriptDelivery.DEFERRED, TranscriptDelivery.CANCELLED,
    full = true, pcRevoked = conditions.pc == PcAvailability.REVOKED) {
    it.complete(ticket, conditions, version, editing)
  }
}

/** Whether somebody still wants what is being heard: the note has not been protected or thrown away, and its audio is the same. */
fun NotebookStore.wantsTranscription(ticket: Ticket): Boolean =
  onTranscription(ticket.requestKey, ticket.owner, deferred = true, cancelled = false, full = false) { it.wants(ticket) }

internal class TranscriptionWork(
  private val job: TranscriptionJob,
  private val source: TranscriptionSource,
  private val work: NotebookTranscriptions,
  private val queue: TranscriptionQueue,
  private val capturing: Boolean,
  private val publish: (NotebookDocument, String, (NoteInfo) -> Boolean) -> Unit,
) {
  private val id = job.pending.noteId
  private val key = job.pending.requestKey

  private fun commit(next: TranscriptionQueue) {
    work.ledger.update { current ->
      if (current != queue) throw ConcurrentModificationException()
      next
    }
  }

  fun wants(ticket: Ticket) = queue.active(ticket) != null && work.permits(source.document.info)

  fun part(ticket: Ticket, partId: String, current: () -> Conditions): TranscriptionPart? {
    if (!job.readInput || queue.active(ticket)?.phase(ticket.pass) != Phase.RUNNING ||
      source.media != Media.READY) return null
    val asset = source.recording?.parts?.singleOrNull { it.id == partId }?.asset ?: return null
    val active = work.ledger.running(ticket, job)
    val info = source.document.info
    return TranscriptionPart(info.id, source.document.revision, asset) {
      val now = current()
      val policy = work.route
      val ready = when (ticket.pass) {
        Pass.PC -> policy?.computer == true && now.pc == PcAvailability.ONLINE
        Pass.LOCAL -> policy != null && now.permits(job.localMode) && now.permits(policy.local)
      }
      if (!ready || now.owner != ticket.owner || now.migrating || !work.permits(info) || !active())
        throw SecurityException("Recording part unavailable")
    }
  }

  fun next(conditions: Conditions): TranscriptionStep {
    val policy = work.route
    // A settings change may narrow a pending authorization, never enlarge it.
    val effective = conditions.copy(
      launch = if (capturing) Launch.DEFER else conditions.launch,
      pc = if (policy?.computer == true || conditions.pc == PcAvailability.REVOKED) conditions.pc
        else PcAvailability.OFFLINE,
      localAllowed = conditions.localAllowed && policy != null && policy.local != LocalMode.OFF &&
        (policy.local != LocalMode.CHARGING || conditions.charging),
    )
    val decision = queue.next(key, source, effective)
    if (decision.ticket != null && (!work.permits(source.document.info) || work.route != policy)) {
      return TranscriptionStep(Action.DEFER)
    }
    if (decision.queue != queue) commit(decision.queue)
    val needsInput = decision.action == Action.START || decision.action == Action.RESUME
    return TranscriptionStep(decision.action, decision.ticket,
      if (needsInput) requireNotNull(source.recording).parts else emptyList(),
      if (needsInput) job.pending.order.options else emptyMap())
  }

  fun complete(
    ticket: Ticket, conditions: Conditions, version: RecordingVersion, editing: (String) -> Boolean,
  ): TranscriptDelivery {
    if (job.stillPresent(source, ticket.pass)) {
      val savedId = if (ticket.pass == Pass.PC) job.pcVersion else job.localVersion
      return if (job.acknowledged(ticket) && savedId == version.id &&
        source.recording?.versions?.contains(version) == true) TranscriptDelivery.ALREADY_SAVED
      else TranscriptDelivery.CANCELLED
    }
    if (queue.active(ticket) == null) return TranscriptDelivery.CANCELLED
    val policy = work.route
    fun permitted() = when (ticket.pass) {
      Pass.PC -> policy?.computer == true && conditions.pc != PcAvailability.REVOKED
      Pass.LOCAL -> policy != null && policy.local != LocalMode.OFF && conditions.localAllowed
    }
    if (!permitted()) {
      commit(if (ticket.pass == Pass.PC) queue.cancelPc(setOf(key))
        else queue.replace(job.copy(local = Phase.CANCELLED)))
      return TranscriptDelivery.CANCELLED
    }
    if (editing(id)) return TranscriptDelivery.DEFERRED
    fun failed(): TranscriptDelivery {
      commit(queue.report(ticket, Outcome.FAILED))
      return TranscriptDelivery.REJECTED
    }
    if (version.text.length >= NotebookArchive.MAX_METADATA || version.text.isBlank() ||
      !version.text.isValidUtf16() || !version.model.isValidUtf16() ||
      version.voices.any { !it.label.isValidUtf16() }) return failed()

    val result = queue.complete(ticket, source, conditions, version)
    val document = result.document
    if (document == null) {
      commit(result.queue)
      val state = result.queue.jobs.getValue(key).phase(ticket.pass)
      return when (state) {
        Phase.DONE -> TranscriptDelivery.ALREADY_SAVED
        Phase.FAILED -> TranscriptDelivery.REJECTED
        else -> TranscriptDelivery.CANCELLED
      }
    }
    val marker = ticket.publication(id, Math.addExact(document.revision, 1L), version)
    try {
      NotebookArchive.checkCorrection(document, marker)
    } catch (_: IllegalArgumentException) {
      return failed()
    }
    // The marker is in the private PN before the journal acknowledges anything. The
    // matching version survives process death or a full disk between the two writes.
    fun current(info: NoteInfo) = !editing(id) && work.permits(info) && work.route == policy &&
      work.ledger.read().active(ticket) == job
    if (!current(document.info)) return TranscriptDelivery.DEFERRED
    publish(document, marker, ::current)
    work.confirmResult(id, queue, result.queue)
    return if (result.compare) TranscriptDelivery.COMPARE else TranscriptDelivery.APPLIED
  }
}
