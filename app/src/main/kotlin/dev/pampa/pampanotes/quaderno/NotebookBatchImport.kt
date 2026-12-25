package dev.pampa.pampanotes.quaderno

import android.content.Context
import android.net.Uri
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.legacy.LegacyWarning
import dev.pampa.pampanotes.core.quaderno.library.FolderPlan
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.storage.NotebookBatch
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.storage.SamsungAlreadyImported
import dev.pampa.pampanotes.core.quaderno.storage.SamsungCheckUnavailable
import dev.pampa.pampanotes.core.quaderno.storage.UnsupportedDocument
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
  /** The folders which will be made for these notes, and where each of them goes. */
  val folders: FolderPlan? = null,
  /** How the folder of each note is called, from the first one on. */
  val names: Map<String, String> = emptyMap(),
  /** Files of the chosen folder which are not notes. */
  val others: Int = 0,
  /** Folders inside of it which stay out, and why. */
  val closed: List<ImportFailure> = emptyList(),
) {
  /** Something of the original is not in the copy, or is not sure: a photo, a drawing in a group, the time of a voice. */
  val toCheck: List<NoteInfo> get() = notes.filter { note -> note.conversion?.let { it.missingImages > 0 || it.skippedObjects > 0 || it.uncertainTiming } == true }
}

internal suspend fun prepareBatch(
  context: Context,
  store: NotebookStore,
  folder: String,
  uris: List<Uri>,
  most: Int = MAX_IMPORTED,
  plan: FolderPlan? = null,
  names: Map<String, String> = emptyMap(),
  others: Int = 0,
  closed: List<ImportFailure> = emptyList(),
  progress: suspend (Int) -> Unit,
): BatchReview {
  require(plan == null || plan.destinations.size == uris.size)
  require(uris.size in (if (plan == null) 2 else 1)..MAX_IMPORTED)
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
      var item: ImportPreview? = null
      try {
        val ready = files.prepare(uri, plan?.destinations?.get(index) ?: folder, knownSamsung = { hash ->
          hash in staged || hash in previous && store.samsungSources(setOf(hash)).isNotEmpty()
        })
        item = ready
        if (notes.size + ready.documents.size > most) throw ImportTooMany()
        val published = if (ready.published) ready.documents else files.confirm(ready, staging = true)
        check(published.none { it.info.id in revisions } && published.map { it.info.id }.toSet().size == published.size)
        // From here on nothing can fail: a file is in with all its notes, or it is not.
        for (note in published) {
          notes.add(note.info)
          revisions[note.info.id] = note.revision
          recordingCount += note.recordings.count { it.canTranscribe }
          if (note.info.locked) lockedAudioDigests.addAll(note.audioDigests())
          if (note.recordings.any { it.parts.any { part -> part.needsReview } }) unverified.add(note.info.id)
          note.originals.filter { it.mime == "application/sdocx" }.mapTo(staged) { it.sha256 }
        }
        warnings.addAll(ready.legacyWarnings)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Exception) {
        // Without room the others would not come in either.
        if (error.isNoSpace()) throw NoImportSpace()
        batch.keepOnly(revisions.keys)
        val name = runCatching { files.title(uri) }.getOrNull()?.ifBlank { null }
          ?: context.getString(R.string.qn_batch_file, index + 1)
        val reason = when (error) {
          is SamsungAlreadyImported -> R.string.qn_samsung_known
          is SamsungCheckUnavailable -> R.string.qn_samsung_check_skipped
          is UnsupportedDocument -> R.string.qmulti_unsupported_import
          is SecurityException -> R.string.qn_import_secure
          else -> importProblem(error) ?: R.string.qn_import_failed
        }
        failures.add(ImportFailure(name, reason))
      } finally {
        item?.directory?.deleteRecursively()
      }
    }
    return BatchReview(batch, revisions, notes, failures, warnings, recordingCount > 0, uris.size,
      recordingCount, unverified, lockedAudioDigests, plan, names, others, closed)
  } catch (error: Throwable) {
    batch.close()
    throw error
  }
}
