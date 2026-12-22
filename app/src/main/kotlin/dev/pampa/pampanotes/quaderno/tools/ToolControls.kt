package dev.pampa.pampanotes.quaderno.tools

import androidx.compose.foundation.background
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import dev.antigravity.fluidengine.ink.FluidInkDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleAction
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleShape
import dev.antigravity.fluidengine.ui.fluid.FluidFloatingCapsuleDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidMetrics
import dev.antigravity.fluidengine.ui.fluid.FluidPressGrip
import dev.antigravity.fluidengine.ui.fluid.fluidColorName
import dev.antigravity.fluidengine.ui.fluid.fluidFormatLocale
import dev.antigravity.fluidengine.ui.fluid.fluidLanguage
import dev.antigravity.fluidengine.ui.fluid.icons.Edit
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Keyboard
import dev.antigravity.fluidengine.ui.fluid.icons.MyLocation
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.text.visibleTextColor
import java.text.NumberFormat
import kotlin.math.sqrt

internal val EditorTool.label: Int
  get() = when (this) {
    EditorTool.TEXT -> R.string.qtools_keyboard
    EditorTool.PEN -> R.string.qtools_pen
    EditorTool.HIGHLIGHTER -> R.string.qtools_highlighter
    EditorTool.ERASER -> R.string.qtools_eraser
    EditorTool.LASSO -> R.string.qtools_lasso
    EditorTool.LASER -> R.string.qtools_laser
    EditorTool.TAPE -> R.string.qtools_tape
  }

internal val EditorTool.icon: ImageVector
  get() = when (this) {
    EditorTool.TEXT -> FluidIcons.Keyboard
    EditorTool.PEN -> FluidIcons.Edit
    EditorTool.HIGHLIGHTER -> InkSymbols.marker
    EditorTool.ERASER -> InkSymbols.eraser
    EditorTool.LASSO -> InkSymbols.lasso
    EditorTool.LASER -> FluidIcons.MyLocation
    EditorTool.TAPE -> InkSymbols.tape
  }

internal val Brush.tipIcon: ImageVector
  get() = when (this) {
    Brush.FOUNTAIN -> InkSymbols.fountain
    Brush.MONOLINE -> InkSymbols.ballpoint
    Brush.PENCIL -> EditorTool.PEN.icon
    Brush.BRUSH -> InkSymbols.brush
    Brush.HIGHLIGHTER -> InkSymbols.marker
    Brush.TAPE -> InkSymbols.tape
  }

internal val penStyles = mapOf(
  Brush.FOUNTAIN to R.string.qtools_pressure,
  Brush.MONOLINE to R.string.qtools_monoline,
  Brush.PENCIL to R.string.qtools_pencil,
  Brush.BRUSH to R.string.qtools_brush,
)

internal fun NotebookTools.withPreset(preset: PenPreset): NotebookTools =
  when (preset.brush) {
    Brush.HIGHLIGHTER -> copy(selected = EditorTool.HIGHLIGHTER, marker = preset)
    Brush.TAPE -> copy(selected = EditorTool.TAPE, tape = preset.copy(color = preset.color or 0xff000000.toInt()))
    else -> copy(selected = EditorTool.PEN, pen = preset)
  }

internal fun PenPreset.displayColor(dark: Boolean) = Color(visibleTextColor(color, dark && brush != Brush.TAPE))

internal fun PenPreset.withDisplayColor(value: Color, dark: Boolean): PenPreset {
  val rgba = when (brush) {
    Brush.TAPE -> value.copy(alpha = 1f)
    Brush.HIGHLIGHTER -> value.copy(alpha = (color ushr 24) / 255f)
    else -> value
  }
  return copy(color = visibleTextColor(rgba.toArgb(), dark && brush != Brush.TAPE))
}

/** The upper palette changes the writing tip, even if the keyboard is active. */
internal fun NotebookTools.pickInk(value: Color, dark: Boolean): NotebookTools = when (selected) {
  EditorTool.LASER -> laserTint(value)
  EditorTool.HIGHLIGHTER, EditorTool.TAPE -> withPreset(activePen.withDisplayColor(value, dark))
  else -> copy(pen = pen.withDisplayColor(value, dark))
}

internal val NotebookTools.tipSize: Float
  get() = if (selected == EditorTool.ERASER) eraserRadius else activePen.width

