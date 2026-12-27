package dev.pampa.pampanotes.ui

import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.security.FluidAppLock
import dev.antigravity.fluidengine.storage.EngineSettingsStore
import dev.antigravity.fluidengine.vault.VaultException
import dev.pampa.pampanotes.core.db.DamagedDatabase
import dev.pampa.pampanotes.core.settings.EndpointLink
import dev.pampa.pampanotes.core.settings.PampaSettings
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import dev.pampa.pampanotes.core.settings.SyncLink
import dev.pampa.pampanotes.core.settings.TranscriptionProviderId
import dev.pampa.pampanotes.core.transcription.CompanionBindResult
import dev.pampa.pampanotes.core.transcription.CompanionBinder
import dev.pampa.pampanotes.recording.VoiceRecorderController
import dev.pampa.pampanotes.security.RecordingsLockState
import dev.pampa.pampanotes.ui.importing.ImportRequest
import dev.pampa.pampanotes.ui.importing.ImportRequestHolder
import javax.inject.Inject
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@HiltViewModel
class MainViewModel @Inject constructor(
  @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context,
  engineSettingsStore: EngineSettingsStore,
  private val settingsStore: PampaSettingsStore,
  private val importRequests: ImportRequestHolder,
  private val scheduler: dev.pampa.pampanotes.work.WorkScheduler,
  private val binder: CompanionBinder,
  private val accountSignIn: dev.pampa.pampanotes.ui.settings.AccountSignIn,
  val appLock: FluidAppLock,
  val recordingsLock: RecordingsLockState,
  val voiceRecorder: VoiceRecorderController,
  private val damagedDatabase: DamagedDatabase,
) : ViewModel() {

  /** Il database era rovinato ed e' stato messo da parte: si dice una volta, finche' non lo si e' letto. */
  val databaseWasDamaged: StateFlow<Boolean> = damagedDatabase.untold
  fun damagedDatabaseSeen() = damagedDatabase.told()

  /** Il tema: parte dall'ultimo valore noto su disco (F8.72) per evitare lampi al primo fotogramma. */
  val engineSettings: StateFlow<EngineSettings> = engineSettingsStore.settings
    .stateIn(viewModelScope, SharingStarted.Eagerly, engineSettingsStore.lastKnown() ?: EngineSettings())

  val settings: StateFlow<PampaSettings> = settingsStore.settings
    .stateIn(viewModelScope, SharingStarted.Eagerly, PampaSettings())

  /**
   * B5 · L'accento di adesso viene dal tema condiviso di Pampa Store (non da una scelta fatta qui): con
   * «Colore della materia anche col tema condiviso» acceso, la materia colora l'app lo stesso.
   */
  val accentFromShared: StateFlow<Boolean> = engineSettingsStore.appearanceOrigin
    .map { origin -> origin?.isFromShared(dev.antigravity.fluidengine.foundation.EngineAppearanceItem.Accent) == true }
    .distinctUntilChanged()
    .stateIn(viewModelScope, SharingStarted.Eagerly, false)

  val recordingsLocked: StateFlow<Boolean> = combine(
    settingsStore.settings.map { it.lockRecordingsSection }.distinctUntilChanged(),
    recordingsLock.unlocked,
  ) { lock, unlocked -> lock && !unlocked }
    .stateIn(viewModelScope, SharingStarted.Eagerly, false)

  /**
   * Se il primo avvio e' gia' stato fatto. `null` finche' non si sa.
   *
   * Tre stati e non due: il default compilato di [PampaSettings] dice "non fatto", e partire da
   * quello vorrebbe dire un lampo di benvenuto a ogni apertura per chi l'app ce l'ha da mesi.
   */
  val onboardingDone: StateFlow<Boolean?> = settingsStore.settings
    .map { it.onboardingDone }
    .stateIn(viewModelScope, SharingStarted.Eagerly, null)

  fun completeOnboarding() {
    viewModelScope.launch { settingsStore.setOnboardingDone(true) }
  }

  /**
   * Cosa portava un intent arrivato da fuori, e cosa deve fare la navigazione di conseguenza.
   *
   * Prima la condivisione, poi il QR del server: un intent di SEND non e' un link, e un link
   * `pampanotes://endpoint` non e' un file. [ImportRequest.fromIntent] sa gia' distinguere.
   */
  /**
   * Recupera eventuali passaggi al wizard salvati su disco (`filesDir/pending-imports`) sopravvissuti
   * a una morte del processo fra `ShareInActivity` e `MainActivity`.
   */
  fun hasPendingImport(): Boolean = importRequests.hasPending()

  val isImportRunning: StateFlow<Boolean> = importRequests.isRunning

  fun prepareImportForPaneMove() {
    importRequests.transferInFlightForPaneMove()
  }

  fun recoverPersistedImports(): Boolean {
    if (!importRequests.hasPending()) {
      dev.pampa.pampanotes.ui.sharein.ShareInSaver.loadPersistedPendingImports(appContext)
        .forEach { importRequests.offer(it) }
    }
    return importRequests.hasPending()
  }

  fun onIntent(intent: Intent): IntentOutcome {
    // Wave B · Le scorciatoie statiche dell'icona: valgono una volta, come l'intent di partenza.
    shortcutOutcome(intent.action)?.let { outcome ->
      intent.action = null
      return outcome
    }
    if (intent.action == ACTION_OPEN_PENDING_IMPORT) {
      // Handoff interno da ShareInActivity: la richiesta e' in memoria o su disco (`pending-imports`).
      intent.action = null
      return if (recoverPersistedImports()) IntentOutcome.Import else IntentOutcome.None
    }
    ImportRequest.fromIntent(intent)?.let { request ->
      importRequests.offer(request)
      return IntentOutcome.Import
    }
    parseEntityDeepLink(intent)?.let { return it }
    return onLinkIntent(intent) ?: IntentOutcome.None
  }

  /**
   * Deep link canonici F8.12 usati da «Cerca in Pampa» e da Aria:
   * - `pampanotes://note/{noteId}` (con opzionale `?tab=fonti|audio|text`)
   * - `pampanotes://session/{sessionId}`
   */
  private fun parseEntityDeepLink(intent: Intent): IntentOutcome? {
    val uri = intent.data ?: return null
    val outcome = entityDeepLinkOutcome(uri) ?: return null
    intent.data = null
    return outcome
  }

  /**
   * Un link di configurazione arrivato e non ancora confermato.
   *
   * Un link `pampanotes://sync` o `pampanotes://endpoint` dice all'app dove mandare le note o le
   * registrazioni. Qualunque pagina web, messaggio o QR puo' aprirne uno, e applicarlo senza
   * chiedere vorrebbe dire che un tocco su un link ricevuto da uno sconosciuto manda i propri
   * appunti al suo server. Quindi si ferma qui, la shell mostra l'indirizzo, e si applica solo con
   * «Collega». Per il QR del proprio computer e' un tocco in piu', ed e' il tocco giusto.
   */
  private val _pendingLink = MutableStateFlow<PendingLink?>(null)
  val pendingLink: StateFlow<PendingLink?> = _pendingLink.asStateFlow()

  /** I link confermati e applicati: la shell apre la pagina giusta e lo dice. */
  private val _linkApplied = MutableSharedFlow<IntentOutcome>(extraBufferCapacity = 4)
  val linkApplied: SharedFlow<IntentOutcome> = _linkApplied.asSharedFlow()

  /**
   * Solo i due link di configurazione, l'indice e il computer di casa. Il primo avvio passa da qui
   * e non da [onIntent]: chi inquadra il QR del companion mentre e' ancora al passo «Chi
   * trascrive» deve poterlo collegare subito, non dopo aver finito. Una condivisione invece aspetta
   * la shell: il wizard dell'import non ha dove aprirsi sopra il benvenuto.
   *
   * Il link non si applica: si mette da parte in [pendingLink] per la conferma.
   *
   * `null` se l'intent non e' un link nostro.
   */
  fun onLinkIntent(intent: Intent): IntentOutcome? {
    val pending = SyncLink.parse(intent.dataString)?.let { PendingLink.Sync(it) }
      ?: EndpointLink.parse(intent.dataString)?.let { PendingLink.Endpoint(it) }
      ?: return null
    // Il link vale una volta. Una rotazione ricrea l'Activity con lo stesso intent, e senza questo
    // ogni giro richiederebbe la stessa conferma sopra le impostazioni che nel frattempo sono cambiate.
    intent.data = null
    _pendingLink.value = pending
    return IntentOutcome.LinkPending
  }

  /** «Annulla»: il link se ne va senza aver toccato niente. */
  fun dismissPendingLink() {
    _pendingLink.value = null
  }

  /** «Collega»: adesso, e solo adesso, le impostazioni cambiano. */
  fun confirmPendingLink() {
    val pending = _pendingLink.value ?: return
    _pendingLink.value = null
    viewModelScope.launch {
      try {
        when (pending) {
          is PendingLink.Sync -> {
            val link = pending.link
            val enableSync = !link.token.isNullOrBlank()
            // B4 · La stessa strada del modulo della pagina Sincronizzazione: la sessione del server di prima
            // si chiude prima di scrivere il nuovo, e il sync periodico segue l'accesso che resta. Con un
            // codice il link dice tutto quello che serve: confermarlo e poi dover trovare l'interruttore da
            // soli era un collegamento che non collegava niente.
            accountSignIn.applySyncServerConfig(
              url = link.url,
              token = link.token,
              deviceName = link.name,
              enable = if (enableSync) true else null,
            )
            _linkApplied.emit(IntentOutcome.SyncLinked(link.url))
          }
          is PendingLink.Endpoint -> {
            val link = pending.link
            // Il modello resta quello che c'era: il QR dice dove sta il server, non quale modello usare.
            // Anche quando il token e' nullo: il QR e' la verita' su quel server, e un token vecchio
            // rimasto dentro farebbe rispondere 401 a un server che non ne vuole.
            settingsStore.saveEndpointConfig(
              url = link.url,
              remoteUrl = link.remoteUrl.orEmpty(),
              name = "",
              model = settings.value.endpointModel,
              token = link.token,
              replaceToken = true,
              preferredProvider = TranscriptionProviderId.CUSTOM,
            )
            // Un computer appena installato non e' di nessuno, e il suo QR porta il codice per
            // diventare di questo account: senza, risponderebbe 401 al biglietto a ogni lezione.
            // Qualche secondo al massimo (il companion chiede all'indice), poi la scheda lo dice.
            val bound = link.bindCode?.let { code ->
              withTimeoutOrNull(BIND_TIMEOUT_MS) { binder.bind(listOfNotNull(link.url, link.remoteUrl), code) }
                ?: CompanionBindResult.Unreachable("tempo scaduto")
            }
            // Sono i setter di chi scrive a mano: il computer e' sporco, e sale all'account adesso,
            // cosi' gli altri dispositivi lo trovano ricollegato senza rifare il QR.
            if (settings.value.syncEnabled) scheduler.syncNow()
            _linkApplied.emit(IntentOutcome.EndpointLinked(link.url, bound))
          }
        }
      } catch (_: VaultException) {
        _linkApplied.emit(IntentOutcome.LinkFailed)
      }
    }
  }

  /** Dal selettore file, o da "importa in questa nota" (dove gli URI arrivano subito dopo). */
  fun onFilesPicked(uris: List<Uri>, intoNoteId: String?) {
    if (uris.isEmpty() && intoNoteId != null) {
      // La nota di destinazione arriva prima del selettore: si ricorda per la chiamata successiva.
      pendingNoteId = intoNoteId
      return
    }
    importRequests.offer(
      ImportRequest(uris = uris, intoNoteId = intoNoteId ?: pendingNoteId, intoFolderId = pendingFolderId, preferPersonal = pendingPersonal),
    )
    pendingNoteId = null
    pendingFolderId = null
    pendingPersonal = false
  }

  /**
   * «Importa» da dentro una cartella di Registrazioni: la cartella arriva prima del selettore, come
   * la nota di [onFilesPicked], e il wizard la trova gia' scelta.
   */
  fun onPickIntoFolder(folderId: String) {
    pendingNoteId = null
    pendingFolderId = folderId
    pendingPersonal = false
  }

  /**
   * «Importa» dalla scheda Registrazioni quando le cartelle sono piu' d'una: il wizard le mostra
   * tutte, ma parte da una di Registrazioni invece che dalla prima materia.
   */
  fun onPickPersonal() {
    pendingNoteId = null
    pendingFolderId = null
    pendingPersonal = true
  }

  /**
   * Il selettore e' tornato senza file. Se era partito da «importa in questa nota», la nota
   * ricordata se ne va: altrimenti il prossimo import dal tasto generale finirebbe in quella nota,
   * senza che nessuno l'abbia chiesto.
   */
  fun onPickerCancelled() {
    pendingNoteId = null
    pendingFolderId = null
    pendingPersonal = false
  }

  private var pendingNoteId: String? = null
  private var pendingFolderId: String? = null
  private var pendingPersonal: Boolean = false

  companion object {
    const val ACTION_OPEN_PENDING_IMPORT = "dev.pampa.pampanotes.OPEN_PENDING_IMPORT"

    /** Wave B · Le azioni delle scorciatoie statiche (`res/xml/shortcuts.xml`). */
    const val ACTION_SHORTCUT_RECORD = "dev.pampa.pampanotes.action.SHORTCUT_RECORD"
    const val ACTION_SHORTCUT_IMPORT = "dev.pampa.pampanotes.action.SHORTCUT_IMPORT"
    const val ACTION_SHORTCUT_SEARCH = "dev.pampa.pampanotes.action.SHORTCUT_SEARCH"
    private const val BIND_TIMEOUT_MS = 30_000L
  }
}

