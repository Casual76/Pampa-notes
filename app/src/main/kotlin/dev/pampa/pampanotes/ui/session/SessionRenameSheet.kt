package dev.pampa.pampanotes.ui.session

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
import dev.antigravity.fluidengine.ui.fluid.FluidChip
import dev.antigravity.fluidengine.ui.fluid.FluidCompactAdaptation
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalPortal
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalPresentation
import dev.antigravity.fluidengine.ui.fluid.FluidPresentationMode
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidTextField
import dev.antigravity.fluidengine.ui.fluid.FluidTextFieldErrorStyle
import dev.antigravity.fluidengine.ui.fluid.FluidTransitionSource
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.ui.common.Formats
import java.time.LocalDate

/**
 * Titolo e data di una sessione.
 *
 * La data e' la meta' che conta davvero, ed e' anche quella che una tastiera rende scomoda: si
 * scrive sbagliata, si scrive in tre formati diversi, e su una lezione di ieri non si vuole
 * scrivere niente. Quindi prima le scorciatoie — oggi, ieri, i giorni della settimana appena
 * passata — e il campo libero solo per chi deve andare piu' indietro.
 */
@Composable
fun SessionRenameSheet(
  title: String,
  date: String,
  onDismiss: () -> Unit,
  onConfirm: (title: String, date: String) -> Unit,
  visible: Boolean = true,
  /** Il tasto da cui nasce: il pannello si apre su di lui con MORPH (F8.140). */
  source: FluidTransitionSource? = null,
  origin: () -> Rect? = { null },
) {
  var text by remember(title) { mutableStateOf(title) }
  var chosen by remember(date) { mutableStateOf(date) }
  var wasVisible by remember { mutableStateOf(false) }
  if (visible && !wasVisible) {
    text = title
    chosen = date
  }
  wasVisible = visible

  val today = remember { LocalDate.now() }
  val shortcuts = remember(today) { (0L..6L).map { today.minusDays(it) } }
  val dateInvalid = chosen.isNotBlank() && Formats.typedDate(chosen) == null

  val openState = rememberUpdatedState(visible)

  FluidGlassModalPortal(
    visible = visible,
    onDismissRequest = { if (openState.value) onDismiss() },
    // Due campi: un pop-up sul comando con MORPH F8.140, modale per TalkBack e scrim.
    presentation = FluidGlassModalPresentation.Popover,
    origin = origin,
    source = source,
    compactAdaptation = FluidCompactAdaptation.Popover,
    mode = FluidPresentationMode.Modal,
    paneTitle = stringResource(R.string.session_rename),
  ) {
    val interactive = openState.value
    FluidSheetScaffold(
      title = stringResource(R.string.session_rename),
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
            text = stringResource(R.string.action_save),
            onClick = { if (openState.value) onConfirm(text, Formats.typedDate(chosen) ?: chosen) },
            // Una data che non si sa leggere non si salva: meglio un tasto spento di una riga di
            // database con dentro "lunedi'".
            enabled = interactive && Formats.typedDate(chosen) != null,
            modifier = Modifier.weight(1f),
            fillWidth = true,
          )
        }
      },
    ) {
      FluidTextField(
        value = text,
        onValueChange = { if (openState.value) text = it },
        enabled = interactive,
        label = stringResource(R.string.session_title_label),
        placeholder = stringResource(R.string.session_title_placeholder),
        modifier = Modifier.fillMaxWidth(),
      )

      FluidSectionFootnote(text = stringResource(R.string.session_date_label))
      val scroll = rememberScrollState()
      Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(scroll),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        shortcuts.forEach { candidate ->
          val iso = Formats.isoDate(candidate)
          FluidChip(
            label = Formats.relativeDate(candidate),
            selected = iso == Formats.typedDate(chosen),
            onClick = { if (openState.value) chosen = iso },
            enabled = interactive,
          )
        }
      }

      val datePlaceholder = remember { Formats.isoDate(LocalDate.now()) }
      FluidTextField(
        value = chosen,
        onValueChange = { if (openState.value) chosen = it },
        enabled = interactive,
        label = stringResource(R.string.session_date_custom),
        placeholder = datePlaceholder,
        isError = dateInvalid,
        supportingText = if (dateInvalid) datePlaceholder else null,
        errorStyle = FluidTextFieldErrorStyle.Pill,
        modifier = Modifier.fillMaxWidth(),
      )

    }
  }
}
