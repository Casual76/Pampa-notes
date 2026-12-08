package dev.pampa.pampanotes.ui.onboarding

import android.content.Intent
import androidx.activity.result.contract.ActivityResultContracts
import dev.antigravity.fluidengine.security.LocalFluidAppLock
import dev.pampa.pampanotes.security.LocalRecordingsLock
import dev.pampa.pampanotes.security.LockSafePampaAccountRow
import dev.pampa.pampanotes.security.rememberAppLockSafeLauncher
import dev.pampa.pampanotes.security.rememberShareSheetLockGuard
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material3.Icon
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.ui.fluid.FluidToggleRow
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidBackHandler
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSelect
import dev.antigravity.fluidengine.ui.fluid.FluidSelectOption
import dev.antigravity.fluidengine.ui.fluid.FluidSwitch
import dev.antigravity.fluidengine.ui.fluid.FluidTextField
import dev.antigravity.fluidengine.ui.fluid.icons.AutoAwesome
import dev.antigravity.fluidengine.ui.fluid.icons.CheckCircle
import dev.antigravity.fluidengine.ui.fluid.icons.CloudUpload
import dev.antigravity.fluidengine.ui.fluid.icons.Computer
import dev.antigravity.fluidengine.ui.fluid.icons.Download
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.GraphicEq
import dev.antigravity.fluidengine.ui.fluid.icons.SystemUpdateAlt
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.ui.common.RowIcon
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.settings.TranscriptionProviderId
import dev.pampa.pampanotes.ui.settings.CheckState
import dev.pampa.pampanotes.ui.settings.openRouterSettings
import dev.pampa.pampanotes.ui.settings.mistralSettings
import dev.pampa.pampanotes.ui.settings.ServicesUiState
import dev.pampa.pampanotes.ui.settings.SettingsViewModel
import dev.pampa.pampanotes.ui.settings.installCompanionContent
import dev.pampa.pampanotes.ui.settings.openCompanionLink
import dev.antigravity.fluidengine.ui.fluid.share.FluidShareItem
import dev.antigravity.fluidengine.ui.fluid.share.FluidShareSheet
import dev.pampa.pampanotes.ui.settings.companionShareItem
import dev.pampa.pampanotes.ui.settings.pampaAuthErrorText
import dev.pampa.pampanotes.ui.common.jobErrorText

/**
 * Il primo avvio.
 *
 * Quattro passi, e nessuno e' obbligatorio tranne leggerli: si puo' arrivare in fondo senza
 * configurare niente, perche' un avvio che non lascia entrare finche' non gli si da' una chiave
 * API e' un avvio che si chiude. Quello che chiede lo chiede pero' **adesso**, che e' l'unico
 * momento in cui qualcuno e' disposto a scrivere l'indirizzo di un server.
 *
 * Non insegna l'interfaccia: dice cosa fa l'app, da dove arrivano gli appunti, chi li trascrive e
 * dove finisce il backup. Un tutorial dei gesti si dimentica prima di essere finito.
 *
 * Con l'accesso Google compilato c'e' un passo in piu', subito dopo il benvenuto: chi ha gia'
 * usato l'app entra con l'account, e i passi dopo trovano gia' scritto quello che l'account sa —
 * il computer di casa per primo.
 */
