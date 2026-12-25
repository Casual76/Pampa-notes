package dev.pampa.pampanotes.quaderno.tools

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.antigravity.fluidengine.ink.FluidInkDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleAction
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleShape
import dev.antigravity.fluidengine.ui.fluid.FluidColorDot
import dev.antigravity.fluidengine.ui.fluid.FluidColorGrid
import dev.antigravity.fluidengine.ui.fluid.FluidColorPickerSheet
import dev.antigravity.fluidengine.ui.fluid.FluidColorPickerStrings
import dev.antigravity.fluidengine.ui.fluid.FluidFloatingCapsuleDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidIcon
import dev.antigravity.fluidengine.ui.fluid.FluidMetrics
import dev.antigravity.fluidengine.ui.fluid.FluidPressFeedback
import dev.antigravity.fluidengine.ui.fluid.FluidPressGrip
import dev.antigravity.fluidengine.ui.fluid.FluidRecentColors
import dev.antigravity.fluidengine.ui.fluid.fluidColorName
import dev.antigravity.fluidengine.ui.fluid.fluidLanguage
import dev.antigravity.fluidengine.ui.fluid.fluidPressable
import dev.antigravity.fluidengine.ui.fluid.icons.Add
import dev.antigravity.fluidengine.ui.fluid.icons.ArrowBack
import dev.antigravity.fluidengine.ui.fluid.icons.FilterList
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Keyboard
import dev.antigravity.fluidengine.ui.fluid.icons.MoreHoriz
import dev.antigravity.fluidengine.ui.fluid.icons.Palette
import dev.antigravity.fluidengine.ui.fluid.icons.Redo
import dev.antigravity.fluidengine.ui.fluid.icons.Star
import dev.antigravity.fluidengine.ui.fluid.icons.Undo
import dev.antigravity.fluidengine.ui.fluid.icons.UnfoldMore
import dev.antigravity.fluidengine.ui.fluid.rememberFluidRecentColors
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.input.WheelPlacement
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.quaderno.WheelQuickAction
import dev.pampa.pampanotes.quaderno.ink.InkPaths
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

private enum class WheelPage(val title: Int) {
  Main(R.string.qtools_wheel),
  Colors(R.string.qtools_color),
  Width(R.string.qtools_width),
  Favorites(R.string.qtools_favorites),
  Tools(R.string.qtools_tools),
  /** Lotto AG · D08: the four pens, reached by touching the pen that is already in use. */
  Tips(R.string.qtools_pen),
}

