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
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.isPaperBackgroundPhoto
import dev.pampa.pampanotes.core.quaderno.model.Crop
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import kotlinx.coroutines.CancellationException
import kotlin.math.*

@Composable
internal fun PagePictures(page: NotePage, close: () -> Unit, select: (PageImage) -> Unit) {
  val images = remember(page) { page.images.filterNot { page.isPaperBackgroundPhoto(it) } }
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
          val subtitle = when {
            image.locked -> stringResource(R.string.qlottoe_image_locked_hint)
            image.id in linked -> stringResource(R.string.qn_photo_following)
            else -> stringResource(R.string.qn_photo_fixed)
          }
          FluidListRow(
            title = stringResource(R.string.qn_photo_number, index + 1),
            subtitle = subtitle,
            leading = { Icon(if (image.locked) FluidIcons.Lock else FluidIcons.Image, null) },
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
  onDuplicate: ((PageImage) -> Unit)? = null,
  draft: PhotoDraft = remember(image) { PhotoDraft("", image) },
) {
  // A photo which cannot be read is not one still being read: it can be turned, resized, unlocked or thrown away.
  var unreadable by remember(image.asset, noteId, waiting) { mutableStateOf(false) }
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
    unreadable = value == null
  }
  var crop by draft::crop
  var scale by draft::scale
  var rotation by draft::rotation
  var locked by draft::locked
  val label = stringResource(R.string.qn_crop)
  val baseResult = if (crop == image.crop && scale == 1f && rotation == image.rotation) image
    else image.reframed(crop, scale, rotation)
  val result = baseResult?.copy(locked = locked)
  FluidGlassSheet(visible = true, onDismissRequest = onDismiss, paneTitle = label) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(focus) { focus.requestFocus() }
    FluidSheetScaffold(
      title = label,
      modifier = Modifier.dismissPageSheetOnEscape(onDismiss).focusRequester(focus).focusable(),
      actions = {
        // A photo which is not here yet cannot be cut or turned, but it can be freed: then it can also be taken away.
        val ready = if (waiting) locked != image.locked else bitmap != null || unreadable
        val canApply = ready && result != null && (!image.locked || !locked)
        FluidButton(stringResource(R.string.qn_apply), { apply(result, false) },
          enabled = canApply, fillWidth = true)
        FluidButton(stringResource(R.string.qn_cancel), onDismiss, style = FluidButtonStyle.Plain, fillWidth = true)
      },
    ) {
      if (following) {
        FluidButton(stringResource(R.string.qn_pin_photo), { apply(result, true) },
          enabled = !locked && !image.locked && result != null, style = FluidButtonStyle.Tinted, fillWidth = true)
      }
      if (locked) {
        FluidInlineMessage(
          message = stringResource(R.string.qlottoe_image_locked_hint),
          tone = FluidTone.Info,
        )
      }
      val source = bitmap.takeUnless { waiting }
      if (source != null) {
        CropArea(source, crop, rotation, enabled = !locked) { crop = it }
      } else if (waiting) {
        Text(androidx.compose.ui.res.pluralStringResource(R.plurals.qn_waiting_images, 1, 1),
          style = MaterialTheme.typography.bodyMedium)
      } else if (unreadable) {
        FluidInlineMessage(message = stringResource(R.string.qlottobi_photo_unreadable), tone = FluidTone.Warning)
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
          }, enabled = !locked, grip = FluidPressGrip.YieldsToScroll)
          Text("${(scale * 100).roundToInt()}%", style = MaterialTheme.typography.labelLarge)
          FluidCapsuleAction(FluidIcons.ExpandLess, stringResource(R.string.qn_larger), {
            scale = (scale * 1.15f).coerceAtMost(5f)
          }, enabled = !locked, grip = FluidPressGrip.YieldsToScroll)
          FluidCapsuleAction(FluidIcons.Replay, stringResource(R.string.qlottoe_image_rotate_left), {
            rotation = (rotation + 270f) % 360f
          }, enabled = !locked, grip = FluidPressGrip.YieldsToScroll)
          FluidCapsuleAction(FluidIcons.RotateRight, stringResource(R.string.qlottoe_image_rotate_right), {
            rotation = (rotation + 90f) % 360f
          }, enabled = !locked, grip = FluidPressGrip.YieldsToScroll)
        }
        FluidCapsuleAction(
          if (locked) FluidIcons.Lock else FluidIcons.LockOpen,
          stringResource(if (locked) R.string.qlottoe_image_unlock else R.string.qlottoe_image_lock),
          { locked = !locked },
          selected = locked,
          grip = FluidPressGrip.YieldsToScroll,
        )
        if (!waiting) {
          if (onDuplicate != null && result != null) {
            FluidCapsuleAction(FluidIcons.ContentCopy, stringResource(R.string.qlottoe_image_duplicate), {
              onDuplicate(result)
            }, grip = FluidPressGrip.YieldsToScroll)
          }
          FluidCapsuleAction(FluidIcons.History, stringResource(R.string.qn_restore), {
            rotation = 0f
            scale = 1f
            crop = Crop()
            locked = false
          }, enabled = !locked, grip = FluidPressGrip.YieldsToScroll)
        }
        FluidCapsuleAction(
          FluidIcons.Delete,
          stringResource(R.string.qn_delete),
          { apply(null, false) },
          enabled = !locked && !image.locked,
          destructive = true,
          grip = FluidPressGrip.YieldsToScroll,
        )
      }
    }
  }
}

