package dev.pampa.pampanotes.quaderno.text

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.quaderno.editor.WritingSheet
import dev.pampa.pampanotes.core.quaderno.model.ParagraphAlignment
import dev.pampa.pampanotes.core.quaderno.model.ParagraphList
import dev.pampa.pampanotes.core.quaderno.model.ParagraphStyle
import dev.pampa.pampanotes.core.quaderno.model.TextFont
import dev.pampa.pampanotes.core.quaderno.model.TextScript
import dev.pampa.pampanotes.core.quaderno.text.ParagraphAttribute
import dev.pampa.pampanotes.core.quaderno.text.TextAttribute
import dev.pampa.pampanotes.core.quaderno.text.TextFormatting
import dev.pampa.pampanotes.core.quaderno.text.TextPreset
import java.text.DecimalFormatSymbols

@Composable
private fun DockLabel(text: String, description: String, onClick: () -> Unit) {
  val target = FluidFloatingCapsuleDefaults.ActionSize
  Box(
    Modifier.sizeIn(minWidth = target, minHeight = target)
      .fluidPressable(onClick = onClick, role = Role.Button, grip = FluidPressGrip.YieldsToScroll,
        focusShape = FluidCapsuleShape)
      .clearAndSetSemantics { contentDescription = description },
    contentAlignment = Alignment.Center,
  ) {
    Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1)
  }
}

@Composable
private fun <T> Choices(options: Map<T, Int>, selected: T?, choose: (T) -> Unit) {
  FluidListGroup(Modifier.selectableGroup()) {
    options.entries.forEachIndexed { index, (option, label) ->
      if (index > 0) FluidListDivider()
      FluidChoiceRow(
        title = stringResource(label),
        selected = selected == option,
        onSelect = { choose(option) },
      )
    }
  }
}

@Composable
internal fun TypographyControls(editor: NotebookTextView?, formatting: TextFormatting) {
  if (editor == null) return
  var styles by remember(editor) { mutableStateOf(false) }
  var paragraph by remember(editor) { mutableStateOf(false) }
  val stylesTitle = stringResource(R.string.qtype_styles)
  val paragraphTitle = stringResource(R.string.qtype_paragraph)
  DockLabel("Aa", stylesTitle) { editor.finishEditing(); styles = true }
  DockLabel("¶", paragraphTitle) { editor.finishEditing(); paragraph = true }
  FluidGlassSheet(visible = styles, onDismissRequest = { styles = false }, paneTitle = stylesTitle) {
    FluidSheetScaffold(title = stylesTitle, insetBottom = false, actions = {
      FluidButton(stringResource(R.string.qtools_done), { styles = false }, fillWidth = true)
    }) {
      Choices(mapOf(
        TextPreset.TITLE to R.string.qtype_title,
        TextPreset.SUBTITLE to R.string.qtype_subtitle,
        TextPreset.HEADING_3 to R.string.qlotto5_heading_3,
        TextPreset.BODY to R.string.qtype_body,
      ), formatting.preset) {
        editor.applyPreset(it)
        styles = false
      }
      FluidSectionHeader(stringResource(R.string.qlotto5_font_section))
      val selectedFont = if (TextAttribute.FONT in formatting.mixed) null else TextFont.knownOrNull(formatting.style.font)
      Choices(mapOf(
        TextFont.DEFAULT to R.string.qlotto5_font_default,
        TextFont.SERIF to R.string.qlotto5_font_serif,
        TextFont.MONOSPACE to R.string.qlotto5_font_mono,
      ), selectedFont) {
        editor.setFont(it)
      }
      val script = formatting.style.script.takeUnless { TextAttribute.SCRIPT in formatting.mixed }
      FluidListGroup {
        FluidToggleRow(stringResource(R.string.qtype_superscript), script == TextScript.SUPERSCRIPT,
          { editor.toggleScript(TextScript.SUPERSCRIPT) })
        FluidListDivider()
        FluidToggleRow(stringResource(R.string.qtype_subscript), script == TextScript.SUBSCRIPT,
          { editor.toggleScript(TextScript.SUBSCRIPT) })
      }
    }
  }
  FluidGlassSheet(visible = paragraph, onDismissRequest = { paragraph = false }, paneTitle = paragraphTitle) {
    FluidSheetScaffold(title = paragraphTitle, insetBottom = false, actions = {
      FluidButton(stringResource(R.string.qtools_done), { paragraph = false }, fillWidth = true)
    }) {
      ParagraphControls(editor, formatting)
    }
  }
}