@Composable
internal fun NotebookWheel(
  placement: WheelPlacement,
  tools: NotebookTools,
  onTools: (NotebookTools) -> Unit,
  dark: Boolean,
  canUndo: Boolean,
  canRedo: Boolean,
  onUndo: () -> Unit,
  onRedo: () -> Unit,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier,
  recents: FluidRecentColors = rememberFluidRecentColors(),
  onEyedropper: (() -> Unit)? = null,
  quickAction: WheelQuickAction = WheelQuickAction.RULER,
  /** A sheet without pages, which only gets longer. */
  roll: Boolean = false,
  onQuickAction: ((WheelQuickAction) -> Unit)? = null,
  onCover: ((androidx.compose.ui.geometry.Rect, Boolean) -> Unit)? = null,
  onHover: ((android.view.MotionEvent) -> Boolean)? = null,
) {
  var page by remember { mutableStateOf(WheelPage.Main) }
  val back = { page = WheelPage.Main }
  // Lotto AG · The colors shown are those of the opening: a choice reorders the recents, never the ring under the finger.
  val openingRecents = remember(recents) { recents.colors }
  // The engine's full picker (the panel's), opened from the Colors page. While it is up, Back belongs to its sheet.
  var picking by remember { mutableStateOf(false) }
  var opening by remember { mutableStateOf<Int?>(null) }
  val latestTools by rememberUpdatedState(tools)
  BackHandler(enabled = !picking) {
    if (page == WheelPage.Main) onDismiss() else back()
  }
  val pen = tools.activePen
  val laser = tools.selected == EditorTool.LASER
  val current = if (laser) Color(tools.laserColor) else pen.displayColor(dark)
  val supportsOpacity = !laser && pen.brush != Brush.TAPE && pen.brush != Brush.HIGHLIGHTER
  val pickerStrings = FluidColorPickerStrings.of(fluidLanguage())
  val sizeLabel = if (tools.selected == EditorTool.ERASER) R.string.qtools_radius else R.string.qtools_width
  WheelLayout(
    placement = placement,
    slots = when {
      page == WheelPage.Colors -> 13
      page == WheelPage.Main && onQuickAction == null -> 8
      else -> 9
    },
    onCover = onCover,
    onHover = onHover,
    title = stringResource(if (page == WheelPage.Width) sizeLabel else page.title),
    modifier = modifier,
    center = { compact -> ActiveTip(tools, dark, compact, onDismiss) },
  ) {
    if (page != WheelPage.Main) WheelAction(FluidIcons.ArrowBack, R.string.qtools_back, onClick = back)
    when (page) {
      WheelPage.Main -> {
        WheelAction(FluidIcons.Undo, R.string.qtools_undo, canUndo, onUndo)
        WheelAction(FluidIcons.Star, R.string.qtools_favorites) { page = WheelPage.Favorites }
        WheelAction(FluidIcons.Redo, R.string.qtools_redo, canRedo, onRedo)
        // The size in use, also between presets. The tape's thickness is already said by the center, by name.
        val sized = !laser && tools.selected != EditorTool.TAPE
        WheelAction(
          FluidIcons.FilterList, stringResource(sizeLabel), enabled = !laser, state = if (sized) sizeText(tools.tipSize) else null,
        ) { page = WheelPage.Width }
        ToolChoice(EditorTool.HIGHLIGHTER, tools, dark) { onTools(tools.copy(selected = EditorTool.HIGHLIGHTER)) }
        WheelAction(FluidIcons.MoreHoriz, R.string.qtools_tools) { page = WheelPage.Tools }
        // The pen in use opens its four tips; any other tool still switches to the pen at once.
        ToolChoice(EditorTool.PEN, tools, dark) {
          if (tools.selected == EditorTool.PEN) page = WheelPage.Tips else onTools(tools.copy(selected = EditorTool.PEN))
        }
        WheelAction(FluidIcons.Palette, R.string.qtools_color) { page = WheelPage.Colors }
        if (onQuickAction != null) {
          val (quickIcon, quickLabel) = quickAction.iconAndLabel(roll)
          WheelAction(quickIcon, quickLabel) {
            onDismiss()
            onQuickAction(quickAction)
          }
        }
      }
      WheelPage.Tips -> for ((brush, name) in penStyles) {
        BrushChoice(brush, name, tools, dark) {
          if (tools.selected != EditorTool.PEN || tools.pen.brush != brush) {
            onTools(tools.copy(selected = EditorTool.PEN, pen = tools.pen.copy(brush = brush)))
          }
          back()
        }
      }
      WheelPage.Tools -> EditorTool.entries.forEach { tool ->
        ToolChoice(tool, tools, dark) {
          onTools(tools.copy(selected = tool))
          back()
        }
      }
      WheelPage.Colors -> {
        val border = MaterialTheme.colorScheme.onSurface.copy(alpha = .35f)
        if (onEyedropper != null) {
          WheelAction(InkSymbols.eyedropper, R.string.qlotto4_eyedropper) {
            onDismiss()
            onEyedropper()
          }
        }
        WheelAction(
          FluidIcons.Palette, pickerStrings.custom,
          state = pickerStrings.colorName(if (supportsOpacity) current else current.copy(alpha = 1f)),
        ) {
          opening = tools.inkArgb(dark)
          picking = true
        }
        for (color in wheelColors(openingRecents)) {
          val opaque = color.copy(alpha = 1f)
          val next = opaque.copy(alpha = current.alpha)
          FluidColorDot(
            color = opaque,
            modifier = Modifier.drawWithContent {
              drawContent()
              drawCircle(border, radius = 15.dp.toPx(), style = Stroke(1.dp.toPx()))
            },
            selected = current == next,
            label = fluidColorName(next, fluidLanguage()),
            onClick = {
              recents.add(opaque)
              onTools(tools.pickInk(next, dark))
              back()
            },
          )
        }
      }
      WheelPage.Width -> {
        val sizes = tools.tipSizes
        val marked = markedSize(tools)
        for (width in wheelSizes(tools)) {
          FluidColorDot(
            color = LocalContentColor.current,
            size = FluidMetrics.CapsuleIconSize * (width / sizes.last()).coerceAtMost(1f),
            selected = width == (marked ?: tools.tipSize),
            // The tape's three widths go by the names the panel gives them.
            label = if (tools.selected == EditorTool.TAPE) stringResource(TapeThickness.nearest(width).label)
              else stringResource(R.string.qtools_size_value, stringResource(sizeLabel), sizeText(width)),
            onClick = {
              onTools(tools.withTipSize(width))
              back()
            },
          )
        }
      }
      WheelPage.Favorites -> FavoriteActions(tools, dark) {
        onTools(tools.withPreset(it))
        back()
      }
    }
  }
  // The panel's picker, from the engine: it rises from the bottom like every sheet and adds the new color to the
  // recents when it closes. The ring keeps the colors of the opening; a changed color takes the wheel back home.
  FluidColorPickerSheet(
    visible = picking,
    color = if (supportsOpacity) current else current.copy(alpha = 1f),
    onColorChange = { onTools(latestTools.pickInk(it, dark)) },
    onDismissRequest = {
      picking = false
      if (opening != null && opening != latestTools.inkArgb(dark)) back()
      opening = null
    },
    supportsOpacity = supportsOpacity,
    recents = recents,
    strings = pickerStrings,
  )
}

