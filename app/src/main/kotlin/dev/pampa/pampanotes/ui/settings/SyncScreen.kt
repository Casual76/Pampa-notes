package dev.pampa.pampanotes.ui.settings

import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.PampaAccount
import dev.pampa.pampanotes.security.LockSafePampaAccountRow
import dev.antigravity.fluidengine.ui.fluid.FluidToggleRow
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidDisclosureGroup
import dev.antigravity.fluidengine.ui.fluid.rememberFluidDisclosureState
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidTextField
import dev.antigravity.fluidengine.ui.fluid.action.FluidActionState
import dev.antigravity.fluidengine.ui.fluid.action.FluidDropletActionButton
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Sync
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.ui.cloudrelay.cloudRelaySection
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.ui.common.jobErrorText
import dev.pampa.pampanotes.ui.nav.SettingsSection
import dev.pampa.pampanotes.core.sync.SyncSizeFailures

/**
 * Text synchronization and the separate, explicitly enabled temporary file relay.
 *
 * Tre campi e un interruttore. L'accesso oggi e' un codice (quello del server, o di sviluppo);
 * quando ci sara' il client ID di Google, al suo posto ci sara' un bottone. Quello che si vede
 * sotto e' l'unica cosa che conta davvero: quante modifiche aspettano, e com'e' andato l'ultimo giro.
 */
