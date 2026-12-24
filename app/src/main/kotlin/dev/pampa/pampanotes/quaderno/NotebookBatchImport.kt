package dev.pampa.pampanotes.quaderno

import android.content.Context
import android.net.Uri
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.legacy.IncompleteLegacyAudio
import dev.pampa.pampanotes.core.quaderno.legacy.IncompleteLegacyTranscript
import dev.pampa.pampanotes.core.quaderno.legacy.LegacyWarning
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.storage.NotebookBatch
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.storage.SamsungAlreadyImported
import dev.pampa.pampanotes.core.quaderno.storage.SamsungCheckUnavailable
import dev.pampa.pampanotes.core.quaderno.storage.UnsupportedDocument
import dev.pampa.pampanotes.quaderno.media.LockedPdf
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.voiceexport.audioDigests
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class ImportFailure(val name: String, val reason: Int)

internal class BatchReview(
  val pending: NotebookBatch,
  val revisions: Map<String, Long>,
  val notes: List<NoteInfo>,
  val failures: List<ImportFailure>,
  val legacy: Set<LegacyWarning>,
  val hasAudio: Boolean,
  val sourceCount: Int,
  val recordingCount: Int = if (hasAudio) 1 else 0,
  val unverifiedVoice: Set<String> = emptySet(),
  val lockedAudioDigests: Set<String> = emptySet(),
)

internal suspend fun prepareBatch(
  context: Context,
  store: NotebookStore,
  folder: String,
  uris: List<Uri>,
  progress: suspend (Int) -> Unit,
): BatchReview {
  require(uris.size in 2..1000)
  val batch = store.beginBatch()
  try {
    val files = NotebookFiles(context, batch.store, NotebookMedia(context, batch.store))
    val failures = mutableListOf<ImportFailure>()
    val warnings = mutableSetOf<LegacyWarning>()
    val notes = mutableListOf<NoteInfo>()
    val revisions = linkedMapOf<String, Long>()
    val previous by lazy { store.samsungSources() }
    val staged = mutableSetOf<String>()
    val unverified = mutableSetOf<String>()
    val lockedAudioDigests = mutableSetOf<String>()
    var recordingCount = 0
    val job = currentCoroutineContext()
    for ((index, uri) in uris.withIndex()) {
      job.ensureActive()
      progress(index + 1)
      val item = try {
        files.prepare(uri, folder, knownSamsung = { hash ->
          !staged.add(hash) || hash in previous && store.samsungSources(setOf(hash)).isNotEmpty()
        })
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (space: NoImportSpace) {
        throw space
      } catch (error: Exception) {
        val name = runCatching { files.title(uri) }.getOrNull()?.ifBlank { null }
          ?: context.getString(R.string.qn_batch_file, index + 1)
        val reason = when (error) {
          is SamsungAlreadyImported -> R.string.qn_samsung_known
          is SamsungCheckUnavailable -> R.string.qn_samsung_check_skipped
          is UnsupportedDocument -> R.string.qmulti_unsupported_import
          is UnsupportedVoice -> R.string.qn_voice_unsupported
          is ImportTextTooLong -> R.string.qlottobl_text_too_long
          is LockedPdf -> R.string.qlottobq_pdf_password
          is IncompleteLegacyAudio -> R.string.qn_import_incomplete
          is IncompleteLegacyTranscript -> R.string.qn_legacy_missing_transcript
          is SecurityException -> R.string.qn_import_secure
          else -> R.string.qn_import_failed
        }
        failures.add(ImportFailure(name, reason))
        continue
      }
      try {
        require(notes.size + item.documents.size <= 1000)
        val published = if (item.published) item.documents else files.confirm(item, staging = true)
        warnings.addAll(item.legacyWarnings)
        for (note in published) {
          notes.add(note.info)
          check(revisions.put(note.info.id, note.revision) == null)
          recordingCount += note.recordings.count { it.canTranscribe }
          if (note.info.locked) lockedAudioDigests.addAll(note.audioDigests())
          if (note.recordings.any { it.parts.any { part -> part.needsReview } }) unverified.add(note.info.id)
        }
      } finally {
        item.directory.deleteRecursively()
      }
    }
    return BatchReview(batch, revisions, notes, failures, warnings, recordingCount > 0, uris.size,
      recordingCount, unverified, lockedAudioDigests)
  } catch (error: Throwable) {
    batch.close()
    throw error
  }
}
