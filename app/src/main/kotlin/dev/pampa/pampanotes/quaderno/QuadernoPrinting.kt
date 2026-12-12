package dev.pampa.pampanotes.quaderno

import android.net.Uri
import android.print.PrintJob
import android.print.PrintJobInfo
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.antigravity.fluidengine.ui.fluid.output.FluidPrint
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

internal class PrintPreview(val file: File, val title: String, val id: String, val revision: Long) {
  var job: PrintJob? = null

  suspend fun confirmedBy(store: NotebookStore): Boolean = withContext(Dispatchers.IO) {
    file.isFile && store.revisions(listOf(id))[id] == revision
  }

  fun accepts(session: NotebookSession?): Boolean {
    val current = session?.state?.value ?: return false
    return current.save == SaveState.SAVED && current.document.info.id == id &&
      current.document.revision == revision && current.document.draft == null
  }
}

@Composable
internal fun PrintFromActivity(model: QuadernoViewModel) {
  val preview = model.printPreview ?: return
  val activity = LocalActivity.current
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  LaunchedEffect(preview, activity) {
    try {
      lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
      if (!preview.file.isFile || !model.canPrint(preview) || !preview.accepts(model.session)) {
        model.printFinished(preview, R.string.qn_export_changed)
        return@LaunchedEffect
      }
      val previous = preview.job
      if (previous == null || previous.info.state == PrintJobInfo.STATE_CREATED) {
        // The adapter belongs to its Activity. Only an unqueued job may need a new one.
        val job = checkNotNull(FluidPrint.printPdf(requireNotNull(activity), Uri.fromFile(preview.file), preview.title))
        preview.job = job
        while (job.info.state == PrintJobInfo.STATE_CREATED) {
          delay(500L)
          lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
        }
      }
      model.printFinished(preview)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      model.printFinished(preview, R.string.qn_print_failed)
    }
  }
}
