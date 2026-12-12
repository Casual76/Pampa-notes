package dev.pampa.pampanotes.quaderno.tools

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ink.FluidInkDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidTransitionSource
import dev.antigravity.fluidengine.ui.fluid.FluidGlassNamespace
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleShape
import dev.antigravity.fluidengine.ui.fluid.fluidTransitionSource
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassNamespace
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleAction
import dev.antigravity.fluidengine.ui.fluid.FluidChoiceRow
import dev.antigravity.fluidengine.ui.fluid.FluidColorRow
import dev.antigravity.fluidengine.ui.fluid.FluidColorWell
import dev.antigravity.fluidengine.ui.fluid.FluidFloatingCapsule
import dev.antigravity.fluidengine.ui.fluid.FluidFloatingCapsuleDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidFloatingCapsulePlacement
import dev.antigravity.fluidengine.ui.fluid.FluidPressGrip
import dev.antigravity.fluidengine.ui.fluid.FluidRecentColors
import dev.antigravity.fluidengine.ui.fluid.FluidSliderRow
import dev.antigravity.fluidengine.ui.fluid.FluidToggleRow
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Palette
import dev.antigravity.fluidengine.ui.fluid.icons.Redo
import dev.antigravity.fluidengine.ui.fluid.icons.Tune
import dev.antigravity.fluidengine.ui.fluid.icons.Undo
import dev.antigravity.fluidengine.ui.fluid.rememberFluidRecentColors
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.quaderno.editor.TapeStudy
import kotlin.math.roundToInt

@Composable
internal fun NotebookToolDock(
  tools: NotebookTools,
  onTools: (NotebookTools) -> Unit,
  dark: Boolean,
  canUndo: Boolean,
  canRedo: Boolean,
  onUndo: () -> Unit,
  onRedo: () -> Unit,
  onWheel: () -> Unit,
  modifier: Modifier = Modifier,
  study: TapeStudy? = null,
  clearPage: (() -> Unit)? = null,
  stacked: Boolean = false,
  onKeyboard: (() -> Unit)? = null,
) {
  val namespace = rememberFluidGlassNamespace()
  var origin by remember { mutableStateOf<Any?>(null) }
  val source = remember(origin, namespace) { origin?.let { FluidTransitionSource(it, namespace) } }
  val settings = stringResource(R.string.qtools_settings)
  val recents = rememberFluidRecentColors()
  FluidFloatingCapsule(
    modifier = modifier,
    placement = if (stacked) FluidFloatingCapsulePlacement.Free else FluidFloatingCapsulePlacement.ReplacingTabBar,
    avoidKeyboard = !stacked,
    label = stringResource(R.string.qtools_tools),
    trailing = {
      FluidCapsuleAction(
        icon = FluidIcons.Palette,
        contentDescription = stringResource(R.string.qtools_wheel),
        modifier = Modifier.inkSample(tools.activePen, dark),
        onClick = onWheel,
      )
      ToolAnchor(Options.Settings, namespace) {
        FluidCapsuleAction(FluidIcons.Tune, settings, onClick = { origin = Options.Settings })
      }
    },
  ) {
    Row(
      modifier = Modifier.weight(1f, fill = false).horizontalScroll(rememberScrollState()),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(FluidFloatingCapsuleDefaults.Spacing),
    ) {
      Row(Modifier.selectableGroup()) {
        for (tool in dockOrder) {
          ToolAnchor(tool, namespace) {
            ToolChoice(tool, tools, dark) {
              if (tools.selected != tool) onTools(tools.copy(selected = tool))
              else if (tool == EditorTool.TEXT && onKeyboard != null) onKeyboard()
              else origin = tool
            }
          }
        }
      }
      ToolAnchor(Options.Guide, namespace) {
        FluidCapsuleAction(
          InkSymbols.guide, stringResource(R.string.qtools_guide), { origin = Options.Guide },
          selected = tools.writingGuide, grip = FluidPressGrip.YieldsToScroll,
        )
      }
      val pen = tools.activePen
      FluidColorWell(
        color = pen.displayColor(dark),
        onColorChange = { onTools(tools.withPreset(pen.withDisplayColor(it, dark))) },
        label = stringResource(R.string.qtools_color),
        recents = recents,
      )
      FluidCapsuleAction(
        FluidIcons.Undo, stringResource(R.string.qtools_undo), onUndo,
        enabled = canUndo, grip = FluidPressGrip.YieldsToScroll,
      )
      FluidCapsuleAction(
        FluidIcons.Redo, stringResource(R.string.qtools_redo), onRedo,
        enabled = canRedo, grip = FluidPressGrip.YieldsToScroll,
      )
    }
  }

  val guide = origin == Options.Guide
  NotebookToolPanel(origin != null, source,
    stringResource(if (guide) R.string.qtools_guide else tools.selected.label), { origin = null }) {
    if (guide) WritingOptions(tools, onTools, dark)
    else {
      when (tools.selected) {
        EditorTool.PEN, EditorTool.HIGHLIGHTER -> InkOptions(tools, onTools, dark, recents)
        EditorTool.ERASER -> EraserOptions(tools, onTools)
        EditorTool.TAPE -> {
          InkOptions(tools, onTools, dark, recents)
          TapeOptions(tools, onTools, study) { origin = null }
        }
        EditorTool.LASSO -> LassoOptions(tools, onTools)
        EditorTool.LASER, EditorTool.TEXT -> Unit
      }
      FluidListGroup {
        if (tools.selected == EditorTool.PEN || tools.selected == EditorTool.HIGHLIGHTER) {
          FluidToggleRow(
            title = stringResource(R.string.qtools_shapes),
            checked = tools.shapes,
            onCheckedChange = { onTools(tools.copy(shapes = it)) },
          )
          FluidListDivider()
        }
        FluidToggleRow(
          title = stringResource(R.string.qtools_draw_with_finger),
          checked = tools.drawWithFinger,
          onCheckedChange = { onTools(tools.copy(drawWithFinger = it)) },
        )
      }
      if (tools.selected == EditorTool.ERASER && clearPage != null) {
        FluidButton(stringResource(tools.clearLabel), {
          origin = null
          clearPage()
        }, style = FluidButtonStyle.Destructive, fillWidth = true, grip = FluidPressGrip.YieldsToScroll)
      }
    }
  }
}

