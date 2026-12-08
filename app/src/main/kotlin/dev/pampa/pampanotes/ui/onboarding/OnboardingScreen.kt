package dev.pampa.pampanotes.ui.onboarding

import android.content.Intent
import androidx.activity.result.contract.ActivityResultContracts
import dev.antigravity.fluidengine.security.LocalFluidAppLock
import dev.pampa.pampanotes.security.LocalRecordingsLock
import dev.pampa.pampanotes.security.LockSafePampaAccountRow
import dev.pampa.pampanotes.security.rememberAppLockSafeLauncher
import dev.pampa.pampanotes.security.rememberShareSheetLockGuard
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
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
import androidx.compose.material3.MaterialTheme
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
import dev.antigravity.fluidengine.ui.fluid.FluidSegmentedControl
import dev.antigravity.fluidengine.ui.fluid.FluidWelcomeContent
import dev.antigravity.fluidengine.ui.fluid.FluidWelcomeFeature
import dev.antigravity.fluidengine.ui.fluid.FluidWelcomePage
import dev.antigravity.fluidengine.ui.fluid.FluidSwitch
import dev.antigravity.fluidengine.ui.fluid.FluidTextField
import dev.antigravity.fluidengine.ui.fluid.icons.AutoAwesome
import dev.antigravity.fluidengine.ui.fluid.icons.CheckCircle
import dev.antigravity.fluidengine.ui.fluid.icons.CloudUpload
import dev.antigravity.fluidengine.ui.fluid.icons.Computer
import dev.antigravity.fluidengine.ui.fluid.icons.Download
import dev.antigravity.fluidengine.ui.fluid.icons.DocumentScanner
import dev.antigravity.fluidengine.ui.fluid.icons.Mic
import dev.antigravity.fluidengine.ui.fluid.icons.Save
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
import dev.pampa.pampanotes.ui.settings.ServicesUiState
import dev.pampa.pampanotes.ui.settings.SettingsViewModel
import dev.pampa.pampanotes.ui.settings.installCompanionContent
import dev.pampa.pampanotes.ui.settings.openCompanionLink
import dev.antigravity.fluidengine.ui.fluid.share.FluidShareItem
import dev.antigravity.fluidengine.ui.fluid.share.FluidShareSheet
import dev.pampa.pampanotes.ui.settings.companionShareItem
import dev.pampa.pampanotes.ui.settings.pampaAuthErrorText
import dev.pampa.pampanotes.ui.common.jobErrorText

/** Wave B · Le pagine del primo avvio, nell'ordine. L'account sta nella prima: quello che porta cambia le pagine dopo. */
enum class OnboardingPage { WELCOME, PROVIDER, BACKUP }

/** Le pagine: tre, sempre. Senza Account Pampa la prima e' solo il benvenuto. Pura. */
fun onboardingPages(): List<OnboardingPage> = OnboardingPage.entries.toList()

/** Wave B · La scelta chiara di «Chi trascrive»: il computer di casa, un servizio cloud con la tua chiave, o dopo. */
enum class TranscriberChoice { COMPUTER, CLOUD, LATER }

/**
 * La scelta che la pagina mostra all'apertura, da quello che c'e' gia': il computer scelto (o arrivato dall'account),
 * un servizio cloud con la sua chiave, altrimenti «Dopo». Pura.
 */
fun transcriberChoiceOf(provider: TranscriptionProviderId, hasEndpoint: Boolean, hasCloudKey: Boolean): TranscriberChoice = when {
  provider == TranscriptionProviderId.CUSTOM || (hasEndpoint && !hasCloudKey) -> TranscriberChoice.COMPUTER
  hasCloudKey -> TranscriberChoice.CLOUD
  else -> TranscriberChoice.LATER
}

/** I tag di prova del primo avvio. */
object OnboardingTags {
  const val ROOT = "onboarding"
  const val ACCOUNT = "onboarding-account"
  const val CHOICE = "onboarding-choice"
  const val BACKUP = "onboarding-backup"
  const val INSTALL = "onboarding-install"
  const val SAVE_FAILED = "onboarding-save-failed"
}

