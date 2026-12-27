package dev.pampa.pampanotes.ui

import android.content.Intent
import androidx.activity.result.contract.ActivityResultContracts
import dev.antigravity.fluidengine.qr.ProvideFluidQr
import dev.antigravity.fluidengine.security.FluidAppLockHost
import dev.antigravity.fluidengine.security.FluidAppLockState
import dev.antigravity.fluidengine.security.LocalFluidAppLock
import dev.antigravity.fluidengine.security.FluidSecurityLabels
import dev.antigravity.fluidengine.security.LocalFluidSecurityLabels
import dev.antigravity.fluidengine.security.rememberFluidLockSafeLauncher
import dev.pampa.pampanotes.recording.VoiceRecorderController
import dev.pampa.pampanotes.recording.RecordingTarget
import dev.pampa.pampanotes.security.LocalRecordingsLock
import dev.pampa.pampanotes.security.RecordingsLockState
import dev.pampa.pampanotes.security.rememberAppLockSafeLauncher
import dev.pampa.pampanotes.ui.recording.VoiceRecorderOverlay
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.booleanResource
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.sp
import dev.antigravity.fluidengine.ui.fluid.FluidFloatingTabBar
import dev.antigravity.fluidengine.ui.fluid.FluidFloatingTabBarDefaults
import dev.antigravity.fluidengine.ui.fluid.rememberFluidFloatingTabBarScrollConnection
import dev.antigravity.fluidengine.ui.navigation.FluidNavHost
import dev.antigravity.fluidengine.ui.navigation.composable
import dev.antigravity.fluidengine.ui.page.FluidPageHostState
import dev.antigravity.fluidengine.ui.page.rememberFluidPageHostState
import dev.pampa.pampanotes.ui.nav.LocalCaptureOverlayOpen
import dev.pampa.pampanotes.ui.nav.LocalTabBarInset
import dev.pampa.pampanotes.ui.nav.PampaPeerMove
import dev.pampa.pampanotes.ui.nav.hidesTabBar
import kotlin.math.roundToInt
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import dev.antigravity.fluidengine.diagnostics.FluidDiagnosticsPage
import dev.antigravity.fluidengine.feedback.FluidFeedbackConfig
import dev.antigravity.fluidengine.feedback.FluidFeedbackGitHub
import dev.antigravity.fluidengine.feedback.FluidFeedbackHost
import dev.antigravity.fluidengine.feedback.rememberFluidFeedbackState
import dev.antigravity.fluidengine.foundation.FluidLanguage
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidChromeController
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.FluidNotification
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationHost
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationTone
import dev.antigravity.fluidengine.ui.fluid.FluidLabels
import dev.antigravity.fluidengine.ui.fluid.LocalFluidLabels
import dev.antigravity.fluidengine.ui.fluid.LocalFluidLanguage
import dev.pampa.pampanotes.ui.nav.SettingsSection
import kotlinx.coroutines.launch
import dev.antigravity.fluidengine.ui.fluid.FluidPaneScaffold
import dev.antigravity.fluidengine.ui.fluid.FluidScrollToTopBus
import dev.antigravity.fluidengine.ui.fluid.FluidSelectHost
import dev.antigravity.fluidengine.ui.fluid.FluidSweepHost
import dev.antigravity.fluidengine.ui.fluid.FluidTabBarDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidTabItem
import dev.antigravity.fluidengine.ui.fluid.FluidTabRail
import dev.antigravity.fluidengine.ui.fluid.GlassBackdropState
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.LocalFluidNotificationHostState
import dev.antigravity.fluidengine.ui.fluid.ProvideFluidChrome
import dev.antigravity.fluidengine.ui.fluid.fluidGlassModalObscured
import dev.antigravity.fluidengine.ui.fluid.fluidPaneLayout
import dev.antigravity.fluidengine.ui.fluid.rememberFluidChromeController
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidNotificationHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidSweepController
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.theme.FluidEmptyState
import dev.antigravity.fluidengine.ui.theme.FluidScreenSurface
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.work.NotificationPermissionGate
import dev.pampa.pampanotes.ui.common.LocalAppCoroutineScope
import dev.pampa.pampanotes.ui.common.LocalSubjectRegistry
import dev.pampa.pampanotes.ui.common.NavPreviewCache
import dev.pampa.pampanotes.ui.common.SubjectRegistry
import dev.pampa.pampanotes.ui.importing.ImportRequest
import dev.pampa.pampanotes.ui.ink.InkAnnotationOverlay
import dev.pampa.pampanotes.ui.scan.DocumentScanOverlay
import java.util.UUID
import dev.pampa.pampanotes.ui.onboarding.OnboardingRoute
import dev.pampa.pampanotes.ui.nav.PampaNavActions
import dev.pampa.pampanotes.ui.nav.PampaSidebar
import dev.pampa.pampanotes.ui.nav.Routes
import dev.pampa.pampanotes.ui.nav.detailDestinations
import dev.pampa.pampanotes.ui.nav.listDestinations
import dev.pampa.pampanotes.ui.nav.syncPanes
import dev.pampa.pampanotes.ui.theme.PampaTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidAmbientSurface
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidSecureWindowHold
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.GraphicEq
import dev.antigravity.fluidengine.ui.fluid.icons.GridView
import dev.antigravity.fluidengine.ui.fluid.icons.Home
import dev.antigravity.fluidengine.ui.fluid.icons.MoreHoriz
import dev.pampa.pampanotes.ui.common.ambientToneOf

/**
 * La radice: tema, host dei modali e delle notifiche, barra di navigazione e grafo delle rotte.
 *
 * Tutto quello che sta sopra la navigazione vive qui, una volta sola: due host di notifiche in
 * due schermate diverse sono due code che non si vedono fra loro.
 */
