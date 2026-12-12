package dev.pampa.pampanotes.core.quaderno.transcription

import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.RecordingVersion

enum class PcAvailability { OFFLINE, ONLINE, REVOKED }
enum class Launch { ALLOWED, NEEDS_OPEN, DEFER }
enum class Action {
  START, PAUSE, RESUME, RECONCILE, REQUEST_OPEN, DEFER, IN_PROGRESS,
  WAIT_PC, WAIT_DEVICE, WAIT_MEDIA, ERROR, CANCELLED, DONE,
}

data class Conditions(
  val owner: TranscriptionOwner,
  val pc: PcAvailability,
  val localAvailable: Boolean = false,
  val localAllowed: Boolean = true,
  val charging: Boolean = false,
  val migrating: Boolean = false,
  val launch: Launch = Launch.ALLOWED,
  val notifications: Boolean = false,
) {
  internal fun permits(mode: LocalMode) = localAvailable && localAllowed &&
    (mode == LocalMode.ALWAYS || mode == LocalMode.CHARGING && charging)
}

data class Decision(
  val queue: TranscriptionQueue,
  val action: Action,
  val ticket: Ticket? = null,
)

fun TranscriptionQueue.next(
  requestKey: String,
  source: TranscriptionSource,
  conditions: Conditions,
): Decision {
  val current = jobs[requestKey] ?: return Decision(this, Action.CANCELLED)
  if (conditions.owner != owner || conditions.migrating) return Decision(this, Action.DEFER)
  if (conditions.pc == PcAvailability.REVOKED && current.pc == Phase.QUEUED) {
    return revokeUnsentPc(requestKey).next(requestKey, source, conditions)
  }
  if (current.finished) return Decision(this, if (current.cancelled) Action.CANCELLED else Action.DONE)
  if (current.pending.order.owner != owner || !current.matches(source)) {
    return Decision(cancel(setOf(requestKey)), Action.CANCELLED)
  }
  val job = current.withReceipts(source)
  val queue = if (job === current) this else replace(job)
  return queue.decide(job, source.media, conditions)
}

private fun TranscriptionQueue.decide(job: TranscriptionJob, media: Media, conditions: Conditions): Decision {
  if (job.finished) return Decision(this, Action.DONE)

  fun issue(pass: Pass, action: Action): Decision {
    if (conditions.launch != Launch.ALLOWED) {
      if (conditions.launch == Launch.NEEDS_OPEN && conditions.notifications && !openRequested) {
        return Decision(copy(openRequested = true), Action.REQUEST_OPEN)
      }
      return Decision(this, Action.DEFER)
    }
    val phase = if (action == Action.RECONCILE) Phase.CHECKING else Phase.RUNNING
    val started = job.withPhase(pass, phase).copy(attempt = job.attempt + 1, readInput = action != Action.RECONCILE)
    return Decision(replace(started).copy(openRequested = false), action, started.ticket(pass))
  }

  val localPermitted = conditions.permits(job.localMode)
  if (job.local == Phase.RUNNING && !localPermitted) {
    val pausing = job.copy(local = Phase.PAUSING)
    return Decision(replace(pausing), Action.PAUSE, pausing.ticket(Pass.LOCAL))
  }
  if (job.local.active) return Decision(this, Action.IN_PROGRESS)
  if (job.local == Phase.UNCERTAIN) return issue(Pass.LOCAL, Action.RECONCILE)
  if (job.pc == Phase.FAILED) return Decision(this, Action.ERROR)
  if (!job.pc.terminal && conditions.pc == PcAvailability.REVOKED) {
    val state = if (job.pc.active || job.pc == Phase.UNCERTAIN) Phase.UNCERTAIN else Phase.FAILED
    return Decision(replace(job.copy(pc = state)), Action.ERROR)
  }
  if (job.pc.active) return Decision(this, Action.IN_PROGRESS)
  if (job.pc == Phase.UNCERTAIN) {
    return if (conditions.pc == PcAvailability.ONLINE) issue(Pass.PC, Action.RECONCILE)
      else Decision(this, Action.WAIT_PC)
  }
  if (media == Media.MISSING) return Decision(this, Action.WAIT_MEDIA)
  if (media == Media.DAMAGED) {
    val blocked = job.mapPhases { if (it.terminal) it else Phase.FAILED }
    return Decision(replace(blocked), Action.ERROR)
  }
  if (job.pc == Phase.QUEUED && conditions.pc == PcAvailability.ONLINE) {
    return issue(Pass.PC, Action.START)
  }
  if (job.local == Phase.QUEUED || job.local == Phase.PAUSED) {
    if (!localPermitted) return Decision(this, Action.WAIT_DEVICE)
    return issue(Pass.LOCAL, if (job.local == Phase.PAUSED) Action.RESUME else Action.START)
  }
  return Decision(this, if (job.failed) Action.ERROR else Action.WAIT_PC)
}

data class TranscriptionResult(
  val queue: TranscriptionQueue,
  val document: NotebookDocument? = null,
  val compare: Boolean = false,
)

fun TranscriptionQueue.complete(
  ticket: Ticket,
  source: TranscriptionSource,
  conditions: Conditions,
  version: RecordingVersion,
): TranscriptionResult {
  val active = active(ticket) ?: return TranscriptionResult(this)
  if (conditions.owner != owner || conditions.migrating) return TranscriptionResult(this)
  if (conditions.pc == PcAvailability.REVOKED && active.pc == Phase.QUEUED) {
    return revokeUnsentPc(ticket.requestKey).complete(ticket, source, conditions, version)
  }
  if (!active.matches(source) || ticket.pass == Pass.PC && conditions.pc == PcAvailability.REVOKED) {
    return TranscriptionResult(cancel(setOf(ticket.requestKey)))
  }
  val job = active.withReceipts(source)
  if (job.finished || job.phase(ticket.pass) == Phase.DONE) return TranscriptionResult(replace(job))

  val recording = requireNotNull(source.recording)
  val current = recording.versions.singleOrNull { it.id == recording.currentVersion }
  val done = job.completed(ticket.pass, version.id)
  if (version in recording.versions) {
    val automatic = ticket.pass == Pass.LOCAL && current == version && !source.protectCurrent
    val recovered = if (automatic) done.copy(automaticLocal = version.fingerprint()) else done
    return TranscriptionResult(replace(recovered))
  }
  val compare = current != null && (source.protectCurrent || recording.manuallySelected || current.fingerprint() != job.automaticLocal)
  val updated = recording.copy(
    versions = recording.versions + version,
    currentVersion = if (compare) recording.currentVersion else version.id,
  )
  val document = source.document.copy(
    recordings = source.document.recordings.map { if (it.id == recording.id) updated else it },
  )
  try {
    document.validate()
  } catch (_: IllegalArgumentException) {
    return TranscriptionResult(report(ticket, Outcome.FAILED))
  }
  val result = if (ticket.pass == Pass.LOCAL && !compare) done.copy(automaticLocal = version.fingerprint()) else done
  return TranscriptionResult(replace(result), document, compare)
}
