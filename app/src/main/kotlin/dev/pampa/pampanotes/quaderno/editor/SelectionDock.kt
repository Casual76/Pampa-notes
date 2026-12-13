package dev.pampa.pampanotes.quaderno.editor

import android.graphics.Matrix
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.ink.SelectionEdits
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.Paper
import dev.pampa.pampanotes.core.quaderno.text.visibleTextColor
import dev.pampa.pampanotes.quaderno.ink.NotebookInkRenderer
import kotlin.math.hypot
import kotlin.math.roundToInt

@Composable
internal fun SelectionDock(
  note: NotebookDocument,
  page: NotePage,
  selected: Set<String>,
  frame: RectF?,
  bitmap: AssetBitmap,
  dark: Boolean,
  onChange: (Set<String>, NotePage) -> Unit,
  onFailure: (Int) -> Unit,
  dismiss: () -> Unit,
  modifier: Modifier,
  work: SelectionWork = remember { SelectionWork() },
  onTransfer: ((Set<String>, String, Boolean) -> Unit)? = null,
  /** N1 · Copia (`false`) o taglia (`true`) negli appunti dei tratti. */
  onCopy: ((Boolean) -> Unit)? = null,
  /** N6 · Condivide la selezione corrente come immagine PNG in chiaro verso altre app (nascosto se bloccata). */
  onShare: (() -> Unit)? = null,
) = key(page.id, selected) {
  val scope = rememberCoroutineScope()
  var adjusting by remember { mutableStateOf(false) }
  val working = work.busy
  val counts = remember(page, selected) {
    page.strokes.count { it.id in selected } to page.images.count { !it.locked && it.id in selected }
  }
  val description = stringResource(R.string.qn_selected_objects, counts.first, counts.second)

  fun submit(edit: (Set<String>) -> NotePage?) {
    if (working) return
    adjusting = false
    work.submit(scope, selected, edit) { requested, next ->
      if (next != null) onChange(requested, next) else onFailure(R.string.qn_selection_limit)
    }
  }

  FluidFloatingCapsule(
    modifier = modifier, label = description,
    placement = FluidFloatingCapsulePlacement.ReplacingTabBar,
  ) {
    FluidCapsuleAction(FluidIcons.RotateRight, stringResource(R.string.qn_transform_selection), {
      adjusting = true
    }, enabled = !working && frame != null)
    if (onCopy != null) {
      FluidCapsuleAction(FluidIcons.ContentCopy, stringResource(R.string.qn_copy_selection), { onCopy(false) },
        enabled = !working)
      FluidCapsuleAction(FluidIcons.ContentCut, stringResource(R.string.qn_cut_selection), { onCopy(true) },
        enabled = !working)
    }
    if (onShare != null) {
      FluidCapsuleAction(FluidIcons.Share, stringResource(R.string.qn6_share_selection), onShare,
        enabled = !working)
    }
    FluidCapsuleAction(FluidIcons.Layers, stringResource(R.string.qn_duplicate), {
      submit { requested -> SelectionEdits.duplicateIn(note, page, requested) }
    }, enabled = !working)
    if (onTransfer != null && note.paginated && note.pages.size > 1 && selected.isNotEmpty()) {
      key(note.info.id) { PageTransferPanel(note.pages, page.id, selected, work, onTransfer) }
    }
    FluidCapsuleAction(FluidIcons.Delete, stringResource(R.string.qn_delete), {
      onChange(selected, page.copy(strokes = page.strokes.filterNot { it.id in selected },
        images = page.images.filterNot { it.id in selected && !it.locked }))
    }, destructive = true, enabled = !working)
    FluidCapsuleAction(FluidIcons.Close, stringResource(R.string.qn_clear_selection), dismiss)
  }
  if (adjusting && frame != null) SelectionOptions(page, selected, frame, bitmap, dark, description,
    dismiss = { adjusting = false },
    apply = { size, angle, rgb -> submit { requested -> SelectionEdits.adjust(page, requested, size, angle, rgb) } })
}