@Composable
fun MainApp(
  viewModel: MainViewModel = hiltViewModel(),
  incomingIntents: Flow<Intent> = emptyFlow(),
) {
  val engineSettings by viewModel.engineSettings.collectAsStateWithLifecycle()
  val appSettings by viewModel.settings.collectAsStateWithLifecycle()
  val onboardingDone by viewModel.onboardingDone.collectAsStateWithLifecycle()
  // Protegge la miniatura nelle app recenti anche quando e' attiva solo la protezione di Registrazioni.
  FluidSecureWindowHold(active = appSettings.lockRecordingsSection, blockScreenshots = false)
  val notificationHostState = rememberFluidNotificationHostState()
  val glassModalHostState = rememberFluidGlassModalHostState()
  // La materia in cui ci si trova colora l'app: le schermate si iscrivono qui, e il tema legge.
  val subjects = remember { SubjectRegistry() }

  val accentFromShared by viewModel.accentFromShared.collectAsStateWithLifecycle()

  PampaTheme(
    settings = engineSettings,
    subject = subjects.current,
    subjectOverShared = appSettings.subjectAccentOverride && accentFromShared,
  ) {
    ProvideFluidQr {
    val chromeController = rememberFluidChromeController()
    val sweepController = rememberFluidSweepController()
    val appScope = rememberCoroutineScope()
    val english = booleanResource(R.bool.fluid_labels_english)
    CompositionLocalProvider(
      LocalFluidLanguage provides if (english) FluidLanguage.English else FluidLanguage.Italian,
      LocalFluidLabels provides if (english) FluidLabels.english() else FluidLabels(),
      LocalFluidSecurityLabels provides if (english) FluidSecurityLabels.English else FluidSecurityLabels(),
      LocalRecordingsLock provides viewModel.recordingsLock,
      LocalFluidNotificationHostState provides notificationHostState,
      LocalFluidGlassModalHostState provides glassModalHostState,
      LocalAppCoroutineScope provides appScope,
      LocalSubjectRegistry provides subjects,
    ) {
      FluidScreenSurface(modifier = Modifier.fillMaxSize()) {
        FluidAppLockHost(
          lock = viewModel.appLock,
          appName = stringResource(R.string.app_name),
        ) {
        FluidSweepHost(controller = sweepController, modifier = Modifier.fillMaxSize()) {
          FluidSelectHost(modifier = Modifier.fillMaxSize()) {
            val feedbackState = rememberFluidFeedbackState(
              config = remember {
                FluidFeedbackConfig(
                  appName = "Pampa Notes",
                  github = FluidFeedbackGitHub(owner = "Casual76", repo = "Pampa-notes"),
                )
              },
            )
            Box(modifier = Modifier.fillMaxSize()) {
              // La pagina sotto un modale di vetro resta visibile — e' il senso del materiale — quindi
              // va tolta all'accessibilita' a mano, o TalkBack cammina dentro allo scrim.
              Box(modifier = Modifier.fillMaxSize().fluidGlassModalObscured()) {
                FluidFeedbackHost(state = feedbackState) {
                  // Finche' non si sa se il primo avvio e' stato fatto non si disegna niente: mezzo
                  // secondo di pagina vuota e' meno peggio di un lampo di benvenuto a ogni apertura.
                  when (onboardingDone) {
                    null -> Unit
                    false -> {
                      FluidDiagnosticsPage("onboarding")
                      OnboardingLinks(
                        incomingIntents = incomingIntents,
                        onLinkIntent = viewModel::onLinkIntent,
                        linkApplied = viewModel.linkApplied,
                      )
                      OnboardingRoute(onDone = viewModel::completeOnboarding)
                    }
                    true -> {
                      val importRunning by viewModel.isImportRunning.collectAsStateWithLifecycle()
                      val recordingsLocked by viewModel.recordingsLocked.collectAsStateWithLifecycle()
                      LaunchedEffect(recordingsLocked) {
                        if (recordingsLocked) NavPreviewCache.clear()
                      }
                      AppShell(
                        chromeController = chromeController,
                        incomingIntents = incomingIntents,
                        onIntent = viewModel::onIntent,
                        linkApplied = viewModel.linkApplied,
                        onPickFiles = viewModel::onFilesPicked,
                        onPickIntoFolder = viewModel::onPickIntoFolder,
                        onPickPersonal = viewModel::onPickPersonal,
                        onPickerCancelled = viewModel::onPickerCancelled,
                        recoverPersistedImports = viewModel::recoverPersistedImports,
                        hasPendingImport = viewModel::hasPendingImport,
                        onMoveImport = viewModel::prepareImportForPaneMove,
                        importRunning = importRunning,
                        voiceRecorder = viewModel.voiceRecorder,
                        recordingsLock = viewModel.recordingsLock,
                        recordingsLocked = recordingsLocked,
                      )
                      // Il permesso delle notifiche si chiede la prima volta che c'e' un lavoro in coda:
                      // prima non si capirebbe a cosa serve, e senza «fatto» e «non riuscita» non arrivano.
                      NotificationPermissionGate()
                    }
                  }
                }
              }
              val databaseWasDamaged by viewModel.databaseWasDamaged.collectAsStateWithLifecycle()
              // Non sopra il benvenuto. Chiuso senza leggerlo torna alla prossima apertura.
              var damagedLater by rememberSaveable { mutableStateOf(false) }
              val sayDamaged = databaseWasDamaged && !damagedLater && onboardingDone == true
              if (sayDamaged) FluidAlert(
                onDismissRequest = { damagedLater = true },
                title = stringResource(R.string.damaged_database_title),
                message = stringResource(R.string.damaged_database_message),
                actions = listOf(
                  FluidAlertAction(label = stringResource(R.string.damaged_database_ok), onClick = viewModel::damagedDatabaseSeen, emphasis = FluidAlertAction.Emphasis.Preferred),
                ),
              )
              val pendingLink by viewModel.pendingLink.collectAsStateWithLifecycle()
              PendingLinkAlert(
                link = pendingLink.takeUnless { sayDamaged },
                onConfirm = viewModel::confirmPendingLink,
                onDismiss = viewModel::dismissPendingLink,
              )
              FluidGlassModalHost(
                state = glassModalHostState,
                backdrop = chromeController.activeBackdrop.value,
              )
              FluidNotificationHost(
                state = notificationHostState,
                backdrop = chromeController.activeBackdrop.value,
                modifier = Modifier.align(Alignment.TopCenter),
              )
            }
          }
        }
        }
      }
    }
    }
  }
}

