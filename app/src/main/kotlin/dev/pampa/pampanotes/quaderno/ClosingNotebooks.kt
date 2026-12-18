package dev.pampa.pampanotes.quaderno

import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import java.io.File
import kotlinx.coroutines.*

/**
 * Register the last writer synchronously when the Activity's owner is destroyed. Its successor
 * must wait before scanning the library, including the case where a save failed and only the
 * journal can supply the last strokes. No blocking on the main thread.
 */
internal object ClosingNotebooks {
  private val jobs = mutableMapOf<File, MutableSet<Job>>()

  fun release(library: File, editor: NotebookSession) {
    val task = CoroutineScope(Dispatchers.IO).launch(start = CoroutineStart.LAZY) {
      editor.flush()
      editor.releaseInk()
    }
    synchronized(jobs) { jobs.getOrPut(library) { mutableSetOf() }.add(task) }
    task.invokeOnCompletion {
      synchronized(jobs) {
        jobs[library]?.let {
          it.remove(task)
          if (it.isEmpty()) jobs.remove(library)
        }
      }
    }
    task.start()
  }

  suspend fun await(library: File) {
    while (true) {
      val closing = synchronized(jobs) { jobs[library]?.toList() ?: return }
      closing.joinAll()
    }
  }
}
