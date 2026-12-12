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
  ): Job? {
    if (busy) return null
    val requested = selection.toSet()
    val job = scope.launch(start = CoroutineStart.LAZY) {
      val self = coroutineContext[Job]
      try {
        val result = withContext(Dispatchers.Default) { edit(requested) }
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
