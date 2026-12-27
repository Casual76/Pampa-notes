package dev.pampa.pampanotes.quaderno.tools

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleAction
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleShape
import dev.antigravity.fluidengine.ui.fluid.FluidChoiceRow
import dev.antigravity.fluidengine.ui.fluid.FluidColorRow
import dev.antigravity.fluidengine.ui.fluid.FluidColorWell
import dev.antigravity.fluidengine.ui.fluid.FluidFloatingCapsuleDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidGlassNamespace
import dev.antigravity.fluidengine.ui.fluid.FluidPressGrip
import dev.antigravity.fluidengine.ui.fluid.FluidRecentColors
import dev.antigravity.fluidengine.ui.fluid.FluidToggleRow
import dev.antigravity.fluidengine.ui.fluid.FluidTransitionSource
import dev.antigravity.fluidengine.ui.fluid.fluidTransitionSource
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Palette
import dev.antigravity.fluidengine.ui.fluid.icons.Redo
import dev.antigravity.fluidengine.ui.fluid.icons.Tune
import dev.antigravity.fluidengine.ui.fluid.icons.Undo
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassNamespace
import dev.antigravity.fluidengine.ui.fluid.rememberFluidRecentColors
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.quaderno.editor.TapeStudy
import dev.pampa.pampanotes.quaderno.ink.WetInkStatus