@Composable
private fun SelectionOptions(
  page: NotePage,
  ids: Set<String>,
  frame: RectF,
  bitmap: AssetBitmap,
  dark: Boolean,
  description: String,
  dismiss: () -> Unit,
  apply: (Float, Float, Int?) -> Unit,
) {
  var size by remember { mutableFloatStateOf(100f) }
  var angle by remember { mutableFloatStateOf(0f) }
  var tint by remember { mutableStateOf<Int?>(null) }
  val label = stringResource(R.string.qn_transform_selection)
  val sample = remember(page, ids) {
    NotePage(width = page.width, height = page.height, paper = Paper.PLAIN,
      strokes = page.strokes.filter { it.id in ids },
      images = page.images.filter { it.id in ids && !it.locked })
  }
  FluidGlassSheet(visible = true, onDismissRequest = dismiss, paneTitle = label) {
    FluidSheetScaffold(
      title = label,
      actions = {
        FluidButton(stringResource(R.string.qn_apply), { apply(size / 100f, angle, tint) },
          enabled = size != 100f || angle != 0f || tint != null, fillWidth = true)
      },
    ) {
      SelectionPreview(sample, frame, bitmap, dark, size / 100f, angle, tint, description)
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center) {
        FluidCapsuleAction(FluidIcons.ExpandMore, stringResource(R.string.qn_smaller), {
          size = (size - 10).coerceAtLeast(25f)
        }, enabled = size > 25f)
        FluidCapsuleAction(FluidIcons.ExpandLess, stringResource(R.string.qn_larger), {
          size = (size + 10).coerceAtMost(200f)
        }, enabled = size < 200f)
        FluidCapsuleAction(FluidIcons.RotateRight, stringResource(R.string.qn_rotate), {
          angle = if (angle > 90) angle - 270 else angle + 90
        })
        FluidCapsuleAction(FluidIcons.History, stringResource(R.string.qn_selection_original), {
          size = 100f
          angle = 0f
          tint = null
        })
      }
      FluidSliderRow(stringResource(R.string.qn_selection_size), size,
        { size = it.roundToInt().toFloat() }, valueRange = 25f..200f, valueLabel = "${size.roundToInt()}%",
        snapValues = listOf(50f, 100f, 150f))
      FluidSliderRow(stringResource(R.string.qn_selection_angle), angle,
        { angle = it.roundToInt().toFloat() }, valueRange = -180f..180f, valueLabel = "${angle.roundToInt()}°",
        snapValues = listOf(-90f, -45f, 0f, 45f, 90f))
      sample.strokes.firstOrNull()?.let { first ->
        val display = visibleTextColor(tint ?: first.color, dark) or 0xff000000.toInt()
        FluidColorRow(title = stringResource(R.string.qn_selection_ink), color = Color(display),
          supportsOpacity = false, onColorChange = { tint = visibleTextColor(it.toArgb(), dark) })
      }
      FluidButton(stringResource(R.string.qn_cancel), dismiss, fillWidth = true)
    }
  }
}

@Composable
private fun SelectionPreview(
  sample: NotePage,
  frame: RectF,
  bitmap: AssetBitmap,
  dark: Boolean,
  scale: Float,
  angle: Float,
  tint: Int?,
  description: String,
) {
  val paper = remember { PaperRenderer() }
  val ink = remember { NotebookInkRenderer() }
  DisposableEffect(ink) { onDispose { ink.clear() } }
  val strokes = remember(sample, tint) {
    if (tint == null) sample.strokes else sample.strokes.map {
      it.copy(color = (it.color and 0xff000000.toInt()) or (tint and 0xffffff))
    }
  }
  Box(Modifier.fillMaxWidth().height(FluidFloatingCapsuleDefaults.Height * 2.5f)
    .clipToBounds().background(if (dark) Color.Black else Color.White)) {
    Canvas(Modifier.matchParentSize().semantics { contentDescription = description }.graphicsLayer {
      scaleX = scale
      scaleY = scale
      rotationZ = angle
    }) {
      val fit = .49f * size.minDimension / hypot(frame.width(), frame.height()).coerceAtLeast(.01f)
      val matrix = Matrix().apply {
        setScale(fit, fit)
        postTranslate(center.x - frame.centerX() * fit, center.y - frame.centerY() * fit)
      }
      val native = drawContext.canvas.nativeCanvas
      paper.draw(native, sample, matrix, dark, bitmap)
      ink.draw(native, strokes, matrix, dark)
    }
  }
}