@Composable
fun SyncSectionRoute(
  onBack: () -> Unit,
  viewModel: SyncViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val relay: dev.pampa.pampanotes.ui.cloudrelay.CloudRelayViewModel = hiltViewModel()
  val relayState by relay.state.collectAsStateWithLifecycle()
  androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { relay.reloadJobs() }
  val context = LocalContext.current
  val pampaAccountState by remember(context) { PampaAccount.state(context) }.collectAsStateWithLifecycle()
  val pampaSignedIn = pampaAccountState is AccountState.SignedIn
  var serverUrl by remember(state.serverUrl) { mutableStateOf(state.serverUrl) }
  var token by remember { mutableStateOf("") }
  var deviceName by remember(state.deviceName) { mutableStateOf(state.deviceName) }
  var confirmServerChange by remember { mutableStateOf(false) }
  val save: () -> Unit = {
    val submittedToken = token
    viewModel.saveSettings(
      serverUrl = serverUrl,
      token = submittedToken.ifBlank { null },
      deviceName = deviceName,
      onSaved = { if (token == submittedToken) token = "" },
    )
  }

  FluidScreen(
    title = SettingsSection.SYNC.label(),
    onBack = onBack,
    ambient = FluidAmbient(tone = FluidHeroTone.PrimaryToSecondary),
  ) {
    item { FluidSectionFootnote(text = stringResource(R.string.relay_sync_intro)) }

    item {
      FluidListGroup {
        LockSafePampaAccountRow()
        if (state.account.isNotBlank()) {
          FluidListDivider()
          FluidListRow(
            title = stringResource(R.string.sync_pampa_account, state.account),
            subtitle = stringResource(R.string.sync_pampa_hint),
          )
        }
      }
    }
    if (state.isLegacyGoogleSession) {
      item {
        FluidInlineMessage(
          title = stringResource(R.string.sync_pampa_migrate_title),
          message = stringResource(R.string.sync_pampa_migrate_detail),
          tone = FluidTone.Neutral,
        )
      }
      if (pampaSignedIn) {
        item {
          FluidButton(
            text = stringResource(R.string.sync_pampa_migrate_action),
            onClick = { viewModel.signInWithPampa(context) },
            enabled = !state.authBusy,
            loading = state.authBusy,
            style = FluidButtonStyle.Filled,
            fillWidth = true,
            modifier = Modifier.fillMaxWidth(),
          )
        }
      }
      item {
        FluidButton(
          text = stringResource(R.string.sync_pampa_signout),
          onClick = viewModel::signOut,
          enabled = !state.authBusy,
          style = FluidButtonStyle.Plain,
          fillWidth = true,
          modifier = Modifier.fillMaxWidth(),
        )
      }
    } else if (state.usesCustomServer) {
      item {
        FluidSectionFootnote(text = stringResource(R.string.sync_pampa_custom_server_note))
      }
    } else if (state.pampaConnected) {
      item {
        FluidButton(
          text = stringResource(R.string.sync_pampa_signout),
          onClick = viewModel::signOut,
          enabled = !state.authBusy,
          style = FluidButtonStyle.Plain,
          fillWidth = true,
          modifier = Modifier.fillMaxWidth(),
        )
      }
    } else if (pampaSignedIn) {
      item {
        FluidButton(
          text = stringResource(R.string.sync_pampa_signin),
          onClick = { viewModel.signInWithPampa(context) },
          // Senza indirizzo scritto si entra in quello compilato: `AccountSignIn` lo mette lui.
          enabled = state.defaultServerUrl.isNotBlank() && !state.authBusy,
          loading = state.authBusy,
          style = FluidButtonStyle.Filled,
          fillWidth = true,
          modifier = Modifier.fillMaxWidth(),
        )
      }
    }
    if (state.authFailure != null || !state.authError.isNullOrBlank()) {
      item {
        val authErrorText = pampaAuthErrorText(state.authFailure, state.authError)
        if (authErrorText != null) {
          FluidInlineMessage(title = stringResource(R.string.sync_pampa_failed), message = authErrorText, tone = FluidTone.Danger)
        }
      }
    }

    // Il nome del dispositivo serve a tutti («In trascrizione su Tab S9»): fuori dal server personalizzato.
    item {
      FluidTextField(
        value = deviceName,
        onValueChange = { deviceName = it },
        label = stringResource(R.string.sync_device_name),
        supportingText = stringResource(R.string.sync_device_name_hint),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { viewModel.setDeviceName(deviceName) }),
        modifier = Modifier.fillMaxWidth(),
      )
    }
    if (deviceName.trim() != state.deviceName && deviceName.isNotBlank()) {
      item {
        FluidButton(
          text = stringResource(R.string.action_save),
          onClick = { viewModel.setDeviceName(deviceName) },
          style = FluidButtonStyle.Tinted,
          fillWidth = true,
          modifier = Modifier.fillMaxWidth(),
        )
      }
    }

    // B4 · Indirizzo, codice e «Salva» servono solo a chi ha un proprio server: chiusi di serie, aperti
    // da soli quando l'indirizzo salvato non e' quello ufficiale.
    item {
      val disclosure = rememberFluidDisclosureState(initiallyExpanded = state.usesCustomServer)
      LaunchedEffect(state.usesCustomServer) { if (state.usesCustomServer) disclosure.expand() }
      FluidDisclosureGroup(
        title = stringResource(R.string.sync_custom_server),
        state = disclosure,
        summary = if (state.usesCustomServer) state.serverUrl.removePrefix("https://") else null,
      ) {
        Column(
          modifier = Modifier.fillMaxWidth().padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          FluidTextField(
            value = serverUrl,
            onValueChange = { serverUrl = it },
            label = stringResource(R.string.sync_server_url),
            placeholder = state.defaultServerUrl.removePrefix("https://").ifBlank { "pampa-notes.qualcuno.workers.dev" },
            supportingText = stringResource(R.string.sync_server_hint),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
          )
          if (state.account.isBlank()) {
            // Chi usa un proprio server senza Account Pampa puo' sempre inserire il suo codice.
            FluidTextField(
              value = token,
              onValueChange = { token = it },
              label = stringResource(R.string.sync_token),
              placeholder = if (state.hasToken) stringResource(R.string.sync_token_present) else stringResource(R.string.sync_token_hint),
              secret = true,
              modifier = Modifier.fillMaxWidth(),
            )
          }
          FluidButton(
            text = stringResource(R.string.action_save),
            onClick = {
              // Cambiare server con una sessione aperta la chiude: prima lo si chiede.
              if (SyncUiState.changesServer(state.serverUrl, serverUrl) && (state.pampaConnected || state.hasToken)) {
                confirmServerChange = true
              } else {
                save()
              }
            },
            enabled = serverUrl.isNotBlank() && (token.isNotBlank() || state.hasToken || pampaSignedIn),
            style = FluidButtonStyle.Tinted,
            fillWidth = true,
            modifier = Modifier.fillMaxWidth(),
          )
        }
      }
    }
    state.saveError?.let { code ->
      item {
        FluidInlineMessage(
          title = stringResource(R.string.settings_section_sync),
          message = jobErrorText(code, null),
          tone = FluidTone.Danger,
        )
      }
    }

    item {
      FluidListGroup {
        FluidToggleRow(
          title = stringResource(R.string.sync_enable),
          subtitle = stringResource(R.string.sync_enable_detail),
          checked = state.enabled,
          onCheckedChange = viewModel::setEnabled,
          enabled = state.configured,
        )
      }
    }
    if (!state.configured) {
      item { FluidSectionFootnote(text = stringResource(if (pampaSignedIn) R.string.sync_not_signed_in else R.string.sync_not_configured)) }
    }

    item { FluidSectionHeader(title = stringResource(R.string.sync_status_header)) }
    item {
      FluidListGroup {
        FluidListRow(
          title = stringResource(R.string.sync_pending_title),
          subtitle = pluralStringResource(R.plurals.sync_pending, state.pending, state.pending),
          tone = if (state.pending > 0) FluidTone.Warning else FluidTone.Neutral,
        )
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.sync_last_title),
          subtitle = if (state.lastSyncAt > 0) {
            java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(state.lastSyncAt))
          } else {
            stringResource(R.string.sync_never)
          },
          tone = if (state.lastSyncError.isNotBlank()) FluidTone.Danger else FluidTone.Neutral,
        )
      }
    }

    item {
      // L'animazione del bottone segue solo la run manuale tracciata (`buttonState`): un sync di
      // background estraneo disabilita il tasto mentre gira ma non rigioca un vecchio successo.
      val syncActionState = remember(state.buttonState) {
        when (state.buttonState) {
          SyncButtonState.WORKING -> FluidActionState.Working()
          SyncButtonState.SUCCEEDED -> FluidActionState.Succeeded
          SyncButtonState.FAILED -> FluidActionState.Failed
          SyncButtonState.IDLE -> FluidActionState.Idle
        }
      }
      Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        FluidDropletActionButton(
          label = stringResource(R.string.sync_now),
          pendingLabel = stringResource(R.string.sync_running),
          errorLabel = stringResource(R.string.sync_error_title),
          state = syncActionState,
          onClick = viewModel::syncNow,
          enabled = state.enabled && state.configured && !state.running && state.buttonState != SyncButtonState.WORKING,
          icon = FluidIcons.Sync,
          resetAfterMillis = 2_000L,
        )
      }
    }

    if (state.lastSyncError.isNotBlank()) {
      item {
        FluidInlineMessage(
          title = stringResource(R.string.sync_error_title),
          message = SyncSizeFailures.count(state.lastSyncError).takeIf { it > 0 }?.let {
            stringResource(R.string.sync_cloud_evidence_too_large, it)
          } ?: state.lastSyncError,
          tone = FluidTone.Danger,
        )
      }
    }
    // Un altro account: il giro si e' fermato per non mescolare le note di due persone. Si esce in
    // due modi — rientrare con l'account di prima, o dire esplicitamente che queste note sono tue.
    if (state.foreignAccount) {
      item {
        FluidInlineMessage(
          title = stringResource(R.string.sync_foreign_title),
          message = stringResource(R.string.sync_foreign_detail),
          tone = FluidTone.Warning,
        )
      }
      item {
        FluidButton(
          text = stringResource(R.string.sync_foreign_adopt),
          onClick = viewModel::adoptAccount,
          style = FluidButtonStyle.Tinted,
          fillWidth = true,
          modifier = Modifier.fillMaxWidth(),
        )
      }
    }
    state.last?.takeIf { it.error == null }?.let { last ->
      item {
        FluidInlineMessage(
          title = stringResource(R.string.sync_status_header),
          message = stringResource(R.string.sync_report, last.pushed, last.pulled, last.deleted) +
            (if (last.forked > 0) " " + pluralStringResource(R.plurals.sync_forked, last.forked, last.forked) else ""),
          tone = if (last.forked > 0) FluidTone.Warning else FluidTone.Success,
        )
      }
    }

    item { FluidSectionFootnote(text = stringResource(R.string.sync_footnote)) }
    cloudRelaySection(relayState, relay)
  }

  if (confirmServerChange) {
    FluidAlert(
      onDismissRequest = { confirmServerChange = false },
      title = stringResource(R.string.sync_change_server_title),
      message = stringResource(R.string.sync_change_server_message),
      actions = listOf(
        FluidAlertAction(
          label = stringResource(R.string.sync_change_server_confirm),
          emphasis = FluidAlertAction.Emphasis.Destructive,
          onClick = {
            confirmServerChange = false
            save()
          },
        ),
        FluidAlertAction(label = stringResource(R.string.action_cancel), onClick = { confirmServerChange = false }),
      ),
    )
  }
}

@Composable
internal fun pampaAuthErrorText(failure: PampaSignInFailure?, detail: String?): String? = when (failure) {
  PampaSignInFailure.SIGNED_OUT -> stringResource(R.string.account_pampa_signed_out)
  PampaSignInFailure.NOT_ALLOWED -> stringResource(R.string.account_pampa_not_allowed)
  PampaSignInFailure.DISCONNECTED -> stringResource(R.string.account_pampa_disconnected)
  PampaSignInFailure.OFFLINE -> stringResource(R.string.account_pampa_offline)
  PampaSignInFailure.UNAVAILABLE -> detail?.takeIf { it.isNotBlank() } ?: stringResource(R.string.account_pampa_unavailable)
  PampaSignInFailure.CUSTOM_SERVER -> stringResource(R.string.account_pampa_custom_server)
  PampaSignInFailure.MIGRATION_CONFLICT -> detail?.takeIf { it.isNotBlank() } ?: stringResource(R.string.account_pampa_migration_conflict)
  null -> detail?.takeIf { it.isNotBlank() }
}