/** A panel borrows this frame during its transition. The active tool stays visible on the dock. */
@Composable
internal fun ToolAnchor(id: Any, namespace: FluidGlassNamespace, content: @Composable () -> Unit) {
  Box {
    Box(Modifier.matchParentSize().fluidTransitionSource(id, namespace, FluidCapsuleShape))
    content()
  }
}

private enum class Options { Guide, Settings }

private val dockOrder = listOf(
  EditorTool.TEXT, EditorTool.PEN, EditorTool.HIGHLIGHTER,
  EditorTool.ERASER, EditorTool.LASSO, EditorTool.TAPE, EditorTool.LASER,
)

@Composable
private fun InkOptions(
  tools: NotebookTools,
  onTools: (NotebookTools) -> Unit,
  dark: Boolean,
  recents: FluidRecentColors,
) {
  if (tools.selected == EditorTool.PEN) {
    FluidListGroup(Modifier.selectableGroup()) {
      penStyles.entries.forEachIndexed { index, (brush, label) ->
        if (index > 0) FluidListDivider()
        FluidChoiceRow(
          title = stringResource(label),
          selected = tools.pen.brush == brush,
          onSelect = { onTools(tools.copy(pen = tools.pen.copy(brush = brush))) },
        )
      }
    }
  }
  val pen = tools.activePen
  FluidListGroup {
    FluidColorRow(
      title = stringResource(R.string.qtools_color),
      color = pen.displayColor(dark),
      onColorChange = { onTools(tools.withPreset(pen.withDisplayColor(it, dark))) },
      recents = recents,
    )
    FluidListDivider()
    TipSlider(tools, onTools)
  }
}

