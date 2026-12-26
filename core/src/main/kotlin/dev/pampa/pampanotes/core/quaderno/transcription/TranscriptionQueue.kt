@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package dev.pampa.pampanotes.core.quaderno.transcription

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable

enum class Phase {
  SKIPPED, QUEUED, RUNNING, PAUSING, PAUSED, UNCERTAIN, CHECKING, FAILED, DONE, CANCELLED;

  internal val active get() = this == RUNNING || this == PAUSING || this == CHECKING
  internal val terminal get() = this == SKIPPED || this == DONE || this == CANCELLED
}

enum class Outcome { PAUSED, UNKNOWN, ACCEPTED, MISSING, FAILED }

@ConsistentCopyVisibility
data class Ticket internal constructor(
  val owner: TranscriptionOwner,
  val requestKey: String,
  val pass: Pass,
  val key: String,
  val attempt: Long,
)

@Serializable
@ConsistentCopyVisibility
data class TranscriptionJob internal constructor(
  val pending: PendingTranscription,
  val pc: Phase = if (pending.order.wantsPc) Phase.QUEUED else Phase.SKIPPED,
  val local: Phase = if (pending.order.wantsLocal) Phase.QUEUED else Phase.SKIPPED,
  val attempt: Long = 0,
  val automaticLocal: String? = null,
  val localMode: LocalMode = if (pending.order.wantsLocal) pending.order.local else LocalMode.OFF,
  val localVersion: String? = null,
  val pcVersion: String? = null,
  @EncodeDefault(EncodeDefault.Mode.NEVER) val localAttempt: Long? = null,
  @EncodeDefault(EncodeDefault.Mode.NEVER) val pcAttempt: Long? = null,
  @EncodeDefault(EncodeDefault.Mode.NEVER) val readInput: Boolean = false,
) {
  val finished get() = pc.terminal && local.terminal
  val cancelled get() = finished && (pc == Phase.CANCELLED || pc == Phase.SKIPPED && local == Phase.CANCELLED)
  val failed get() = pc == Phase.FAILED || local == Phase.FAILED

  internal fun phase(pass: Pass) = if (pass == Pass.PC) pc else local

  internal fun withPhase(pass: Pass, phase: Phase) =
    if (pass == Pass.PC) copy(pc = phase) else copy(local = phase)

  internal fun ticket(pass: Pass) = Ticket(pending.order.owner, pending.requestKey, pass, pending.key(pass), attempt)

  internal fun acknowledged(ticket: Ticket): Boolean {
    val number = if (ticket.pass == Pass.PC) pcAttempt else localAttempt
    return number != null && ticket == ticket(ticket.pass).copy(attempt = number)
  }

  internal fun matches(source: TranscriptionSource) =
    pending.matches(source) && (local != Phase.DONE || source.recording?.currentVersion != null)

  internal fun withReceipts(source: TranscriptionSource): TranscriptionJob {
    if (finished || source.validResults.isEmpty()) return this
    source.result(pending.key(Pass.PC))?.let { return completed(Pass.PC, it.id) }
    val localKey = pending.key(Pass.LOCAL)
    val version = source.result(localKey)
    if (!local.terminal && version != null) {
      val fingerprint = if (!source.protectCurrent && version.id == source.recording?.currentVersion) {
        source.originalFingerprints[localKey] ?: version.fingerprint()
      } else null
      return completed(Pass.LOCAL, version.id).copy(automaticLocal = fingerprint)
    }
    return this
  }

  internal fun completed(pass: Pass, version: String) = when (pass) {
    Pass.PC -> copy(pc = Phase.DONE, pcVersion = version, pcAttempt = attempt, readInput = false,
      local = if (local.terminal) local else Phase.SKIPPED)
    Pass.LOCAL -> copy(local = Phase.DONE, localVersion = version, localAttempt = attempt, readInput = false)
  }

  internal fun stillPresent(source: TranscriptionSource, pass: Pass): Boolean {
    val result = if (pass == Pass.PC) pcVersion else localVersion
    return phase(pass) == Phase.DONE && result != null &&
      source.recording?.versions?.any { it.id == result } == true
  }

  internal fun mapPhases(change: (Phase) -> Phase) = copy(pc = change(pc), local = change(local))
}

