package dev.pampa.pampanotes.ui.settings

import android.content.Context
import android.content.Intent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.rememberCoroutineScope
import dev.antigravity.fluidengine.security.rememberFluidSystemAuthenticator
import dev.antigravity.fluidengine.vault.VaultAuthResult
import dev.pampa.pampanotes.security.rememberAppLockSafeLauncher
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.ui.fluid.FluidToggleRow
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidFullScreenConfirmation
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidProgressBar
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.action.FluidActionState
import dev.antigravity.fluidengine.ui.fluid.action.FluidDropletActionButton
import dev.antigravity.fluidengine.ui.fluid.fluidSweepOrigin
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Save
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.backup.BackupManifest
import dev.pampa.pampanotes.ui.common.Formats
import dev.pampa.pampanotes.ui.nav.SettingsSection

/**
 * Backup e ripristino.
 *
 * Due mestieri opposti nella stessa pagina, e per questo separati da un titolo: uno scrive un file
 * e non tocca niente, l'altro sostituisce tutto l'archivio. Quello che sostituisce chiede conferma
 * **dopo** aver letto cosa c'e' dentro il file scelto, perche' "3 note del 12 marzo" e' l'unica
 * cosa che permette di accorgersi di aver preso il backup sbagliato mentre si puo' ancora dire no.
 */