/**
 * Il primo avvio.
 *
 * Wave B (4.0) · Tre pagine del benvenuto dell'engine (`FluidWelcomeContent`), da sfogliare col dito e col tasto fermo
 * in basso: **Benvenuto** (cosa fa l'app, e l'Account Pampa in un tocco se lo Store e' collegato), **Chi trascrive** (il
 * computer di casa, un servizio cloud, o dopo) e **Backup e pronti**. Nessuna e' obbligatoria: si puo' arrivare in fondo
 * senza configurare niente, perche' un avvio che non lascia entrare finche' non gli si da' una chiave e' un avvio che si
 * chiude. Unica attesa: mentre l'accesso all'account lavora il tasto aspetta, o si arriverebbe a «Chi trascrive» un
 * attimo prima che il computer dell'account ci arrivi.
 *
 * I campi del computer e le chiavi si salvano anche andando avanti, non solo con «Prova»: lasciando la pagina (col tasto
 * o col dito) quello che c'e' scritto vale gia' come un «si', questo». Si salva **solo quello della scelta mostrata**
 * ([onboardingDrafts]: con «Servizio cloud» la chiave del servizio scelto, mai quella di un altro), un salvataggio alla
 * volta, e l'ultimo tasto chiude il benvenuto **solo a salvataggio riuscito**: se il Keystore non risponde, il benvenuto
 * resta aperto e lo dice, invece di chiudersi perdendo la chiave in silenzio.
 */