private fun NotebookTools.inkArgb(dark: Boolean): Int =
  if (selected == EditorTool.LASER) laserColor else activePen.displayColor(dark).toArgb()

/** Lotto AG · How many recents the ring keeps beside the fixed colors (13 places at most with Back, eyedropper, picker). */
internal const val WHEEL_RECENT_COLORS = 4

/**
 * Lotto AG · The ring's colors: first the fixed ones (the quick colors and the first of the grid), always in the same
 * places, then up to four recents that are not among them. Opaque: the opacity is the tip's.
 */
internal fun wheelColors(recents: List<Color>): List<Color> {
  val fixed = (FluidInkDefaults.QuickColors + FluidColorGrid.first()).map { it.copy(alpha = 1f) }.distinctBy { it.toArgb() }
  val taken = fixed.map { it.toArgb() }.toSet()
  val extra = recents.map { it.copy(alpha = 1f) }.distinctBy { it.toArgb() }.filter { it.toArgb() !in taken }
  return fixed + extra.take(WHEEL_RECENT_COLORS)
}

/** Two sizes the wheel writes the same way (one decimal) are the same position. */
private fun sameSize(a: Float, b: Float) = abs(a - b) < 0.05f

/**
 * Lotto AG · The position that stands for the tip in use: the preset it matches, the tape's thickness by name (D59, the
 * three maxima), or null when the size is between presets and the wheel shows it as a place of its own.
 */
internal fun markedSize(tools: NotebookTools): Float? =
  if (tools.selected == EditorTool.TAPE) TapeThickness.nearest(tools.tipSize).width
  else tools.tipSizes.firstOrNull { sameSize(it, tools.tipSize) }

