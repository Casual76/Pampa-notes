package dev.pampa.pampanotes.core.quaderno.transcription

import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.Recording
import dev.pampa.pampanotes.core.quaderno.model.RecordingVersion
import java.security.MessageDigest
import kotlinx.serialization.Serializable

enum class LocalMode { OFF, CHARGING, ALWAYS }
enum class Pass { LOCAL, PC }
enum class Media { READY, MISSING, DAMAGED }
enum class Origin {
  NOTES_RECORDING, IMPORT, TRANSCRIBE_ALL, IMPROVE_ON_PC, REDO,
  PN_REIMPORT, RESTORE, CONVERSION, SYNC, PC_RECOVERY,
}

@Serializable
data class TranscriptionOwner(val accountId: String, val deviceId: String) {
  init {
    require(accountId.isNotBlank() && deviceId.isNotBlank())
  }
}

data class TranscriptionSource(
  val document: NotebookDocument,
  val recordingId: String,
  val authorized: Boolean,
  val editRevision: String = "",
  val media: Media = Media.READY,
  val protectCurrent: Boolean = document.recordings.firstOrNull { it.id == recordingId }?.manuallySelected == true,
  val validResults: Map<String, String> = emptyMap(),
  val originalFingerprints: Map<String, String> = emptyMap(),
) {
  internal val recording = document.recordings.singleOrNull { it.id == recordingId }

  internal fun result(passKey: String): RecordingVersion? {
    val id = validResults[passKey] ?: return null
    return recording?.versions?.singleOrNull { it.id == id }
  }
}

@Serializable
data class TranscriptionOrder(
  val owner: TranscriptionOwner,
  val operationId: String,
  val origin: Origin,
  val paired: Boolean,
  val pc: Boolean = true,
  val local: LocalMode = LocalMode.OFF,
  val importConsent: Boolean = false,
  val options: Map<String, String> = emptyMap(),
) {
  init {
    require(operationId.isNotBlank())
  }

  internal val wantsPc get() = paired && (pc || origin == Origin.IMPROVE_ON_PC)
  internal val wantsLocal get() = local != LocalMode.OFF && origin != Origin.IMPROVE_ON_PC

  internal val allowed get() = (wantsPc || wantsLocal) && when (origin) {
    Origin.NOTES_RECORDING, Origin.TRANSCRIBE_ALL, Origin.IMPROVE_ON_PC, Origin.REDO -> true
    Origin.IMPORT -> importConsent
    else -> false
  }

  fun prepare(target: TranscriptionSource): PendingTranscription? {
    val recording = target.recording ?: return null
    if (!allowed || !target.authorized || !recording.canTranscribe) return null
    require(target.document.revision > 0)
    return PendingTranscription(
      copy(options = options.toSortedMap()), target.document.info.id, target.document.revision,
      recording.id, recording.audioRevision(target.editRevision), recording.currentVersion,
    )
  }
}

@Serializable
@ConsistentCopyVisibility
data class PendingTranscription internal constructor(
  val order: TranscriptionOrder,
  val noteId: String,
  val generation: Long,
  val recordingId: String,
  val audioRevision: String,
  val initialVersion: String?,
) {
  val requestKey: String get() = fingerprint("quaderno.transcription.v1") {
    field(order.owner.accountId)
    field(recordingId)
    field(audioRevision)
    field(if (order.origin == Origin.REDO) order.operationId else "")
    for ((name, value) in order.options.toSortedMap()) {
      field(name)
      field(value)
    }
  }

  fun key(pass: Pass) = fingerprint("quaderno.pass.v1") {
    field(requestKey)
    field(pass.name)
  }

  internal fun matches(source: TranscriptionSource): Boolean {
    val current = source.recording ?: return false
    return order.allowed && source.authorized && current.canTranscribe && source.document.info.id == noteId &&
      source.document.revision >= generation && current.id == recordingId &&
      current.audioRevision(source.editRevision) == audioRevision &&
      (current.currentVersion != null || initialVersion == null && !source.protectCurrent)
  }
}

private fun Recording.audioRevision(editRevision: String) = fingerprint("quaderno.audio.v1") {
  field(editRevision)
  for (part in parts) {
    field(part.id)
    field(part.asset.sha256)
    field(part.asset.bytes.toString())
    field(part.durationMs.toString())
    if (part.isTrimmed) field("trim:${part.trimStartMs}:${part.effectiveEndMs}")
  }
}

internal fun RecordingVersion.fingerprint() = fingerprint("quaderno.version.v1") {
  field(id)
  field(model)
  field(text)
  for (voice in voices) {
    field(voice.start.toString())
    field(voice.end.toString())
    field(voice.partId)
    field(voice.label)
  }
  for (anchor in anchors) {
    field(anchor.start.toString())
    field(anchor.end.toString())
    field(anchor.audio.partId)
    field(anchor.audio.startMs.toString())
    field(anchor.audio.endMs.toString())
  }
}

// A PN publishes either an order (a random batch id) or one result. These
// markers are private. Copied and replicated notes cannot acknowledge work.
internal const val RESULT_PREFIX = "tr_"

internal fun Ticket.publication(noteId: String, revision: Long, version: RecordingVersion) =
  RESULT_PREFIX + fingerprint("quaderno.transcription.publication.v1") {
    field(owner.accountId)
    field(owner.deviceId)
    field(noteId)
    field(revision.toString())
    field(key)
    field(attempt.toString())
    field(version.fingerprint())
  }

internal fun TranscriptionJob.reconcilePublication(source: TranscriptionSource, marker: String?): TranscriptionJob {
  if (marker == null || !marker.startsWith(RESULT_PREFIX)) return withReceipts(source)
  // A result is always appended, even when a manual version remains current.
  val last = source.recording?.versions?.lastOrNull() ?: return this
  val pass = Pass.entries.singleOrNull { phase(it).active || phase(it) == Phase.UNCERTAIN } ?: return this
  val ticket = ticket(pass)
  if (marker != ticket.publication(source.document.info.id, source.document.revision, last)) return this
  return withReceipts(source.copy(validResults = mapOf(ticket.key to last.id)))
}

private fun fingerprint(domain: String, write: MessageDigest.() -> Unit): String {
  val digest = MessageDigest.getInstance("SHA-256")
  digest.field(domain)
  digest.write()
  return digest.digest().toHexString()
}

private fun MessageDigest.field(value: String) {
  val bytes = value.encodeToByteArray(throwOnInvalidSequence = true)
  update((bytes.size ushr 24).toByte())
  update((bytes.size ushr 16).toByte())
  update((bytes.size ushr 8).toByte())
  update(bytes.size.toByte())
  update(bytes)
}
