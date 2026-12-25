package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.RecordingVersion
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.Recording
import dev.pampa.pampanotes.core.quaderno.model.newId
import dev.pampa.pampanotes.core.quaderno.transcription.ConfirmedBatch
import dev.pampa.pampanotes.core.quaderno.transcription.LocalMode
import dev.pampa.pampanotes.core.quaderno.transcription.Media
import dev.pampa.pampanotes.core.quaderno.transcription.Origin
import dev.pampa.pampanotes.core.quaderno.transcription.Phase
import dev.pampa.pampanotes.core.quaderno.transcription.Ticket
import dev.pampa.pampanotes.core.quaderno.transcription.TranscriptionQueue
import dev.pampa.pampanotes.core.quaderno.transcription.TranscriptionLedger
import dev.pampa.pampanotes.core.quaderno.transcription.TranscriptionOrder
import dev.pampa.pampanotes.core.quaderno.transcription.TranscriptionSource
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import java.io.File

/** Lotto F (Q7) · Stato persistito per-registrazione nella coda locale durevole (`TranscriptionLedger`). */
enum class RecordingQueueState {
  QUEUED,
  CHARGING,
  WAITING_MEDIA,
  FAILED,
}

data class TranscriptionPreferences(
  val paired: Boolean,
  val pc: Boolean = true,
  val local: LocalMode = LocalMode.OFF,
) {
  val computer get() = paired && pc
  val available get() = computer || local != LocalMode.OFF
}

class ChangedTranscriptionRoute : IllegalStateException("Review transcription settings again")

// Only identities and audio revisions are used by the order ledger. Never write this view as a note.
internal fun NotebookDocument.orderReferences() = copy(
  pages = listOf(NotePage()),
  originals = emptyList(),
  recordings = recordings.map { recording ->
    recording.copy(title = "", bookmarks = emptyList(), versions = recording.versions.map {
      RecordingVersion(it.id, "", "")
    })
  },
)

