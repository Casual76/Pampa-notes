package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Owned by one editor. UI commands and publication are serialized on its main thread. */
internal class SelectionWork {
  private var running by mutableStateOf<Job?>(null)
  val busy get() = running != null

  fun cancel(): Boolean {
    val job = running ?: return false
    running = null
    job.cancel()
    return true
  }

  fun submit(
    scope: CoroutineScope,
    selection: Set<String>,
    edit: (Set<String>) -> NotePage?,
    publish: (Set<String>, NotePage?) -> Unit,
  ): Job? = run(scope, selection, { ids -> withContext(Dispatchers.Default) { edit(ids) } }, publish)

  /** The session prepares on a worker and commits on our dispatcher. Cancelling a selection
   * while that worker runs must also prevent the commit, not just dismiss the panel. */
  fun transfer(
    scope: CoroutineScope,
    selection: Set<String>,
    change: suspend (Set<String>) -> Boolean,
    done: (Boolean) -> Unit,
  ): Job? = run(scope, selection, change) { _, accepted -> done(accepted) }

  private fun <T> run(
    scope: CoroutineScope,
    selection: Set<String>,
    edit: suspend (Set<String>) -> T,
    publish: (Set<String>, T) -> Unit,
  ): Job? {
    if (busy) return null
    val requested = selection.toSet()
    val job = scope.launch(start = CoroutineStart.LAZY) {
      val self = coroutineContext[Job]
      try {
        val result = edit(requested)
        if (running === self) {
          running = null
          publish(requested, result)
        }
      } finally {
        if (running === self) running = null
      }
    }
    running = job
    if (!job.start()) running = null
    return job
  }
}
