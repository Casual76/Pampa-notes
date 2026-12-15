package dev.pampa.pampanotes.quaderno

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R

internal enum class LocalBackupAction { CREATE, VERIFY, RESTORE }

/**
 * Q9c (`SYNC.md`, T20) · Foglio Impostazioni per backup locale cifrato via SAF (crea / verifica / ripristina).
 * La cartella SAF viene scelta PRIMA di aprire questo foglio così `ON_STOP` non può mai azzerare la frase segreta
 * prima dell'esecuzione. La frase vive solo in memoria mentre il foglio è visibile, con tastiera password
 * senza auto-correzione, e viene azzerata in `LaunchedEffect(visible)` e su chiusura/scrim.
 */
@Composable
internal fun LocalBackupSheet(
  visible: Boolean,
  lastVerifiedLabel: String?,
  busy: Boolean,
  onRunAction: (LocalBackupAction, CharArray) -> Unit,
  onDismiss: () -> Unit,
) {
  val title = stringResource(R.string.qlottob_backup_title)
  var passphrase by remember { mutableStateOf("") }
  var showError by remember { mutableStateOf(false) }

  LaunchedEffect(visible) {
    if (!visible) {
      passphrase = ""
      showError = false
    }
  }

  fun dismissClean() {
    passphrase = ""
    showError = false
    onDismiss()
  }

  FluidGlassSheet(
    visible = visible,
    onDismissRequest = ::dismissClean,
    paneTitle = title,
  ) {
    fun submit(action: LocalBackupAction) {
      if (passphrase.length < 6) {
        showError = true
        return
      }
      showError = false
      val chars = passphrase.toCharArray()
      passphrase = ""
      onRunAction(action, chars)
    }

    FluidSheetScaffold(
      title = title,
      message = stringResource(R.string.qlottob_backup_subtitle),
      actions = {
        FluidButton(
          text = stringResource(R.string.qn_cancel),
          onClick = ::dismissClean,
          style = FluidButtonStyle.Plain,
          fillWidth = true,
        )
      },
    ) {
      if (!lastVerifiedLabel.isNullOrBlank()) {
        FluidInlineMessage(
          message = stringResource(R.string.qlottob_backup_last_ok, lastVerifiedLabel),
          tone = FluidTone.Success,
        )
      }
      Text(
        text = stringResource(R.string.qlottob_backup_passphrase_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      FluidTextField(
        value = passphrase,
        onValueChange = {
          passphrase = it
          if (showError && it.length >= 6) showError = false
        },
        label = stringResource(R.string.qlottob_backup_passphrase),
        keyboardOptions = KeyboardOptions(
          keyboardType = KeyboardType.Password,
          autoCorrectEnabled = false,
        ),
        singleLine = true,
        secret = true,
        modifier = Modifier.fillMaxWidth().testTag("qbackup:passphrase"),
      )
      if (showError) {
        FluidInlineMessage(
          message = stringResource(R.string.qlottob_backup_passphrase_short),
          tone = FluidTone.Danger,
          modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        )
      }
      FluidButton(
        text = stringResource(R.string.qlottob_backup_create),
        onClick = { submit(LocalBackupAction.CREATE) },
        enabled = !busy,
        fillWidth = true,
        grip = FluidPressGrip.YieldsToScroll,
        modifier = Modifier.testTag("qbackup:create"),
      )
      FluidButton(
        text = stringResource(R.string.qlottob_backup_verify),
        onClick = { submit(LocalBackupAction.VERIFY) },
        enabled = !busy,
        style = FluidButtonStyle.Tinted,
        fillWidth = true,
        grip = FluidPressGrip.YieldsToScroll,
        modifier = Modifier.testTag("qbackup:verify"),
      )
      FluidButton(
        text = stringResource(R.string.qlottob_backup_restore),
        onClick = { submit(LocalBackupAction.RESTORE) },
        enabled = !busy,
        style = FluidButtonStyle.Destructive,
        fillWidth = true,
        grip = FluidPressGrip.YieldsToScroll,
        modifier = Modifier.testTag("qbackup:restore"),
      )
    }
  }
}