@Composable
fun OnboardingRoute(
  onDone: () -> Unit,
  viewModel: SettingsViewModel = hiltViewModel(),
  onboarding: OnboardingViewModel = hiltViewModel(),
) {
  val settings by viewModel.settings.collectAsStateWithLifecycle()
  val services by viewModel.services.collectAsStateWithLifecycle()
  val account by onboarding.account.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val pampaAccountState by remember(context) { PampaAccount.state(context) }.collectAsStateWithLifecycle()
  androidx.compose.runtime.LaunchedEffect(services.openRouterKeyPresent) {
    if (services.openRouterKeyPresent) viewModel.loadOpenRouterModels()
  }

  // Le chiavi non sopravvivono a una rotazione: lo stato salvato finisce su disco, in chiaro, e un segreto non ci va.
  // Una bozza per servizio: la chiave scritta per OpenRouter resta di OpenRouter anche passando a Groq.
  val cloudKeys = remember { mutableStateMapOf<TranscriptionProviderId, String>() }
  // Gli indirizzi si': riscriverli a meta' primo avvio e' il modo di farli saltare.
  var endpointUrl by rememberSaveable(settings.endpointUrl) { mutableStateOf(settings.endpointUrl) }
  var endpointRemoteUrl by rememberSaveable(settings.endpointRemoteUrl) { mutableStateOf(settings.endpointRemoteUrl) }
  var endpointToken by remember { mutableStateOf("") }
  // Il computer arrivato dall'account (o gia' collegato) si mostra come una riga; «Cambia» riapre i campi.
  var editingEndpoint by rememberSaveable { mutableStateOf(false) }
  val endpointLinked = settings.hasEndpoint && !editingEndpoint
  val hasCloudKey = services.groqKeyPresent || services.openRouterKeyPresent || services.mistralKeyPresent
  var choice by rememberSaveable { mutableStateOf<TranscriberChoice?>(null) }
  val shownChoice = choice ?: transcriberChoiceOf(settings.preferredProvider, settings.hasEndpoint, hasCloudKey)
  // Il servizio cloud toccato qui vale subito, anche prima che le preferenze lo riportino: la bozza della chiave va con
  // il servizio che si vede.
  var cloudPick by rememberSaveable { mutableStateOf<TranscriptionProviderId?>(null) }
  val cloudProvider = cloudPick
    ?: settings.preferredProvider.takeIf { it in CloudTranscribers }
    ?: TranscriptionProviderId.GROQ
  // Il servizio di prima, passando al computer: «Dopo» senza un computer ci torna ([providerForChoice]).
  var beforeComputer by rememberSaveable { mutableStateOf<TranscriptionProviderId?>(null) }

  // Quello che e' scritto nei campi vale anche senza «Prova» (vedi l'intestazione): si salva lasciando la pagina e alla
  // fine, un salvataggio alla volta, e la fine aspetta il suo esito.
  var savingDrafts by remember { mutableStateOf(false) }
  var finishing by remember { mutableStateOf(false) }
  var finished by remember { mutableStateOf(false) }
  var draftsFailed by remember { mutableStateOf(false) }
  val currentOnDone by rememberUpdatedState(onDone)
  val drafts = rememberUpdatedState(
    onboardingDrafts(
      choice = shownChoice,
      endpointLinked = endpointLinked,
      endpointUrl = endpointUrl,
      endpointRemoteUrl = endpointRemoteUrl,
      endpointToken = endpointToken,
      savedEndpointUrl = settings.endpointUrl,
      savedEndpointRemoteUrl = settings.endpointRemoteUrl,
      cloudProvider = cloudProvider,
      cloudKeys = cloudKeys.toMap(),
    ),
  )
  val persistDrafts: () -> Unit = persist@{
    // Chiuso (o un salvataggio gia' in volo, che a fine corsa chiude lui se si sta finendo): niente.
    if (finished || savingDrafts) return@persist
    val pending = drafts.value
    if (pending.isEmpty) {
      if (finishing) {
        finished = true
        currentOnDone()
      }
      return@persist
    }
    savingDrafts = true
    draftsFailed = false
    viewModel.saveOnboardingDrafts(pending) { saved ->
      savingDrafts = false
      if (saved) {
        // Salvati: i segreti non restano in memoria, e non si salvano una seconda volta.
        pending.cloudKey?.let { draft -> if (cloudKeys[draft.provider] == draft.key) cloudKeys.remove(draft.provider) }
        pending.endpoint?.let { draft -> if (endpointToken == draft.token) endpointToken = "" }
        if (finishing) {
          finished = true
          currentOnDone()
        }
      } else {
        // Il benvenuto resta aperto, con l'errore: i campi sono ancora li', e «Inizia» riprova.
        finishing = false
        draftsFailed = true
      }
    }
  }
  // La pagina che si chiude chiama sempre l'ultima versione (le scelte cambiano mentre la pagina e' aperta).
  val currentPersistDrafts = rememberUpdatedState(persistDrafts)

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
  // sopra al benvenuto invece che in una rotta, perche' il primo avvio non ha navigazione.
  var showInstall by rememberSaveable { mutableStateOf(false) }
  var installSearched by remember { mutableStateOf(false) }
  var sharingCompanion by rememberSaveable(stateSaver = FluidShareItem.Saver) { mutableStateOf<FluidShareItem?>(null) }
  val shareLockGuard = rememberShareSheetLockGuard(sharingCompanion != null)
  FluidShareSheet(
    item = sharingCompanion,
    onShared = shareLockGuard::onOutcome,
    onDismissRequest = { sharingCompanion = null },
  )

  val welcomeFeatures = listOf(
    FluidWelcomeFeature(FluidIcons.Download, stringResource(R.string.onboarding_step_import), stringResource(R.string.onboarding_w_notes_detail)),
    FluidWelcomeFeature(FluidIcons.DocumentScanner, stringResource(R.string.onboarding_w_capture), stringResource(R.string.onboarding_w_capture_detail)),
    FluidWelcomeFeature(FluidIcons.GraphicEq, stringResource(R.string.onboarding_step_transcribe), stringResource(R.string.onboarding_w_transcribe_detail)),
    // Aria e' l'assistente: risponde sulle note in sola lettura (PampAI e' solo l'app che la ospita).
    FluidWelcomeFeature(FluidIcons.AutoAwesome, stringResource(R.string.onboarding_step_aria), stringResource(R.string.onboarding_step_aria_detail)),
    FluidWelcomeFeature(FluidIcons.CloudUpload, stringResource(R.string.onboarding_step_export), stringResource(R.string.onboarding_step_export_detail)),
  )
  val accountBusyReason = stringResource(R.string.onboarding_account_busy)
  val savingReason = stringResource(R.string.onboarding_saving)
  val pages = onboardingPages().map { page ->
    when (page) {
      OnboardingPage.WELCOME -> FluidWelcomePage(
        title = stringResource(R.string.onboarding_w_title),
        features = welcomeFeatures,
        content = if (onboarding.accountAvailable) {
          {
            AccountSection(
              account = settings.syncAccount,
              pampaSignedIn = pampaAccountState is AccountState.SignedIn,
              state = account,
              computer = settings.endpointName.ifBlank { settings.endpointUrl.ifBlank { settings.endpointRemoteUrl } }
                .takeIf { settings.endpointFromAccount && settings.hasEndpoint },
              onSignIn = { onboarding.signIn(context) },
            )
          }
        } else {
          null
        },
        // Mentre l'accesso lavora si aspetta (vedi l'intestazione).
        canContinue = { !account.busy },
        blockedReason = accountBusyReason,
      )
      OnboardingPage.PROVIDER -> FluidWelcomePage(
        title = stringResource(R.string.onboarding_provider_title),
        icon = FluidIcons.Mic,
        message = stringResource(R.string.onboarding_w_provider_message),
        content = {
          // Lasciando la pagina (col tasto o col dito) i campi scritti valgono come un «si'». «Installa sul tuo
          // computer» non la lascia: si apre sopra, e il benvenuto sotto resta montato.
          DisposableEffect(Unit) { onDispose { currentPersistDrafts.value() } }
          if (draftsFailed) DraftsFailedMessage()
          ProviderSection(
            choice = shownChoice,
            onChoice = { picked ->
              choice = picked
              val current = settings.preferredProvider
              if (picked == TranscriberChoice.COMPUTER && current != TranscriptionProviderId.CUSTOM) beforeComputer = current
              providerForChoice(picked, current, settings.hasEndpoint, cloudPick ?: beforeComputer)
                ?.let(viewModel::setPreferredProvider)
            },
            cloudProvider = cloudProvider,
            onCloudProvider = { picked ->
              cloudPick = picked
              viewModel.setPreferredProvider(picked)
            },
            services = services,
            cloudKey = cloudKeys[cloudProvider].orEmpty(),
            onCloudKeyChange = { cloudKeys[cloudProvider] = it },
            onVerifyCloudKey = {
              val key = cloudKeys[cloudProvider].orEmpty()
              if (key.isNotBlank()) {
                viewModel.saveCloudKey(cloudProvider, key)
                cloudKeys.remove(cloudProvider)
              }
            },
            linkedComputer = settings.endpointName.ifBlank { settings.endpointUrl.ifBlank { settings.endpointRemoteUrl } }
              .takeIf { endpointLinked },
            fromAccount = settings.endpointFromAccount,
            onChangeComputer = { editingEndpoint = true },
            onInstall = { showInstall = true },
            endpointUrl = endpointUrl,
            onEndpointUrlChange = { endpointUrl = it },
            endpointRemoteUrl = endpointRemoteUrl,
            onEndpointRemoteUrlChange = { endpointRemoteUrl = it },
            endpointToken = endpointToken,
            onEndpointTokenChange = { endpointToken = it },
            onTestEndpoint = { viewModel.saveAndTestEndpoint(endpointUrl, endpointRemoteUrl, endpointToken) },
            autoTranscribe = settings.autoTranscribeOnImport,
            onAutoTranscribe = viewModel::setAutoTranscribe,
          )
        },
      )
      OnboardingPage.BACKUP -> FluidWelcomePage(
        title = stringResource(R.string.onboarding_w_backup_title),
        icon = FluidIcons.Save,
        message = stringResource(R.string.onboarding_w_backup_message),
        actionLabel = stringResource(R.string.onboarding_start),
        content = {
          if (draftsFailed) DraftsFailedMessage()
          FluidButton(
            text = stringResource(
              if (settings.backupFolderUri.isNotBlank()) R.string.onboarding_backup_chosen else R.string.onboarding_backup_choose,
            ),
            onClick = { pickFolder.launch(null) },
            style = FluidButtonStyle.Tinted,
            fillWidth = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag(OnboardingTags.BACKUP),
          )
        },
        // «Inizia» aspetta il salvataggio in corso: un secondo tocco non ne parte un altro, e si chiude solo se riesce.
        canContinue = { !savingDrafts },
        blockedReason = savingReason,
      )
    }
  }
  OnboardingFrame(
    showInstall = showInstall,
    onCloseInstall = { showInstall = false },
    modifier = Modifier.fillMaxSize().testTag(OnboardingTags.ROOT),
    welcome = {
      FluidWelcomeContent(
        pages = pages,
        onFinish = {
          if (!finishing && !finished) {
            finishing = true
            persistDrafts()
          }
        },
        // Il benvenuto occupa la finestra: sta sotto le barre di sistema e sopra la tastiera (i campi del computer).
        // La pagina d'installazione sopra e' una `FluidScreen`, che le barre le gestisce da se'.
        modifier = Modifier.fillMaxSize().systemBarsPadding().imePadding(),
      )
    },
    install = {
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
    },
  )
}

