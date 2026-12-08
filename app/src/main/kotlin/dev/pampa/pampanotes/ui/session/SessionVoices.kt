package dev.pampa.pampanotes.ui.session

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidSheetScaffold
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleShape
import dev.antigravity.fluidengine.ui.fluid.FluidChip
import dev.antigravity.fluidengine.ui.fluid.FluidCompactAdaptation
import dev.antigravity.fluidengine.ui.fluid.fluidExpandOrigin
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalPortal
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalPresentation
import dev.antigravity.fluidengine.ui.fluid.FluidPresentationMode
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidTextField
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.transcription.VoiceNames

/**
 * Una voce della sessione, com'e' a schermo: la chiave a cui si attacca il nome, il numero di
 * «Voce N» e il nome dato, se c'e'.
 */
data class VoiceLabel(val key: String, val number: Int, val name: String?)

/**
 * «0:42 · Marco»: il tempo del paragrafo e la voce, nella riga piccola in cima alla card.
 *
 * I gesti visivi usano `pointerInput` (non `clickable`), cosi' TalkBack fonde l'intero paragrafo
 * in un unico nodo (`mergeDescendants = true` su `ParagraphCard`), esponendo «Ascolta da qui» come
 * azione principale e «Dai un nome alla voce» come azione personalizzata del paragrafo.
 */
@Composable
internal fun VoiceTimeLabel(
  time: String,
  voice: VoiceLabel,
  color: Color,
  onVoiceClick: ((VoiceLabel, Rect?) -> Unit)?,
  onTimeClick: (() -> Unit)? = null,
  onVoiceBoundsChanged: ((Rect) -> Unit)? = null,
) {
  val atLabel = stringResource(R.string.session_at, time)
  val shown = voice.name ?: stringResource(R.string.session_voice, voice.number)
  var bounds by remember { mutableStateOf<Rect?>(null) }
  val latestOnTimeClick = rememberUpdatedState(onTimeClick)
  val latestOnVoiceClick = rememberUpdatedState(onVoiceClick)
  val latestVoice = rememberUpdatedState(voice)
  val voiceInteraction = remember { MutableInteractionSource() }
  val voiceFocused by voiceInteraction.collectIsFocusedAsState()
  val focusHighlight = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)

  Row(verticalAlignment = Alignment.CenterVertically) {
    Text(
      text = "$time ·",
      style = MaterialTheme.typography.labelMedium,
      color = color,
      fontWeight = FontWeight.SemiBold,
      modifier = Modifier
        .then(
          if (onTimeClick != null) {
            Modifier
              .touchHeight()
              .pointerInput(Unit) { detectTapGestures { latestOnTimeClick.value?.invoke() } }
              .wrapContentHeight()
              .clip(FluidCapsuleShape)
              .padding(end = 2.dp)
          } else {
            Modifier
          },
        )
        .semantics { contentDescription = atLabel },
    )
    Text(
      text = shown,
      style = MaterialTheme.typography.labelMedium,
      color = color,
      fontWeight = FontWeight.SemiBold,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier
        .fluidExpandOrigin(onMeasured = {
          bounds = it
          onVoiceBoundsChanged?.invoke(it)
        })
        .touchHeight()
        .wrapContentHeight()
        .clip(FluidCapsuleShape)
        .then(if (voiceFocused) Modifier.background(focusHighlight) else Modifier)
        .then(
          if (onVoiceClick != null) {
            Modifier
              .focusable(interactionSource = voiceInteraction)
              .onKeyEvent { event ->
                val activate = event.key == Key.Enter ||
                  event.key == Key.NumPadEnter ||
                  event.key == Key.DirectionCenter ||
                  event.key == Key.Spacebar
                if (event.type == KeyEventType.KeyUp && activate) {
                  latestOnVoiceClick.value?.invoke(latestVoice.value, bounds)
                  true
                } else {
                  false
                }
              }
              .pointerInput(voice.key) {
                detectTapGestures { latestOnVoiceClick.value?.invoke(latestVoice.value, bounds) }
              }
          } else {
            Modifier
          },
        )
        .semantics { contentDescription = shown }
        .padding(horizontal = 6.dp, vertical = 2.dp),
    )
  }
}

/**
 * «Chi e' Voce 2?»: il nome di una voce separata dal computer.
 *
 * Un campo solo, e sotto i nomi gia' usati nella nota — di solito sono le stesse persone, e
 * riscriverli a ogni sessione e' il modo di ritrovarsi «Marco» in una e «marco» nell'altra. Il nome
 * vale per questa sessione ([VoiceNames]): l'etichetta del computer non dice niente fuori dalla
 * separazione che l'ha data. «Torna a Voce 2» toglie il nome.
 */