@Composable
private fun TipSlider(tools: NotebookTools, onTools: (NotebookTools) -> Unit) {
  val sizes = tools.tipSizes
  val value = tools.tipSize
  val max = if (tools.selected == EditorTool.PEN) FluidInkDefaults.PenWidths.last().value else sizes.last()
  FluidSliderRow(
    title = stringResource(if (tools.selected == EditorTool.ERASER) R.string.qtools_radius else R.string.qtools_width),
    value = value,
    valueLabel = sizeText(value),
    valueRange = sizes.first()..max,
    onValueChange = { onTools(tools.withTipSize((it * 10).roundToInt() / 10f)) },
  )
}

@Composable
private fun ModeChoices(first: Int, second: Int, firstSelected: Boolean, onSelect: (Boolean) -> Unit) {
  FluidListGroup(Modifier.selectableGroup()) {
    FluidChoiceRow(stringResource(first), firstSelected, onSelect = { onSelect(true) })
    FluidListDivider()
    FluidChoiceRow(stringResource(second), !firstSelected, onSelect = { onSelect(false) })
  }
}

@Composable
private fun EraserOptions(tools: NotebookTools, onTools: (NotebookTools) -> Unit) {
  ModeChoices(R.string.qtools_object, R.string.qtools_area, tools.wholeStroke) {
    onTools(tools.copy(wholeStroke = it))
  }
  FluidListGroup {
    TipSlider(tools, onTools)
    FluidListDivider()
    FluidToggleRow(
      title = stringResource(R.string.qtools_marker_only),
      checked = tools.eraseHighlighterOnly,
      onCheckedChange = { onTools(tools.copy(eraseHighlighterOnly = it)) },
    )
    FluidListDivider()
    FluidToggleRow(
      title = stringResource(R.string.qtools_tape_only),
      checked = tools.eraseTapeOnly,
      onCheckedChange = { onTools(tools.copy(eraseTapeOnly = it)) },
    )
  }
}

@Composable
private fun LassoOptions(tools: NotebookTools, onTools: (NotebookTools) -> Unit) {
  ModeChoices(R.string.qtools_freehand, R.string.qtools_rectangle, !tools.rectangle) {
    onTools(tools.copy(rectangle = !it))
  }
  FluidListGroup {
    FluidToggleRow(
      title = stringResource(R.string.qtools_partial),
      checked = tools.lassoPartial,
      onCheckedChange = { onTools(tools.copy(lassoPartial = it)) },
    )
    FluidListDivider()
    FluidToggleRow(
      title = stringResource(R.string.qtools_strokes),
      checked = tools.lassoPens,
      enabled = !tools.lassoPens || tools.lassoHighlighters || tools.lassoImages || tools.lassoTapes,
      onCheckedChange = { onTools(tools.copy(lassoPens = it)) },
    )
    FluidListDivider()
    FluidToggleRow(
      title = stringResource(R.string.qtools_marks),
      checked = tools.lassoHighlighters,
      enabled = !tools.lassoHighlighters || tools.lassoPens || tools.lassoImages || tools.lassoTapes,
      onCheckedChange = { onTools(tools.copy(lassoHighlighters = it)) },
    )
    FluidListDivider()
    FluidToggleRow(
      title = stringResource(R.string.qtools_images),
      checked = tools.lassoImages,
      enabled = !tools.lassoImages || tools.lassoPens || tools.lassoHighlighters || tools.lassoTapes,
      onCheckedChange = { onTools(tools.copy(lassoImages = it)) },
    )
    FluidListDivider()
    FluidToggleRow(
      title = stringResource(R.string.qtools_tape_items),
      checked = tools.lassoTapes,
      enabled = !tools.lassoTapes || tools.lassoImages || tools.lassoPens || tools.lassoHighlighters,
      onCheckedChange = { onTools(tools.copy(lassoTapes = it)) },
    )
  }
}