/** Cosa ha trovato [MainViewModel.onIntent], e quindi dove deve andare la navigazione. */
sealed interface IntentOutcome {
  /** Roba da importare: si apre il wizard. */
  data object Import : IntentOutcome

  /** Un link di configurazione, messo da parte in attesa della conferma. */
  data object LinkPending : IntentOutcome

  /**
   * Il QR del server companion, confermato: le impostazioni sono salvate, si apre la pagina dei servizi.
   *
   * @param bound com'e' andato il collegamento all'account, se il QR portava il codice; `null` se no.
   */
  data class EndpointLinked(val url: String, val bound: CompanionBindResult? = null) : IntentOutcome

  /** Il link dell'indice in cloud, confermato: si apre la pagina Sincronizzazione. */
  data class SyncLinked(val url: String) : IntentOutcome

  /** Il salvataggio sicuro del token nel link e' fallito: la configurazione precedente resta intatta. */
  data object LinkFailed : IntentOutcome

  /** Deep link `pampanotes://note/{noteId}` da «Cerca in Pampa» o da Aria. */
  data class OpenNote(val noteId: String, val tab: String? = null) : IntentOutcome

  /**
   * Deep link `pampanotes://session/{sessionId}` da «Cerca in Pampa» o da Aria. B5: con `?at=<ms>` il
   * lettore si prepara a quel momento, con `?q=<testo>` anche la ricerca dentro la sessione.
   */
  data class OpenSession(val sessionId: String, val atMs: Long? = null, val query: String? = null) : IntentOutcome

