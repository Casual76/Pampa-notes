package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.ParagraphList
import dev.pampa.pampanotes.core.quaderno.model.ParagraphStyle
import dev.pampa.pampanotes.core.quaderno.text.ParagraphAttribute
import dev.pampa.pampanotes.core.quaderno.text.TextAttribute
import dev.pampa.pampanotes.core.quaderno.text.TextFormatting
import dev.pampa.pampanotes.core.quaderno.text.visibleTextColor
import dev.pampa.pampanotes.quaderno.text.NotebookTextView

@Composable
internal fun FormattingDock(
  editor: NotebookTextView?,
  formatting: TextFormatting,
  dark: Boolean,
  pen: () -> Unit,
  undo: () -> Unit,
  redo: () -> Unit,
  canUndo: Boolean,
  canRedo: Boolean,
  modifier: Modifier,
  stacked: Boolean = false,
) {
  val style = formatting.style
  val size = style.fontSize ?: NotebookTextView.BASE_SIZE
  FluidFloatingCapsule(
    modifier = modifier, label = stringResource(R.string.qn_format),
    placement = if (stacked) FluidFloatingCapsulePlacement.Free else FluidFloatingCapsulePlacement.ReplacingTabBar,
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
        { editor?.setFontSize((size - 2).coerceAtLeast(8f)) }, enabled = size > 8, grip = grip)
      dev.pampa.pampanotes.quaderno.text.FontSizeControl(editor, size, TextAttribute.FONT_SIZE in formatting.mixed)
      FluidCapsuleAction(FluidIcons.ExpandLess, stringResource(R.string.qn_bigger_text),
        { editor?.setFontSize((size + 2).coerceAtMost(144f)) }, enabled = size < 144, grip = grip)
      FluidColorWell(
        color = Color(visibleTextColor(style.color ?: android.graphics.Color.BLACK, dark)),
        onColorChange = { editor?.setInkColor(visibleTextColor(it.toArgb(), dark)) },
        label = stringResource(R.string.qn_text_color),
      )
      FluidCapsuleAction(FluidIcons.Palette, stringResource(R.string.qn_highlight),
        { editor?.setHighlight(if (style.highlight == null) android.graphics.Color.YELLOW else null) },
        selected = style.highlight != null, grip = grip)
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
        FluidCapsuleAction(FluidIcons.Undo, stringResource(R.string.qtools_undo), undo, enabled = canUndo, grip = grip)
        FluidCapsuleAction(FluidIcons.Redo, stringResource(R.string.qtools_redo), redo, enabled = canRedo, grip = grip)
      }
    }
  }
}
