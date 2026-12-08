package dev.pampa.pampanotes.ui.session

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidSheetScaffold
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidCompactAdaptation
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalPortal
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalPresentation
import dev.antigravity.fluidengine.ui.fluid.FluidPresentationMode
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSelect
import dev.antigravity.fluidengine.ui.fluid.FluidSelectOption
import dev.antigravity.fluidengine.ui.fluid.FluidTextField
import dev.antigravity.fluidengine.ui.fluid.FluidTransitionSource
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.settings.RefinementPreset

/**
 * Il pannello che chiede quanto intervenire sulla trascrizione.
 *
 * La riga che conta e' la prima: **la grezza resta**. E' l'unica cosa che rende accettabile far
 * riscrivere una fonte a una macchina, e va detta prima della scelta, non dopo.
 */
@Composable
fun RefineSheet(
  initialPreset: RefinementPreset,
  initialCustomPrompt: String,
  hasKey: Boolean,
  onDismiss: () -> Unit,
  onConfirm: (RefinementPreset, String) -> Unit,
  visible: Boolean = true,
  /** Il tasto da cui nasce: il pannello si apre su di lui con MORPH (F8.140). */
  source: FluidTransitionSource? = null,
  origin: () -> Rect? = { null },
) {
  var preset by remember(initialPreset) { mutableStateOf(initialPreset) }
  var custom by remember(initialCustomPrompt) { mutableStateOf(initialCustomPrompt) }
  var wasVisible by remember { mutableStateOf(false) }
  if (visible && !wasVisible) {
    preset = initialPreset
    custom = initialCustomPrompt
  }
  wasVisible = visible

  val cleanLabel = stringResource(R.string.refine_preset_clean)
  val structuredLabel = stringResource(R.string.refine_preset_structured)
  val customLabel = stringResource(R.string.refine_preset_custom)

  val openState = rememberUpdatedState(visible)

  FluidGlassModalPortal(
    visible = visible,
    onDismissRequest = { if (openState.value) onDismiss() },
    // Una scelta fra tre e un tasto: un pop-up sul comando con MORPH F8.140, modale per TalkBack e scrim.
    presentation = FluidGlassModalPresentation.Popover,
    origin = origin,
    source = source,
    compactAdaptation = FluidCompactAdaptation.Popover,
    mode = FluidPresentationMode.Modal,
    paneTitle = stringResource(R.string.refine_title),
  ) {
    val interactive = openState.value
    FluidSheetScaffold(
      title = stringResource(R.string.refine_title),
      message = stringResource(R.string.refine_explain),
      insetBottom = false,
      actions = {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          FluidButton(
            text = stringResource(R.string.action_cancel),
            onClick = { if (openState.value) onDismiss() },
            enabled = interactive,
            style = FluidButtonStyle.Plain,
            modifier = Modifier.weight(1f),
            fillWidth = true,
          )
          FluidButton(
            text = stringResource(R.string.refine_action),
            onClick = { if (openState.value) onConfirm(preset, custom) },
            // Senza chiave non c'e' niente da chiamare: meglio un tasto spento di un lavoro che
            // fallisce trenta secondi dopo con un 401.
            enabled = interactive && hasKey && (preset != RefinementPreset.CUSTOM || custom.isNotBlank()),
            modifier = Modifier.weight(1f),
            fillWidth = true,
          )
        }
      },
    ) {
      if (!hasKey) {
        FluidInlineMessage(
          title = stringResource(R.string.refine_title),
          message = stringResource(R.string.refine_no_key),
          tone = FluidTone.Warning,
        )
      }

      FluidSectionFootnote(text = stringResource(R.string.refine_preset_label))
      val presetOptions = listOf(
        FluidSelectOption(RefinementPreset.CLEAN, cleanLabel),
        FluidSelectOption(RefinementPreset.STRUCTURED, structuredLabel),
        FluidSelectOption(RefinementPreset.CUSTOM, customLabel),
      )
      FluidSelect(
        options = presetOptions,
        selected = preset,
        onSelect = { if (openState.value) preset = it },
        enabled = interactive,
        modifier = Modifier.fillMaxWidth(),
      )
      FluidSectionFootnote(
        text = stringResource(
          when (preset) {
            RefinementPreset.CLEAN -> R.string.refine_preset_clean_detail
            RefinementPreset.STRUCTURED -> R.string.refine_preset_structured_detail
            RefinementPreset.CUSTOM -> R.string.refine_preset_custom_detail
          },
        ),
      )

      if (preset == RefinementPreset.CUSTOM) {
        FluidTextField(
          value = custom,
          onValueChange = { if (openState.value) custom = it },
          enabled = interactive,
          placeholder = stringResource(R.string.refine_custom_hint),
          singleLine = false,
          minLines = 3,
          modifier = Modifier.fillMaxWidth(),
        )
      }
    }
  }
}