/**
 * Wave B · Il benvenuto e, sopra, «Installa sul tuo computer». La pagina d'installazione e' uno **strato sopra**, non
 * un'alternativa: prima un `return` prima del benvenuto lo smontava, e col suo `HorizontalPager` se ne andavano la pagina
 * a cui si era (indietro riportava al primo passo) e i campi di «Chi trascrive», che uscendo dalla composizione si
 * salvavano a meta'. Qui il benvenuto resta montato sotto — al suo posto, ma senza dito ne' TalkBack — e indietro chiude
 * solo lo strato, tornando esattamente a «Chi trascrive».
 */
@Composable
internal fun OnboardingFrame(
  showInstall: Boolean,
  onCloseInstall: () -> Unit,
  modifier: Modifier = Modifier,
  welcome: @Composable () -> Unit,
  install: @Composable () -> Unit,
) {
  Box(modifier) {
    Box(
      Modifier
        .fillMaxSize()
        // Sotto lo strato il benvenuto non si legge: TalkBack non ci cammina dentro.
        .then(if (showInstall) Modifier.clearAndSetSemantics {} else Modifier),
    ) {
      welcome()
    }
    FluidBackHandler(enabled = showInstall, onBack = onCloseInstall)
    if (showInstall) {
      Box(
        Modifier
          .fillMaxSize()
          // Opaco, e prende ogni tocco: niente arriva al benvenuto sotto, nemmeno dove la pagina non ha niente.
          .background(MaterialTheme.colorScheme.background)
          .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
          .testTag(OnboardingTags.INSTALL),
      ) {
        install()
      }
    }
  }
}

