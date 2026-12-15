package dev.pampa.pampanotes.quaderno.tools

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.antigravity.fluidengine.ink.FluidInkDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleAction
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleShape
import dev.antigravity.fluidengine.ui.fluid.FluidColorDot
import dev.antigravity.fluidengine.ui.fluid.FluidColorGrid
import dev.antigravity.fluidengine.ui.fluid.FluidFloatingCapsuleDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidIcon
import dev.antigravity.fluidengine.ui.fluid.FluidMetrics
import dev.antigravity.fluidengine.ui.fluid.FluidPressFeedback
import dev.antigravity.fluidengine.ui.fluid.FluidPressGrip
import dev.antigravity.fluidengine.ui.fluid.FluidRecentColors
import dev.antigravity.fluidengine.ui.fluid.fluidColorName
import dev.antigravity.fluidengine.ui.fluid.fluidLanguage
import dev.antigravity.fluidengine.ui.fluid.fluidPressable
import dev.antigravity.fluidengine.ui.fluid.rememberFluidRecentColors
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
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.input.WheelPlacement
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.quaderno.WheelQuickAction

private enum class WheelPage(val title: Int) {
  Main(R.string.qtools_wheel),
  Colors(R.string.qtools_color),
  Width(R.string.qtools_width),
  Favorites(R.string.qtools_favorites),
  Tools(R.string.qtools_tools),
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
  onQuickAction: ((WheelQuickAction) -> Unit)? = null,
) {
  var page by remember { mutableStateOf(WheelPage.Main) }
  val back = { page = WheelPage.Main }
  BackHandler {
    if (page == WheelPage.Main) onDismiss() else back()
  }
  val sizeLabel = if (tools.selected == EditorTool.ERASER) R.string.qtools_radius else R.string.qtools_width
  WheelLayout(
    placement = placement,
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
        WheelAction(FluidIcons.FilterList, sizeLabel, enabled = tools.selected != EditorTool.LASER) { page = WheelPage.Width }
        ToolChoice(EditorTool.HIGHLIGHTER, tools, dark) { onTools(tools.copy(selected = EditorTool.HIGHLIGHTER)) }
        WheelAction(FluidIcons.MoreHoriz, R.string.qtools_tools) { page = WheelPage.Tools }
        ToolChoice(EditorTool.PEN, tools, dark) { onTools(tools.copy(selected = EditorTool.PEN)) }
        WheelAction(FluidIcons.Palette, R.string.qtools_color) { page = WheelPage.Colors }
        if (onQuickAction != null) {
          val (quickIcon, quickLabel) = quickAction.iconAndLabel()
          WheelAction(quickIcon, quickLabel) {
            onDismiss()
            onQuickAction(quickAction)
          }
        }
      }
      WheelPage.Tools -> EditorTool.entries.forEach { tool ->
        ToolChoice(tool, tools, dark) {
          onTools(tools.copy(selected = tool))
          back()
        }
      }
      WheelPage.Colors -> {
        val pen = tools.activePen
        val laser = tools.selected == EditorTool.LASER
        val current = if (laser) Color(tools.laserColor) else pen.displayColor(dark)
        val border = MaterialTheme.colorScheme.onSurface.copy(alpha = .35f)
        if (onEyedropper != null) {
          WheelAction(InkSymbols.eyedropper, R.string.qlotto4_eyedropper) {
            onDismiss()
            onEyedropper()
          }
        }
        val palette = (recents.colors.take(4) + FluidInkDefaults.QuickColors + FluidColorGrid.first())
          .distinctBy { it.copy(alpha = 1f).toArgb() }
          .take(if (onEyedropper != null) 11 else 12)
        for (color in palette) {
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
        for (width in sizes) {
          FluidColorDot(
            color = LocalContentColor.current,
            size = FluidMetrics.CapsuleIconSize * (width / sizes.last()),
            selected = width == tools.tipSize,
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
}

@Composable
private fun WheelAction(icon: ImageVector, label: Int, enabled: Boolean = true, onClick: () -> Unit) {
  FluidCapsuleAction(
    icon, stringResource(label), onClick,
    enabled = enabled, grip = FluidPressGrip.YieldsToScroll,
  )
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
    val icon = if (tools.selected == EditorTool.PEN && tools.pen.brush == Brush.FOUNTAIN) InkSymbols.fountain
      else tools.selected.icon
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

internal fun WheelQuickAction.iconAndLabel(): Pair<ImageVector, Int> = when (this) {
  WheelQuickAction.RULER -> InkSymbols.ruler to R.string.qlottoe_wheel_action_ruler
  WheelQuickAction.EYEDROPPER -> InkSymbols.eyedropper to R.string.qlottoe_wheel_action_eyedropper
  WheelQuickAction.LASSO -> InkSymbols.lasso to R.string.qlottoe_wheel_action_lasso
  WheelQuickAction.TAPE -> InkSymbols.tape to R.string.qlottoe_wheel_action_tape
  WheelQuickAction.ERASER -> InkSymbols.eraser to R.string.qlottoe_wheel_action_eraser
  WheelQuickAction.KEYBOARD -> FluidIcons.Keyboard to R.string.qlottoe_wheel_action_keyboard
  WheelQuickAction.INSERT_SPACE -> FluidIcons.UnfoldMore to R.string.qlottoe_wheel_action_insert_space
  WheelQuickAction.NEW_PAGE -> FluidIcons.Add to R.string.qlottoe_wheel_action_new_page
}
