package dev.pampa.pampanotes.quaderno.computer

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.transcription.ComputerState
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** What the computer at home is doing, as whoever waits for the words wants to know it. */
@Composable
internal fun computerStatus(link: ComputerLink.Linked?, state: ComputerState): String = when {
  link == null -> stringResource(R.string.qlottocr_none)
  state is ComputerState.Away -> pluralStringResource(R.plurals.qlottocr_away, state.waiting, state.waiting)
  state is ComputerState.Refused -> stringResource(R.string.qlottocr_refused)
  state is ComputerState.NoRoom -> stringResource(R.string.qlottocr_no_room)
  state is ComputerState.Working -> said(LocalContext.current, state)
  else -> stringResource(R.string.qlottocr_ready)
}

/** Where the computer at home is. It is kept only once it has answered, and its code is not shown any more. */
@Composable
internal fun ComputerPanel(
  visible: Boolean,
  link: ComputerLink,
  doing: StateFlow<ComputerState>,
  automatic: Boolean,
  onAutomatic: (Boolean) -> Unit,
  onChanged: () -> Unit,
  onDismiss: () -> Unit,
) {
  val title = stringResource(R.string.qlottocr_title)
  FluidGlassSheet(visible = visible, onDismissRequest = onDismiss, paneTitle = title) {
    val linked = link.linked
    val state by doing.collectAsState()
    var changing by remember { mutableStateOf(false) }
    if (linked == null || changing) ComputerAddress(title, linked, link, onDone = { changing = false; onChanged() },
      onCancel = { if (changing) changing = false else onDismiss() })
    else FluidSheetScaffold(title = title, message = stringResource(R.string.qlottocr_what), actions = {
      FluidButton(stringResource(R.string.qpage_done), onDismiss, fillWidth = true, grip = FluidPressGrip.YieldsToScroll)
    }) {
      FluidListGroup {
        FluidListRow(title = linked.address.substringAfter("://"), subtitle = computerStatus(linked, state), onClick = { changing = true },
          modifier = Modifier.testTag("qcomputer:address").semantics { if (state !is ComputerState.Working) liveRegion = LiveRegionMode.Polite })
        FluidListDivider()
        FluidToggleRow(stringResource(R.string.qlottocr_automatic), automatic, onAutomatic,
          subtitle = stringResource(R.string.qlottocr_automatic_detail), modifier = Modifier.testTag("qcomputer:automatic"))
        if (linked.tellsVoices) {
          FluidListDivider()
          FluidToggleRow(stringResource(R.string.qlottocr_voices), linked.voices, link::chooseVoices,
            subtitle = stringResource(R.string.qlottocr_voices_detail), modifier = Modifier.testTag("qcomputer:voices"))
        }
      }
      if (state is ComputerState.Away || state is ComputerState.Refused || state is ComputerState.NoRoom) {
        FluidButton(stringResource(R.string.qlottocr_again), onChanged, style = FluidButtonStyle.Tinted, fillWidth = true,
          grip = FluidPressGrip.YieldsToScroll, modifier = Modifier.testTag("qcomputer:again"))
      }
      FluidButton(stringResource(R.string.qlottocr_unlink), { link.unlink(); onChanged() }, style = FluidButtonStyle.Plain, fillWidth = true,
        grip = FluidPressGrip.YieldsToScroll, modifier = Modifier.testTag("qcomputer:unlink"))
    }
  }
}

@Composable
private fun ComputerAddress(title: String, linked: ComputerLink.Linked?, link: ComputerLink, onDone: () -> Unit, onCancel: () -> Unit) {
  var address by remember { mutableStateOf(linked?.address?.removePrefix("http://").orEmpty()) }
  var outside by remember { mutableStateOf(linked?.outside?.removePrefix("http://").orEmpty()) }
  // Not in what Android keeps of the screen, which is on the disk.
  var code by remember { mutableStateOf("") }
  var answer by remember { mutableStateOf<ComputerLink.Answer?>(null) }
  var asking by remember { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  fun typed(text: String) {
    answer = null
    val whole = ComputerLink.pasted(text)
    if (whole == null) address = text else {
      address = whole.url
      // All of it is of this computer: nothing is left of another one.
      outside = whole.remoteUrl.orEmpty()
      code = whole.token.orEmpty()
    }
  }
  fun ask() {
    if (asking || address.isBlank()) return
    asking = true
    answer = null
    scope.launch {
      try {
        val said = link.link(address, outside, code)
        answer = said
        if (said == ComputerLink.Answer.LINKED) onDone()
      } finally { asking = false }
    }
  }
  FluidSheetScaffold(title = title, message = stringResource(R.string.qlottocr_what), actions = {
    FluidButton(stringResource(R.string.qlottocr_link), ::ask, enabled = !asking && address.isNotBlank(), loading = asking,
      fillWidth = true, grip = FluidPressGrip.YieldsToScroll, modifier = Modifier.testTag("qcomputer:link"))
    FluidButton(stringResource(R.string.qn_cancel), onCancel, style = FluidButtonStyle.Plain, fillWidth = true, grip = FluidPressGrip.YieldsToScroll)
  }) {
    val plain = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, imeAction = ImeAction.Next)
    FluidTextField(address, ::typed, label = stringResource(R.string.qlottocr_address), singleLine = true, keyboardOptions = plain,
      modifier = Modifier.fillMaxWidth().testTag("qcomputer:home"))
    CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
      FluidTextField(code, { code = it; answer = null }, label = stringResource(if (linked == null) R.string.qlottocr_code else R.string.qlottocr_code_same),
        singleLine = true, secret = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth().testTag("qcomputer:code"))
    }
    FluidTextField(outside, { outside = it; answer = null }, label = stringResource(R.string.qlottocr_outside), singleLine = true, keyboardOptions = plain.copy(imeAction = ImeAction.Done),
      keyboardActions = KeyboardActions(onDone = { ask() }),
      modifier = Modifier.fillMaxWidth().testTag("qcomputer:outside"))
    val wrong = when (answer) {
      ComputerLink.Answer.SILENT -> R.string.qlottocr_silent
      ComputerLink.Answer.REFUSED -> R.string.qlottocr_wrong_code
      ComputerLink.Answer.WRONG_ADDRESS -> R.string.qlottocr_wrong_address
      ComputerLink.Answer.NOT_KEPT -> R.string.qlottocr_not_kept
      else -> null
    }
    if (wrong != null) FluidInlineMessage(message = stringResource(wrong), tone = FluidTone.Danger,
      modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive })
  }
}