internal fun PageImage.reframed(next: Crop, scale: Float, turn: Float): PageImage? {
  val originalWidth = width / (crop.right - crop.left)
  val originalHeight = height / (crop.bottom - crop.top)
  val newWidth = (if (next.left == crop.left && next.right == crop.right) width
    else (next.right - next.left) * originalWidth) * scale
  val newHeight = (if (next.top == crop.top && next.bottom == crop.bottom) height
    else (next.bottom - next.top) * originalHeight) * scale
  val deltaX = ((next.left - crop.left) + (next.right - crop.right)) * originalWidth / 2
  val deltaY = ((next.top - crop.top) + (next.bottom - crop.bottom)) * originalHeight / 2
  val angle = Math.toRadians(rotation.toDouble())
  val centerX = left + width / 2 + (cos(angle) * deltaX - sin(angle) * deltaY).toFloat()
  val centerY = top + height / 2 + (sin(angle) * deltaX + cos(angle) * deltaY).toFloat()
  val nextLeft = centerX - newWidth / 2
  val nextTop = centerY - newHeight / 2
  if (newWidth !in .01f..100_000f || newHeight !in .01f..100_000f ||
    nextLeft !in -100_000f..100_000f || nextTop !in -100_000f..10_000_000f) return null
  return copy(left = nextLeft, top = nextTop, width = newWidth, height = newHeight, crop = next, rotation = turn)
}

internal fun cropToVisual(crop: Crop, quarterTurns: Int): Crop = when (quarterTurns and 3) {
  1 -> Crop(1f - crop.bottom, crop.left, 1f - crop.top, crop.right)
  2 -> Crop(1f - crop.right, 1f - crop.bottom, 1f - crop.left, 1f - crop.top)
  3 -> Crop(crop.top, 1f - crop.right, crop.bottom, 1f - crop.left)
  else -> crop
}

internal fun visualToCrop(visual: Crop, quarterTurns: Int): Crop = when (quarterTurns and 3) {
  1 -> Crop(visual.top, 1f - visual.right, visual.bottom, 1f - visual.left)
  2 -> Crop(1f - visual.right, 1f - visual.bottom, 1f - visual.left, 1f - visual.top)
  3 -> Crop(1f - visual.bottom, visual.left, 1f - visual.top, visual.right)
  else -> visual
}

/** Keep untouched source coordinates bit-for-bit. The inverse of 1f - x can
 * round to a different source pixel when exporting a crop. */
internal fun visualToCrop(visual: Crop, quarterTurns: Int, previous: Crop): Crop {
  val before = cropToVisual(previous, quarterTurns)
  val mapped = visualToCrop(visual, quarterTurns)
  fun same(edge: Int) = when ((edge + quarterTurns) and 3) {
    0 -> before.left == visual.left
    1 -> before.top == visual.top
    2 -> before.right == visual.right
    else -> before.bottom == visual.bottom
  }
  return Crop(if (same(0)) previous.left else mapped.left, if (same(1)) previous.top else mapped.top,
    if (same(2)) previous.right else mapped.right, if (same(3)) previous.bottom else mapped.bottom)
}