enum class BatchStatus { ADDED, AVAILABLE, IN_PROGRESS, WAITING_MEDIA, FAILED, CANCELLED }

data class ConfirmedBatch(val queue: TranscriptionQueue, val requests: Map<String, BatchStatus>) {
  val added get() = requests.values.count { it == BatchStatus.ADDED }
  val available get() = requests.values.count { it == BatchStatus.AVAILABLE }
  val inProgress get() = requests.values.count { it == BatchStatus.IN_PROGRESS }
  val waitingMedia get() = requests.values.count { it == BatchStatus.WAITING_MEDIA }
  val failed get() = requests.values.count { it == BatchStatus.FAILED }
  val cancelled get() = requests.values.count { it == BatchStatus.CANCELLED }
}

@Serializable
data class TranscriptionQueue(
  val owner: TranscriptionOwner,
  val jobs: Map<String, TranscriptionJob> = emptyMap(),
  val openRequested: Boolean = false,
) {
  fun confirm(
    publishedOperationId: String,
    pending: List<PendingTranscription>,
    saved: List<TranscriptionSource>,
  ): ConfirmedBatch = confirm(publishedOperationId, pending, saved, restartCancelled = false)

  internal fun confirm(
    publishedOperationId: String,
    pending: List<PendingTranscription>,
    saved: List<TranscriptionSource>,
    restartCancelled: Boolean,
  ): ConfirmedBatch {
    val sources = saved.associateBy { it.document.info.id to it.recordingId }
    val updated = jobs.toMutableMap()
    val requests = linkedMapOf<String, BatchStatus>()
    for (intent in pending) {
      val order = intent.order
      if (order.owner != owner || order.operationId != publishedOperationId) continue
      val source = sources[intent.noteId to intent.recordingId] ?: continue
      if (source.document.revision != intent.generation || !intent.matches(source)) continue
      val key = intent.requestKey
      if (key in requests) continue
      val existing = jobs[key]
      if (existing != null && (existing.pending.noteId != intent.noteId ||
          existing.pending.generation > intent.generation)) continue
      val previous = existing?.withReceipts(source)
      if (previous != null) updated[key] = previous
      val requested = TranscriptionJob(intent).withReceipts(source)
      if (requested.finished || previous?.stillPresent(source, Pass.PC) == true ||
        !order.wantsPc && previous?.stillPresent(source, Pass.LOCAL) == true) {
        requests[key] = BatchStatus.AVAILABLE
        continue
      }
      if (restartCancelled) {
        if (order.origin != Origin.TRANSCRIBE_ALL || previous == null || !previous.cancelled) continue
        // Keep the key and any saved local pass. A reply from the cancelled attempt must stay invalid.
        val next = if (previous.stillPresent(source, Pass.LOCAL)) requested.copy(
          local = Phase.DONE, localVersion = previous.localVersion, localAttempt = previous.localAttempt,
          automaticLocal = previous.automaticLocal,
        ) else requested
        updated[key] = next.copy(attempt = Math.addExact(previous.attempt, 1L))
        requests[key] = if (source.media == Media.MISSING) BatchStatus.WAITING_MEDIA else BatchStatus.ADDED
        continue
      }
      val lostResult = previous != null && previous.finished && !previous.cancelled &&
        (previous.pc == Phase.DONE || previous.local == Phase.DONE && !previous.stillPresent(source, Pass.LOCAL))
      if (lostResult) {
        if (order.origin != Origin.TRANSCRIBE_ALL && order.origin != Origin.IMPROVE_ON_PC ||
          order.operationId == previous!!.pending.order.operationId) {
          requests[key] = BatchStatus.CANCELLED
        } else {
          updated[key] = requested.copy(attempt = previous.attempt)
          requests[key] = if (source.media == Media.MISSING) BatchStatus.WAITING_MEDIA else BatchStatus.ADDED
        }
        continue
      }
      val upgrade = previous?.pc == Phase.SKIPPED && order.wantsPc && !previous.cancelled
      if (previous != null && !upgrade) {
        requests[key] = when {
          previous.cancelled -> BatchStatus.CANCELLED
          previous.failed -> BatchStatus.FAILED
          source.media == Media.MISSING -> BatchStatus.WAITING_MEDIA
          else -> BatchStatus.IN_PROGRESS
        }
        continue
      }
      updated[key] = if (previous == null) requested else {
        // A PC-only upgrade does not renegotiate the local pass. A reviewed
        // batch can narrow the existing local permission but cannot broaden it.
        val mode = when {
          order.origin == Origin.IMPROVE_ON_PC -> previous.localMode
          previous.localMode == LocalMode.OFF || order.local == LocalMode.OFF -> LocalMode.OFF
          previous.localMode == LocalMode.CHARGING || order.local == LocalMode.CHARGING -> LocalMode.CHARGING
          else -> LocalMode.ALWAYS
        }
        val skip = mode == LocalMode.OFF && (previous.local == Phase.QUEUED || previous.local == Phase.PAUSED)
        previous.copy(pending = intent, pc = Phase.QUEUED, localMode = mode,
          local = if (skip) Phase.SKIPPED else previous.local)
      }
      requests[key] = if (source.media == Media.MISSING) BatchStatus.WAITING_MEDIA else BatchStatus.ADDED
    }
    return ConfirmedBatch(withJobs(updated), requests)
  }

  fun cancel(requestKeys: Set<String>) = change(requestKeys) { job ->
    job.mapPhases { if (it.terminal) it else Phase.CANCELLED }
  }

  fun cancelPc(requestKeys: Set<String>) = change(requestKeys) { job ->
    if (job.pc.terminal) job else job.copy(pc = Phase.CANCELLED)
  }

  // An unstarted improvement must not survive unpairing while the local
  // pass runs. Already dispatched work still needs reconciliation.
  internal fun revokeUnsentPc(key: String) = if (jobs[key]?.pc == Phase.QUEUED)
    cancelPc(setOf(key)) else this

  fun retryErrors(requestKeys: Set<String>) = change(requestKeys) { job ->
    job.mapPhases { if (it == Phase.FAILED) Phase.QUEUED else it }
  }

  fun recoverInterrupted() = change(jobs.keys) { job ->
    job.mapPhases { if (it.active) Phase.UNCERTAIN else it }
  }

  private fun change(keys: Set<String>, transform: (TranscriptionJob) -> TranscriptionJob) =
    withJobs(jobs.mapValues { (key, job) -> if (key in keys) transform(job) else job })

  private fun withJobs(updated: Map<String, TranscriptionJob>) =
    copy(jobs = updated, openRequested = openRequested && updated.values.any { !it.finished })

  internal fun active(ticket: Ticket): TranscriptionJob? {
    if (ticket.owner != owner) return null
    val job = jobs[ticket.requestKey] ?: return null
    return job.takeIf { it.phase(ticket.pass).active && it.ticket(ticket.pass) == ticket }
  }

  internal fun replace(job: TranscriptionJob) = withJobs(jobs + (job.pending.requestKey to job))

  fun report(ticket: Ticket, outcome: Outcome): TranscriptionQueue {
    val job = active(ticket) ?: return this
    val phase = job.phase(ticket.pass)
    val next = when (outcome) {
      Outcome.UNKNOWN -> Phase.UNCERTAIN
      Outcome.ACCEPTED -> if (phase == Phase.CHECKING) Phase.RUNNING else return this
      Outcome.MISSING -> if (phase == Phase.CHECKING) Phase.QUEUED else return this
      Outcome.PAUSED -> if (ticket.pass == Pass.LOCAL && phase != Phase.RUNNING) Phase.PAUSED else return this
      Outcome.FAILED -> Phase.FAILED
    }
    return replace(job.withPhase(ticket.pass, next))
  }
}