internal val NotebookTools.tipSizes: List<Float>
  get() = when {
    selected == EditorTool.ERASER -> FluidInkDefaults.EraserWidths.map { it.value / 2 }
    selected == EditorTool.TAPE -> TapeThickness.entries.map { it.width }
    selected == EditorTool.HIGHLIGHTER -> FluidInkDefaults.HighlighterWidths.map { it.value }
    pen.brush == Brush.PENCIL -> FluidInkDefaults.PencilWidths.map { it.value }
    else -> FluidInkDefaults.PenWidths.map { it.value }
  }

/** As [pickInk]: from the text or the lasso it is the pen which changes, and the tool in use stays. */
internal fun NotebookTools.withTipSize(size: Float): NotebookTools = when (selected) {
  EditorTool.ERASER -> copy(eraserRadius = size)
  EditorTool.HIGHLIGHTER, EditorTool.TAPE -> withPreset(activePen.copy(width = size))
  else -> copy(pen = pen.copy(width = size))
}

@Composable
internal fun sizeText(value: Float): String {
  val locale = fluidFormatLocale()
  val format = remember(locale) { NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 1 } }
  return format.format(value)
}

@Composable
internal fun PenPreset.description(dark: Boolean): String =
  // The tape by its thickness, as the panel names it: «Nastro spesso, giallo».
  if (brush == Brush.TAPE) stringResource(R.string.qtools_size_value,
    stringResource(TapeThickness.nearest(width).label), fluidColorName(displayColor(dark), fluidLanguage()))
  else stringResource(
    R.string.qtools_preset,
    stringResource(penStyles[brush] ?: R.string.qtools_highlighter),
    fluidColorName(displayColor(dark), fluidLanguage()),
    sizeText(width),
  )

@Composable
internal fun Modifier.inkSample(preset: PenPreset, dark: Boolean): Modifier {
  val color = preset.displayColor(dark)
  val outline = MaterialTheme.colorScheme.outline
  val marker = preset.brush == Brush.HIGHLIGHTER || preset.brush == Brush.TAPE
  val cap = if (marker) StrokeCap.Butt else StrokeCap.Round
  val widths = if (marker) FluidInkDefaults.HighlighterWidths else FluidInkDefaults.PenWidths
  val weight = sqrt((preset.width / widths.last().value).coerceIn(0f, 1f))
  return drawWithContent {
    drawContent()
    val inset = FluidFloatingCapsuleDefaults.Spacing.toPx()
    val width = FluidMetrics.IconSize.toPx()
    val from = Offset(center.x - width / 2, size.height - inset)
    val to = Offset(from.x + width, from.y)
    drawLine(outline, from, to, inset * weight + 2, cap)
    drawLine(color, from, to, inset * weight, cap)
  }
}

@Composable
internal fun ToolChoice(
  tool: EditorTool,
  tools: NotebookTools,
  dark: Boolean,
  favorite: PenPreset? = null,
  onClick: () -> Unit,
) {
  val active = when (tool) {
    EditorTool.PEN -> tools.pen
    EditorTool.HIGHLIGHTER -> tools.marker
    EditorTool.TAPE -> tools.tape
    else -> null
  }
  val preset = favorite ?: active
  val description = preset?.description(dark)
  val chosen = tools.selected == tool && preset == active
  val scheme = MaterialTheme.colorScheme
  val modifier = Modifier.semantics {
    role = Role.RadioButton
    selected = chosen
    if (favorite == null && description != null) stateDescription = description
  }.then(if (chosen) Modifier.background(scheme.primaryContainer, FluidCapsuleShape) else Modifier)
  FluidCapsuleAction(
    icon = if (tool == EditorTool.PEN) (favorite ?: tools.pen).brush.tipIcon else tool.icon,
    contentDescription = when {
      favorite != null && description != null -> description
      tool == EditorTool.PEN && tools.selected == EditorTool.TEXT -> stringResource(R.string.qn_use_pen)
      else -> stringResource(tool.label)
    },
    modifier = if (preset != null) modifier.inkSample(preset, dark) else modifier,
    onClick = onClick,
    tint = if (chosen) scheme.onPrimaryContainer else LocalContentColor.current,
    grip = FluidPressGrip.YieldsToScroll,
  )
}
