package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.ink.PrintedHighlight
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.ParagraphList
import dev.pampa.pampanotes.core.quaderno.model.ParagraphStyle
import dev.pampa.pampanotes.core.quaderno.text.ParagraphAttribute
import dev.pampa.pampanotes.core.quaderno.text.TextAttribute
import dev.pampa.pampanotes.core.quaderno.text.TextFormatting
import dev.pampa.pampanotes.core.quaderno.text.visibleTextColor
import dev.pampa.pampanotes.quaderno.text.NotebookTextView
import dev.pampa.pampanotes.quaderno.tools.DockFace
import dev.pampa.pampanotes.quaderno.tools.ToolAnchor
import dev.pampa.pampanotes.quaderno.tools.DockKind
import dev.pampa.pampanotes.quaderno.tools.InkSymbols
import dev.pampa.pampanotes.quaderno.tools.guardDockEdit

/** Il formato del testo: sotto gli strumenti quando c'è posto ([stacked]), al loro posto quando non c'è. */
@Composable
internal fun formattingDock(
  editor: NotebookTextView?,
  formatting: TextFormatting,
  dark: Boolean,
  pen: () -> Unit,
  undo: () -> Unit,
  redo: () -> Unit,
  canUndo: Boolean,
  canRedo: Boolean,
  stacked: Boolean = false,
  /** The colour which a touch gives, and how to choose another. */
  highlight: Int = android.graphics.Color.YELLOW,
  onHighlight: () -> Unit = {},
  namespace: FluidGlassNamespace = rememberFluidGlassNamespace(),
): DockFace {
  val style = formatting.style
  val size = style.fontSize ?: NotebookTextView.BASE_SIZE
  // The words chosen are not all of this size: some can still grow, and some can still shrink.
  val mixedSize = TextAttribute.FONT_SIZE in formatting.mixed
  val highlighted = style.highlight != null && TextAttribute.HIGHLIGHT !in formatting.mixed
  return DockFace(
    kind = DockKind.Formatting,
    label = stringResource(R.string.qn_format),
    leading = if (stacked) null else {
      { FluidCapsuleAction(FluidIcons.Edit, stringResource(R.string.qn_use_pen), pen) }
    },
  ) {
    Row(Modifier.weight(1f, fill = false).horizontalScroll(rememberScrollState()),
      verticalAlignment = Alignment.CenterVertically) {
      val grip = FluidPressGrip.YieldsToScroll
      val list = formatting.paragraph.list.takeUnless { ParagraphAttribute.LIST in formatting.mixedParagraph }
      val indent = formatting.paragraph.indent.takeUnless { ParagraphAttribute.INDENT in formatting.mixedParagraph }
      FluidCapsuleAction(FluidIcons.CheckBox, stringResource(R.string.qtype_checklist),
        { editor?.toggleList(ParagraphList.CHECKLIST) }, selected = list == ParagraphList.CHECKLIST, grip = grip)
      dev.pampa.pampanotes.quaderno.text.TypographyControls(editor, formatting)
      FluidCapsuleAction(FluidIcons.FormatBold, stringResource(R.string.qn_bold), { editor?.toggleBold() },
        selected = style.bold && TextAttribute.BOLD !in formatting.mixed, grip = grip)
      FluidCapsuleAction(FluidIcons.FormatItalic, stringResource(R.string.qn_italic), { editor?.toggleItalic() },
        selected = style.italic && TextAttribute.ITALIC !in formatting.mixed, grip = grip)
      FluidCapsuleAction(FluidIcons.FormatUnderlined, stringResource(R.string.qn_underline), { editor?.toggleUnderline() },
        selected = style.underline && TextAttribute.UNDERLINE !in formatting.mixed, grip = grip)
      val strike = stringResource(R.string.qn_strike)
      val strikeSelected = style.strike && TextAttribute.STRIKE !in formatting.mixed
      Box(
        Modifier
          .sizeIn(minWidth = FluidFloatingCapsuleDefaults.ActionSize, minHeight = FluidFloatingCapsuleDefaults.ActionSize)
          .then(if (strikeSelected) Modifier.background(MaterialTheme.colorScheme.primaryContainer, FluidCapsuleShape) else Modifier)
          .semantics {
            contentDescription = strike
            selected = strikeSelected
          }
          .fluidPressable(onClick = { editor?.toggleStrike() }, role = Role.Button, focusShape = FluidCapsuleShape, grip = grip),
        contentAlignment = Alignment.Center,
      ) {
        Text(
          text = "S",
          textDecoration = TextDecoration.LineThrough,
          style = MaterialTheme.typography.titleMedium,
          color = if (strikeSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
          modifier = Modifier.clearAndSetSemantics {},
        )
      }
      FluidCapsuleAction(FluidIcons.ExpandMore, stringResource(R.string.qn_smaller_text),
        { editor?.setFontSize((size - 2).coerceAtLeast(8f)) }, enabled = size > 8 || mixedSize, grip = grip)
      dev.pampa.pampanotes.quaderno.text.FontSizeControl(editor, size, mixedSize)
      FluidCapsuleAction(FluidIcons.ExpandLess, stringResource(R.string.qn_bigger_text),
        { editor?.setFontSize((size + 2).coerceAtMost(144f)) }, enabled = size < 144 || mixedSize, grip = grip)
      FluidColorWell(
        color = Color(visibleTextColor(style.color ?: android.graphics.Color.BLACK, dark)),
        onColorChange = { editor?.setInkColor(visibleTextColor(it.toArgb(), dark)) },
        label = stringResource(R.string.qn_text_color),
      )
      val colors = stringResource(R.string.qlottobw_highlight_colors)
      val next = HIGHLIGHTS.find { it.first == highlight }?.let { stringResource(it.second) }
      ToolAnchor(HighlightAnchor, namespace) { FluidCapsuleAction(FluidIcons.Palette, stringResource(R.string.qn_highlight),
        { editor?.setHighlight(if (highlighted) null else highlight) },
        modifier = Modifier.semantics { if (next != null) stateDescription = next; customActions = listOf(CustomAccessibilityAction(colors) { onHighlight(); true }) }
          .nextColor(Color(visibleTextColor(highlight, dark))),
        onLongClick = onHighlight, selected = highlighted, grip = grip) }
      FluidCapsuleAction(FluidIcons.FormatListNumbered, stringResource(R.string.qtype_numbers),
        { editor?.toggleList(ParagraphList.NUMBERED) }, selected = list == ParagraphList.NUMBERED, grip = grip)
      FluidCapsuleAction(FluidIcons.FormatListBulleted, stringResource(R.string.qtype_bullets),
        { editor?.toggleList(ParagraphList.BULLET) }, selected = list == ParagraphList.BULLET, grip = grip)
      FluidCapsuleAction(FluidIcons.FormatIndentDecrease, stringResource(R.string.qtype_decrease),
        { editor?.changeIndent(-1) }, enabled = indent != 0, grip = grip)
      FluidCapsuleAction(FluidIcons.FormatIndentIncrease, stringResource(R.string.qtype_increase),
        { editor?.changeIndent(1) }, enabled = indent != ParagraphStyle.MAX_INDENT, grip = grip)
      FluidCapsuleAction(FluidIcons.TextFormat, stringResource(R.string.qn_reset_style), { editor?.clearFormatting() }, grip = grip)
      if (!stacked) {
        FluidCapsuleAction(FluidIcons.Undo, stringResource(R.string.qtools_undo), undo,
          modifier = Modifier.guardDockEdit(), enabled = canUndo, grip = grip)
        FluidCapsuleAction(FluidIcons.Redo, stringResource(R.string.qtools_redo), redo,
          modifier = Modifier.guardDockEdit(), enabled = canRedo, grip = grip)
      }
    }
  }
}

/** The colour which a touch will give, as under the pens. */
private fun Modifier.nextColor(color: Color) = drawWithContent {
  drawContent()
  val line = Size(size.width * .42f, 3.dp.toPx())
  drawRoundRect(color, Offset((size.width - line.width) / 2, size.height - 9.dp.toPx()), line, CornerRadius(line.height))
}

/** What to do with the words chosen on a PDF; [mark] is what can only be done while writing. */
@Composable
internal fun printedDock(
  chosen: PrintedChoice.Chosen, copy: () -> Unit, everything: () -> Unit, dismiss: () -> Unit,
  search: (() -> Unit)? = null, mark: @Composable () -> Unit = {},
) = DockFace(
  kind = DockKind.Printed,
  label = stringResource(R.string.qlottoca_chosen),
  trailing = { FluidCapsuleAction(FluidIcons.Close, stringResource(R.string.qn_clear_selection), dismiss) },
) {
  // On a phone, or next to another note, they may not all fit.
  Row(Modifier.weight(1f, fill = false).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
    val grip = FluidPressGrip.YieldsToScroll
    FluidCapsuleAction(FluidIcons.ContentCopy, stringResource(R.string.qlottoca_copy), copy, grip = grip)
    mark()
    // A word or a name: a whole paragraph is nowhere else.
    if (search != null) FluidCapsuleAction(FluidIcons.Search, stringResource(R.string.qlottoca_search), search,
      enabled = remember(chosen) { chosen.text.length <= 80 && '\n' !in chosen.text }, grip = grip)
    FluidCapsuleAction(FluidIcons.Description, stringResource(R.string.qlottoca_all), everything, enabled = chosen.range != chosen.words.everything, grip = grip)
  }
}

@Composable
internal fun PrintedHighlightAction(
  page: NotePage, chosen: PrintedChoice.Chosen, color: Int, namespace: FluidGlassNamespace, highlight: (Boolean) -> Unit, chooseColor: () -> Unit,
) {
  val lines = remember(chosen, page.width, page.height) { chosen.words.linesOn(page, chosen.range) }
  val marked = remember(page.strokes, lines) { PrintedHighlight.covers(page, lines) }
  val colors = stringResource(R.string.qlottobw_highlight_colors)
  val next = PRINTED_HIGHLIGHTS.find { it.first == color }?.let { stringResource(it.second) }
  ToolAnchor(HighlightAnchor, namespace) {
    FluidCapsuleAction(InkSymbols.marker, stringResource(if (marked) R.string.qlottoca_unhighlight else R.string.qlottoca_highlight),
      { highlight(!marked) },
      modifier = Modifier.guardDockEdit()
        .semantics { if (next != null) stateDescription = next; customActions = listOf(CustomAccessibilityAction(colors) { chooseColor(); true }) }
        .nextColor(Color(color)),
      onLongClick = chooseColor, selected = marked, grip = FluidPressGrip.YieldsToScroll)
  }
}

/** Il contagocce prende il posto degli strumenti finché non si tocca il foglio o si annulla. */
@Composable
internal fun eyedropperDock(cancel: () -> Unit): DockFace {
  val hint = stringResource(R.string.qlotto4_eyedropper_hint)
  return DockFace(
    kind = DockKind.Eyedropper,
    label = null,
    leading = {
      FluidIcon(InkSymbols.eyedropper, contentDescription = null, modifier = Modifier.padding(start = FluidMetrics.GlassSpacing))
    },
    trailing = { FluidCapsuleAction(FluidIcons.Close, stringResource(R.string.qlotto4_eyedropper_cancel), cancel) },
  ) {
    Text(
      text = hint,
      modifier = Modifier.weight(1f, fill = false),
      style = MaterialTheme.typography.labelLarge,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

/** I nastri da scoprire mentre si studia in sola lettura; senza nastri la capsula si ritira. */
@Composable
internal fun tapeReadingDock(study: TapeStudy?): DockFace? {
  if (study == null || study.count <= 0) return null
  val revealed = study.revealed.size
  val allRevealed = revealed >= study.count
  val counter = stringResource(R.string.qlottoe_tape_reading_counter, revealed, study.count)
  return DockFace(DockKind.Reading, counter) {
    Text(
      text = counter,
      style = MaterialTheme.typography.labelLarge,
      modifier = Modifier.padding(horizontal = FluidMetrics.GlassSpacing),
    )
    FluidCapsuleAction(
      FluidIcons.SkipNext,
      stringResource(R.string.qlottoe_tape_reading_next),
      { study.next() },
      enabled = !allRevealed,
    )
    FluidCapsuleAction(
      if (allRevealed) FluidIcons.VisibilityOff else FluidIcons.Visibility,
      stringResource(if (allRevealed) R.string.qlottoe_tape_reading_cover_all else R.string.qlottoe_tape_reading_reveal_all),
      { if (allRevealed) study.coverPage() else study.revealAll() },
    )
  }
}