@Composable
internal fun CropArea(source: Bitmap, crop: Crop, rotation: Float, enabled: Boolean, onCrop: (Crop) -> Unit) {
  val normalizedDeg = ((rotation % 360f) + 360f) % 360f
  val quarterTurns = when {
    kotlin.math.abs(normalizedDeg - 90f) < 0.5f -> 1
    kotlin.math.abs(normalizedDeg - 180f) < 0.5f -> 2
    kotlin.math.abs(normalizedDeg - 270f) < 0.5f -> 3
    else -> 0
  }
  val displayBitmap = remember(source, quarterTurns) {
    if (quarterTurns == 0) source
    else {
      val matrix = android.graphics.Matrix().apply { postRotate(quarterTurns * 90f) }
      runCatching { Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true) }.getOrDefault(source)
    }
  }
  val effectiveTurns = if (displayBitmap === source) 0 else quarterTurns
  val visualCrop = cropToVisual(crop, effectiveTurns)
  val outline = MaterialTheme.colorScheme.primary
  val minimumX = max(.035f, 2f / displayBitmap.width).coerceAtMost(1f)
  val minimumY = max(.035f, 2f / displayBitmap.height).coerceAtMost(1f)
  // A crop imported below the handle minimum can grow without moving the other axis.
  fun Crop.drag(fromLeft: Boolean, fromTop: Boolean, dx: Float, dy: Float) = Crop(
    if (fromLeft) (left + dx).coerceIn(0f, max(left, right - minimumX)) else left,
    if (fromTop) (top + dy).coerceIn(0f, max(top, bottom - minimumY)) else top,
    if (!fromLeft) (right + dx).coerceIn(min(right, left + minimumX), 1f) else right,
    if (!fromTop) (bottom + dy).coerceIn(min(bottom, top + minimumY), 1f) else bottom,
  )
  val resources = LocalResources.current
  val latest by rememberUpdatedState(crop)
  val turns by rememberUpdatedState(effectiveTurns)
  val update by rememberUpdatedState(onCrop)
  val canDrag by rememberUpdatedState(enabled)
  val shrink = stringResource(R.string.qn_crop)
  val restore = stringResource(R.string.qn_restore)
  Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
    Box(Modifier.fillMaxWidth().heightIn(max = FluidFloatingCapsuleDefaults.Height * 5)
      .aspectRatio(displayBitmap.width.toFloat() / displayBitmap.height, matchHeightConstraintsFirst = true)) {
      Image(displayBitmap.asImageBitmap(), null, Modifier.matchParentSize(), contentScale = ContentScale.FillBounds)
      Canvas(Modifier.matchParentSize().semantics {
        contentDescription = shrink
        if (enabled) {
          customActions = buildList {
            add(CustomAccessibilityAction(shrink) {
              if (visualCrop.right - visualCrop.left > minimumX + .1f && visualCrop.bottom - visualCrop.top > minimumY + .1f) {
                update(visualToCrop(Crop(visualCrop.left + .05f, visualCrop.top + .05f, visualCrop.right - .05f, visualCrop.bottom - .05f), turns))
                true
              } else false
            })
            fun edge(label: Int, left: Boolean = false, top: Boolean = false, dx: Float = 0f, dy: Float = 0f) {
              val next = visualCrop.drag(left, top, dx, dy)
              if (next == visualCrop) return
              add(CustomAccessibilityAction(resources.getString(label)) {
                if (!canDrag || turns != effectiveTurns || latest != crop) false else {
                  update(visualToCrop(next, turns, crop))
                  true
                }
              })
            }
            edge(R.string.qlottodf_crop_left, left = true, dx = .05f)
            edge(R.string.qlottodf_crop_right, dx = -.05f)
            edge(R.string.qlottodf_crop_top, top = true, dy = .05f)
            edge(R.string.qlottodf_crop_bottom, dy = -.05f)
            edge(R.string.qlottodf_extend_left, left = true, dx = -.05f)
            edge(R.string.qlottodf_extend_right, dx = .05f)
            edge(R.string.qlottodf_extend_top, top = true, dy = -.05f)
            edge(R.string.qlottodf_extend_bottom, dy = .05f)
            add(CustomAccessibilityAction(restore) { update(Crop()); true })
          }
        }
      }.pointerInput(displayBitmap) {
        var current = latest
        var left = false
        var top = false
        detectDragGestures(orientationLock = null, onDragEnd = {}, onDragCancel = {}, shouldAwaitTouchSlop = { true },
          onDragStart = { down, _, _ ->
            if (!canDrag) return@detectDragGestures
            current = latest
            val view = cropToVisual(current, turns)
            left = down.position.x < size.width * (view.left + view.right) / 2
            top = down.position.y < size.height * (view.top + view.bottom) / 2
          }) { change, amount ->
          if (!canDrag) return@detectDragGestures
          change.consume()
          val before = cropToVisual(current, turns)
          val dx = amount.x / size.width
          val dy = amount.y / size.height
          current = visualToCrop(before.drag(left, top, dx, dy), turns, current)
          update(current)
        }
      }) {
        val left = size.width * visualCrop.left
        val top = size.height * visualCrop.top
        val right = size.width * visualCrop.right
        val bottom = size.height * visualCrop.bottom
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