/**
 * La conferma di un link di configurazione: dice a chi andranno le note, o le registrazioni, prima
 * che ci vadano. L'host sta nel titolo del messaggio perche' e' la cosa da riconoscere: il proprio
 * computer, il proprio Worker, o un nome che non si e' mai visto.
 */
@Composable
private fun PendingLinkAlert(
  link: PendingLink?,
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
) {
  val syncTitle = stringResource(R.string.link_confirm_sync_title)
  val endpointTitle = stringResource(R.string.link_confirm_endpoint_title)
  val connectLabel = stringResource(R.string.link_confirm_connect)
  val cancelLabel = stringResource(R.string.action_cancel)
  val resources = androidx.compose.ui.platform.LocalContext.current.resources
  FluidAlert(
    item = link,
    onDismissRequest = onDismiss,
    title = { shown ->
      when (shown) {
        is PendingLink.Sync -> syncTitle
        is PendingLink.Endpoint -> endpointTitle
      }
    },
    message = { shown ->
      val host = runCatching { java.net.URI(shown.url).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: shown.url
      when (shown) {
        is PendingLink.Sync -> resources.getString(R.string.link_confirm_sync_message, host, shown.url)
        is PendingLink.Endpoint -> resources.getString(R.string.link_confirm_endpoint_message, host, shown.url)
      }
    },
    actions = {
      listOf(
        FluidAlertAction(label = connectLabel, onClick = onConfirm, emphasis = FluidAlertAction.Emphasis.Preferred),
        FluidAlertAction(label = cancelLabel, onClick = onDismiss),
      )
    },
  )
}

/**
 * I link di configurazione durante il primo avvio: il QR del companion e il link dell'indice si
 * possono collegare subito — con la stessa conferma della shell — e il passo «Chi trascrive» li
 * mostra gia' scritti. Tutto il resto — una condivisione, un «Apri con» — resta nel flusso (che ha
 * replay) e lo raccoglie la shell quando il primo avvio finisce. Un link gia' preso qui ha perso il
 * suo `data`, quindi la shell non lo richiede.
 */
@Composable
private fun OnboardingLinks(
  incomingIntents: Flow<Intent>,
  onLinkIntent: (Intent) -> IntentOutcome?,
  linkApplied: Flow<IntentOutcome>,
) {
  val notifications = LocalFluidNotificationHostState.current
  val syncLinkedTitle = stringResource(R.string.sync_linked_title)
  val syncLinkedMessage = stringResource(R.string.sync_linked)
  val linkFailedTitle = stringResource(R.string.link_save_failed_title)
  val linkFailedMessage = stringResource(R.string.error_vault_unavailable)
  val endpointNotice = rememberEndpointLinkedNotice()
  LaunchedEffect(incomingIntents) {
    incomingIntents.collect { intent -> onLinkIntent(intent) }
  }
  LaunchedEffect(linkApplied) {
    linkApplied.collect { outcome ->
      val notice = when (outcome) {
        is IntentOutcome.EndpointLinked -> endpointNotice(outcome)
        is IntentOutcome.SyncLinked -> FluidNotification(
          id = "sync-linked",
          title = syncLinkedTitle,
          message = syncLinkedMessage.format(outcome.url),
          tone = FluidNotificationTone.Success,
        )
        IntentOutcome.LinkFailed -> FluidNotification(
          id = "link-failed",
          title = linkFailedTitle,
          message = linkFailedMessage,
          tone = FluidNotificationTone.Error,
        )
        else -> return@collect
      }
      launch { notifications?.show(notice) }
    }
  }
}

/**
 * La shell: i pannelli, la chrome che li affianca, e i due padroni di casa della navigazione.
 *
 * I controller stanno qui e non dentro i pannelli: in una finestra stretta il dettaglio non si
 * emette, il suo `NavController` conserva lo stack, e una rotazione e' un cambio di layout e
 * basta — con [syncPanes] che sposta la nota aperta nel pannello giusto.
 */
@Composable
internal fun AppShell(
  chromeController: FluidChromeController,
  incomingIntents: Flow<Intent>,
  onIntent: (Intent) -> IntentOutcome,
  linkApplied: Flow<IntentOutcome>,
  onPickFiles: (List<android.net.Uri>, String?) -> Unit,
  onPickIntoFolder: (String) -> Unit,
  onPickPersonal: () -> Unit,
  onPickerCancelled: () -> Unit,
  recoverPersistedImports: () -> Boolean = { false },
  hasPendingImport: () -> Boolean = { false },
  onMoveImport: () -> Unit = {},
  importRunning: Boolean = false,
  voiceRecorder: VoiceRecorderController? = null,
  recordingsLock: RecordingsLockState? = null,
  recordingsLocked: Boolean = false,
  listGraph: NavGraphBuilder.(PampaNavActions, NavHostController) -> Unit = { actions, nav ->
    listDestinations(actions, nav)
    // Su una pagina stretta il dettaglio sta qui, sopra chi lo ha aperto.
    detailDestinations(actions, nav)
  },
  detailGraph: NavGraphBuilder.(PampaNavActions, NavHostController) -> Unit = { actions, nav ->
    composable(Routes.DETAIL_EMPTY) { EmptyDetail() }
    detailDestinations(actions, nav)
  },
) {
  val listNav = rememberNavController()
  val detailNav = rememberNavController()
  // La pillola in basso legge cosa si muove nell'host della lista (vedi TabBarScaffold).
  val listPages = rememberFluidPageHostState()
  val scrollToTop = remember { FluidScrollToTopBus() }
  // La materia che le schermate hanno dichiarato: da' il colore al fondale della finestra.
  val subjectRegistry = LocalSubjectRegistry.current
  val subject = subjectRegistry?.current

  BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
    // Cosa c'e' aperto nel dettaglio: e' quello che decide se accanto alla barra laterale sta
    // l'elenco o la cosa aperta. Due pannelli, mai tre.
    val detailEntry by detailNav.currentBackStackEntryAsState()
    val detailOpen = detailEntry != null && detailEntry?.destination?.route != Routes.DETAIL_EMPTY
    // Stato degli overlay a schermo intero (inchiostro e scanner documenti): vivono sopra
    // `FluidPaneScaffold`, cosi' rotazioni, cambi 1↔2 pannelli e tocchi alla barra laterale non
    // perdono mai tratti, pagine scansionate o sessioni PDFium gia' sbloccate.
    var activeInk by rememberSaveable(stateSaver = InkOverlayRequestSaver) { mutableStateOf<InkOverlayRequest?>(null) }
    var activeScan by rememberSaveable(stateSaver = ScanOverlayRequestSaver) { mutableStateOf<ScanOverlayRequest?>(null) }
    val captureOpen = activeInk != null || activeScan != null
    val holdPanes = captureOpen || importRunning

    val liveLayout = remember(maxWidth, detailOpen) {
      fluidPaneLayout(maxWidth, hasSide = true, hasRail = true, showDetail = detailOpen)
    }
    // Finche' un overlay full-screen o un import in `RUNNING` e' attivo congeliamo il layout dei
    // pannelli sottostanti: passare tra 1 e 2 pannelli altrimenti smonterebbe il visore (chiudendo
    // il PDFium sotto lease) oppure il `ImportViewModel` (cancellando la scrittura in corso).
    val heldLayout = remember { HeldLayout(liveLayout) }
    if (!holdPanes) heldLayout.value = liveLayout
    val layout = if (holdPanes) heldLayout.value else liveLayout
    val splits = rememberUpdatedState(layout.splits)
    val sharedAmbient = layout.panes.size > 1 || layout.showRail
    val pageColor = if (sharedAmbient) Color.Transparent else MaterialTheme.colorScheme.background
    // Allegato salvato da aprire solo dopo la chiusura dell'overlay e il rimontaggio di `liveLayout`
    // (garantisce che `detailNav` abbia gia' montato il proprio grafo dopo un passaggio compatto→largo).
    var pendingSavedAttachment by remember { mutableStateOf<Pair<String, String>?>(null) }

    // Il selettore file e le azioni si conoscono a vicenda: il selettore, finito, apre il wizard;
    // le azioni lanciano il selettore. Il rimando passa da uno stato perche' i due nascono in
    // ordine e nessuno dei due puo' nascere per primo.
    val launchPicker = remember { mutableStateOf<() -> Unit>({}) }
    // Scelti da dentro una nota: il wizard si apre sopra di lei invece di prenderne il posto.
    val pickingInto = remember { mutableStateOf(false) }
    val actions = remember(listNav, detailNav) {
      PampaNavActions(
        listNav = listNav,
        detailNav = detailNav,
        twoPane = { splits.value },
        pickFiles = {
          pickingInto.value = false
          launchPicker.value()
        },
        pickFilesInto = { noteId ->
          pickingInto.value = true
          onPickFiles(emptyList(), noteId)
          launchPicker.value()
        },
        pickFilesIntoFolder = { folderId ->
          pickingInto.value = false
          onPickIntoFolder(folderId)
          launchPicker.value()
        },
        pickFilesPersonal = {
          pickingInto.value = false
          onPickPersonal()
          launchPicker.value()
        },
        onOpenInk = { noteId, sourceId ->
          activeScan = null
          activeInk = InkOverlayRequest(UUID.randomUUID().toString(), noteId, sourceId)
        },
        onOpenScan = { noteId, folderId ->
          activeInk = null
          activeScan = ScanOverlayRequest(UUID.randomUUID().toString(), noteId, folderId)
        },
        onRecordVoice = { target ->
          voiceRecorder?.openFor(target)
        },
        hasPendingImport = hasPendingImport,
      )
    }
    // Il selettore file: la stessa lista di tipi che il manifest dichiara per la condivisione.
    // Protetto su entrambi i blocchi cosi' il rientro dal selettore non richiude l'app ne' Registrazioni.
    val pickFiles = rememberAppLockSafeLauncher(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
      if (uris.isNotEmpty()) {
        onPickFiles(uris, null)
        actions.openImport(fresh = !pickingInto.value)
      } else {
        onPickerCancelled()
      }
    }
    launchPicker.value = {
      pickFiles.launch(ImportRequest.PICKER_MIME_TYPES)
    }

    // Mentre un overlay a schermo intero o un import in `RUNNING` e' attivo sospendiamo `syncPanes`
    // per non smontare il visore (PDFium sotto lease) ne' cancellare la scrittura dell'import.
    // Al termine `FluidPaneScaffold` ricompone con `liveLayout` (montando `detailNav` se serve) e
    // solo dopo questo effetto riallinea i pannelli e apre l'eventuale allegato salvato.
    LaunchedEffect(liveLayout.splits, holdPanes, pendingSavedAttachment) {
      if (!holdPanes) {
        syncPanes(listNav, detailNav, liveLayout.splits, onMoveImport = onMoveImport)
        pendingSavedAttachment?.let { (noteId, sourceId) ->
          pendingSavedAttachment = null
          actions.openSavedAttachment(noteId, sourceId)
        }
      }
    }

    val notifications = LocalFluidNotificationHostState.current
    val endpointNotice = rememberEndpointLinkedNotice()
    val syncLinkedTitle = stringResource(R.string.sync_linked_title)
    val syncLinkedMessage = stringResource(R.string.sync_linked)
    val linkFailedTitle = stringResource(R.string.link_save_failed_title)
    val linkFailedMessage = stringResource(R.string.error_vault_unavailable)
    LaunchedEffect(listNav) {
      if (recoverPersistedImports()) {
        actions.openImport()
      }
    }
    // Wave B · Il blocco dell'app: quello che un intent apre (il selettore dei documenti di sistema, una pagina, il
    // registratore) aspetta che l'app sia aperta, e le scorciatoie anche che inchiostro e scanner siano chiusi.
    val appLock = LocalFluidAppLock.current
    LaunchedEffect(listNav, incomingIntents) {
      incomingIntents.collect { intent ->
        // Prima la condivisione, poi i deep link: un intent di SEND non e' un link e non ha una rotta. `onIntent` subito:
        // gli URI di una condivisione valgono una volta sola, e si copiano adesso; ad aspettare e' solo quello che si apre.
        val outcome = onIntent(intent)
        awaitIntentGate(
          gate = intentGateOf(outcome),
          lockState = appLock?.state,
          captureOpen = snapshotFlow { activeInk != null || activeScan != null },
        )
        when (outcome) {
          IntentOutcome.Import -> actions.openImport()
          is IntentOutcome.OpenNote -> actions.openNote(outcome.noteId, outcome.tab)
          // B5 · `?q=` apre anche la ricerca nella sessione (e porta il lettore al minuto, se c'e');
          // `?at=` da solo prepara il lettore a quel momento. Sempre una pagina nuova: con la stessa sessione
          // gia' aperta il link nuovo deve valere lo stesso (`openSessionLink`).
          is IntentOutcome.OpenSession -> when {
            outcome.query == null && outcome.atMs == null -> actions.openSession(outcome.sessionId)
            else -> actions.openSessionLink(outcome.sessionId, outcome.atMs, outcome.query)
          }
          // La conferma la mostra la radice; quello che segue a «Collega» arriva da `linkApplied`.
          // Wave B · Le scorciatoie dell'icona: dritte all'azione.
          is IntentOutcome.Shortcut -> when (outcome.action) {
            ShortcutAction.RECORD -> actions.onRecordVoice(RecordingTarget.QuickPersonal)
            ShortcutAction.IMPORT -> actions.pickFiles()
            ShortcutAction.SEARCH -> actions.openSearch()
          }
          IntentOutcome.LinkPending, is IntentOutcome.EndpointLinked, is IntentOutcome.SyncLinked, IntentOutcome.LinkFailed -> Unit
          IntentOutcome.None -> listNav.handleDeepLink(intent)
        }
      }
    }
    LaunchedEffect(listNav, linkApplied) {
      linkApplied.collect { outcome ->
        when (outcome) {
          is IntentOutcome.EndpointLinked -> {
            // La pagina dei servizi, cosi' si vede cosa e' stato scritto e si prova la connessione subito.
            actions.openSettingsSection(SettingsSection.SERVICES)
            // In un ramo suo: `show` torna solo a scheda mostrata, e intanto non si bloccano gli intent.
            launch { notifications?.show(endpointNotice(outcome)) }
          }
          is IntentOutcome.SyncLinked -> {
            actions.openSettingsSection(SettingsSection.SYNC)
            launch {
              notifications?.show(
                FluidNotification(
                  id = "sync-linked",
                  title = syncLinkedTitle,
                  message = syncLinkedMessage.format(outcome.url),
                  tone = FluidNotificationTone.Success,
                ),
              )
            }
          }
          IntentOutcome.LinkFailed -> {
            launch {
              notifications?.show(
                FluidNotification(
                  id = "link-failed",
                  title = linkFailedTitle,
                  message = linkFailedMessage,
                  tone = FluidNotificationTone.Error,
                ),
              )
            }
          }
          else -> Unit
        }
      }
    }

    val listEntry by listNav.currentBackStackEntryAsState()
    val listRoute = listEntry?.destination?.route?.substringBefore("?")
    val detailRoute = detailEntry?.destination?.route?.substringBefore("?")
    val frontRoute = if (detailOpen) detailRoute else listRoute
    val routeAllowsSubject = frontRoute.allowsSubjectAccent()
    SideEffect {
      subjectRegistry?.routeAllowsSubject = routeAllowsSubject
    }
    val selectedFolderId = listEntry?.takeIf { it.destination.route == Routes.FOLDER }?.arguments?.getString("folderId")
    // La pillola in basso solo dove non c'e' altra chrome: col rail o con la barra laterale
    // sarebbe la stessa cosa detta due volte.
    val hasTabBar = !layout.showRail && !layout.showSide
    val onTab = listRoute in Routes.topLevelSet
    // La scheda evidenziata e' l'ultima che e' stata davanti: mentre la pillola esce con la pagina
    // che si apre sopra, la scheda scelta non deve spegnersi.
    val lastTab = remember { LastTab() }
    if (listRoute != null && onTab) lastTab.route = listRoute

    val tabItems = listOf(
      FluidTabItem(Routes.HOME, stringResource(R.string.tab_home), FluidIcons.Home, filledIcon = FluidIcons.Filled.Home),
      FluidTabItem(Routes.FOLDERS, stringResource(R.string.tab_folders), FluidIcons.GridView, filledIcon = FluidIcons.Filled.GridView),
      FluidTabItem(Routes.RECORDINGS, stringResource(R.string.tab_recordings), FluidIcons.GraphicEq, filledIcon = FluidIcons.Filled.GraphicEq),
      FluidTabItem(Routes.MORE, stringResource(R.string.tab_more), FluidIcons.MoreHoriz, filledIcon = FluidIcons.Filled.MoreHoriz),
    )

    // La policy del movimento e' gia' fornita da PampaTheme/FluidTheme (incluso settings.reducedMotion).
    // Mentre un overlay full-screen (Ink/Scan) e' aperto, i pannelli sottostanti restano montati
    // (per tenere viva la sessione PDFium condivisa) ma non ricevono tocchi, focus ne' TalkBack.
    CompositionLocalProvider(LocalCaptureOverlayOpen provides captureOpen) {
      Box(
        modifier = Modifier
          .fillMaxSize()
          .then(
            if (captureOpen) {
              Modifier
                .focusProperties {
                  canFocus = false
                  onEnter = { cancelFocusChange() }
                }
                .clearAndSetSemantics {}
            } else {
              Modifier
            },
          ),
      ) {
        TabBarScaffold(
        items = tabItems,
        selectedRoute = lastTab.route,
        hasTabBar = hasTabBar,
        onTab = onTab,
        pages = listPages,
        chromeController = chromeController,
        scrollToTop = scrollToTop,
        onSelect = { item ->
          subjectRegistry?.routeAllowsSubject = item.route.allowsSubjectAccent()
          actions.switchTopLevel(item.route)
        },
        onReselect = { scrollToTop.request() },
      ) { backdrop ->
        // Un fondale solo sotto tutta la finestra quando sono visibili piu' pannelli oppure il
        // rail laterale: elimina la cucitura verticale fra la colonna del rail e il contenuto.
        FluidAmbientSurface(ambient = if (sharedAmbient) windowAmbient(subject) else null) {
        FluidPaneScaffold(
          layout = layout,
          rail = {
            BoxWithConstraints(modifier = Modifier.fillMaxHeight(), contentAlignment = Alignment.CenterStart) {
              val insets = WindowInsets.systemBars.asPaddingValues()
              val availableRailHeight = (maxHeight - insets.calculateTopPadding() - insets.calculateBottomPadding())
                .coerceAtLeast(FluidTabBarDefaults.Height)
              val railHeight = rememberTabRailHeight(tabItems, availableRailHeight)
              FluidTabRail(
                items = tabItems,
                selectedRoute = listRoute,
                onSelect = { item ->
                  subjectRegistry?.routeAllowsSubject = item.route.allowsSubjectAccent()
                  actions.switchTopLevel(item.route)
                },
                onReselect = { scrollToTop.request() },
                backdrop = backdrop,
                modifier = Modifier
                  .windowInsetsPadding(WindowInsets.systemBars)
                  .padding(horizontal = FluidTabBarDefaults.HorizontalMargin)
                  .height(railHeight),
              )
            }
          },
          side = {
            PampaSidebar(
              selectedRoute = listRoute,
              selectedFolderId = selectedFolderId,
              backdrop = backdrop,
              onHome = {
                subjectRegistry?.routeAllowsSubject = false
                actions.switchTopLevel(Routes.HOME)
              },
              onFolder = { folderId ->
                subjectRegistry?.routeAllowsSubject = true
                actions.showFolder(folderId)
              },
              onAllFolders = {
                subjectRegistry?.routeAllowsSubject = false
                actions.switchTopLevel(Routes.FOLDERS)
              },
              onRecordings = {
                subjectRegistry?.routeAllowsSubject = false
                actions.switchTopLevel(Routes.RECORDINGS)
              },
              onSearch = {
                subjectRegistry?.routeAllowsSubject = false
                actions.openSearch()
              },
              onMore = {
                subjectRegistry?.routeAllowsSubject = false
                actions.switchTopLevel(Routes.MORE)
              },
            )
          },
          list = {
            // Le pagine le muove l'engine: apertura da destra o dal tocco, il back sotto il dito, il
            // passo laterale fra le schede (`peer`). Con piu' pannelli le pagine non dipingono: il
            // fondale e' quello della finestra.
            FluidNavHost(
              navController = listNav,
              startDestination = Routes.HOME,
              modifier = Modifier.fillMaxSize(),
              peer = PampaPeerMove,
              state = listPages,
              pageColor = pageColor,
            ) {
              listGraph(actions, listNav)
            }
          },
          detail = {
            FluidNavHost(
              navController = detailNav,
              startDestination = Routes.DETAIL_EMPTY,
              modifier = Modifier.fillMaxSize(),
              pageColor = pageColor,
            ) {
              detailGraph(actions, detailNav)
            }
          },
        )
        }
      }
      }
    }
    if (captureOpen) {
      // Scudo pointer sotto gli overlay: assorbe qualunque tocco su aree vuote (es. ritaglio dello
      // scanner o stato di caricamento/errore di Ink) prima che raggiunga sidebar o navigazione.
      Box(
        modifier = Modifier
          .fillMaxSize()
          .pointerInput(Unit) {
            awaitPointerEventScope {
              while (true) {
                awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
              }
            }
          },
      )
    }
    activeInk?.let { req ->
      key(req.sessionId) {
        InkAnnotationOverlay(
          sessionId = req.sessionId,
          noteId = req.noteId,
          sourceId = req.sourceId,
          onClose = { activeInk = null },
          onSaved = { noteId, newSourceId ->
            activeInk = null
            pendingSavedAttachment = noteId to newSourceId
          },
        )
      }
    }
    activeScan?.let { req ->
      key(req.sessionId) {
        DocumentScanOverlay(
          sessionId = req.sessionId,
          noteId = req.noteId,
          folderId = req.folderId,
          onClose = { activeScan = null },
          onSaved = { noteId, newSourceId ->
            activeScan = null
            pendingSavedAttachment = noteId to newSourceId
          },
        )
      }
    }
    if (voiceRecorder != null) {
      VoiceRecorderOverlay(
        controller = voiceRecorder,
        backdrop = chromeController.activeBackdrop.value,
        recordingsLocked = recordingsLocked,
        onOpenSaved = { saved ->
          if (saved.sessionId.isNotBlank()) actions.openSession(saved.sessionId)
          else actions.openNote(saved.noteId, tab = "audio")
        },
      )
    }
  }
}

