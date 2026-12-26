package dev.pampa.pampanotes.quaderno

import android.app.Application
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.Recording
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookCatalog
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.core.quaderno.voice.WaveDrafts
import dev.pampa.pampanotes.core.quaderno.voice.attachCapture
import dev.pampa.pampanotes.quaderno.capture.MicPhase
import dev.pampa.pampanotes.quaderno.capture.MicState
import dev.pampa.pampanotes.quaderno.capture.NotebookCapture
import dev.pampa.pampanotes.quaderno.capture.roomToKeep
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The voice is whole in its draft, but there is no room to bring it into the note. */
internal class NoRecordingSpace : IOException()

internal class NotebookRecording(
  private val context: Application, private val store: NotebookStore,
  /** Throws away what is only a copy of this app, when there is no room. */
  private val makeRoom: () -> Unit = {},
  private val available: (File) -> Long = { it.usableSpace },
) {
  private val directory = File(context.filesDir, "voice-drafts")
  private val drafts = WaveDrafts(directory)

  /** [quiet] is called when the note already says that it records, so nothing old can speak after it, and before the microphone. */
  suspend fun begin(session: NotebookSession, appendToRecordingId: String? = null, quiet: () -> Unit): Boolean {
    if (NotebookCapture.state.value.phase != MicPhase.IDLE) return false
    val current = session.state.value.document
    val draft = if (appendToRecordingId != null) {
      val index = current.recordings.indexOfFirst { it.id == appendToRecordingId }
      if (index < 0) return false
      val existing = current.recordings[index]
      CaptureDraft(
        recordingId = existing.id,
        title = existing.title.ifBlank { context.getString(R.string.qn_record_name, index + 1) },
        append = true,
      )
    } else {
      CaptureDraft(title = context.getString(R.string.qn_record_name, current.recordings.size + 1))
    }
    val target = withContext(Dispatchers.IO) { drafts.target(draft.partId).also { check(!it.exists()) } }
    if (!session.reserveRecording(draft)) return false
    if (!session.flush()) return false
    quiet()
    return NotebookCapture.start(context, draft.partId, target)
  }

  /**
   * A private file which grows writes what is new twice. Once the voice belongs to the note, every save carries it: on a
   * full disk they would all fail, with whatever is written meanwhile. Until there is room it waits in its draft.
   */
  private fun checkSpace(partId: String) {
    if (hasRoomFor(partId)) return
    makeRoom()
    if (!hasRoomFor(partId)) throw NoRecordingSpace()
  }

  /** Whether the voice which waits in its draft would enter the note now. */
  fun hasRoomFor(partId: String): Boolean {
    val bytes = drafts.target(partId).length()
    return bytes <= 44 || available(directory) >= roomToKeep(bytes)
  }

  /** Lotto CX · The voice of [partId] waits, nobody is recording it, and there is room for it now. */
  suspend fun canRecover(partId: String): Boolean {
    val live = NotebookCapture.state.value
    if (live.partId == partId && !live.terminal) return false
    return withContext(Dispatchers.IO) {
      if (drafts.target(partId).length() <= 44) return@withContext false
      if (!hasRoomFor(partId)) makeRoom()
      hasRoomFor(partId)
    }
  }

  /** The same for the notes of the library. Only their labels are read: what is written in them is nobody's business here (D54). */
  suspend fun canRecover(notes: Set<String>): Boolean = notes.any { id ->
    withContext(Dispatchers.IO) { runCatching { store.waitingPart(id) }.getOrNull() }?.let { canRecover(it) } == true
  }

  suspend fun commit(session: NotebookSession, partId: String): Boolean = withContext(Dispatchers.IO) {
    lock.withLock {
      val before = session.state.value
      try {
        if (before.document.draft?.partId == partId) {
          checkSpace(partId)
          val part = drafts.inspect(partId)
          val target = drafts.target(partId)
          check(session.finishRecording(partId, part, target.takeIf { part != null }) { target.delete() })
        } else {
          check(before.document.recordings.any { recording -> recording.parts.any { it.id == partId } })
          if (before.save == SaveState.FAILED) session.retry()
        }
        check(session.flush())
        session.state.value.document.recordings.any { recording -> recording.parts.any { it.id == partId } }
      } finally {
        NotebookCapture.release(partId)
      }
    }
  }

  data class Recovery(val active: String?, val notice: Int?)

  suspend fun recover(catalog: NotebookCatalog): Recovery = withContext(Dispatchers.IO) {
    lock.withLock {
      var active: String? = null
      var notice: Int? = null
      val awaited = hashSetOf<String>()
      for (id in catalog.recordingDrafts) {
        try {
          val document = store.load(id)
          val draft = document.draft ?: continue
          val partId = draft.partId
          awaited += partId
          val live = NotebookCapture.state.value
          if (live.partId == partId && !live.terminal) {
            active = id
            continue
          }
          val part = try {
            checkSpace(partId)
            drafts.inspect(partId).also { part ->
              val assets = if (part == null) emptyMap() else mapOf(part.asset.sha256 to drafts.target(partId))
              store.save(document.attachCapture(part), assets)
              drafts.target(partId).delete()
            }
          } finally {
            // As in [commit]: a voice which waits for room is in its draft. The microphone is free for the next one.
            NotebookCapture.release(partId)
          }
          if (notice == null) notice = if (part == null) R.string.qn_record_empty else R.string.qn_record_recovered
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: NoRecordingSpace) {
          if (notice != R.string.qn_record_incomplete) notice = R.string.qn_record_space
        } catch (_: Exception) {
          notice = R.string.qn_record_incomplete
        }
      }
      if (catalog.unreadable == 0 && active == null && notice != R.string.qn_record_incomplete) {
        val alone = removePublishedDrafts(catalog) - awaited
        // A note of a newer app does not say which voice it is waiting for.
        val taken = if (catalog.unsupported.isEmpty()) takeIn(alone, catalog) else null
        if (taken != null && (notice == null || notice == R.string.qn_record_empty)) notice = taken
      }
      Recovery(active, notice)
    }
  }

  /**
   * Lotto DB · A voice which is in no note, and which no note is waiting for: whatever has happened to its note, a recording is never thrown away. It gets one of
   * its own. Nobody knows any more whether it was of a protected one (D54): where there are some, this is protected too. What is left without room is said: no
   * note shows it, and no backup has it.
   */
  private fun takeIn(alone: Set<String>, catalog: NotebookCatalog): Int? {
    var notice: Int? = null
    for (partId in alone) try {
      checkSpace(partId)
      val part = drafts.inspect(partId)
      if (part != null) {
        val wave = drafts.target(partId)
        val title = context.getString(R.string.qlottodb_voice_alone)
        store.save(NotebookDocument(info = NoteInfo(title = title, locked = catalog.notes.any { it.locked }, createdAt = wave.lastModified()),
          recordings = listOf(Recording(parts = listOf(part), startedAt = (wave.lastModified() - part.durationMs).coerceAtLeast(0L)))), mapOf(part.asset.sha256 to wave))
        if (notice == null) notice = R.string.qlottodb_voice_found
      }
      drafts.target(partId).delete()
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: NoRecordingSpace) {
      notice = R.string.qlottodb_voice_room
    } catch (_: Exception) {
      // It stays where it is, and the next time it is tried again.
    }
    return notice
  }

  /** What is left: the drafts which are in no note at all, not even in the trash. Nothing, when some note cannot be asked. */
  private fun removePublishedDrafts(catalog: NotebookCatalog): Set<String> {
    val candidates = directory.listFiles().orEmpty().filter {
      it.extension == "wav" && it.isFile && NotebookDocument.validId(it.nameWithoutExtension)
    }.mapTo(mutableSetOf()) { it.nameWithoutExtension }
    candidates.remove(NotebookCapture.state.value.partId)
    val somewhere = hashSetOf<String>()
    val prints = hashMapOf<String, String>()
    var sure = true
    // The ones of the trash are asked only about what is not in the others.
    for (id in catalog.durations.keys + catalog.notes.filter { it.trashedAt != null }.map { it.id }) {
      if (candidates.all { it in somewhere }) break
      try {
        val note = store.load(id)
        note.draft?.let { somewhere += it.partId }
        for (voice in note.recordings) for (part in voice.parts) {
          // By its name, or by what is in it: moved to another note, or copied, it is called something else.
          val draft = candidates.firstOrNull { it == part.id } ?: candidates.firstOrNull { name ->
            part.asset.mime == "audio/wav" && drafts.target(name).length() == part.asset.bytes &&
              prints.getOrPut(name) { NotebookArchive.sha256(drafts.target(name)) } == part.asset.sha256
          } ?: continue
          somewhere += draft
          if (note.draft != null || part.asset.mime != "audio/wav") continue
          val wave = drafts.target(draft)
          if (part.asset.bytes != wave.length() || prints.getOrPut(draft) { NotebookArchive.sha256(wave) } != part.asset.sha256) continue
          store.verifyAsset(id, part.asset)
          if (wave.delete()) candidates.remove(draft)
        }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        // Keep the draft if either copy cannot be verified.
        sure = false
      }
    }
    return if (sure) candidates - somewhere else emptySet()
  }

  private companion object {
    val lock = Mutex()
  }
}

internal val MicState.terminal: Boolean get() = phase == MicPhase.STOPPED || phase == MicPhase.FAILED

internal fun NotebookSession.recordingTime(): AudioAnchor? {
  val live = NotebookCapture.state.value
  val part = state.value.document.draft?.partId ?: return null
  return if (part == live.partId && live.phase == MicPhase.RECORDING) {
    AudioAnchor(part, NotebookCapture.elapsedMs())
  } else null
}

/** The voice paused or ended under the pen: the mark begun at [start] reaches the last moment which was heard. */
internal fun NotebookSession.recordedSince(start: AudioAnchor): AudioAnchor? {
  val note = state.value.document
  if (note.draft?.partId == start.partId) {
    val heard = if (NotebookCapture.state.value.partId == start.partId) NotebookCapture.elapsedMs() else 0L
    return start.copy(endMs = maxOf(start.endMs, heard))
  }
  val part = note.recordings.firstNotNullOfOrNull { voice -> voice.parts.find { it.id == start.partId } } ?: return null
  return start.copy(startMs = minOf(start.startMs, part.durationMs), endMs = part.durationMs)
}
