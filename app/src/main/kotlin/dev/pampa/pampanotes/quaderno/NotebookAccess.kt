package dev.pampa.pampanotes.quaderno

import android.content.Context
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.storage.StagedSamsung
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

internal class UnclassifiedFolder : SecurityException()

internal suspend fun Context.notebookFolders(): LibraryPreferences = try {
  libraryPreferences.data.first()
} catch (_: IOException) {
  // The explicitly public root remains available. Never infer parentage on read errors.
  LibraryPreferences()
}

internal fun LibraryPreferences.requireFolder(id: String) {
  if (!classified(id)) throw UnclassifiedFolder()
}

/** Serialize the final authorization and publication with folder changes. All
 * media have already been projected and staged. No preferences are changed. */
internal suspend fun Context.publishSamsung(staged: StagedSamsung): NotebookDocument = withContext(Dispatchers.IO) {
  lateinit var published: NotebookDocument
  libraryPreferences.updateData { current ->
    published = staged.publish { info ->
      current.requireFolder(info.folderId)
      true
    }
    current
  }
  published
}

internal suspend fun Context.noteRevisions(
  store: NotebookStore,
  ids: List<String>,
  extraCheck: (dev.pampa.pampanotes.core.quaderno.model.NoteInfo) -> Boolean = { true },
) = withContext(Dispatchers.IO) {
  val folders = notebookFolders()
  store.revisions(ids) { info ->
    folders.requireFolder(info.folderId)
    if (!extraCheck(info)) throw SecurityException("Note unavailable")
    true
  }
}