private data class InkOverlayRequest(
  val sessionId: String,
  val noteId: String,
  val sourceId: String?,
)

private val InkOverlayRequestSaver: Saver<InkOverlayRequest?, List<String>> = Saver(
  save = { req ->
    if (req == null) emptyList() else listOf(req.sessionId, req.noteId, req.sourceId.orEmpty())
  },
  restore = { list ->
    if (list.size < 2) null
    else InkOverlayRequest(list[0], list[1], list.getOrNull(2)?.takeIf { it.isNotBlank() })
  },
)

private data class ScanOverlayRequest(
  val sessionId: String,
  val noteId: String?,
  val folderId: String?,
)

private val ScanOverlayRequestSaver: Saver<ScanOverlayRequest?, List<String>> = Saver(
  save = { req ->
    if (req == null) emptyList() else listOf(req.sessionId, req.noteId.orEmpty(), req.folderId.orEmpty())
  },
  restore = { list ->
    if (list.isEmpty()) null
    else ScanOverlayRequest(
      sessionId = list[0],
      noteId = list.getOrNull(1)?.takeIf { it.isNotBlank() },
      folderId = list.getOrNull(2)?.takeIf { it.isNotBlank() },
    )
  },
)

/**
 * Il fondale della finestra: il tono della materia in cui ci si trova, senza motivi decorativi.
 *
 * In 4.0 la superficie ambientale segue solo il tono della materia (niente pattern sullo sfondo),
 * cosi' il vetro liquido rifrange una tinta calma e coerente.
 */