/** Il salvataggio di «Chi trascrive» non e' riuscito: lo si dice dove si e', coi campi ancora pieni. */
@Composable
private fun DraftsFailedMessage() {
  FluidInlineMessage(
    title = stringResource(R.string.onboarding_save_failed_title),
    message = stringResource(R.string.onboarding_save_failed),
    tone = FluidTone.Danger,
    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag(OnboardingTags.SAVE_FAILED),
  )
}

/**
 * «Hai gia' usato Pampa Notes?», dentro il benvenuto: chi ha gia' un account entra con un tocco e trova le sue cose e il
 * computer di casa; chi e' nuovo va avanti. Non e' una registrazione: si puo' fare dopo, da Sincronizzazione.
 */
@Composable
private fun AccountSection(
  account: String,
  pampaSignedIn: Boolean,
  state: AccountStepState,
  /** Nome o indirizzo del computer arrivato dall'account, se e' arrivato. */
  computer: String?,
  onSignIn: () -> Unit,
) {
  Column(
    verticalArrangement = Arrangement.spacedBy(12.dp),
    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag(OnboardingTags.ACCOUNT),
  ) {
    if (account.isNotBlank() && !state.busy) {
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
    } else if (pampaSignedIn) {
      // Lo Store e' collegato: un tocco, e l'account porta note, cartelle e computer di casa.
      FluidButton(
        text = stringResource(R.string.onboarding_account_signin),
        onClick = onSignIn,
        enabled = !state.busy,
        loading = state.busy,
        fillWidth = true,
        modifier = Modifier.fillMaxWidth(),
      )
    } else {
      FluidListGroup { LockSafePampaAccountRow() }
    }
    pampaAuthErrorText(state.failure, state.error)?.let { authError ->
      FluidInlineMessage(title = stringResource(R.string.sync_pampa_failed), message = authError, tone = FluidTone.Danger)
    }
  }
}

/**
 * «Chi trascrive»: tre scelte chiare — il computer di casa (sul tuo PC, gratis), un servizio cloud con la tua chiave, o
 * dopo — e sotto solo quello che serve alla scelta fatta.
 */