/** Lotto AG · The Width page: the presets, plus the exact size in use in its order when it is none of them. */
internal fun wheelSizes(tools: NotebookTools): List<Float> {
  val sizes = tools.tipSizes
  return if (markedSize(tools) != null) sizes else (sizes + tools.tipSize).sorted()
}

@Composable
private fun WheelAction(icon: ImageVector, label: Int, enabled: Boolean = true, onClick: () -> Unit) =
  WheelAction(icon, stringResource(label), enabled, onClick = onClick)

/** [state], when given, is what the command currently stands at (the size in use, the color in use). */
@Composable
private fun WheelAction(
  icon: ImageVector,
  label: String,
  enabled: Boolean = true,
  state: String? = null,
  onClick: () -> Unit,
) {
  FluidCapsuleAction(
    icon, label, onClick,
    modifier = if (state != null) Modifier.semantics { stateDescription = state } else Modifier,
    enabled = enabled, grip = FluidPressGrip.YieldsToScroll,
  )
}

/**
 * Lotto AG · D08 · One of the four pens of the panel's strip, with a short trace of its own ink: chosen like a radio
 * button, and it says color and size as the strip does. Choosing keeps color and size, as the strip does.
 */
@Composable
private fun BrushChoice(brush: Brush, name: Int, tools: NotebookTools, dark: Boolean, onClick: () -> Unit) {
  val pen = tools.pen
  val chosen = tools.selected == EditorTool.PEN && pen.brush == brush
  val width = stringResource(R.string.qtools_size_value, stringResource(R.string.qtools_width), sizeText(pen.width))
  val details = stringResource(R.string.qtools_size_value, fluidColorName(pen.displayColor(dark), fluidLanguage()), width)
  val scheme = MaterialTheme.colorScheme
  FluidCapsuleAction(
    icon = brush.tipIcon,
    contentDescription = stringResource(name),
    onClick = onClick,
    modifier = Modifier
      .semantics {
        role = Role.RadioButton
        selected = chosen
        if (chosen) stateDescription = details
      }
      .then(if (chosen) Modifier.background(scheme.primaryContainer, FluidCapsuleShape) else Modifier)
      .brushTrace(pen.copy(brush = brush), dark),
    tint = if (chosen) scheme.onPrimaryContainer else LocalContentColor.current,
    grip = FluidPressGrip.YieldsToScroll,
  )
}

/** A short wave drawn by the real ink geometry of [preset]'s brush, under the icon where [inkSample] puts its line. */
@Composable
private fun Modifier.brushTrace(preset: PenPreset, dark: Boolean): Modifier {
  val ink = preset.displayColor(dark)
  val color = if (preset.brush == Brush.PENCIL) ink.copy(alpha = ink.alpha * .76f) else ink
  val halo = MaterialTheme.colorScheme.outline.copy(alpha = .35f)
  val trace = remember(preset.brush) { traceOf(preset.brush) }
  return drawWithContent {
    drawContent()
    val unit = FluidMetrics.IconSize.toPx() / TRACE_SPAN
    val baseline = size.height - FluidFloatingCapsuleDefaults.Spacing.toPx() * 1.5f
    withTransform({
      translate(center.x, baseline)
      scale(unit, unit, Offset.Zero)
    }) {
      drawPath(trace, halo, style = Stroke(.6f))
      drawPath(trace, color)
    }
  }
}

private const val TRACE_SPAN = 26f

private fun traceOf(brush: Brush): androidx.compose.ui.graphics.Path {
  val count = 25
  val points = InkPoints.Builder(count)
  for (i in 0 until count) {
    val t = i / (count - 1f)
    points.add(-12f + 24f * t, -1.6f * sin(t * 2 * PI).toFloat(), i * 8, .25f + .6f * sin(t * PI).toFloat(), tilt = .24f)
  }
  val stroke = PenStroke(id = "wheel-trace", brush = brush, width = 3f, points = points.build())
  return android.graphics.Path().also { InkPaths().build(stroke, listOf(0 until count), it) }.asComposePath()
}