@Composable
fun VoiceRenameSheet(
  voice: VoiceLabel?,
  /** I nomi da proporre (vedi [VoiceNames.suggestions]), gia' senza quello che la voce ha. */
  suggestions: List<String>,
  onDismiss: () -> Unit,
  /** Il nome nuovo, o null per tornare a «Voce N». */
  onConfirm: (VoiceLabel, String?) -> Unit,
  /** L'etichetta da cui nasce: il pannello si apre su di lei con MORPH (F8.140). */
  origin: () -> Rect? = { null },
) {
  var lastVoice by remember { mutableStateOf(voice) }
  var lastSuggestions by remember { mutableStateOf(suggestions) }
  if (voice != null) {
    lastVoice = voice
    lastSuggestions = suggestions
  }
  val shown = lastVoice ?: return
  val shownSuggestions = if (voice != null) suggestions else lastSuggestions
  val isOpen = voice != null
  val openState = rememberUpdatedState(isOpen)

  var text by remember(shown.key) { mutableStateOf(shown.name.orEmpty()) }
  var wasOpen by remember { mutableStateOf(false) }
  if (isOpen && !wasOpen) {
    text = shown.name.orEmpty()
  }
  wasOpen = isOpen

  val numbered = stringResource(R.string.session_voice, shown.number)

  fun save() {
    if (!openState.value) return
    onConfirm(shown, VoiceNames.normalize(text))
  }

  FluidGlassModalPortal(
    visible = isOpen,
    onDismissRequest = { if (openState.value) onDismiss() },
    // Un campo e un tasto: un pop-up sull'etichetta con MORPH F8.140, modale per TalkBack e scrim.
    presentation = FluidGlassModalPresentation.Popover,
    origin = origin,
    compactAdaptation = FluidCompactAdaptation.Popover,
    mode = FluidPresentationMode.Modal,
    paneTitle = stringResource(R.string.session_voice_rename_title, numbered),
  ) {
    val interactive = openState.value
    FluidSheetScaffold(
      title = stringResource(R.string.session_voice_rename_title, numbered),
      insetBottom = false,
      actions = {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          if (shown.name != null) {
            FluidButton(
              text = stringResource(R.string.session_voice_reset, numbered),
              onClick = { if (openState.value) onConfirm(shown, null) },
              enabled = interactive,
              style = FluidButtonStyle.Plain,
              modifier = Modifier.weight(1f),
              fillWidth = true,
            )
          } else {
            FluidButton(
              text = stringResource(R.string.action_cancel),
              onClick = { if (openState.value) onDismiss() },
              enabled = interactive,
              style = FluidButtonStyle.Plain,
              modifier = Modifier.weight(1f),
              fillWidth = true,
            )
          }
          FluidButton(
            text = stringResource(R.string.action_save),
            onClick = ::save,
            // Un nome vuoto non e' un nome: per tornare a «Voce 2» c'e' il tasto accanto.
            enabled = interactive && VoiceNames.normalize(text) != null,
            modifier = Modifier.weight(1f),
            fillWidth = true,
          )
        }
      },
    ) {
      FluidTextField(
        value = text,
        // Il tetto si tiene mentre si scrive, non al salvataggio: un nome tagliato di nascosto e'
        // un nome diverso da quello che si e' visto.
        onValueChange = { typed -> if (openState.value && typed.codePointCount(0, typed.length) <= VoiceNames.MAX_LENGTH) text = typed },
        enabled = interactive,
        label = stringResource(R.string.session_voice_name_label),
        placeholder = stringResource(R.string.session_voice_name_placeholder),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { if (openState.value && VoiceNames.normalize(text) != null) save() }),
        modifier = Modifier.fillMaxWidth(),
      )

      if (shownSuggestions.isNotEmpty()) {
        FluidSectionFootnote(text = stringResource(R.string.session_voice_suggestions))
        val scroll = rememberScrollState()
        Row(
          modifier = Modifier.fillMaxWidth().horizontalScroll(scroll),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          shownSuggestions.forEach { name ->
            FluidChip(
              label = name,
              selected = VoiceNames.normalize(text)?.equals(name, ignoreCase = true) == true,
              onClick = { if (openState.value) text = name },
              enabled = interactive,
            )
          }
        }
      }

      FluidSectionFootnote(text = stringResource(R.string.session_voice_rename_footnote))
    }
  }
}