/** One instance per active library. All operations run under its publication lock. */
class NotebookTranscriptions internal constructor(
  internal val ledger: TranscriptionLedger,
  private val preferences: () -> TranscriptionPreferences,
  private val authorized: (NoteInfo) -> Boolean,
  private val beforeConfirm: () -> Unit,
) {
  constructor(
    ledger: TranscriptionLedger,
    preferences: () -> TranscriptionPreferences,
    authorized: (NoteInfo) -> Boolean,
  ) : this(ledger, preferences, authorized, {})

  /** Whether a recording is asked for as soon as it ends. The ones asked for by hand do not depend on it. */
  @Volatile var automatic: () -> Boolean = { true }

  private var startup = true
  private var outstanding = false
  private var resultNote: String? = null

  internal fun library(root: File) = File(root, "profile-" + ledger.scope)

  val route get() = preferences().takeIf { it.available }
  val owner get() = ledger.owner

  internal fun checkRoute(expected: TranscriptionPreferences?) {
    if (expected != null && expected != route) throw ChangedTranscriptionRoute()
  }

  private fun order(origin: Origin, consent: Boolean = false): TranscriptionOrder {
    val policy = preferences()
    return TranscriptionOrder(ledger.owner, newId(), origin, policy.paired, policy.pc, policy.local, consent)
  }

  internal fun permits(info: NoteInfo) = info.trashedAt == null && !info.locked && authorized(info)

  internal fun source(note: NotebookDocument, recording: Recording): TranscriptionSource {
    val waiting = recording.parts.any { it.asset.sha256 in note.missingMedia }
    return TranscriptionSource(note, recording.id, permits(note.info),
      media = if (waiting) Media.MISSING else Media.READY)
  }

  internal fun recover(load: (String) -> Pair<NotebookDocument, String?>?) {
    if (!startup && !outstanding && resultNote == null) return
    var last: Pair<NotebookDocument, String?>? = null
    fun lookup(id: String, recordingId: String): TranscriptionSource? {
      if (last?.first?.info?.id != id) last = load(id)
      val current = last?.first ?: return null
      val recording = current.recordings.singleOrNull { it.id == recordingId } ?: return null
      return source(current, recording)
    }
    fun proof(note: NotebookDocument): String? = last?.takeIf { it.first === note }?.second
    ledger.recoverStore(::proof, ::lookup, startup, resultNote)
    resultNote = null
    outstanding = false
    startup = false
  }

  internal fun completedRecording(note: NotebookDocument, draft: CaptureDraft): String? {
    if (note.draft != null || !automatic()) return null
    val current = note.recordings.singleOrNull { it.id == draft.recordingId } ?: return null
    if (current.parts.lastOrNull()?.id != draft.partId) return null
    return stage(listOf(source(note, current)), order(Origin.NOTES_RECORDING))
  }

  internal fun imported(notes: List<NotebookDocument>, expected: TranscriptionPreferences?): String? {
    val selected = order(Origin.IMPORT, consent = true)
    if (expected != null && expected != TranscriptionPreferences(selected.paired, selected.pc, selected.local)) {
      throw ChangedTranscriptionRoute()
    }
    return stage(sources(notes), selected)
  }

  internal fun requestAll(notes: List<NotebookDocument>): ConfirmedBatch =
    ledger.requestExisting(order(Origin.TRANSCRIBE_ALL), sources(notes))

  internal fun review(notes: List<NotebookDocument>, allowed: (NoteInfo) -> Boolean): TranscriptionReview {
    val selected = order(Origin.TRANSCRIBE_ALL)
    if (notes.any { !allowed(it.info) || !authorized(it.info) }) throw SecurityException()
    val destination = TranscriptionPreferences(selected.paired, selected.pc, selected.local)
    checkRoute(destination)
    return reviewOrders(ledger.scope, notes, sources(notes), destination, selected, ledger.read())
  }

  internal fun applyReview(
    review: TranscriptionReview, action: BatchAction, notes: List<NotebookDocument>, allowed: (NoteInfo) -> Boolean,
  ): TranscriptionReview {
    val selected = sources(notes)
    val updated = review.perform(action, selected, ledger) {
      checkRoute(review.route)
      if (notes.any { !allowed(it.info) || !authorized(it.info) }) throw SecurityException()
    }
    return reviewOrders(ledger.scope, notes, selected, review.route, review.order, updated)
  }

  private fun stage(sources: List<TranscriptionSource>, order: TranscriptionOrder): String? {
    val pending = sources.mapNotNull(order::prepare)
    if (pending.isEmpty()) return null
    outstanding = true
    return ledger.stage(pending)
  }

  private fun sources(notes: List<NotebookDocument>): List<TranscriptionSource> =
    notes.flatMap { note -> note.recordings.map { source(note, it) } }

  internal fun confirm(marker: String, notes: List<NotebookDocument>) {
    try {
      beforeConfirm()
      ledger.confirmPublished(marker, sources(notes))
      outstanding = false
    } catch (failure: Exception) {
      throw UnconfirmedPublication(failure)
    }
  }

  internal fun rememberResult(noteId: String) {
    resultNote = noteId
  }

  internal fun confirmResult(id: String, old: TranscriptionQueue, next: TranscriptionQueue) {
    rememberResult(id)
    try {
      beforeConfirm()
      ledger.update { current ->
        if (current != old) throw ConcurrentModificationException()
        next
      }
      resultNote = null
    } catch (failure: Exception) {
      throw UnconfirmedPublication(failure)
    }
  }

  /** A recording which still has to be heard. [failed]: only whoever uses the app can ask for it again. */
  class Waiting(val key: String, val noteId: String, val recordingId: String, val failed: Boolean)

  /** What is still to be heard, in the order in which it was asked. */
  fun waiting(): List<Waiting> = ledger.read().jobs.values.filterNot { it.finished }
    .map { Waiting(it.pending.requestKey, it.pending.noteId, it.pending.recordingId, it.failed) }

  /** Nobody has cancelled it, and it has not been given to someone else. */
  fun isActive(ticket: Ticket): Boolean = ledger.read().active(ticket) != null

  /**
   * Lotto F (Q7) · Legge in sola lettura lo stato delle registrazioni della nota [noteId] nella coda locale durevole.
   * Restituisce solo job non terminali (escludendo completati/annullati) così `VoicePanel` mostra badge onesti.
   */
  fun pendingStatesForNote(
    noteId: String,
    waitingMediaRecordingIds: Set<String> = emptySet(),
  ): Map<String, RecordingQueueState> {
    val queue = try {
      ledger.read()
    } catch (_: Exception) {
      return emptyMap()
    }
    val out = LinkedHashMap<String, RecordingQueueState>()
    for (job in queue.jobs.values) {
      if (job.pending.noteId != noteId || job.finished) continue
      val recId = job.pending.recordingId
      val state = when {
        job.failed -> RecordingQueueState.FAILED
        recId in waitingMediaRecordingIds -> RecordingQueueState.WAITING_MEDIA
        job.pc == Phase.SKIPPED && job.local != Phase.SKIPPED && job.localMode == LocalMode.CHARGING ->
          RecordingQueueState.CHARGING
        else -> RecordingQueueState.QUEUED
      }
      val previous = out[recId]
      if (previous == null || (previous == RecordingQueueState.FAILED && state != RecordingQueueState.FAILED)) {
        out[recId] = state
      }
    }
    return out
  }
}