@Composable
private fun ProviderSection(
  choice: TranscriberChoice,
  onChoice: (TranscriberChoice) -> Unit,
  cloudProvider: TranscriptionProviderId,
  onCloudProvider: (TranscriptionProviderId) -> Unit,
  services: ServicesUiState,
  cloudKey: String,
  onCloudKeyChange: (String) -> Unit,
  onVerifyCloudKey: () -> Unit,
  /** Nome o indirizzo del computer gia' collegato (dall'account o da prima), non in modifica; `null` altrimenti. */
  linkedComputer: String?,
  fromAccount: Boolean,
  onChangeComputer: () -> Unit,
  onInstall: () -> Unit,
  endpointUrl: String,
  onEndpointUrlChange: (String) -> Unit,
  endpointRemoteUrl: String,
  onEndpointRemoteUrlChange: (String) -> Unit,
  endpointToken: String,
  onEndpointTokenChange: (String) -> Unit,
  onTestEndpoint: () -> Unit,
  autoTranscribe: Boolean,
  onAutoTranscribe: (Boolean) -> Unit,
) {
  val computerLabel = stringResource(R.string.onboarding_choice_computer)
  val cloudLabel = stringResource(R.string.onboarding_choice_cloud)
  val laterLabel = stringResource(R.string.onboarding_choice_later)
  Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
    FluidSegmentedControl(
      options = TranscriberChoice.entries.toList(),
      selected = choice,
      onSelect = onChoice,
      label = {
        when (it) {
          TranscriberChoice.COMPUTER -> computerLabel
          TranscriberChoice.CLOUD -> cloudLabel
          TranscriberChoice.LATER -> laterLabel
        }
      },
      modifier = Modifier.fillMaxWidth().testTag(OnboardingTags.CHOICE),
    )
    when (choice) {
      TranscriberChoice.COMPUTER -> ComputerChoice(
        linkedComputer = linkedComputer,
        fromAccount = fromAccount,
        onChangeComputer = onChangeComputer,
        onInstall = onInstall,
        services = services,
        endpointUrl = endpointUrl,
        onEndpointUrlChange = onEndpointUrlChange,
        endpointRemoteUrl = endpointRemoteUrl,
        onEndpointRemoteUrlChange = onEndpointRemoteUrlChange,
        endpointToken = endpointToken,
        onEndpointTokenChange = onEndpointTokenChange,
        onTestEndpoint = onTestEndpoint,
      )
      TranscriberChoice.CLOUD -> CloudChoice(
        provider = cloudProvider,
        onProvider = onCloudProvider,
        services = services,
        key = cloudKey,
        onKeyChange = onCloudKeyChange,
        onVerify = onVerifyCloudKey,
      )
      TranscriberChoice.LATER -> FluidSectionFootnote(text = stringResource(R.string.onboarding_choice_later_detail))
    }
    if (choice != TranscriberChoice.LATER) {
      FluidListGroup {
        FluidToggleRow(
          title = stringResource(R.string.settings_auto_transcribe),
          checked = autoTranscribe,
          onCheckedChange = onAutoTranscribe,
        )
      }
    }
  }
}

@Composable
private fun ComputerChoice(
  linkedComputer: String?,
  fromAccount: Boolean,
  onChangeComputer: () -> Unit,
  onInstall: () -> Unit,
  services: ServicesUiState,
  endpointUrl: String,
  onEndpointUrlChange: (String) -> Unit,
  endpointRemoteUrl: String,
  onEndpointRemoteUrlChange: (String) -> Unit,
  endpointToken: String,
  onEndpointTokenChange: (String) -> Unit,
  onTestEndpoint: () -> Unit,
) {
  if (linkedComputer != null) {
    // Gia' collegato (dall'account, o da un QR): indirizzi e token ci sono, chiederli di nuovo sarebbe chiedere
    // proprio quello che l'account doveva risparmiare.
    FluidListGroup {
      FluidListRow(
        title = stringResource(R.string.onboarding_computer_from_account, linkedComputer),
        subtitle = if (fromAccount) stringResource(R.string.onboarding_computer_from_account_detail) else "",
        tone = FluidTone.Success,
        leading = { RowIcon(FluidIcons.Computer, FluidTone.Success) },
        leadingTile = false,
      )
    }
    FluidButton(
      text = stringResource(R.string.onboarding_computer_change),
      onClick = onChangeComputer,
      style = FluidButtonStyle.Plain,
      fillWidth = true,
      modifier = Modifier.fillMaxWidth(),
    )
    return
  }
  // Chi non ha ancora il companion: la strada per averlo, prima dei campi che presuppongono di si'.
  FluidListGroup {
    FluidListRow(
      title = stringResource(R.string.install_onboarding_row),
      subtitle = "",
      leading = { RowIcon(FluidIcons.SystemUpdateAlt, FluidTone.Primary) },
      leadingTile = false,
      onClick = onInstall,
    )
  }
  FluidTextField(
    value = endpointUrl,
    onValueChange = onEndpointUrlChange,
    label = stringResource(R.string.settings_endpoint_url),
    placeholder = "192.168.1.10:8765",
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
    modifier = Modifier.fillMaxWidth(),
  )
  FluidTextField(
    value = endpointRemoteUrl,
    onValueChange = onEndpointRemoteUrlChange,
    label = stringResource(R.string.settings_endpoint_remote_url),
    placeholder = "100.x.y.z:8765",
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
    modifier = Modifier.fillMaxWidth(),
  )
  FluidTextField(
    value = endpointToken,
    onValueChange = onEndpointTokenChange,
    label = stringResource(R.string.settings_endpoint_token),
    placeholder = stringResource(R.string.settings_endpoint_token_hint),
    secret = true,
    modifier = Modifier.fillMaxWidth(),
  )
  FluidButton(
    text = stringResource(R.string.settings_test_connection),
    onClick = onTestEndpoint,
    enabled = (endpointUrl.isNotBlank() || endpointRemoteUrl.isNotBlank()) && services.endpointCheck !is CheckState.Running,
    loading = services.endpointCheck is CheckState.Running,
    style = FluidButtonStyle.Tinted,
    fillWidth = true,
    modifier = Modifier.fillMaxWidth(),
  )
  (services.endpointCheck as? CheckState.Ok)?.let { ok ->
    FluidInlineMessage(
      message = stringResource(if (ok.detail == SettingsViewModel.ENDPOINT_VIA_REMOTE) R.string.settings_endpoint_ok_remote else R.string.settings_endpoint_ok_lan, ok.latencyMs),
      title = stringResource(R.string.settings_endpoint),
      tone = FluidTone.Success,
    )
  }
  (services.endpointCheck as? CheckState.Failed)?.let { failed ->
    FluidInlineMessage(
      message = jobErrorText(failed.reason, null, TranscriptionProviderId.CUSTOM.id),
      title = stringResource(R.string.settings_endpoint),
      tone = FluidTone.Danger,
    )
  }
}