@Composable
private fun ParagraphControls(editor: NotebookTextView, formatting: TextFormatting) {
  val style = formatting.paragraph
  val mixed = formatting.mixedParagraph
  val alignment = style.alignment.takeUnless { ParagraphAttribute.ALIGNMENT in mixed }
  Choices(mapOf(ParagraphAlignment.START to R.string.qtype_start, ParagraphAlignment.CENTER to R.string.qtype_center,
    ParagraphAlignment.END to R.string.qtype_end), alignment, editor::setAlignment)
  val indent = style.indent.takeUnless { ParagraphAttribute.INDENT in mixed }
  Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Text(stringResource(R.string.qtype_indent), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
    FluidCapsuleAction(FluidIcons.FormatIndentDecrease, stringResource(R.string.qtype_decrease),
      { editor.changeIndent(-1) }, enabled = indent != 0, grip = FluidPressGrip.YieldsToScroll)
    Text(indent?.toString() ?: "–", style = MaterialTheme.typography.labelLarge)
    FluidCapsuleAction(FluidIcons.FormatIndentIncrease, stringResource(R.string.qtype_increase),
      { editor.changeIndent(1) }, enabled = indent != ParagraphStyle.MAX_INDENT, grip = FluidPressGrip.YieldsToScroll)
  }
  val list = style.list.takeUnless { ParagraphAttribute.LIST in mixed }
  Choices(mapOf(ParagraphList.NONE to R.string.qtype_plain, ParagraphList.BULLET to R.string.qtype_bullets,
    ParagraphList.NUMBERED to R.string.qtype_numbers, ParagraphList.CHECKLIST to R.string.qtype_checklist), list) {
    if (it != list) editor.toggleList(it)
  }
  if (list == ParagraphList.CHECKLIST) {
    val varied = ParagraphAttribute.CHECKED in mixed
    FluidListGroup {
      FluidToggleRow(stringResource(R.string.qtype_checked), style.checked && !varied, { editor.toggleChecked() },
        subtitle = if (varied) stringResource(R.string.qtype_mixed) else "")
    }
  }
  val varied = ParagraphAttribute.QUOTE in mixed
  FluidListGroup {
    FluidToggleRow(stringResource(R.string.qtype_quote), style.quote && !varied, { editor.toggleQuote() },
      subtitle = if (varied) stringResource(R.string.qtype_mixed) else "")
  }
  val spacing = style.lineSpacing.takeUnless { ParagraphAttribute.SPACING in mixed }
  Choices(mapOf(100 to R.string.qtype_single, 115 to R.string.qtype_compact, 150 to R.string.qtype_wide,
    200 to R.string.qtype_double), spacing, editor::setLineSpacing)
}

internal fun parseFontSize(value: String): Float? {
  val numeric = buildString {
    for (char in value.trim()) when (char) {
      '.', ',', '٫' -> append('.')
      else -> append(char.digitToIntOrNull() ?: return null)
    }
  }
  return numeric.toFloatOrNull()?.takeIf { it in 8f..144f }
}

@Composable
internal fun FontSizeControl(editor: NotebookTextView?, size: Float, mixed: Boolean) {
  val locale = LocalConfiguration.current.locales[0]
  val separator = remember(locale) { DecimalFormatSymbols.getInstance(locale).decimalSeparator }
  val display = if (mixed) "" else size.toString().removeSuffix(".0").replace('.', separator)
  var visible by remember(editor) { mutableStateOf(false) }
  var input by remember(editor) { mutableStateOf(TextFieldValue()) }
  val title = stringResource(R.string.qtype_size)
  val value = display.ifEmpty { stringResource(R.string.qtype_mixed) }
  DockLabel(display.ifEmpty { "–" }, stringResource(R.string.qtype_size_value, value)) {
    editor?.finishEditing()
    input = TextFieldValue(display, TextRange(0, display.length))
    visible = true
  }
  FluidGlassSheet(visible = visible, onDismissRequest = { visible = false }, paneTitle = title) {
    val number = parseFontSize(input.text)
    val apply: () -> Unit = {
      if (number != null) {
        editor?.setFontSize(number)
        visible = false
      }
    }
    WritingSheet(title = title, insetBottom = false, actions = {
      FluidButton(stringResource(R.string.qn_apply), apply, enabled = number != null, fillWidth = true)
    }) {
      FluidTextField(
        value = input,
        onValueChange = { input = it },
        modifier = Modifier.fillMaxWidth(),
        label = title,
        supportingText = stringResource(R.string.qtype_size_range),
        isError = input.text.isNotBlank() && number == null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { apply() }),
      )
    }
  }
}