  /**
   * Wave B · Una scorciatoia statica dell'icona dell'app (tenendola premuta): «Registra», «Importa», «Cerca». La shell
   * porta direttamente all'azione: il registratore, il selettore dei file, la ricerca.
   */
  data class Shortcut(val action: ShortcutAction) : IntentOutcome

  /** Niente di nostro: si lascia alla navigazione, che magari ci riconosce una rotta. */
  data object None : IntentOutcome
}

/** Wave B · Le tre scorciatoie statiche. */
enum class ShortcutAction { RECORD, IMPORT, SEARCH }

/** L'azione di una scorciatoia statica, o null per qualunque altra azione. Pura. */
internal fun shortcutOutcome(action: String?): IntentOutcome.Shortcut? = when (action) {
  MainViewModel.ACTION_SHORTCUT_RECORD -> IntentOutcome.Shortcut(ShortcutAction.RECORD)
  MainViewModel.ACTION_SHORTCUT_IMPORT -> IntentOutcome.Shortcut(ShortcutAction.IMPORT)
  MainViewModel.ACTION_SHORTCUT_SEARCH -> IntentOutcome.Shortcut(ShortcutAction.SEARCH)
  else -> null
}

/**
 * I deep link delle entita' (`pampanotes://note/<id>?tab=…`, `pampanotes://session/<id>?at=<ms>&q=<testo>`), come
 * li scrivono «Cerca in Pampa», Aria e le notifiche. Null per tutto il resto (anche i link di configurazione, che
 * hanno la loro strada con la conferma). `at` vale solo se e' un numero non negativo; `q` solo se non e' vuoto.
 */
internal fun entityDeepLinkOutcome(uri: android.net.Uri): IntentOutcome? {
  if (!uri.scheme.equals("pampanotes", ignoreCase = true)) return null
  val id = uri.pathSegments.firstOrNull()?.takeIf { it.isNotBlank() } ?: return null
  return when (uri.host?.lowercase()) {
    "note" -> IntentOutcome.OpenNote(noteId = id, tab = uri.getQueryParameter("tab")?.takeIf { it.isNotBlank() })
    "session" -> IntentOutcome.OpenSession(
      sessionId = id,
      atMs = uri.getQueryParameter("at")?.toLongOrNull()?.takeIf { it >= 0L },
      query = uri.getQueryParameter("q")?.trim()?.takeIf { it.isNotEmpty() },
    )
    else -> null
  }
}

/** Un link di configurazione in attesa di «Collega». */
sealed interface PendingLink {
  /** L'indirizzo che si mostra: e' quello che l'utente deve riconoscere prima di dire si'. */
  val url: String

  data class Sync(val link: SyncLink) : PendingLink {
    override val url: String get() = link.url
  }

  data class Endpoint(val link: EndpointLink) : PendingLink {
    override val url: String get() = link.url
  }
}
