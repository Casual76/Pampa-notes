package dev.pampa.pampanotes.quaderno.editor

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.Crop
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import kotlinx.coroutines.CancellationException
import kotlin.math.*

@Composable
internal fun PagePictures(page: NotePage, close: () -> Unit, select: (PageImage) -> Unit) {
  val images = remember(page.images) { page.images.filterNot { it.locked } }
  val linked = remember(page.text.figures) { page.text.figures.mapNotNullTo(hashSetOf()) { it.imageId } }
  val title = stringResource(R.string.qn_manage_photos)
  FluidGlassModalPortal(visible = true, onDismissRequest = close,
    presentation = FluidGlassModalPresentation.Sheet, paneTitle = title) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(focus) { focus.requestFocus() }
    FluidSheetScaffold(title = title, modifier = Modifier.dismissPageSheetOnEscape(close), scrollable = false) {
      LazyColumn(Modifier.fillMaxWidth().focusRequester(focus).focusable()) {
        fluidGroupedItems(images.size, key = { images[it].id }, animateItems = false) { index ->
          val image = images[index]
          FluidListRow(
            title = stringResource(R.string.qn_photo_number, index + 1),
            subtitle = stringResource(if (image.id in linked) R.string.qn_photo_following else R.string.qn_photo_fixed),
            leading = { Icon(FluidIcons.Image, null) },
            disclosure = true,
            onClick = { select(image) },
          )
        }
      }
    }
  }
}

@Composable
internal fun ImageEditorDialog(
  image: PageImage,
  noteId: String,
  media: NotebookMedia,
  following: Boolean,
  waiting: Boolean,
  onDismiss: () -> Unit,
  apply: (PageImage?, Boolean) -> Unit,
) {
  val bitmap by produceState<Bitmap?>(null, image.asset, noteId, waiting) {
    value = null
    if (waiting) return@produceState
    value = try {
      media.bitmap(noteId, image.asset, 1280)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      null
    }
  }
  var crop by remember(image) { mutableStateOf(image.crop) }
  var scale by remember(image) { mutableFloatStateOf(1f) }
  var rotation by remember(image) { mutableFloatStateOf(image.rotation) }
  val label = stringResource(R.string.qn_crop)
  val result = if (crop == image.crop && scale == 1f && rotation == image.rotation) image
    else image.reframed(crop, scale, rotation)
  FluidGlassSheet(visible = true, onDismissRequest = onDismiss, paneTitle = label) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(focus) { focus.requestFocus() }
    FluidSheetScaffold(
      title = label,
      modifier = Modifier.dismissPageSheetOnEscape(onDismiss).focusRequester(focus).focusable(),
      actions = {
        FluidButton(stringResource(R.string.qn_apply), { apply(result, false) },
          enabled = !waiting && result != null && bitmap != null, fillWidth = true)
        FluidButton(stringResource(R.string.qn_cancel), onDismiss, style = FluidButtonStyle.Plain, fillWidth = true)
      },
    ) {
      if (following) {
        FluidButton(stringResource(R.string.qn_pin_photo), { apply(result, true) },
          enabled = result != null, style = FluidButtonStyle.Tinted, fillWidth = true)
      }
      val source = bitmap.takeUnless { waiting }
      if (source != null) {
        CropArea(source, crop) { crop = it }
      } else if (waiting) {
        Text(androidx.compose.ui.res.pluralStringResource(R.plurals.qn_waiting_images, 1, 1),
          style = MaterialTheme.typography.bodyMedium)
      } else {
        Text(stringResource(R.string.qn_working), style = MaterialTheme.typography.bodyMedium)
      }
      Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing, Alignment.CenterHorizontally),
      ) {
        if (!waiting) {
          FluidCapsuleAction(FluidIcons.ExpandMore, stringResource(R.string.qn_smaller), {
            scale = (scale / 1.15f).coerceAtLeast(.1f)
          })
          Text("${(scale * 100).roundToInt()}%", style = MaterialTheme.typography.labelLarge)
          FluidCapsuleAction(FluidIcons.ExpandLess, stringResource(R.string.qn_larger), {
            scale = (scale * 1.15f).coerceAtMost(5f)
          })
          FluidCapsuleAction(FluidIcons.RotateRight, stringResource(R.string.qn_rotate), {
            rotation = (rotation + 90) % 360
          })
          FluidCapsuleAction(FluidIcons.History, stringResource(R.string.qn_restore), {
            rotation = 0f
            scale = 1f
            crop = Crop()
          })
        }
        FluidCapsuleAction(FluidIcons.Delete, stringResource(R.string.qn_delete), { apply(null, false) }, destructive = true)
      }
    }
  }
}