@Composable
private fun windowAmbient(subject: dev.pampa.pampanotes.ui.common.SubjectIdentity?): FluidAmbient =
  FluidAmbient(
    tone = subject?.let { ambientToneOf(it.tone) } ?: FluidHeroTone.PrimaryToSecondary,
  )

/** Solo le destinazioni legate a una materia scolastica possono tingere il tema dell'app. */
private fun String?.allowsSubjectAccent(): Boolean {
  val base = this?.substringBefore("?") ?: return false
  // Le rotte con argomenti facoltativi (`session/{sessionId}?play=…`, `editor/{noteId}?draftFolder=…`) si
  // confrontano senza la parte dopo il `?`, da tutti e due i lati.
  return subjectAccentRoutes.any { route -> base == route.substringBefore("?") }
}

private val subjectAccentRoutes = listOf(Routes.FOLDER, Routes.NOTE, Routes.SESSION, Routes.EDITOR, Routes.SOURCE_VIEWER)

/**
 * Altezza della capsula `FluidTabRail`: al 100% coincide con `Height * items.size` (256 dp),
 * mentre con testo grande (fino al 200%) cresce per contenere tutte le etichette senza tagliare
 * l'ultima voce («Altro»), restando comunque dentro lo spazio verticale disponibile.
 */
