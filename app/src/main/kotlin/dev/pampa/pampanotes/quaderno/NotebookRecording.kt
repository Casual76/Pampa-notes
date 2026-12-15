package dev.pampa.pampanotes.quaderno

import android.app.Application
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookCatalog
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.core.quaderno.voice.WaveDrafts
import dev.pampa.pampanotes.core.quaderno.voice.attachCapture
import dev.pampa.pampanotes.quaderno.capture.MicPhase
import dev.pampa.pampanotes.quaderno.capture.MicState
import dev.pampa.pampanotes.quaderno.capture.NotebookCapture
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class NotebookRecording(private val context: Application, private val store: NotebookStore) {
  private val directory = File(context.filesDir, "voice-drafts")
  private val drafts = WaveDrafts(directory)

  suspend fun begin(session: NotebookSession, appendToRecordingId: String? = null): Boolean {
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
    return NotebookCapture.start(context, draft.partId, target)
  }

  suspend fun commit(session: NotebookSession, partId: String): Boolean = withContext(Dispatchers.IO) {
    lock.withLock {
      val before = session.state.value
      try {
        if (before.document.draft?.partId == partId) {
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
      for (id in catalog.recordingDrafts) {
        try {
          val document = store.load(id)
          val draft = document.draft ?: continue
          val partId = draft.partId
          val live = NotebookCapture.state.value
          if (live.partId == partId && !live.terminal) {
            active = id
            continue
          }
          val part = drafts.inspect(partId)
          val assets = if (part == null) emptyMap() else mapOf(part.asset.sha256 to drafts.target(partId))
          store.save(document.attachCapture(part), assets)
          drafts.target(partId).delete()
          NotebookCapture.release(partId)
          if (notice == null) notice = if (part == null) R.string.qn_record_empty else R.string.qn_record_recovered
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          notice = R.string.qn_record_incomplete
        }
      }
      if (catalog.unreadable == 0 && active == null && notice != R.string.qn_record_incomplete) {
        removePublishedDrafts(catalog)
      }
      Recovery(active, notice)
    }
  }

  private fun removePublishedDrafts(catalog: NotebookCatalog) {
    val candidates = directory.listFiles().orEmpty().filter {
      it.extension == "wav" && it.isFile && NotebookDocument.validId(it.nameWithoutExtension)
    }.mapTo(mutableSetOf()) { it.nameWithoutExtension }
    candidates.remove(NotebookCapture.state.value.partId)
    for (id in catalog.durations.keys) {
      if (candidates.isEmpty()) break
      try {
        val note = store.load(id)
        if (note.draft != null) continue
        for (voice in note.recordings) for (part in voice.parts) {
          if (part.id !in candidates || part.asset.mime != "audio/wav") continue
          val wave = drafts.target(part.id)
          if (part.asset.bytes != wave.length() || NotebookArchive.sha256(wave) != part.asset.sha256) continue
          store.verifyAsset(id, part.asset)
          if (wave.delete()) candidates.remove(part.id)
        }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        // Keep the draft if either copy cannot be verified.
      }
    }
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