/** Gli strumenti della capsula in fondo al foglio; il pannello di uno strumento nasce dal suo tasto. */
@Composable
internal fun toolDock(
  tools: NotebookTools,
  onTools: (NotebookTools) -> Unit,
  dark: Boolean,
  canUndo: Boolean,
  canRedo: Boolean,
  onUndo: () -> Unit,
  onRedo: () -> Unit,
  onWheel: () -> Unit,
  study: TapeStudy? = null,
  clearPage: (() -> Unit)? = null,
  clearTapes: (() -> Unit)? = null,
  onKeyboard: (() -> Unit)? = null,
  /** N6b · Colori recenti condivisi e persistiti fra riavvii. */
  recents: FluidRecentColors = rememberFluidRecentColors(),
  /** U02 · Modalità mancini: sposta ruota e impostazioni strumenti nel lato sinistro della capsula. */
  leftHanded: Boolean = false,
  /** U05 · Righello virtuale interattivo sul foglio. */
  rulerVisible: Boolean = false,
  onToggleRuler: (() -> Unit)? = null,
  /** Lotto 4 · Attiva il contagocce live sul foglio per campionare un colore. */
  onEyedropper: (() -> Unit)? = null,
  /** Dove sono scorsi gli strumenti su un telefono: chi tiene la capsula lo ritrova dopo selezione e contagocce. */
  scroll: ScrollState = rememberScrollState(),
  /** D32 · The first three favourites next to the pens, at one touch: only where nothing else has to scroll away for them. */
  favorites: Boolean = false,
  wheelPosition: ((Float) -> Unit)? = null,
): DockFace {
  val namespace = rememberFluidGlassNamespace()
  var origin by remember { mutableStateOf<Any?>(null) }
  val source = remember(origin, namespace) { origin?.let { FluidTransitionSource(it, namespace) } }
  val settings = stringResource(R.string.qtools_settings)
  val sideControls: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {
    FluidCapsuleAction(
      icon = FluidIcons.Palette,
      contentDescription = stringResource(R.string.qtools_wheel),
      modifier = Modifier.inkSample(tools.activePen, dark).onGloballyPositioned {
        wheelPosition?.invoke(it.positionInWindow().x + it.size.width / 2f)
      },
      onClick = onWheel,
    )
    ToolAnchor(Options.Settings, namespace) {
      FluidCapsuleAction(FluidIcons.Tune, settings, onClick = { origin = Options.Settings })
    }
  }
  val physicalLeading = leftHanded != (LocalLayoutDirection.current == LayoutDirection.Rtl)
  val guide = origin == Options.Guide
  val panelIcon = when {
    guide -> InkSymbols.guide
    tools.selected == EditorTool.PEN -> tools.pen.brush.tipIcon
    else -> tools.selected.icon
  }
  NotebookToolPanel(
    visible = origin != null,
    source = source,
    title = stringResource(if (guide) R.string.qtools_guide else tools.selected.label),
    close = { origin = null },
    icon = panelIcon,
  ) {
    if (guide) WritingOptions(tools, onTools, dark)
    else {
      val startEyedropper: (() -> Unit)? = onEyedropper?.let { open ->
        {
          origin = null
          open()
        }
      }
      when (tools.selected) {
        EditorTool.PEN, EditorTool.HIGHLIGHTER -> InkOptions(tools, onTools, dark, recents, startEyedropper)
        EditorTool.ERASER -> EraserOptions(tools, onTools)
        EditorTool.TAPE -> TapeOptions(tools, onTools, recents, study, clearTapes) { origin = null }
        EditorTool.LASSO -> LassoOptions(tools, onTools)
        EditorTool.LASER -> LaserOptions(tools, onTools, recents)
        EditorTool.TEXT -> Unit
      }
      if (startEyedropper != null && (tools.selected == EditorTool.TAPE || tools.selected == EditorTool.LASER)) {
        FluidListGroup {
          FluidListRow(
            title = stringResource(R.string.qlotto4_eyedropper),
            subtitle = "",
            leadingTile = false,
            leading = { dev.antigravity.fluidengine.ui.fluid.FluidIcon(InkSymbols.eyedropper, null) },
            onClick = startEyedropper,
          )
        }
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
        if (tools.selected == EditorTool.PEN) {
          FluidListDivider()
          InstantInkRow()
        }
      }
      if (tools.selected == EditorTool.ERASER && clearPage != null) {
        FluidButton(stringResource(tools.clearLabel), {
          origin = null
          clearPage()
        }, style = FluidButtonStyle.Destructive, fillWidth = true, grip = FluidPressGrip.YieldsToScroll)
      }
    }
  }

  return DockFace(
    kind = DockKind.Tools,
    label = stringResource(R.string.qtools_tools),
    leading = if (physicalLeading) sideControls else null,
    trailing = if (physicalLeading) null else sideControls,
  ) {
    Row(
      modifier = Modifier.weight(1f, fill = false).horizontalScroll(scroll),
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
          if (favorites && tool == EditorTool.HIGHLIGHTER) FavoriteDots(tools, dark) { onTools(tools.withPreset(it)) }
        }
      }
      ToolAnchor(Options.Guide, namespace) {
        FluidCapsuleAction(
          InkSymbols.guide, stringResource(R.string.qtools_guide), { origin = Options.Guide },
          selected = tools.writingGuide, grip = FluidPressGrip.YieldsToScroll,
        )
      }
      if (onToggleRuler != null) {
        FluidCapsuleAction(
          icon = InkSymbols.ruler,
          contentDescription = stringResource(if (rulerVisible) R.string.qlotto4_ruler_hide else R.string.qlotto4_ruler),
          onClick = onToggleRuler,
          selected = rulerVisible,
          grip = FluidPressGrip.YieldsToScroll,
        )
      }
      val pen = tools.activePen
      val supportsOpacity = tools.selected != EditorTool.LASER && pen.brush != Brush.TAPE && pen.brush != Brush.HIGHLIGHTER
      val rawWellColor = if (tools.selected == EditorTool.LASER) Color(tools.laserColor) else pen.displayColor(dark)
      FluidColorWell(
        color = if (supportsOpacity) rawWellColor else rawWellColor.copy(alpha = 1f),
        onColorChange = { onTools(tools.pickInk(it, dark)) },
        label = stringResource(if (tools.selected == EditorTool.TEXT) R.string.qtools_pen_color else R.string.qtools_color),
        supportsOpacity = supportsOpacity,
        recents = recents,
      )
      FluidCapsuleAction(
        FluidIcons.Undo, stringResource(R.string.qtools_undo), onUndo,
        modifier = Modifier.guardDockEdit(), enabled = canUndo, grip = FluidPressGrip.YieldsToScroll,
      )
      FluidCapsuleAction(
        FluidIcons.Redo, stringResource(R.string.qtools_redo), onRedo,
        modifier = Modifier.guardDockEdit(), enabled = canRedo, grip = FluidPressGrip.YieldsToScroll,
      )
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

/** D40 · Se il tratto istantaneo è attivo e quanto era indietro l'ultimo tratto: per giudicarlo sul tablet. */
@Composable
private fun InstantInkRow() {
  val status by WetInkStatus.state.collectAsState()
  val subtitle = when (status.mode) {
    WetInkStatus.Mode.ACTIVE -> stringResource(R.string.qtools_instant_active, status.lastMs)
    WetInkStatus.Mode.WAITING -> stringResource(R.string.qtools_instant_waiting)
    WetInkStatus.Mode.FELL_BACK -> stringResource(R.string.qtools_instant_fell_back, status.lastMs)
    WetInkStatus.Mode.UNAVAILABLE -> stringResource(R.string.qtools_instant_unavailable)
  }
  FluidListRow(title = stringResource(R.string.qtools_instant_ink), subtitle = subtitle)
}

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
  onEyedropper: (() -> Unit)? = null,
) {
  if (tools.selected == EditorTool.PEN) PenTipStrip(tools, onTools, dark)
  if (tools.selected != EditorTool.TAPE) FavoriteTipButton(tools, dark)
  val pen = tools.activePen
  QuickInkColors(tools, onTools, dark, recents, onEyedropper)
  FluidListGroup {
    FluidColorRow(
      title = stringResource(R.string.qtools_color),
      color = if (tools.selected == EditorTool.PEN) pen.displayColor(dark) else pen.displayColor(dark).copy(alpha = 1f),
      onColorChange = { onTools(tools.pickInk(it, dark)) },
      supportsOpacity = tools.selected == EditorTool.PEN,
      recents = recents,
    )
    FluidListDivider()
    TipSlider(tools, onTools)
    if (tools.selected == EditorTool.HIGHLIGHTER) {
      FluidListDivider()
      MarkerOpacity(tools, onTools)
      FluidListDivider()
      FluidToggleRow(
        title = stringResource(R.string.qtools_tape_straight),
        checked = tools.markerStraight,
        onCheckedChange = { onTools(tools.copy(markerStraight = it)) },
      )
    }
  }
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