@Composable
private fun rememberTabRailHeight(items: List<FluidTabItem>, maxAvailableHeight: Dp): Dp {
  if (items.isEmpty()) return 0.dp
  val density = LocalDensity.current
  val measurer = rememberTextMeasurer(cacheSize = items.size)
  val baseLabelStyle = MaterialTheme.typography.labelSmall.copy(
    fontWeight = FontWeight.Medium,
    textAlign = TextAlign.Center,
  )
  val labelWidthPx = with(density) { (FluidTabBarDefaults.RailWidth - 8.dp).roundToPx().coerceAtLeast(1) }
  val labels = items.map { it.label }
  val itemHeight = remember(labels, baseLabelStyle, labelWidthPx, density) {
    val fittedStyle = if (density.fontScale > 1f && baseLabelStyle.fontSize.type == TextUnitType.Sp) {
      val floor = baseLabelStyle.fontSize.value / density.fontScale
      val words = labels.flatMap { it.split(Regex("\\s+")).filter(String::isNotEmpty) }
      var sizeSp = baseLabelStyle.fontSize.value
      repeat(4) {
        val widest = words.maxOfOrNull { word ->
          measurer.measure(word, baseLabelStyle.copy(fontSize = sizeSp.sp), softWrap = false, maxLines = 1).size.width.toFloat()
        } ?: 0f
        if (widest <= labelWidthPx || sizeSp <= floor) return@repeat
        sizeSp = maxOf(floor, sizeSp * labelWidthPx / widest * 0.99f)
      }
      val ratio = sizeSp / baseLabelStyle.fontSize.value
      val lineHeight = if (baseLabelStyle.lineHeight.type == TextUnitType.Sp) {
        TextUnit(baseLabelStyle.lineHeight.value * ratio, TextUnitType.Sp)
      } else {
        baseLabelStyle.lineHeight
      }
      baseLabelStyle.copy(fontSize = sizeSp.sp, lineHeight = lineHeight)
    } else {
      baseLabelStyle
    }
    with(density) {
      val maxLabelHeightPx = labels.maxOf { label ->
        measurer.measure(label, fittedStyle, constraints = Constraints(maxWidth = labelWidthPx)).size.height
      }
      // Stessa formula di `FluidTabRailBody`: icona 24 dp + gap 2 dp + inset 6 dp × 2.
      val faceHeightPx = maxLabelHeightPx + FluidTabBarDefaults.RailIconSize.roundToPx() + 2.dp.roundToPx()
      maxOf(FluidTabBarDefaults.Height.roundToPx(), faceHeightPx + 12.dp.roundToPx()).toDp()
    }
  }
  return (itemHeight * items.size).coerceAtMost(maxAvailableHeight)
}

