package dev.pampa.pampanotes.quaderno

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.view.DragEvent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.FluidMetrics
import dev.antigravity.fluidengine.ui.fluid.FluidScreenDefaults
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.text.TextLinks

/** Files dragged in from another window. They take the road of the shared ones: same questions, same refusals. */
internal object DroppedFiles {
  /**
   * Whether this drag is for the whole window. Over an open note only a file is: a photo and a sentence have their own
   * place on its sheet. What moves inside Quaderno never is.
   */
  fun expects(event: DragEvent, noteOpen: Boolean): Boolean {
    val kinds = event.clipDescription ?: return false
    if (event.localState != null || kinds.mimeTypeCount == 0) return false
    return !noteOpen || (0 until kinds.mimeTypeCount).any { !kinds.isWordsOrPicture(it) }
  }

  private fun ClipDescription.isWordsOrPicture(index: Int): Boolean =
    getMimeType(index).let { it.startsWith("text/") || it.startsWith("image/") }

  /** The files of a clip. Next to words a file is only their preview, as in a share. */
  fun files(clip: ClipData): List<Uri> {
    val items = List(clip.itemCount) { clip.getItemAt(it) }
    return if (items.any { !it.text.isNullOrBlank() }) emptyList()
    else items.mapNotNull { item -> item.uri?.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT } }
  }

  /** Null when there is nothing to take. The permission to read lasts until [SharedContent.release]. */
  fun take(context: Context, event: DragEvent): SharedContent? {
    val clip = event.clipData ?: return null
    val files = files(clip)
    if (files.isEmpty()) {
      val items = List(clip.itemCount) { clip.getItemAt(it) }
      // As in SharedText.of: an address is words only when it is a safe link, never a file:// or content:// one.
      val words = items.mapNotNull { it.text ?: it.uri?.let { uri -> TextLinks.normalizeSafeUrl(uri.toString()) } }
      val text = SharedContent(text = words.singleOrNull() ?: words.joinToString("\n"))
      // An address which is no words is refused like a shared one, with its message.
      return if (text.hasText) text else items.mapNotNull { it.uri }.takeIf { it.isNotEmpty() }?.let { SharedContent(it) }
    }
    var owner = context
    while (owner is ContextWrapper && owner !is Activity) owner = owner.baseContext
    // Without it the file cannot be read, and the import says so.
    val permission = try {
      (owner as? Activity)?.requestDragAndDropPermissions(event)
    } catch (_: SecurityException) {
      null
    }
    return SharedContent(files, release = {
      try {
        permission?.release()
      } catch (_: SecurityException) {
        // The other app may already have taken it back.
      }
    })
  }
}

/** The whole window receives what no open sheet has a place for, and says so while it is above. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DropWindow(noteOpen: Boolean, receive: (SharedContent) -> Unit, content: @Composable BoxScope.() -> Unit) {
  val context = LocalContext.current
  val open by rememberUpdatedState(noteOpen)
  val take by rememberUpdatedState(receive)
  var above by remember { mutableStateOf(false) }
  val target = remember(context) {
    object : DragAndDropTarget {
      override fun onEntered(event: DragAndDropEvent) { above = true }
      override fun onExited(event: DragAndDropEvent) { above = false }
      override fun onEnded(event: DragAndDropEvent) { above = false }
      override fun onDrop(event: DragAndDropEvent): Boolean {
        above = false
        take(DroppedFiles.take(context, event.toAndroidDragEvent()) ?: return false)
        return true
      }
    }
  }
  Box(Modifier.fillMaxSize().dragAndDropTarget({ DroppedFiles.expects(it.toAndroidDragEvent(), open) }, target)) {
    content()
    if (above) Surface(Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(FluidScreenDefaults.HorizontalPadding)
      .testTag("qdrop:above"), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.inverseSurface) {
      Text(stringResource(R.string.qlottobj_drop_here), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.inverseOnSurface, modifier = Modifier.padding(FluidMetrics.GlassSpacing))
    }
  }
}