@Composable
fun OnboardingRoute(
  onDone: () -> Unit,
  viewModel: SettingsViewModel = hiltViewModel(),
  onboarding: OnboardingViewModel = hiltViewModel(),
) {
  // Il passo dell'account c'e' solo se questa build sa entrare con Google: senza client ID non
  // c'e' niente da proporre, e un passo che dice «non disponibile» e' un passo in piu' e basta.
  val steps = remember { OnboardingStep.entries.filter { it != OnboardingStep.ACCOUNT || onboarding.accountAvailable } }
  // Salvabile: una rotazione a meta' del primo avvio non deve rimandare al benvenuto.
  var index by rememberSaveable { mutableIntStateOf(0) }
  val step = steps[index.coerceIn(0, steps.lastIndex)]
  val settings by viewModel.settings.collectAsStateWithLifecycle()
  val services by viewModel.services.collectAsStateWithLifecycle()
  val account by onboarding.account.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val pampaAccountState by remember(context) { PampaAccount.state(context) }.collectAsStateWithLifecycle()
  androidx.compose.runtime.LaunchedEffect(services.openRouterKeyPresent) {
    if (services.openRouterKeyPresent) viewModel.loadOpenRouterModels()
  }

  var groqKey by remember { mutableStateOf("") }
  var openRouterKey by remember { mutableStateOf("") }
  var mistralKey by remember { mutableStateOf("") }
  // Gli indirizzi sopravvivono a una rotazione: riscriverli a meta' primo avvio e' il modo di farli
  // saltare. Il codice e la chiave di Groq invece no — lo stato salvato finisce su disco, in chiaro,
  // e un segreto non ci va: al massimo si riscrive.
  var endpointUrl by rememberSaveable(settings.endpointUrl) { mutableStateOf(settings.endpointUrl) }
  var endpointRemoteUrl by rememberSaveable(settings.endpointRemoteUrl) { mutableStateOf(settings.endpointRemoteUrl) }
  var endpointToken by remember { mutableStateOf("") }
  // Il computer arrivato dall'account si mostra come una riga; «Cambia» riapre i campi.
  var editingEndpoint by rememberSaveable { mutableStateOf(false) }
  val endpointFromAccount = settings.endpointFromAccount && settings.hasEndpoint && !editingEndpoint

  var savingStep by remember { mutableStateOf(false) }

  // Quello che e' scritto nei campi vale anche senza «Prova»: andare avanti e' gia' un «si', questo».
  // Aspetta il salvataggio atomico dell'endpoint prima di svuotare la bozza o cambiare passo, cosi'
  // un errore del portachiavi resta visibile qui senza perdere il codice scritto.
  val leaveStepAndThen: (() -> Unit) -> Unit = { proceed ->
    val saveOtherKeys = {
      if (step == OnboardingStep.PROVIDER && mistralKey.isNotBlank()) {
        viewModel.saveMistralKey(mistralKey)
        mistralKey = ""
      }
      if (step == OnboardingStep.PROVIDER && openRouterKey.isNotBlank()) {
        viewModel.saveOpenRouterKey(openRouterKey)
        openRouterKey = ""
      }
      // Anche la chiave di Groq: incollata e lasciata li', andava persa, e la prima lezione falliva.
      if (step == OnboardingStep.PROVIDER && groqKey.isNotBlank()) {
        viewModel.saveGroqKey(groqKey)
        groqKey = ""
      }
    }
    if (step == OnboardingStep.PROVIDER && settings.preferredProvider == TranscriptionProviderId.CUSTOM && !endpointFromAccount &&
      (endpointUrl != settings.endpointUrl || endpointRemoteUrl != settings.endpointRemoteUrl || endpointToken.isNotBlank())
    ) {
      val submittedUrl = endpointUrl
      val submittedRemoteUrl = endpointRemoteUrl
      val submittedToken = endpointToken
      savingStep = true
      viewModel.saveEndpoint(submittedUrl, submittedRemoteUrl, submittedToken) { saved ->
        savingStep = false
        val draftUnchanged = endpointUrl == submittedUrl &&
          endpointRemoteUrl == submittedRemoteUrl &&
          endpointToken == submittedToken
        if (saved && draftUnchanged) {
          endpointToken = ""
          saveOtherKeys()
          proceed()
        }
      }
    } else {
      saveOtherKeys()
      proceed()
    }
  }

  val appLock = LocalFluidAppLock.current
  val recordingsLock = LocalRecordingsLock.current
  val pickFolder = rememberAppLockSafeLauncher(ActivityResultContracts.OpenDocumentTree()) { uri ->
    if (uri != null) {
      runCatching {
        context.contentResolver.takePersistableUriPermission(
          uri,
          Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
      }
      viewModel.setBackupFolder(uri)
    }
  }

  // «Installa sul tuo computer», aperta da «Chi trascrive»: la stessa pagina delle impostazioni, qui
  // sopra al passo invece che in una rotta, perche' il primo avvio non ha navigazione.
  var showInstall by rememberSaveable { mutableStateOf(false) }
  var installSearched by remember { mutableStateOf(false) }
  var sharingCompanion by rememberSaveable(stateSaver = FluidShareItem.Saver) { mutableStateOf<FluidShareItem?>(null) }
  val shareLockGuard = rememberShareSheetLockGuard(sharingCompanion != null)
  FluidShareSheet(
    item = sharingCompanion,
    onShared = shareLockGuard::onOutcome,
    onDismissRequest = { sharingCompanion = null },
  )
  if (showInstall) {
    FluidBackHandler { showInstall = false }
    FluidScreen(
      title = stringResource(R.string.install_title),
      onBack = { showInstall = false },
      ambient = FluidAmbient(tone = FluidHeroTone.PrimaryToSecondary),
    ) {
      installCompanionContent(
        settings = settings,
        check = if (installSearched) services.endpointCheck else CheckState.Idle,
        onShare = { sharingCompanion = companionShareItem(context) },
        onOpen = {
          openCompanionLink(
            context = context,
            appLock = appLock,
            recordingsLock = recordingsLock,
            onNoBrowser = { sharingCompanion = companionShareItem(context) },
          )
        },
        onSearch = {
          installSearched = true
          viewModel.testEndpoint(settings.endpointUrl, settings.endpointRemoteUrl)
        },
      )
    }
    return
  }

  val last = steps.lastIndex
  val goBack: () -> Unit = {
    if (!savingStep) leaveStepAndThen { index -= 1 }
  }
  // Il tasto indietro del sistema fa quello che fa la freccia: un passo indietro. Al benvenuto
  // lascia fare al sistema, che chiude l'app.
  FluidBackHandler(enabled = index > 0, onBack = goBack)
  FluidScreen(
    title = stringResource(step.title),
    subtitle = stringResource(R.string.onboarding_step, index + 1, last + 1),
    onBack = if (index > 0) goBack else null,
    ambient = FluidAmbient(tone = FluidHeroTone.PrimaryToSecondary),
  ) {
    when (step) {
      OnboardingStep.WELCOME -> welcomeStep()
      OnboardingStep.ACCOUNT -> accountStep(
        account = settings.syncAccount,
        pampaSignedIn = pampaAccountState is AccountState.SignedIn,
        state = account,
        computer = settings.endpointName.ifBlank { settings.endpointUrl.ifBlank { settings.endpointRemoteUrl } }
          .takeIf { settings.endpointFromAccount && settings.hasEndpoint },
        onSignIn = { onboarding.signIn(context) },
      )
      OnboardingStep.IMPORT -> importStep(settings.autoTranscribeOnImport, viewModel::setAutoTranscribe)
      OnboardingStep.PROVIDER -> {
        providerStep(
          provider = settings.preferredProvider,
          onProvider = viewModel::setPreferredProvider,
          accountComputer = settings.endpointName.ifBlank { settings.endpointUrl.ifBlank { settings.endpointRemoteUrl } }
            .takeIf { endpointFromAccount },
          onChangeComputer = { editingEndpoint = true },
          onInstall = {
            if (!savingStep) leaveStepAndThen { showInstall = true }
          },
          services = services,
          groqKey = groqKey,
          onGroqKeyChange = { groqKey = it },
          onVerifyGroq = {
            viewModel.saveGroqKey(groqKey)
            groqKey = ""
          },
          endpointUrl = endpointUrl,
          onEndpointUrlChange = { endpointUrl = it },
          endpointRemoteUrl = endpointRemoteUrl,
          onEndpointRemoteUrlChange = { endpointRemoteUrl = it },
          endpointToken = endpointToken,
          onEndpointTokenChange = { endpointToken = it },
          onTestEndpoint = {
            viewModel.saveAndTestEndpoint(endpointUrl, endpointRemoteUrl, endpointToken)
          },
        )

        if (settings.preferredProvider == TranscriptionProviderId.MISTRAL) {
          mistralSettings(settings, services, mistralKey, { mistralKey = it }, {
            viewModel.saveMistralKey(mistralKey)
            mistralKey = ""
          }, viewModel)
        }
        if (settings.preferredProvider == TranscriptionProviderId.OPENROUTER) {
          openRouterSettings(settings, services, openRouterKey, { openRouterKey = it }, {
            viewModel.saveOpenRouterKey(openRouterKey)
            openRouterKey = ""
          }, viewModel)
        }
      }
      OnboardingStep.BACKUP -> backupStep(
        folderChosen = settings.backupFolderUri.isNotBlank(),
        onPickFolder = { pickFolder.launch(null) },
      )
    }

    item {
      FluidButton(
        text = stringResource(if (index == last) R.string.onboarding_start else R.string.onboarding_next),
        onClick = {
          leaveStepAndThen { if (index == last) onDone() else index++ }
        },
        // Mentre l'accesso lavora si aspetta: andare avanti a meta' vorrebbe dire arrivare a «Chi
        // trascrive» un attimo prima che il computer dell'account ci arrivi.
        enabled = !account.busy && !savingStep,
        loading = savingStep,
        fillWidth = true,
        modifier = Modifier.fillMaxWidth(),
      )
    }
    if (index < last) {
      item {
        FluidButton(
          text = stringResource(R.string.onboarding_skip),
          onClick = {
            leaveStepAndThen { onDone() }
          },
          enabled = !savingStep,
          style = FluidButtonStyle.Plain,
          fillWidth = true,
          modifier = Modifier.fillMaxWidth(),
        )
      }
    }
  }
}

/** I passi, nell'ordine. L'account viene subito dopo il benvenuto: quello che porta cambia i passi dopo. */
private enum class OnboardingStep(val title: Int) {
  WELCOME(R.string.onboarding_welcome_title),
  ACCOUNT(R.string.onboarding_account_title),
  IMPORT(R.string.onboarding_import_title),
  PROVIDER(R.string.onboarding_provider_title),
  BACKUP(R.string.onboarding_backup_title),
}

/**
 * «Hai gia' usato Pampa Notes?» Chi ha gia' un account entra, e trova le sue cose e il computer
 * di casa; chi e' nuovo va avanti. Non e' una registrazione: non si crea niente che non si possa
 * fare dopo, da Sincronizzazione.
 */
private fun LazyListScope.accountStep(
  account: String,
  pampaSignedIn: Boolean,
  state: AccountStepState,
  /** Nome o indirizzo del computer arrivato dall'account, se e' arrivato. */
  computer: String?,
  onSignIn: () -> Unit,
) {
  item { FluidSectionFootnote(text = stringResource(R.string.onboarding_account_detail)) }
  item {
    FluidListGroup {
      LockSafePampaAccountRow()
    }
  }
  if (account.isNotBlank() && !state.busy) {
    item {
      FluidListGroup {
        FluidListRow(
          title = stringResource(R.string.onboarding_account_welcome, account),
          subtitle = when (val notes = state.notes) {
            null -> stringResource(R.string.onboarding_account_background)
            0 -> stringResource(R.string.onboarding_account_empty)
            else -> pluralStringResource(R.plurals.onboarding_account_notes, notes, notes)
          },
          tone = FluidTone.Success,
          leading = { RowIcon(FluidIcons.Filled.CheckCircle, FluidTone.Success) },
          leadingTile = false,
        )
        if (computer != null) {
          FluidListDivider()
          FluidListRow(
            title = stringResource(R.string.onboarding_computer_from_account, computer),
            subtitle = stringResource(R.string.onboarding_computer_from_account_detail),
            leading = { RowIcon(FluidIcons.Computer, FluidTone.Info) },
            leadingTile = false,
          )
        }
      }
    }
  } else if (pampaSignedIn) {
    item {
      FluidButton(
        text = stringResource(R.string.onboarding_account_signin),
        onClick = onSignIn,
        enabled = !state.busy,
        loading = state.busy,
        fillWidth = true,
        modifier = Modifier.fillMaxWidth(),
      )
    }
  }
  item {
    val authError = pampaAuthErrorText(state.failure, state.error)
    if (authError != null) {
      FluidInlineMessage(title = stringResource(R.string.sync_pampa_failed), message = authError, tone = FluidTone.Danger)
    }
  }
  item { FluidSectionFootnote(text = stringResource(R.string.onboarding_account_later)) }
}

private fun LazyListScope.welcomeStep() {
  item { FluidSectionFootnote(text = stringResource(R.string.onboarding_welcome_detail)) }
  item {
    FluidListGroup {
      FluidListRow(
        title = stringResource(R.string.onboarding_step_import),
        subtitle = stringResource(R.string.onboarding_step_import_detail),
        leading = { RowIcon(FluidIcons.Download, FluidTone.Success) },
        leadingTile = false,
      )
      FluidListDivider()
      FluidListRow(
        title = stringResource(R.string.onboarding_step_transcribe),
        subtitle = stringResource(R.string.onboarding_step_transcribe_detail),
        leading = { RowIcon(FluidIcons.GraphicEq, FluidTone.Info) },
        leadingTile = false,
      )
      FluidListDivider()
      // Aria e' l'assistente: risponde sulle note in sola lettura (PampAI e' solo l'app che la ospita).
      FluidListRow(
        title = stringResource(R.string.onboarding_step_aria),
        subtitle = stringResource(R.string.onboarding_step_aria_detail),
        leading = { RowIcon(FluidIcons.AutoAwesome, FluidTone.Warning) },
        leadingTile = false,
      )
      FluidListDivider()
      FluidListRow(
        title = stringResource(R.string.onboarding_step_export),
        subtitle = stringResource(R.string.onboarding_step_export_detail),
        leading = { RowIcon(FluidIcons.CloudUpload, FluidTone.Primary) },
        leadingTile = false,
      )
    }
  }
  // Una riga sola per l'audio che non e' scuola: senza, chi registra un'intervista la metteva fra le
  // materie, e finiva nelle lezioni da trascrivere e nelle statistiche.
  item { FluidSectionFootnote(text = stringResource(R.string.onboarding_welcome_recordings)) }
}

private fun LazyListScope.importStep(
  autoTranscribe: Boolean,
  onAutoTranscribe: (Boolean) -> Unit,
) {
  item { FluidSectionFootnote(text = stringResource(R.string.onboarding_import_detail)) }
  item {
    FluidListGroup {
      FluidListRow(
        title = stringResource(R.string.onboarding_import_samsung),
        subtitle = stringResource(R.string.onboarding_import_samsung_detail),
      )
      FluidListDivider()
      FluidListRow(
        title = stringResource(R.string.onboarding_import_share),
        subtitle = stringResource(R.string.onboarding_import_share_detail),
      )
      FluidListDivider()
      FluidListRow(
        title = stringResource(R.string.onboarding_import_picker),
        subtitle = stringResource(R.string.onboarding_import_picker_detail),
      )
    }
  }
  item {
    FluidListGroup {
      FluidToggleRow(
        title = stringResource(R.string.settings_auto_transcribe),
        subtitle = stringResource(R.string.settings_auto_transcribe_detail),
        checked = autoTranscribe,
        onCheckedChange = onAutoTranscribe,
      )
    }
  }
}

private fun LazyListScope.providerStep(
  provider: TranscriptionProviderId,
  onProvider: (TranscriptionProviderId) -> Unit,
  /** Nome o indirizzo del computer arrivato dall'account e non ancora toccato qui; `null` altrimenti. */
  accountComputer: String?,
  onChangeComputer: () -> Unit,
  onInstall: () -> Unit,
  services: ServicesUiState,
  groqKey: String,
  onGroqKeyChange: (String) -> Unit,
  onVerifyGroq: () -> Unit,
  endpointUrl: String,
  onEndpointUrlChange: (String) -> Unit,
  endpointRemoteUrl: String,
  onEndpointRemoteUrlChange: (String) -> Unit,
  endpointToken: String,
  onEndpointTokenChange: (String) -> Unit,
  onTestEndpoint: () -> Unit,
) {
  item { FluidSectionFootnote(text = stringResource(R.string.onboarding_provider_detail)) }
  item {
    val options = listOf(
      FluidSelectOption(TranscriptionProviderId.GROQ, stringResource(R.string.provider_groq)),
      FluidSelectOption(TranscriptionProviderId.OPENROUTER, stringResource(R.string.provider_openrouter)),
      FluidSelectOption(TranscriptionProviderId.MISTRAL, stringResource(R.string.provider_mistral)),
      FluidSelectOption(TranscriptionProviderId.CUSTOM, stringResource(R.string.provider_custom)),
    )
    FluidSelect(
      options = options,
      selected = provider,
      onSelect = onProvider,
      modifier = Modifier.fillMaxWidth(),
    )
  }

  if (provider == TranscriptionProviderId.GROQ) {
    item {
      FluidTextField(
        value = groqKey,
        onValueChange = onGroqKeyChange,
        label = stringResource(R.string.settings_groq_key),
        placeholder = "gsk_…",
        secret = true,
        supportingText = stringResource(R.string.settings_groq_key_hint),
        modifier = Modifier.fillMaxWidth(),
      )
    }
    item {
      FluidButton(
        text = stringResource(R.string.settings_verify),
        onClick = onVerifyGroq,
        enabled = groqKey.isNotBlank() && services.groqCheck !is CheckState.Running,
        loading = services.groqCheck is CheckState.Running,
        style = FluidButtonStyle.Tinted,
        fillWidth = true,
        modifier = Modifier.fillMaxWidth(),
      )
    }
    (services.groqCheck as? CheckState.Ok)?.let { ok ->
      item {
        FluidInlineMessage(
          message = stringResource(R.string.settings_groq_ok, ok.detail),
          title = stringResource(R.string.settings_groq),
          tone = FluidTone.Success,
        )
      }
    }
    (services.groqCheck as? CheckState.Failed)?.let { failed ->
      item {
        FluidInlineMessage(
          message = jobErrorText(failed.reason, null),
          title = stringResource(R.string.settings_groq),
          tone = FluidTone.Danger,
        )
      }
    }
  } else if (provider == TranscriptionProviderId.OPENROUTER || provider == TranscriptionProviderId.MISTRAL) {
    // Shared setup in the provider step.
  } else if (accountComputer != null) {
    // Arrivato con l'accesso: indirizzi e token ci sono gia', e chiederli di nuovo sarebbe chiedere
    // proprio quello che l'account doveva risparmiare.
    item {
      FluidListGroup {
        FluidListRow(
          title = stringResource(R.string.onboarding_computer_from_account, accountComputer),
          subtitle = stringResource(R.string.onboarding_computer_from_account_detail),
          tone = FluidTone.Success,
          leading = { RowIcon(FluidIcons.Computer, FluidTone.Success) },
          leadingTile = false,
        )
      }
    }
    item {
      FluidButton(
        text = stringResource(R.string.onboarding_computer_change),
        onClick = onChangeComputer,
        style = FluidButtonStyle.Plain,
        fillWidth = true,
        modifier = Modifier.fillMaxWidth(),
      )
    }
  } else {
    item { FluidSectionFootnote(text = stringResource(R.string.onboarding_server_detail)) }
    // Chi non ha ancora il companion: la strada per averlo, prima dei campi che presuppongono di si'.
    item {
      FluidListGroup {
        FluidListRow(
          title = stringResource(R.string.install_onboarding_row),
          subtitle = stringResource(R.string.install_row_detail),
          leading = { RowIcon(FluidIcons.SystemUpdateAlt, FluidTone.Primary) },
          leadingTile = false,
          onClick = onInstall,
        )
      }
    }
    item {
      FluidTextField(
        value = endpointUrl,
        onValueChange = onEndpointUrlChange,
        label = stringResource(R.string.settings_endpoint_url),
        placeholder = "192.168.1.10:8765",
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth(),
      )
    }
    item {
      FluidTextField(
        value = endpointRemoteUrl,
        onValueChange = onEndpointRemoteUrlChange,
        label = stringResource(R.string.settings_endpoint_remote_url),
        placeholder = "100.x.y.z:8765",
        supportingText = stringResource(R.string.settings_endpoint_remote_hint),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth(),
      )
    }
    item {
      FluidTextField(
        value = endpointToken,
        onValueChange = onEndpointTokenChange,
        label = stringResource(R.string.settings_endpoint_token),
        placeholder = stringResource(R.string.settings_endpoint_token_hint),
        secret = true,
        modifier = Modifier.fillMaxWidth(),
      )
    }
    item {
      FluidButton(
        text = stringResource(R.string.settings_test_connection),
        onClick = onTestEndpoint,
        enabled = (endpointUrl.isNotBlank() || endpointRemoteUrl.isNotBlank()) && services.endpointCheck !is CheckState.Running,
        loading = services.endpointCheck is CheckState.Running,
        style = FluidButtonStyle.Tinted,
        fillWidth = true,
        modifier = Modifier.fillMaxWidth(),
      )
    }
    (services.endpointCheck as? CheckState.Ok)?.let { ok ->
      item {
        FluidInlineMessage(
          message = stringResource(if (ok.detail == SettingsViewModel.ENDPOINT_VIA_REMOTE) R.string.settings_endpoint_ok_remote else R.string.settings_endpoint_ok_lan, ok.latencyMs),
          title = stringResource(R.string.settings_endpoint),
          tone = FluidTone.Success,
        )
      }
    }
    (services.endpointCheck as? CheckState.Failed)?.let { failed ->
      item {
        FluidInlineMessage(
          message = jobErrorText(failed.reason, null, TranscriptionProviderId.CUSTOM.id),
          title = stringResource(R.string.settings_endpoint),
          tone = FluidTone.Danger,
        )
      }
    }
  }

  item { FluidSectionFootnote(text = stringResource(R.string.onboarding_provider_later)) }
}

private fun LazyListScope.backupStep(
  folderChosen: Boolean,
  onPickFolder: () -> Unit,
) {
  item { FluidSectionFootnote(text = stringResource(R.string.onboarding_backup_detail)) }
  item {
    FluidButton(
      text = stringResource(
        if (folderChosen) R.string.onboarding_backup_chosen else R.string.onboarding_backup_choose,
      ),
      onClick = onPickFolder,
      style = FluidButtonStyle.Tinted,
      fillWidth = true,
      modifier = Modifier.fillMaxWidth(),
    )
  }
  item { FluidSectionFootnote(text = stringResource(R.string.onboarding_backup_later)) }
}