@Composable
private fun ActiveTip(tools: NotebookTools, dark: Boolean, compact: Boolean, onDismiss: () -> Unit) {
  val isInk = tools.selected == EditorTool.PEN || tools.selected == EditorTool.HIGHLIGHTER ||
    tools.selected == EditorTool.TAPE
  val size = if (isInk || tools.selected == EditorTool.ERASER) sizeText(tools.tipSize) else null
  val close = stringResource(R.string.qtools_close)
  val state = when {
    isInk -> tools.activePen.description(dark)
    size != null -> stringResource(R.string.qtools_size_value, stringResource(R.string.qtools_radius), size)
    else -> stringResource(tools.selected.label)
  }
  val scheme = MaterialTheme.colorScheme
  val modifier = Modifier
    .semantics {
      contentDescription = close
      stateDescription = state
    }
    .fluidPressable(
      onClick = onDismiss,
      role = Role.Button,
      focusShape = FluidCapsuleShape,
      feedback = FluidPressFeedback.Expand,
      grip = FluidPressGrip.YieldsToScroll,
    )
    .background(scheme.primaryContainer, FluidCapsuleShape)
    .then(if (isInk) Modifier.inkSample(tools.activePen, dark) else Modifier)
  val face: @Composable () -> Unit = {
    val icon = if (tools.selected == EditorTool.PEN) tools.pen.brush.tipIcon else tools.selected.icon
    FluidIcon(icon, null, tint = scheme.onPrimaryContainer)
    if (size != null) {
      Text(
        text = size,
        style = MaterialTheme.typography.labelMedium,
        color = scheme.onPrimaryContainer,
        modifier = Modifier.clearAndSetSemantics { },
      )
    }
  }
  if (compact) {
    Row(
      modifier.height(FluidMetrics.TouchTarget).padding(horizontal = FluidMetrics.GroupSpacing),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
    ) { face() }
  } else {
    Column(
      modifier.size(FluidFloatingCapsuleDefaults.Height),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center,
    ) { face() }
  }
}

private class FavoritePens(private val settings: ToolPreferences) : ViewModel() {
  private val defaults = NotebookTools()
  var presets by mutableStateOf(settings.favorites(
    listOf(
      defaults.pen,
      defaults.pen.withDisplayColor(FluidInkDefaults.QuickColors[1], dark = false),
      defaults.pen.withDisplayColor(FluidInkDefaults.QuickColors.last(), dark = false),
      defaults.marker,
    ),
  ))
    private set

  fun toggle(pen: PenPreset) {
    if (pen !in presets && presets.size >= 6) return
    presets = if (pen in presets) presets - pen else presets + pen
    settings.saveFavorites(presets)
  }
}

/** From this width of the note on, the whole bar has room for the three dots too. */
internal val FAVORITES_WIDTH = 900.dp