/** Il dettaglio quando non c'e' niente di aperto: una pagina calma, non una pagina vuota. */
@Composable
private fun EmptyDetail() {
  Box(
    // Niente fondo suo: lo dipinge la finestra, e un rettangolo opaco qui sarebbe la cucitura.
    modifier = Modifier.fillMaxSize(),
    contentAlignment = Alignment.Center,
  ) {
    FluidEmptyState(
      title = stringResource(R.string.detail_empty_title),
      detail = stringResource(R.string.detail_empty_detail),
    )
  }
}

/** L'ultima scheda che e' stata davanti: un valore che si scrive durante la composizione senza riscriverla. */
private class LastTab {
  var route: String = Routes.HOME
}

/** Ultimo layout visibile prima dell'apertura di un overlay full-screen (senza scrivere state in composizione). */
private class HeldLayout(var value: dev.antigravity.fluidengine.ui.fluid.FluidPaneLayout)

/**
 * La pillola in basso.
 *
 * Sta fuori dall'host delle pagine ed e' una sola: non viaggia con nessuna pagina, ma esce con quella
 * che si apre sopra e rientra con quella che si chiude, **sotto il dito** (legge `pages.fractionToward`
 * con `hidesTabBar()`). Lo spazio che la pagina di una scheda le lascia lo da'
 * [LocalTabBarInset], e vale per le schede e non per quello che si apre sopra.
 */
