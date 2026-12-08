package dev.pampa.pampanotes.ui

import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.security.FluidAppLock
import dev.antigravity.fluidengine.storage.EngineSettingsStore
import dev.antigravity.fluidengine.vault.VaultException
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
  val appLock: FluidAppLock,
  val recordingsLock: RecordingsLockState,
  val voiceRecorder: VoiceRecorderController,
) : ViewModel() {

  /** Il tema: parte dall'ultimo valore noto su disco (F8.72) per evitare lampi al primo fotogramma. */
  val engineSettings: StateFlow<EngineSettings> = engineSettingsStore.settings
    .stateIn(viewModelScope, SharingStarted.Eagerly, engineSettingsStore.lastKnown() ?: EngineSettings())

  val settings: StateFlow<PampaSettings> = settingsStore.settings
    .stateIn(viewModelScope, SharingStarted.Eagerly, PampaSettings())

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
    if (!uri.scheme.equals("pampanotes", ignoreCase = true)) return null
    val id = uri.pathSegments.firstOrNull()?.takeIf { it.isNotBlank() } ?: return null
    return when (uri.host?.lowercase()) {
      "note" -> {
        val tab = uri.getQueryParameter("tab")?.takeIf { it.isNotBlank() }
        intent.data = null
        IntentOutcome.OpenNote(noteId = id, tab = tab)
      }
      "session" -> {
        intent.data = null
        IntentOutcome.OpenSession(sessionId = id)
      }
      else -> null
    }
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
            settingsStore.saveSyncConfig(
              url = link.url,
              token = link.token,
              deviceName = link.name,
              enable = if (enableSync) true else null,
            )
            // Con un codice il link dice tutto quello che serve: confermarlo e poi dover trovare
            // l'interruttore da soli era un collegamento che non collegava niente.
            if (enableSync) {
              scheduler.setPeriodicSync(true)
              scheduler.syncNow(force = true)
            }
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

  /** Deep link `pampanotes://session/{sessionId}` da «Cerca in Pampa» o da Aria. */
  data class OpenSession(val sessionId: String) : IntentOutcome

  /** Niente di nostro: si lascia alla navigazione, che magari ci riconosce una rotta. */
  data object None : IntentOutcome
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
