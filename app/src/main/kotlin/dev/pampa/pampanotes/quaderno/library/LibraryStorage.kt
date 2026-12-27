package dev.pampa.pampanotes.quaderno.library

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.datastore.core.DataStore
import androidx.datastore.dataStore
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.library.LibrarySerializer
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.Paper
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Context.libraryFile by dataStore("quaderno_library.json", LibrarySerializer)

// A collector can miss an entire revoke-and-restore cycle while the UI is busy. Invalidate
// before each folder change in the serialized transaction, even if the new value is short-lived.
private data class FolderStore(private val file: DataStore<LibraryPreferences>) : DataStore<LibraryPreferences> by file {
  // DataStore runs a change where it was asked, and all the others wait for it: on a thread which is still there when the screen has gone.
  override suspend fun updateData(transform: suspend (LibraryPreferences) -> LibraryPreferences) = withContext(Dispatchers.IO) {
    file.updateData { old ->
      val next = transform(old)
      if (next.folders != old.folders) NotebookStore.revokeInkMemory()
      next
    }
  }
}

internal val Context.libraryPreferences: DataStore<LibraryPreferences>
  get() = FolderStore(libraryFile)

internal typealias LibraryChange = (LibraryPreferences) -> LibraryPreferences

internal class LibraryUpdates {
  private val changes = ArrayDeque<LibraryChange>()
  private var writing = false
  val pending get() = changes.isNotEmpty()

  fun enqueue(base: LibraryPreferences, change: LibraryChange): LibraryPreferences {
    val result = change(base)
    changes.addLast(change)
    return result
  }

  suspend fun flush(write: suspend (LibraryChange) -> LibraryPreferences): LibraryPreferences? {
    if (writing) return null
    writing = true
    try {
      var last: LibraryPreferences? = null
      while (changes.isNotEmpty()) {
        val batch = changes.toList()
        last = write { initial -> batch.fold(initial) { library, update -> update(library) } }
        repeat(batch.size) { changes.removeFirst() }
      }
      return last
    } finally {
      writing = false
    }
  }

  fun reset() = changes.clear()
}

/** [fallback] is the paper of the settings: a folder is remembered when it differs from that, «Bianca» included. */
internal suspend fun rememberNotebookPaper(context: Context, folderId: String, paper: Paper, fallback: Paper): Boolean =
  try {
    context.libraryPreferences.updateData { it.withPaper(folderId, paper, fallback) }
    true
  } catch (_: IOException) {
    false
  }

internal class LibraryStorage(
  val library: LibraryPreferences,
  val readFailed: Boolean,
  val writeFailed: Boolean,
  val retry: () -> Unit,
  val update: (LibraryChange) -> Unit,
)

@Composable
internal fun rememberLibraryStorage(notes: List<NoteInfo>): LibraryStorage? {
  val store = LocalContext.current.libraryPreferences
  val scope = rememberCoroutineScope()
  var saved by remember(store) { mutableStateOf<LibraryPreferences?>(null) }
  var optimistic by remember(store) { mutableStateOf<LibraryPreferences?>(null) }
  val edits = remember(store) { LibraryUpdates() }
  var readFailed by remember(store) { mutableStateOf(false) }
  var writeFailed by remember(store) { mutableStateOf(false) }
  var attempt by remember(store) { mutableIntStateOf(0) }
  LaunchedEffect(store, attempt) {
    try {
      store.data.collect {
        saved = it
        readFailed = false
      }
    } catch (_: IOException) {
      readFailed = true
      if (saved == null) saved = LibraryPreferences()
    }
  }
  val library = remember(saved, optimistic, notes) { (optimistic ?: saved)?.recover(notes) } ?: return null
  fun persist() {
    scope.launch {
      try {
        val stored = edits.flush { transform -> store.updateData { transform(it.recover(notes)) } } ?: return@launch
        saved = stored
        optimistic = null
        writeFailed = false
      } catch (_: IOException) {
        writeFailed = true
      } catch (failure: RuntimeException) {
        if (failure !is NoSuchElementException && failure !is IllegalArgumentException) throw failure
        edits.reset()
        optimistic = null
        writeFailed = true
      }
    }
  }
  fun update(transform: LibraryChange) {
    try {
      if (readFailed) {
        saved = transform(library)
        return
      }
      optimistic = edits.enqueue(optimistic ?: library, transform)
      persist()
    } catch (failure: RuntimeException) {
      if (failure !is NoSuchElementException && failure !is IllegalArgumentException) throw failure
      writeFailed = true
    }
  }
  return LibraryStorage(
    library, readFailed, writeFailed,
    retry = {
      if (edits.pending) persist() else {
        writeFailed = false
        attempt++
      }
    },
    update = ::update,
  )
}