/** Un servizio cloud con la tua chiave: quale, e la chiave (verificata subito, o salvata andando avanti). */
@Composable
private fun CloudChoice(
  provider: TranscriptionProviderId,
  onProvider: (TranscriptionProviderId) -> Unit,
  services: ServicesUiState,
  key: String,
  onKeyChange: (String) -> Unit,
  onVerify: () -> Unit,
) {
  val groq = stringResource(R.string.provider_groq)
  val openRouter = stringResource(R.string.provider_openrouter)
  val mistral = stringResource(R.string.provider_mistral)
  FluidSegmentedControl(
    options = listOf(TranscriptionProviderId.GROQ, TranscriptionProviderId.OPENROUTER, TranscriptionProviderId.MISTRAL),
    selected = provider,
    onSelect = onProvider,
    label = {
      when (it) {
        TranscriptionProviderId.OPENROUTER -> openRouter
        TranscriptionProviderId.MISTRAL -> mistral
        else -> groq
      }
    },
    modifier = Modifier.fillMaxWidth(),
  )
  val (present, check) = when (provider) {
    TranscriptionProviderId.OPENROUTER -> services.openRouterKeyPresent to services.openRouterCheck
    TranscriptionProviderId.MISTRAL -> services.mistralKeyPresent to services.mistralCheck
    else -> services.groqKeyPresent to services.groqCheck
  }
  FluidTextField(
    value = key,
    onValueChange = onKeyChange,
    label = stringResource(
      when (provider) {
        TranscriptionProviderId.OPENROUTER -> R.string.openrouter_key
        TranscriptionProviderId.MISTRAL -> R.string.mistral_key
        else -> R.string.settings_groq_key
      },
    ),
    placeholder = if (provider == TranscriptionProviderId.GROQ) "gsk_…" else null,
    secret = true,
    supportingText = if (present) stringResource(R.string.onboarding_cloud_key_saved) else null,
    modifier = Modifier.fillMaxWidth(),
  )
  FluidButton(
    text = stringResource(R.string.settings_verify),
    onClick = onVerify,
    enabled = key.isNotBlank() && check !is CheckState.Running,
    loading = check is CheckState.Running,
    style = FluidButtonStyle.Tinted,
    fillWidth = true,
    modifier = Modifier.fillMaxWidth(),
  )
  (check as? CheckState.Failed)?.let { failed ->
    FluidInlineMessage(message = jobErrorText(failed.reason, null, provider.id), tone = FluidTone.Danger)
  }
  if (check is CheckState.Ok) {
    FluidInlineMessage(message = stringResource(R.string.onboarding_cloud_key_ok), tone = FluidTone.Success)
  }
}