/** The first three favourites: a round one for a pen, as wide as it writes, and a flat one for the highlighter. */
@Composable
internal fun FavoriteDots(tools: NotebookTools, dark: Boolean, onSelect: (PenPreset) -> Unit) {
  val context = LocalContext.current
  val favorites = viewModel { FavoritePens(ToolPreferences(context)) }
  val scheme = MaterialTheme.colorScheme
  for (preset in favorites.presets.take(3)) {
    val marker = preset.brush == Brush.HIGHLIGHTER
    val chosen = tools.selected == (if (marker) EditorTool.HIGHLIGHTER else EditorTool.PEN) && preset == tools.activePen
    val color = preset.displayColor(dark)
    val label = stringResource(R.string.qlottocc_favorite, preset.description(dark))
    val used = stringResource(R.string.qlottocc_favorite_used)
    Box(
      Modifier.size(FluidMetrics.TouchTarget)
        // The chosen one of the group is the tool. This says which pen it has.
        .semantics { contentDescription = label; if (chosen) stateDescription = used }
        .fluidPressable(onClick = { onSelect(preset) }, role = Role.Button, focusShape = FluidCapsuleShape, grip = FluidPressGrip.YieldsToScroll)
        .drawBehind {
          val ring = 13.dp.toPx()
          if (chosen) drawCircle(scheme.primaryContainer, 20.dp.toPx())
          if (marker) {
            val box = Size(22.dp.toPx(), 12.dp.toPx())
            val at = Offset(center.x - box.width / 2, center.y - box.height / 2)
            drawRoundRect(color.copy(alpha = 1f), at, box, CornerRadius(3.dp.toPx()))
            drawRoundRect(scheme.outline, at, box, CornerRadius(3.dp.toPx()), Stroke(1.dp.toPx()))
          } else {
            // A fine pen and a thick one of the same colour are not the same dot.
            val radius = (4 + 6 * sqrt((preset.width / FluidInkDefaults.PenWidths.last().value).coerceIn(0f, 1f))).dp.toPx()
            drawCircle(color, radius)
            drawCircle(scheme.outline, radius, style = Stroke(1.dp.toPx()))
          }
          if (chosen) drawCircle(scheme.primary, ring, style = Stroke(2.dp.toPx()))
        },
    )
  }
}

@Composable
internal fun FavoriteTipButton(tools: NotebookTools, dark: Boolean) {
  val context = LocalContext.current
  val favorites = viewModel { FavoritePens(ToolPreferences(context)) }
  Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Text(tools.activePen.description(dark), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    FavoriteStar(favorites, tools.activePen)
  }
}

@Composable
private fun FavoriteStar(favorites: FavoritePens, current: PenPreset) {
  val saved = current in favorites.presets
  val full = !saved && favorites.presets.size >= 6
  val label = when {
    saved -> R.string.qtools_remove_favorite
    full -> R.string.qtools_favorites_full
    else -> R.string.qtools_add_favorite
  }
  WheelAction(if (saved) FluidIcons.Filled.Star else FluidIcons.Star, label, enabled = !full) {
    favorites.toggle(current)
  }
}

@Composable
private fun FavoriteActions(tools: NotebookTools, dark: Boolean, onSelect: (PenPreset) -> Unit) {
  val context = LocalContext.current
  val favorites = viewModel { FavoritePens(ToolPreferences(context)) }
  if (tools.selected == EditorTool.PEN || tools.selected == EditorTool.HIGHLIGHTER) {
    FavoriteStar(favorites, tools.activePen)
  }
  for (preset in favorites.presets) {
    val tool = if (preset.brush == Brush.HIGHLIGHTER) EditorTool.HIGHLIGHTER else EditorTool.PEN
    ToolChoice(tool, tools, dark, favorite = preset) { onSelect(preset) }
  }
}

internal fun WheelQuickAction.iconAndLabel(roll: Boolean = false): Pair<ImageVector, Int> = when (this) {
  WheelQuickAction.RULER -> InkSymbols.ruler to R.string.qlottoe_wheel_action_ruler
  WheelQuickAction.EYEDROPPER -> InkSymbols.eyedropper to R.string.qlottoe_wheel_action_eyedropper
  WheelQuickAction.LASSO -> InkSymbols.lasso to R.string.qlottoe_wheel_action_lasso
  WheelQuickAction.TAPE -> InkSymbols.tape to R.string.qlottoe_wheel_action_tape
  WheelQuickAction.ERASER -> InkSymbols.eraser to R.string.qlottoe_wheel_action_eraser
  WheelQuickAction.KEYBOARD -> FluidIcons.Keyboard to R.string.qlottoe_wheel_action_keyboard
  WheelQuickAction.INSERT_SPACE -> FluidIcons.UnfoldMore to R.string.qlottoe_wheel_action_insert_space
  WheelQuickAction.NEW_PAGE -> FluidIcons.Add to if (roll) R.string.qlottocm_more_paper else R.string.qlottoe_wheel_action_new_page
}