@Composable
fun BackupSectionRoute(
  onBack: () -> Unit,
  viewModel: BackupViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val recordingsLocked by viewModel.recordingsLocked.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val authenticator = rememberFluidSystemAuthenticator()
  val authScope = rememberCoroutineScope()
  var backupAuthError by remember { mutableStateOf<String?>(null) }
  val backupUnlockTitle = stringResource(R.string.backup_unlock_recordings_title)
  val backupUnlockSubtitle = stringResource(R.string.backup_unlock_recordings_subtitle)
  val authFailedLabel = stringResource(R.string.security_auth_failed)
  val authUnavailableLabel = stringResource(R.string.security_recordings_unavailable)

  // Il permesso sulla cartella va reso permanente subito: senza, alla prossima apertura dell'app
  // l'URI salvato non vale piu' e il backup fallisce senza spiegazioni.
  val pickFolder = rememberAppLockSafeLauncher(ActivityResultContracts.OpenDocumentTree()) { uri ->
    if (uri != null) {
      runCatching {
        context.contentResolver.takePersistableUriPermission(
          uri,
          Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
      }
      viewModel.setFolder(uri)
    }
  }

  // Tipi larghi apposta: Drive e OneDrive dichiarano uno zip in modi diversi, e un selettore che
  // non mostra il file che l'utente vede nella cartella e' peggio di uno permissivo.
  val pickFile = rememberAppLockSafeLauncher(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null) viewModel.inspect(uri)
  }

  var showBackupConfirmation by remember { mutableStateOf(false) }
  var confirmedBackupDetail by remember { mutableStateOf<String?>(null) }
  var celebratedBackupAt by rememberSaveable { mutableStateOf<Long?>(null) }
  val written = state.written
  val writtenDetail = written?.let { stringResource(R.string.backup_done_detail, it.displayName, Formats.bytes(it.sizeBytes)) }
  LaunchedEffect(written?.manifest?.createdAt) {
    val at = written?.manifest?.createdAt
    if (at != null && at != celebratedBackupAt) {
      celebratedBackupAt = at
      confirmedBackupDetail = writtenDetail
      showBackupConfirmation = true
    } else if (at == null) {
      showBackupConfirmation = false
    }
  }

  val backupActionState = remember(state.stage, state.written, state.error, state.errorFromWrite) {
    when {
      state.stage == BackupStage.WRITING -> FluidActionState.Working(progress = { state.progress })
      state.written != null -> FluidActionState.Succeeded
      state.error != null && state.errorFromWrite -> FluidActionState.Failed
      else -> FluidActionState.Idle
    }
  }

  Box(modifier = Modifier.fillMaxSize()) {
    FluidScreen(
      title = SettingsSection.BACKUP.label(),
      onBack = onBack,
      ambient = FluidAmbient(tone = FluidHeroTone.PrimaryToSecondary),
    ) {
    item { FluidSectionFootnote(text = stringResource(R.string.backup_explain)) }

    item {
      FluidListGroup {
        FluidListRow(
          title = stringResource(R.string.backup_folder),
          subtitle = state.folderName.ifBlank { stringResource(R.string.backup_folder_missing) },
          meta = if (state.folderUri.isNotBlank()) stringResource(R.string.backup_folder_change) else null,
          onClick = { pickFolder.launch(null) },
        )
        FluidListDivider()
        FluidToggleRow(
          title = stringResource(R.string.backup_include_audio),
          subtitle = stringResource(R.string.backup_include_audio_detail),
          checked = state.includeAudio,
          onCheckedChange = viewModel::setIncludeAudio,
        )
        FluidListDivider()
        FluidToggleRow(
          title = stringResource(R.string.backup_include_sources),
          subtitle = stringResource(R.string.backup_include_sources_detail),
          checked = state.includeSources,
          onCheckedChange = viewModel::setIncludeSources,
        )
      }
    }

    state.preview?.let { preview ->
      item {
        FluidListGroup {
          FluidListRow(
            title = stringResource(R.string.backup_contents),
            subtitle = contentsOf(preview),
            meta = Formats.bytes(preview.totalBytes),
          )
          FluidListDivider()
          FluidListRow(
            title = stringResource(R.string.backup_last),
            subtitle = if (state.lastBackupAt > 0) {
              Formats.relativeDate(state.lastBackupAt)
            } else {
              stringResource(R.string.backup_never)
            },
          )
        }
      }
    }

    item {
      Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        FluidDropletActionButton(
          label = stringResource(R.string.backup_now),
          successLabel = stringResource(R.string.backup_done),
          errorLabel = stringResource(R.string.backup_failed),
          state = backupActionState,
          onClick = {
            backupAuthError = null
            if (!recordingsLocked) {
              viewModel.writeBackup()
            } else {
              val auth = authenticator
              if (auth == null) {
                backupAuthError = authUnavailableLabel
              } else {
                authScope.launch {
                  viewModel.recordingsLock.allowLeaving()
                  when (val res = auth.authenticateUser(backupUnlockTitle, backupUnlockSubtitle, null)) {
                    VaultAuthResult.Success -> {
                      viewModel.recordingsLock.cancelLeaving()
                      viewModel.recordingsLock.unlock()
                      viewModel.writeBackup()
                    }
                    VaultAuthResult.Cancelled, VaultAuthResult.Fallback -> {
                      viewModel.recordingsLock.cancelLeaving()
                    }
                    is VaultAuthResult.Failed -> {
                      viewModel.recordingsLock.cancelLeaving()
                      backupAuthError = res.message.ifBlank { authFailedLabel }
                    }
                    is VaultAuthResult.Unavailable -> {
                      viewModel.recordingsLock.cancelLeaving()
                      backupAuthError = authUnavailableLabel
                    }
                  }
                }
              }
            }
          },
          enabled = state.canWrite,
          icon = FluidIcons.Save,
          resetAfterMillis = 2_400L,
          modifier = Modifier.fluidSweepOrigin(),
        )
      }
    }

    backupAuthError?.let { message ->
      item {
        FluidInlineMessage(
          message = message,
          tone = FluidTone.Danger,
          onDismiss = { backupAuthError = null },
        )
      }
    }

    if (state.busy) {
      item { FluidProgressBar(progress = { state.progress }, modifier = Modifier.fillMaxWidth()) }
    }

    state.written?.let { result ->
      item {
        FluidInlineMessage(
          title = stringResource(R.string.backup_done),
          message = stringResource(R.string.backup_done_detail, result.displayName, Formats.bytes(result.sizeBytes)),
          tone = FluidTone.Success,
          onDismiss = viewModel::dismissMessage,
        )
      }
    }

    state.error?.let { message ->
      item {
        FluidInlineMessage(
          title = stringResource(R.string.backup_failed),
          message = message,
          tone = FluidTone.Danger,
          onDismiss = viewModel::dismissMessage,
        )
      }
    }

    item {
      FluidSectionHeader(
        title = stringResource(R.string.backup_restore_title),
        detail = stringResource(R.string.backup_restore_detail),
      )
    }
    item {
      FluidButton(
        text = stringResource(R.string.backup_restore_action),
        onClick = { pickFile.launch(arrayOf("application/zip", "application/octet-stream")) },
        enabled = !state.busy,
        style = FluidButtonStyle.Tinted,
        fillWidth = true,
        modifier = Modifier.fillMaxWidth(),
      )
    }
    item { FluidSectionFootnote(text = stringResource(R.string.backup_secrets_note)) }
    }

    FluidFullScreenConfirmation(
      visible = showBackupConfirmation,
      title = stringResource(R.string.backup_done),
      subtitle = confirmedBackupDetail,
      onDismiss = { showBackupConfirmation = false },
    )
  }

  val confirmingPending = state.pending.takeIf { state.stage == BackupStage.CONFIRMING }
  var lastPending by remember { mutableStateOf(confirmingPending) }
  if (confirmingPending != null) lastPending = confirmingPending
  val pendingTitle = stringResource(R.string.backup_restore_confirm_title)
  val pendingMessage = lastPending?.let { shown ->
    stringResource(
      R.string.backup_restore_confirm_message,
      contentsOf(shown),
      Formats.relativeDate(shown.createdAt),
    )
  }.orEmpty()
  val restoreActionLabel = stringResource(R.string.backup_restore_confirm_action)
  val cancelLabel = stringResource(R.string.action_cancel)
  val restoredTitle = stringResource(R.string.backup_restored_title)
  val restoredMessage = stringResource(R.string.backup_restored_message)
  val restartLabel = stringResource(R.string.backup_restart)

  FluidAlert(
    item = confirmingPending,
    onDismissRequest = viewModel::cancelRestore,
    title = { pendingTitle },
    message = { pendingMessage },
    actions = {
      listOf(
        FluidAlertAction(
          label = restoreActionLabel,
          emphasis = FluidAlertAction.Emphasis.Destructive,
          onClick = viewModel::confirmRestore,
        ),
        FluidAlertAction(label = cancelLabel, onClick = viewModel::cancelRestore),
      )
    },
  )

  FluidAlert(
    item = state.restored,
    // Nessun modo di chiuderlo senza riavviare: da qui in poi il processo non ha piu' un
    // database aperto, e ogni schermata dietro mostrerebbe i dati di prima.
    onDismissRequest = { restart(context) },
    title = { restoredTitle },
    message = { restoredMessage },
    actions = {
      listOf(
        FluidAlertAction(
          label = restartLabel,
          emphasis = FluidAlertAction.Emphasis.Preferred,
          onClick = { restart(context) },
        ),
      )
    },
  )
}

/** "2 cartelle · 7 note · 3 registrazioni": cosa c'e' dentro, nell'ordine in cui lo si cerca. */
@Composable
private fun contentsOf(manifest: BackupManifest): String {
  val counts = manifest.counts
  val notes = pluralStringResource(R.plurals.export_notes, counts.notes, counts.notes)
  val parts = pluralStringResource(R.plurals.export_recordings, counts.parts, counts.parts)
  val audio = if (manifest.includesAudio) "" else " " + stringResource(R.string.backup_without_audio)
  return "$notes · $parts$audio"
}

/**
 * Riavvia l'app.
 *
 * Non e' una scorciatoia: dopo un ripristino il database e' un altro file, e ogni ViewModel vivo
 * tiene ancora in mano le righe di prima. Ripartire da zero e' l'unico stato di cui ci si possa
 * fidare, e farlo subito evita che qualcuno scriva sopra quello appena ripristinato.
 */
private fun restart(context: Context) {
  val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
  if (intent != null) {
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    context.startActivity(intent)
  }
  Runtime.getRuntime().exit(0)
}