internal fun PageImage.reframed(next: Crop, scale: Float, turn: Float): PageImage? {
  val originalWidth = width / (crop.right - crop.left)
  val originalHeight = height / (crop.bottom - crop.top)
  val newWidth = (next.right - next.left) * originalWidth * scale
  val newHeight = (next.bottom - next.top) * originalHeight * scale
  val deltaX = (next.left + next.right - crop.left - crop.right) * originalWidth / 2
  val deltaY = (next.top + next.bottom - crop.top - crop.bottom) * originalHeight / 2
  val angle = Math.toRadians(rotation.toDouble())
  val centerX = left + width / 2 + (cos(angle) * deltaX - sin(angle) * deltaY).toFloat()
  val centerY = top + height / 2 + (sin(angle) * deltaX + cos(angle) * deltaY).toFloat()
  val nextLeft = centerX - newWidth / 2
  val nextTop = centerY - newHeight / 2
  if (newWidth !in .01f..100_000f || newHeight !in .01f..100_000f ||
    nextLeft !in -100_000f..100_000f || nextTop !in -100_000f..10_000_000f) return null
  return copy(left = nextLeft, top = nextTop, width = newWidth, height = newHeight, crop = next, rotation = turn)
}

@Composable
private fun CropArea(source: Bitmap, crop: Crop, onCrop: (Crop) -> Unit) {
  val outline = MaterialTheme.colorScheme.primary
  val minimumX = max(.035f, 2f / source.width).coerceAtMost(1f)
  val minimumY = max(.035f, 2f / source.height).coerceAtMost(1f)
  val latest by rememberUpdatedState(crop)
  val update by rememberUpdatedState(onCrop)
  val shrink = stringResource(R.string.qn_crop)
  val restore = stringResource(R.string.qn_restore)
  Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
    Box(Modifier.fillMaxWidth().heightIn(max = FluidFloatingCapsuleDefaults.Height * 5)
      .aspectRatio(source.width.toFloat() / source.height, matchHeightConstraintsFirst = true)) {
      Image(source.asImageBitmap(), null, Modifier.matchParentSize(), contentScale = ContentScale.FillBounds)
      Canvas(Modifier.matchParentSize().semantics {
        contentDescription = shrink
        customActions = listOf(
          CustomAccessibilityAction(shrink) {
            if (crop.right - crop.left > minimumX + .1f && crop.bottom - crop.top > minimumY + .1f) {
              update(Crop(crop.left + .05f, crop.top + .05f, crop.right - .05f, crop.bottom - .05f))
              true
            } else false
          },
          CustomAccessibilityAction(restore) { update(Crop()); true },
        )
      }.pointerInput(source) {
        var left = false
        var top = false
        detectDragGestures(onDragStart = { start ->
          left = start.x < size.width * (latest.left + latest.right) / 2
          top = start.y < size.height * (latest.top + latest.bottom) / 2
        }) { change, amount ->
          change.consume()
          val before = latest
          val dx = amount.x / size.width
          val dy = amount.y / size.height
          val nextLeft = if (left) (before.left + dx).coerceIn(0f, max(0f, before.right - minimumX)) else before.left
          val nextTop = if (top) (before.top + dy).coerceIn(0f, max(0f, before.bottom - minimumY)) else before.top
          val nextRight = if (!left) (before.right + dx).coerceIn(min(1f, before.left + minimumX), 1f) else before.right
          val nextBottom = if (!top) (before.bottom + dy).coerceIn(min(1f, before.top + minimumY), 1f) else before.bottom
          update(Crop(nextLeft, nextTop, nextRight, nextBottom))
        }
      }) {
        val left = size.width * crop.left
        val top = size.height * crop.top
        val right = size.width * crop.right
        val bottom = size.height * crop.bottom
        val mask = Color.Black.copy(alpha = .6f)
        drawRect(mask, size = Size(size.width, top))
        drawRect(mask, Offset(0f, bottom), Size(size.width, size.height - bottom))
        drawRect(mask, Offset(0f, top), Size(left, bottom - top))
        drawRect(mask, Offset(right, top), Size(size.width - right, bottom - top))
        drawRect(outline, Offset(left, top), Size(right - left, bottom - top), style = Stroke(2 * density))
        for (posX in listOf(left, right)) for (posY in listOf(top, bottom)) {
          drawCircle(outline, 7 * density, Offset(posX, posY))
        }
      }
    }
  }
}
