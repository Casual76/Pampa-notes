package dev.pampa.pampanotes.quaderno.tools

import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ink.FluidInkDefaults
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.Add
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.pampa.pampanotes.R
import kotlin.math.roundToInt

@Composable
internal fun Modifier.sliderKeys(
  current: Float, range: ClosedFloatingPointRange<Float>, step: Float, change: (Float) -> Unit,
): Modifier {
  val forward = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -step else step
  return onPreviewKeyEvent { event ->
    if (event.type != KeyEventType.KeyDown || event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) {
      return@onPreviewKeyEvent false
    }
    val next = when (event.key) {
      Key.DirectionRight -> current + forward
      Key.DirectionLeft -> current - forward
      Key.DirectionUp -> current + step
      Key.DirectionDown -> current - step
      Key.MoveHome -> range.start
      Key.MoveEnd -> range.endInclusive
      else -> return@onPreviewKeyEvent false
    }
    change(next.coerceIn(range))
    true
  }.focusable()
}

@Composable
internal fun TipSlider(tools: NotebookTools, onTools: (NotebookTools) -> Unit) {
  val sizes = tools.tipSizes
  val value = tools.tipSize
  val max = if (tools.selected == EditorTool.PEN) FluidInkDefaults.PenWidths.last().value else sizes.last()
  val range = sizes.first()..max
  val step = when (tools.selected) {
    EditorTool.PEN -> .5f
    EditorTool.TAPE -> 2f
    else -> 1f
  }
  val name = stringResource(if (tools.selected == EditorTool.ERASER) R.string.qtools_radius else R.string.qtools_width)
  val state = sizeText(value)
  fun change(next: Float) = onTools(tools.withTipSize(((next * 10).roundToInt() / 10f).coerceIn(range)))
  Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp)) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
      Text(state, style = MaterialTheme.typography.labelLarge)
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      FluidCapsuleAction(InkSymbols.minus, stringResource(R.string.qtools_tip_less, name),
        { change(value - step) }, enabled = value > range.start, grip = FluidPressGrip.YieldsToScroll)
      FluidSlider(value.coerceIn(range), ::change, Modifier.weight(1f).sliderKeys(value, range, step, ::change), valueRange = range,
        contentDescription = name, stateDescription = state)
      FluidCapsuleAction(FluidIcons.Add, stringResource(R.string.qtools_tip_more, name),
        { change(value + step) }, enabled = value < range.endInclusive, grip = FluidPressGrip.YieldsToScroll)
    }
  }
}

@Composable
internal fun QuickInkColors(
  tools: NotebookTools,
  onTools: (NotebookTools) -> Unit,
  dark: Boolean,
  recents: FluidRecentColors? = null,
  onEyedropper: (() -> Unit)? = null,
) {
  val pen = tools.activePen
  val current = pen.displayColor(dark)
  val border = MaterialTheme.colorScheme.outline.copy(alpha = .65f)
  Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
    horizontalArrangement = Arrangement.SpaceEvenly,
    verticalAlignment = Alignment.CenterVertically) {
    if (onEyedropper != null) {
      FluidCapsuleAction(
        icon = InkSymbols.eyedropper,
        contentDescription = stringResource(R.string.qlotto4_eyedropper),
        onClick = onEyedropper,
        grip = FluidPressGrip.YieldsToScroll,
      )
    }
    for (color in FluidInkDefaults.QuickColors + Color(0xff8247e5)) {
      val next = color.copy(alpha = current.alpha)
      FluidColorDot(
        color = color, selected = next == current, label = fluidColorName(next, fluidLanguage()),
        onClick = {
          recents?.add(color.copy(alpha = 1f))
          onTools(tools.withPreset(pen.withDisplayColor(next, dark)))
        },
        modifier = Modifier.drawWithContent {
          drawContent()
          drawCircle(border, radius = 15.dp.toPx(), style = Stroke(1.dp.toPx()))
        },
      )
    }
  }
}

@Composable
internal fun MarkerOpacity(tools: NotebookTools, onTools: (NotebookTools) -> Unit) {
  val current = tools.marker.color
  // Older markers stored 255 to mean the renderer's default translucent tip.
  val alpha = (current ushr 24).let { if (it == 255) 96 else it }
  val percent = (alpha / 2.55f).roundToInt()
  fun change(value: Float) {
    val next = ((value * 2.55f).roundToInt().coerceIn(1, 254) shl 24) or (current and 0xffffff)
    onTools(tools.copy(marker = tools.marker.copy(color = next)))
  }
  val range = 5f..95f
  val value = percent.toFloat().coerceIn(range)
  FluidSliderRow(
    title = stringResource(R.string.qtools_opacity),
    value = value, valueLabel = sizeText(value) + "%",
    modifier = Modifier.sliderKeys(value, range, 5f, ::change),
    valueRange = range, onValueChange = ::change,
  )
}
