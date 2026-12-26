package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.transcription.BatchStatus
import dev.pampa.pampanotes.core.quaderno.transcription.Pass
import dev.pampa.pampanotes.core.quaderno.transcription.PendingTranscription
import dev.pampa.pampanotes.core.quaderno.transcription.Phase
import dev.pampa.pampanotes.core.quaderno.transcription.TranscriptionJob
import dev.pampa.pampanotes.core.quaderno.transcription.TranscriptionLedger
import dev.pampa.pampanotes.core.quaderno.transcription.TranscriptionOrder
import dev.pampa.pampanotes.core.quaderno.transcription.TranscriptionQueue
import dev.pampa.pampanotes.core.quaderno.transcription.TranscriptionSource

enum class BatchAction { START, RETRY, CANCEL, RESTART }

class ChangedTranscriptionReview : IllegalStateException("Recording selection has changed")

/** Short-lived review. No audio, ink, title, transcript text, or reference to a UI is retained. */
class TranscriptionReview internal constructor(
  internal val scope: String,
  internal val revisions: Map<String, Long>,
  val route: TranscriptionPreferences,
  internal val order: TranscriptionOrder,
  internal val requests: List<PendingTranscription>,
  internal val previous: Map<String, TranscriptionJob?>,
  internal val statuses: Map<String, BatchStatus>,
  val excluded: Int,
) {
  val notes get() = revisions.size
  val noteIds get() = revisions.keys.toList()
  fun matchesEditor(id: String, revision: Long) = revisions.size == 1 && revisions[id] == revision
  val recordings get() = statuses.size
  val available get() = statuses.values.count { it == BatchStatus.AVAILABLE }
  val waitingMedia get() = statuses.values.count { it == BatchStatus.WAITING_MEDIA }
  private val restartKeys = statuses.filter { (key, status) ->
    status == BatchStatus.CANCELLED && previous[key]?.cancelled == true
  }.keys
  val cancelled get() = restartKeys.size
  private val failedKeys = statuses.filterValues { it == BatchStatus.FAILED }.keys
  private val retryKeys = failedKeys.filterTo(linkedSetOf()) { key ->
    val job = requireNotNull(previous[key])
    !job.pc.active && !job.local.active && job.pending.order.wantsPc == order.wantsPc && job.localMode == order.local
  }
  val incompatible = failedKeys.count { key ->
    val job = requireNotNull(previous[key])
    job.pending.order.wantsPc != order.wantsPc || job.localMode != order.local
  }
  internal val cancelKeys = statuses.filter { (key, status) ->
    val job = previous[key]
    status == BatchStatus.IN_PROGRESS || status == BatchStatus.WAITING_MEDIA && job?.finished == false ||
      status == BatchStatus.FAILED && job != null && listOf(job.pc, job.local).any { !it.terminal && it != Phase.FAILED }
  }.keys
  internal val startKeys = statuses.filter { (key, status) ->
    status == BatchStatus.ADDED || status == BatchStatus.WAITING_MEDIA && key !in cancelKeys
  }.keys
  val pending get() = cancelKeys.size
  val failed get() = retryKeys.size
  val toAdd get() = startKeys.size

  internal fun check(queue: TranscriptionQueue) {
    if (previous.any { (key, job) -> queue.jobs[key] != job }) throw ChangedTranscriptionReview()
  }

  internal fun perform(
    action: BatchAction, sources: List<TranscriptionSource>, ledger: TranscriptionLedger, permitted: () -> Unit,
  ): TranscriptionQueue {
    if (ledger.scope != scope) throw SecurityException()
    fun checkNow(queue: TranscriptionQueue) {
      check(queue)
      permitted()
    }
    return when (action) {
      BatchAction.START, BatchAction.RESTART -> {
        val restart = action == BatchAction.RESTART
        val keys = if (restart) restartKeys else startKeys
        require(keys.isNotEmpty())
        val starting = requests.filter { it.requestKey in keys }.mapTo(hashSetOf()) { it.noteId to it.recordingId }
        val selected = sources.filter { (it.document.info.id to it.recordingId) in starting }
        ledger.requestExisting(order, selected, restartCancelled = restart) { queue, added ->
          checkNow(queue)
          if (added.requests.keys != keys) throw ChangedTranscriptionReview()
          if (restart) {
            if (added.added + added.waitingMedia != keys.size) throw ChangedTranscriptionReview()
          } else if (added.requests.any { (key, status) -> statuses[key] != status }) throw ChangedTranscriptionReview()
        }.queue
      }
      BatchAction.RETRY -> ledger.update { queue ->
        checkNow(queue)
        require(retryKeys.isNotEmpty())
        queue.retryErrors(retryKeys)
      }
      BatchAction.CANCEL -> ledger.update { queue ->
        checkNow(queue)
        require(cancelKeys.isNotEmpty())
        queue.cancel(cancelKeys)
      }
    }
  }
}

internal fun reviewOrders(
  scope: String,
  notes: List<NotebookDocument>,
  sources: List<TranscriptionSource>,
  route: TranscriptionPreferences,
  order: TranscriptionOrder,
  queue: TranscriptionQueue,
): TranscriptionReview {
  val targets = sources.mapNotNull { source -> order.prepare(source)?.let { it to source } }
  val requests = targets.map { it.first }
  val previous = requests.associate { it.requestKey to queue.jobs[it.requestKey] }
  // Imported or manually supplied text without a corresponding order is already
  // available. An explicit redo is a separate command, never implied by this selection.
  // Nor is a cancelled one whose words came all the same, from another request or before it was cancelled.
  val already = targets.filter { (request, source) ->
    val job = previous[request.requestKey]
    request.initialVersion != null && (job == null || job.cancelled && !job.stillPresent(source, Pass.LOCAL))
  }.associate { it.first.requestKey to BatchStatus.AVAILABLE }
  val candidates = requests.filterNot { it.requestKey in already }
  val statuses = queue.confirm(order.operationId, candidates, sources).requests + already
  if (statuses.size != requests.size) throw ChangedTranscriptionReview()
  return TranscriptionReview(scope, notes.associate { it.info.id to it.revision }, route, order, requests, previous,
    statuses, sources.size - requests.size)
}