@Composable
private fun TabBarScaffold(
  items: List<FluidTabItem>,
  selectedRoute: String,
  hasTabBar: Boolean,
  onTab: Boolean,
  pages: FluidPageHostState,
  chromeController: FluidChromeController,
  scrollToTop: FluidScrollToTopBus,
  onSelect: (FluidTabItem) -> Unit,
  onReselect: (FluidTabItem) -> Unit,
  content: @Composable (GlassBackdropState) -> Unit,
) {
  val fallbackBackdrop = rememberGlassBackdrop()
  val tabBarScroll = rememberFluidFloatingTabBarScrollConnection()
  val backdrop = chromeController.activeBackdrop.value ?: fallbackBackdrop

  ProvideFluidChrome(controller = chromeController, bottomInset = 0.dp, scrollToTop = scrollToTop) {
    Box(
      modifier = Modifier
        .fillMaxSize()
        .then(if (hasTabBar) Modifier.nestedScroll(tabBarScroll) else Modifier),
    ) {
      CompositionLocalProvider(
        LocalTabBarInset provides if (hasTabBar) FluidFloatingTabBarDefaults.ContentInset else 0.dp,
      ) {
        Box(modifier = Modifier.fillMaxSize()) { content(backdrop) }
      }

      // C'e' finche' davanti c'e' una scheda, e mentre una pagina senza (la nota) si apre o si chiude.
      if (hasTabBar && (onTab || pages.isMoving)) {
        Box(
          modifier = Modifier
            // Su uno schermo largo la pillola non si stira da bordo a bordo: resta larga come su un telefono.
            .align(Alignment.BottomCenter)
            .widthIn(max = 500.dp)
            .slideOffBottom {
              if (!pages.isMoving && !onTab) 1f else pages.fractionToward { it.hidesTabBar() }
            }
            .navigationBarsPadding()
            .padding(
              horizontal = FluidFloatingTabBarDefaults.HorizontalMargin,
              vertical = FluidFloatingTabBarDefaults.BottomMargin,
            ),
        ) {
          FluidFloatingTabBar(
            items = items,
            selectedRoute = selectedRoute,
            onSelect = onSelect,
            onReselect = onReselect,
            scrollConnection = tabBarScroll,
            backdrop = backdrop,
          )
        }
      }
    }
  }
}

/**
 * Sposta in basso, fuori dallo schermo, di [hidden] volte la propria altezza: 0 e' al suo posto, 1 e' via.
 * E' un offset di posizione, letto quando si posa: il vetro della pillola sa dov'e' davvero, e non c'e'
 * mai un layer traslato sopra una lastra che rifrange.
 */
private fun Modifier.slideOffBottom(hidden: () -> Float): Modifier = layout { measurable, constraints ->
  val placeable = measurable.measure(constraints)
  layout(placeable.width, placeable.height) {
    placeable.place(0, (placeable.height * hidden().coerceIn(0f, 1f)).roundToInt())
  }
}

/** Wave B · Che cosa aspetta un intent prima di aprire qualcosa. */
internal enum class IntentGate {
  /** Niente: la conferma di un link la mostra la radice, e quello che segue arriva da `linkApplied`. */
  NONE,

  /** L'app aperta: mai una pagina o il selettore di sistema sopra la schermata di blocco (o il `BiometricPrompt`). */
  UNLOCKED,

  /**
   * L'app aperta e nessun inchiostro o scanner a schermo: una scorciatoia («Registra», «Importa», «Cerca») toccata con
   * un'annotazione non salvata aperta non le passa sotto (ne' le apre sopra il selettore di sistema), aspetta che si chiuda.
   */
  UNLOCKED_NO_CAPTURE,
}

/** Wave B · La porta di un intent, dal suo esito ([IntentGate]). Pura. */
internal fun intentGateOf(outcome: IntentOutcome): IntentGate = when (outcome) {
  is IntentOutcome.Shortcut -> IntentGate.UNLOCKED_NO_CAPTURE
  IntentOutcome.LinkPending, is IntentOutcome.EndpointLinked, is IntentOutcome.SyncLinked, IntentOutcome.LinkFailed -> IntentGate.NONE
  IntentOutcome.Import, is IntentOutcome.OpenNote, is IntentOutcome.OpenSession, IntentOutcome.None -> IntentGate.UNLOCKED
}

/**
 * Wave B · Aspetta che un intent possa aprire quello che apre ([gate]): l'app sbloccata ([lockState], null se non c'e'
 * un blocco) e, per le scorciatoie, nessuna cattura a schermo ([captureOpen]). Le due cose devono valere **insieme**:
 * chiusa l'annotazione, l'app puo' essersi bloccata nel frattempo.
 */
internal suspend fun awaitIntentGate(gate: IntentGate, lockState: Flow<FluidAppLockState>?, captureOpen: Flow<Boolean>) {
  if (gate == IntentGate.NONE) return
  val unlocked = lockState?.map { it == FluidAppLockState.Unlocked } ?: flowOf(true)
  val clear = if (gate == IntentGate.UNLOCKED_NO_CAPTURE) captureOpen.map { !it } else flowOf(true)
  combine(unlocked, clear) { open, free -> open && free }.first { it }
}
