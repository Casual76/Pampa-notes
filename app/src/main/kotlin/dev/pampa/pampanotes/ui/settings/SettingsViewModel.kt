package dev.pampa.pampanotes.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.antigravity.fluidengine.ai.keys.AiKeyStore
import dev.antigravity.fluidengine.ai.keys.AiSettingsStore
import dev.antigravity.fluidengine.ai.provider.ProviderId
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.foundation.audio.FluidRecordingQuality
import dev.antigravity.fluidengine.security.FluidAppLock
import dev.antigravity.fluidengine.storage.EngineSettingsStore
import dev.antigravity.fluidengine.vault.VaultException
import dev.pampa.pampanotes.security.RecordingsLockState
import dev.pampa.pampanotes.core.export.ExportOptions
import dev.pampa.pampanotes.core.export.ExportOptionsCodec
import dev.pampa.pampanotes.core.refinement.RefinementService
import dev.pampa.pampanotes.core.repo.TranscriptionRepository
import dev.pampa.pampanotes.core.settings.PampaSettings
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import dev.pampa.pampanotes.core.settings.TranscriptionProviderId
import dev.pampa.pampanotes.core.transcription.CompanionSaveResult
import dev.pampa.pampanotes.core.transcription.CompanionSettings
import dev.pampa.pampanotes.core.transcription.CompanionSettingsApi
import dev.pampa.pampanotes.core.transcription.CompanionStatus
import dev.pampa.pampanotes.core.transcription.EndpointHealth
import dev.pampa.pampanotes.core.transcription.VramEstimate
import dev.pampa.pampanotes.core.transcription.EndpointResolver
import dev.pampa.pampanotes.core.transcription.GroqWhisperProvider
import dev.pampa.pampanotes.core.transcription.OpenAiCompatProvider
import dev.pampa.pampanotes.core.transcription.TranscriptionError
import dev.pampa.pampanotes.core.transcription.TranscriptionHttp
import dev.pampa.pampanotes.ui.onboarding.OnboardingDrafts
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Com'e' andata l'ultima verifica di una chiave o di un indirizzo. */
sealed interface CheckState {
  data object Idle : CheckState
  data object Running : CheckState

  /**
   * Andata bene.
   *
   * @param detail il modello scelto, per Groq.
   * @param latencyMs e [modelCount] per un endpoint: le parole attorno ai numeri le mette la UI,
   *   perche' scriverle qui vorrebbe dire scriverle in una lingua sola.
   */
  data class Ok(val detail: String = "", val latencyMs: Long = 0, val modelCount: Int = 0) : CheckState

  data class Failed(val reason: String) : CheckState
}

data class ServicesUiState(
  val groqKeyPresent: Boolean = false,
  val groqVerified: Boolean = false,
  val groqModels: List<String> = emptyList(),
  val groqCheck: CheckState = CheckState.Idle,
  val openRouterKeyPresent: Boolean = false,
  val openRouterModels: List<String> = emptyList(),
  val openRouterCheck: CheckState = CheckState.Idle,
  val mistralKeyPresent: Boolean = false,
  val mistralCheck: CheckState = CheckState.Idle,
  val endpointCheck: CheckState = CheckState.Idle,
  val endpointModels: List<String> = emptyList(),
  /** I modelli di chat che Groq dichiara, fra cui scegliere quello del raffinamento. */
  val refinementModels: List<String> = emptyList(),
  /** Quello che «automatico» sceglierebbe oggi, per dirlo invece di farlo indovinare. */
  val refinementAuto: String? = null,
)

/**
 * La memoria video del computer di casa, com'e' e come la si sta cambiando.
 *
 * @param draft le impostazioni come l'utente le sta scegliendo; si confrontano con quelle di
 *   [status] per sapere se c'e' qualcosa da salvare.
 * @param preview la stima del companion per [draft], prima di salvare. Null finche' non arriva, o se
 *   il companion non sa farla: allora vale quella di [status].
 */
data class CompanionUiState(
  val loading: Boolean = false,
  val status: CompanionStatus? = null,
  val draft: CompanionSettings? = null,
  val preview: VramEstimate? = null,
  val saving: Boolean = false,
  val saveResult: CompanionSaveResult? = null,
) {
  val saved: CompanionSettings? get() = (status as? CompanionStatus.Ready)?.settings
  val dirty: Boolean get() = draft != null && draft != saved

  /** La stima da mostrare: quella delle scelte fatte adesso, se c'e', altrimenti quella del companion. */
  val shownEstimate: VramEstimate? get() = preview ?: (status as? CompanionStatus.Ready)?.vram
}

@HiltViewModel
class SettingsViewModel @Inject constructor(
  private val engineSettingsStore: EngineSettingsStore,
  private val settingsStore: PampaSettingsStore,
  private val keys: AiKeyStore,
  private val aiSettings: AiSettingsStore,
  private val http: TranscriptionHttp,
  private val resolver: EndpointResolver,
  private val scheduler: dev.pampa.pampanotes.work.WorkScheduler,
  private val computerAuth: dev.pampa.pampanotes.core.transcription.ComputerAuth,
  private val companionApi: CompanionSettingsApi,
  private val transcription: TranscriptionRepository,
  private val cloudCredentials: dev.pampa.pampanotes.core.transcription.CloudCredentials,
  private val alignment: dev.pampa.pampanotes.work.AlignmentScheduler,
  val appLock: FluidAppLock,
  val recordingsLock: RecordingsLockState,
  /** B5 · Per `Flags.Refinement`; null nei test, dove il raffinamento resta acceso come di serie. */
  private val remoteConfig: dev.antigravity.fluidengine.config.EngineRemoteConfig? = null,
) : ViewModel() {
  private val cloudSetup = dev.pampa.pampanotes.core.transcription.CloudSetupMetadata(http)

  companion object {
    /** In [CheckState.Ok.detail] per un endpoint: da quale strada e' arrivata la risposta. */
    const val ENDPOINT_VIA_LAN = "lan"
    const val ENDPOINT_VIA_REMOTE = "remote"
  }

  val engineSettings: StateFlow<EngineSettings> = engineSettingsStore.settings
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), engineSettingsStore.lastKnown() ?: EngineSettings())

  /** B5 · Spento da remoto (`Flags.Refinement`), la sezione Raffinamento non lascia accendere niente. */
  val refinementAvailable: StateFlow<Boolean> =
    (remoteConfig?.flag(dev.pampa.pampanotes.Flags.Refinement) ?: kotlinx.coroutines.flow.flowOf(dev.pampa.pampanotes.Flags.Refinement.default))
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), dev.pampa.pampanotes.Flags.Refinement.default)

  /** B5 · `Flags.Refinement` adesso, dall'ultima copia del manifest; senza, il default della build. */
  private suspend fun refinementEnabledNow(): Boolean {
    val config = remoteConfig ?: return dev.pampa.pampanotes.Flags.Refinement.default
    return try {
      config.current().isEnabled(dev.pampa.pampanotes.Flags.Refinement)
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      dev.pampa.pampanotes.Flags.Refinement.default
    }
  }

  /** B5 · «Colore della materia anche col tema condiviso». */
  fun setSubjectAccentOverride(enabled: Boolean) {
    viewModelScope.launch { settingsStore.setSubjectAccentOverride(enabled) }
  }

  val appearanceOrigin: StateFlow<dev.antigravity.fluidengine.foundation.EngineAppearanceOrigin?> =
    engineSettingsStore.appearanceOrigin
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

  val settings: StateFlow<PampaSettings> = settingsStore.settings
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PampaSettings())

  /**
   * Le opzioni con cui si esportera' la prossima volta.
   *
   * Vivono nelle preferenze e non in un preset del database: sono una preferenza dell'utente, non
   * un oggetto che si crea, si nomina e si cancella.
   */
  val exportDefaults: StateFlow<ExportOptions> = settingsStore.settings
    .map { ExportOptionsCodec.decode(it.exportDefaultsJson) }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ExportOptions())

  private val _services = MutableStateFlow(ServicesUiState())
  val services: StateFlow<ServicesUiState> = _services.asStateFlow()

  init {
    viewModelScope.launch {
      cloudCredentials.changes.collect {
        _services.update { it.copy(mistralKeyPresent = cloudCredentials.key("mistral") != null) }
      }
    }
    viewModelScope.launch {
      keys.states.collect { states ->
        val groq = states[ProviderId.GROQ]
        _services.update { it.copy(groqKeyPresent = groq?.present == true, groqVerified = groq?.verified == true,
          openRouterKeyPresent = states[ProviderId.OPENROUTER]?.present == true) }
      }
    }
  }

  // --- Aspetto ---
  /**
   * L'aspetto e' la sezione dell'engine, che consegna le impostazioni intere e nuove: tema, nero pieno,
   * accento (marchio o colori di sistema) e vibrazione, con le regole fra loro (`FluidAppearance`) che
   * qui non si riscrivono. Le preferenze salvate non cambiano formato.
   */
  fun setEngineSettings(shown: EngineSettings, next: EngineSettings) = viewModelScope.launch {
    engineSettingsStore.updateFromApp(shown, next)
  }

  fun followSharedAppearance() = viewModelScope.launch { engineSettingsStore.followShared() }

  // --- Groq ---
  /**
   * Salva la chiave e la prova subito.
   *
   * Provarla adesso e non alla prima trascrizione: scoprire che la chiave e' sbagliata dopo aver
   * aspettato la decodifica di un'ora di audio e' il momento peggiore in cui scoprirlo.
   */
  private var groqLoad: Job? = null
  fun saveGroqKey(key: String) = checkGroq(store = key)

  /** Prova la chiave di Groq; con [store] prima la salva (`null`: e' gia' salvata, si prova e basta). */
  private fun checkGroq(store: String?) {
    groqLoad?.cancel()
    groqLoad = viewModelScope.launch {
      _services.update { it.copy(groqCheck = CheckState.Running) }
      try {
        if (store != null) {
          val previousKey = keys.key(ProviderId.GROQ)
          keys.set(ProviderId.GROQ, store)
          if (previousKey != store.trim() && transcription.queuedCount("groq") > 0) scheduler.wake("groq")
        }
        val stored = keys.key(ProviderId.GROQ) ?: throw TranscriptionError.Unauthorized("Missing Groq key")
        val whisper = cloudSetup.groq(stored)
        // Il default dell'engine e' whisper-large-v3; qui vogliamo il turbo, che costa meno
        // secondi di quota a parita' di risultato su una lezione.
        val picked = settingsStore.current().groqTranscriptionModel
        keys.markVerified(ProviderId.GROQ, System.currentTimeMillis())
        if (picked !in whisper) {
          _services.update { it.copy(groqModels = whisper, groqCheck = CheckState.Failed("unknown_model")) }
          return@launch
        }
        aiSettings.setSttModel(ProviderId.GROQ, picked)
        _services.update {
          // Il modello *scelto*, non il primo dell'elenco: e' quello che verra' usato davvero, e
          // mostrarne un altro fa credere che la preferenza non sia stata applicata.
          it.copy(groqModels = whisper, groqCheck = CheckState.Ok(picked.orEmpty()))
        }
      } catch (cancel: kotlinx.coroutines.CancellationException) {
        throw cancel
      } catch (_: VaultException) {
        _services.update { it.copy(groqCheck = CheckState.Failed("vault_unavailable")) }
      } catch (error: Exception) {
        _services.update { it.copy(groqCheck = CheckState.Failed(TranscriptionError.from(error).code)) }
      }
    }
  }

  fun clearGroqKey() {
    groqLoad?.cancel()
    viewModelScope.launch {
      keys.set(ProviderId.GROQ, null)
      _services.update { it.copy(groqModels = emptyList(), groqCheck = CheckState.Idle) }
    }
  }

  // --- OpenRouter: dedicated transcription catalogue, separate from the engine chat catalogue. ---
  private var openRouterLoad: Job? = null

  fun saveOpenRouterKey(key: String) {
    openRouterLoad?.cancel()
    openRouterLoad = viewModelScope.launch {
      _services.update { it.copy(openRouterModels = emptyList(), openRouterCheck = CheckState.Running) }
      try {
        val previousKey = keys.key(ProviderId.OPENROUTER)
        keys.set(ProviderId.OPENROUTER, key)
        if (previousKey != key.trim() && transcription.queuedCount("openrouter") > 0) scheduler.wake("openrouter")
        fetchOpenRouterModels()
      } catch (_: VaultException) {
        _services.update { it.copy(openRouterCheck = CheckState.Failed("vault_unavailable")) }
      } catch (error: Exception) {
        if (error is kotlinx.coroutines.CancellationException) throw error
        _services.update { it.copy(openRouterCheck = CheckState.Failed(TranscriptionError.from(error).code)) }
      }
    }
  }

  fun loadOpenRouterModels() {
    if (openRouterLoad?.isActive == true) return
    openRouterLoad = viewModelScope.launch {
      _services.update { it.copy(openRouterCheck = CheckState.Running) }
      try {
        fetchOpenRouterModels()
      } catch (error: Exception) {
        if (error is kotlinx.coroutines.CancellationException) throw error
        _services.update { it.copy(openRouterCheck = CheckState.Failed(TranscriptionError.from(error).code)) }
      }
    }
  }

  private suspend fun fetchOpenRouterModels() {
    val key = keys.key(ProviderId.OPENROUTER)
    if (key == null) {
      // Se la chiave risulta ancora presente nello stato, AiKeyStore.key() l'ha conservata per un
      // errore passeggero del Keystore (Unavailable / NeedsAuthentication), non per chiave assente.
      if (keys.currentStates()[ProviderId.OPENROUTER]?.present == true) {
        _services.update { it.copy(openRouterCheck = CheckState.Failed("vault_unavailable")) }
        return
      }
      throw TranscriptionError.Unauthorized("Missing OpenRouter key")
    }
    val models = cloudSetup.openRouter(key)
    if (models.isEmpty()) throw TranscriptionError.UnknownModel("", "No transcription models")
    keys.markVerified(ProviderId.OPENROUTER, System.currentTimeMillis())
    val saved = settingsStore.current().openRouterTranscriptionModel
    if (saved.isBlank()) settingsStore.setOpenRouterTranscriptionModel(models.first())
    _services.update { it.copy(openRouterModels = models, openRouterCheck =
      if (saved.isNotBlank() && saved !in models) CheckState.Failed("unknown_model") else CheckState.Ok(modelCount = models.size)) }
  }

  fun setOpenRouterModel(model: String) = viewModelScope.launch {
    if (model in services.value.openRouterModels) {
      settingsStore.setOpenRouterTranscriptionModel(model)
      _services.update { it.copy(openRouterCheck = CheckState.Ok(modelCount = it.openRouterModels.size)) }
    }
  }

  fun clearOpenRouterKey() {
    openRouterLoad?.cancel()
    viewModelScope.launch {
      keys.set(ProviderId.OPENROUTER, null)
      _services.update { it.copy(openRouterModels = emptyList(), openRouterCheck = CheckState.Idle) }
    }
  }

  private var mistralCheck: Job? = null
  fun saveMistralKey(key: String) = checkMistral(store = key)

  /** Prova la chiave di Mistral; con [store] prima la salva (`null`: e' gia' salvata, si prova e basta). */
  private fun checkMistral(store: String?) {
    mistralCheck?.cancel()
    mistralCheck = viewModelScope.launch {
      _services.update { it.copy(mistralCheck = CheckState.Running) }
      try {
        if (store != null) {
          val previousKey = cloudCredentials.key("mistral")
          cloudCredentials.saveMistral(store)
          if (previousKey != store.trim() && transcription.queuedCount("mistral") > 0) scheduler.wake("mistral")
        }
        val stored = cloudCredentials.key("mistral") ?: throw TranscriptionError.Unauthorized("Missing Mistral key")
        val health = cloudSetup.mistral(stored)
        _services.update { it.copy(mistralCheck = CheckState.Ok(modelCount = health.models.size)) }
      } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
      catch (_: VaultException) { _services.update { it.copy(mistralCheck = CheckState.Failed("vault_unavailable")) } }
      catch (error: Exception) { _services.update { it.copy(mistralCheck = CheckState.Failed(TranscriptionError.from(error).code)) } }
    }
  }
  fun clearMistralKey() {
    mistralCheck?.cancel()
    viewModelScope.launch {
      cloudCredentials.saveMistral("")
      _services.update { it.copy(mistralCheck = CheckState.Idle) }
    }
  }
  fun setMistralModel(model: String) = viewModelScope.launch { settingsStore.setMistralTranscriptionModel(model) }
  fun setGroqModel(model: String) = viewModelScope.launch { settingsStore.setGroqTranscriptionModel(model) }

  /**
   * Wave B · La chiave del servizio cloud [provider], salvata e provata: la strada di «Verifica» nel primo avvio, col
   * servizio detto esplicitamente (prima un servizio non riconosciuto finiva nella chiave di Groq). Il computer di casa
   * non ha una chiave: niente.
   */
  fun saveCloudKey(provider: TranscriptionProviderId, key: String) {
    when (provider) {
      TranscriptionProviderId.GROQ -> saveGroqKey(key)
      TranscriptionProviderId.OPENROUTER -> saveOpenRouterKey(key)
      TranscriptionProviderId.MISTRAL -> saveMistralKey(key)
      TranscriptionProviderId.CUSTOM -> Unit
    }
  }

  /**
   * Wave B · Il primo avvio che lascia «Chi trascrive» (o finisce): quello che e' scritto nei campi si salva **davvero**,
   * e [onResult] dice se e' andato. Un errore del Keystore ([VaultException]) — o di DataStore — dice `false`, segna
   * l'errore sulla riga che lo riguarda, e il benvenuto resta aperto invece di chiudersi perdendo la chiave o il token
   * in silenzio. Scritta una chiave, la verifica (modelli, quota) parte come da Impostazioni, ma non si aspetta: per
   * andare avanti conta che sia stata salvata.
   */
  fun saveOnboardingDrafts(drafts: OnboardingDrafts, onResult: (Boolean) -> Unit) = viewModelScope.launch {
    var saved = true
    drafts.endpoint?.let { endpoint ->
      try {
        val current = settingsStore.current()
        settingsStore.saveEndpointConfig(
          url = endpoint.url,
          remoteUrl = endpoint.remoteUrl,
          name = current.endpointName,
          model = current.endpointModel,
          token = endpoint.token.takeIf { it.isNotBlank() },
          replaceToken = false,
        )
        shareEndpointWithAccount()
      } catch (cancel: kotlinx.coroutines.CancellationException) {
        throw cancel
      } catch (error: Exception) {
        val code = if (error is VaultException) "vault_unavailable" else TranscriptionError.from(error).code
        _services.update { it.copy(endpointCheck = CheckState.Failed(code)) }
        saved = false
      }
    }
    drafts.cloudKey?.let { draft ->
      if (storeCloudKey(draft.provider, draft.key)) verifyStoredKey(draft.provider) else saved = false
    }
    onResult(saved)
  }

  /** Scrive la chiave di [provider] e basta (la prova [verifyStoredKey]); `false` se non e' finita nel Keystore. */
  private suspend fun storeCloudKey(provider: TranscriptionProviderId, key: String): Boolean = try {
    val previous = when (provider) {
      TranscriptionProviderId.GROQ -> keys.key(ProviderId.GROQ).also { keys.set(ProviderId.GROQ, key) }
      TranscriptionProviderId.OPENROUTER -> keys.key(ProviderId.OPENROUTER).also { keys.set(ProviderId.OPENROUTER, key) }
      TranscriptionProviderId.MISTRAL -> cloudCredentials.key("mistral").also { cloudCredentials.saveMistral(key) }
      TranscriptionProviderId.CUSTOM -> throw IllegalArgumentException("The home computer has no cloud key")
    }
    if (previous != key.trim() && transcription.queuedCount(provider.id) > 0) scheduler.wake(provider.id)
    true
  } catch (cancel: kotlinx.coroutines.CancellationException) {
    throw cancel
  } catch (error: Exception) {
    val failed = CheckState.Failed(if (error is VaultException) "vault_unavailable" else TranscriptionError.from(error).code)
    _services.update {
      when (provider) {
        TranscriptionProviderId.GROQ -> it.copy(groqCheck = failed)
        TranscriptionProviderId.OPENROUTER -> it.copy(openRouterCheck = failed)
        TranscriptionProviderId.MISTRAL -> it.copy(mistralCheck = failed)
        TranscriptionProviderId.CUSTOM -> it
      }
    }
    false
  }

  /** La verifica di una chiave appena salvata, senza riscriverla. */
  private fun verifyStoredKey(provider: TranscriptionProviderId) {
    when (provider) {
      TranscriptionProviderId.GROQ -> checkGroq(store = null)
      TranscriptionProviderId.OPENROUTER -> loadOpenRouterModels()
      TranscriptionProviderId.MISTRAL -> checkMistral(store = null)
      TranscriptionProviderId.CUSTOM -> Unit
    }
  }

  // --- Server personale ---
  fun setEndpoint(url: String, model: String) = viewModelScope.launch {
    // Il nome resta quello che c'e' (arriva dall'account): riscriverlo vuoto sarebbe una modifica,
    // e salirebbe all'account come se l'utente l'avesse cancellato.
    settingsStore.setEndpoint(url, name = settingsStore.current().endpointName, model = model)
  }

  /**
   * I tre campi del computer come li ha lasciati chi li ha scritti, in un colpo solo: dal primo
   * avvio quando si va avanti senza aver premuto «Prova». Un token vuoto lascia quello di prima.
   */
  fun saveEndpoint(
    url: String,
    remoteUrl: String,
    token: String,
    onResult: (Boolean) -> Unit = {},
  ) = viewModelScope.launch {
    val current = settingsStore.current()
    try {
      settingsStore.saveEndpointConfig(
        url = url,
        remoteUrl = remoteUrl,
        name = current.endpointName,
        model = current.endpointModel,
        token = token.takeIf { it.isNotBlank() },
        replaceToken = false,
      )
      shareEndpointWithAccount()
      onResult(true)
    } catch (_: VaultException) {
      _services.update { it.copy(endpointCheck = CheckState.Failed("vault_unavailable")) }
      onResult(false)
    }
  }

  /** Salva atomicamente indirizzi + token eventuale e solo se il salvataggio riesce lancia la verifica. */
  fun saveAndTestEndpoint(url: String, remoteUrl: String, token: String) = viewModelScope.launch {
    val current = settingsStore.current()
    try {
      settingsStore.saveEndpointConfig(
        url = url,
        remoteUrl = remoteUrl,
        name = current.endpointName,
        model = current.endpointModel,
        token = token.takeIf { it.isNotBlank() },
        replaceToken = false,
      )
    } catch (_: VaultException) {
      _services.update { it.copy(endpointCheck = CheckState.Failed("vault_unavailable")) }
      return@launch
    }
    testEndpoint(url, remoteUrl)
  }

  /**
   * Un computer appena cambiato sale all'account adesso, non fra sei ore: chi ricollega il PC sul
   * telefono e poi apre il tablet deve trovarlo gia' li'. `KEEP`: se un giro e' gia' in corso,
   * la modifica resta sporca e sale col prossimo.
   */
  private suspend fun shareEndpointWithAccount() {
    val settings = settingsStore.current()
    if (settings.syncEnabled && settings.endpointDirty) scheduler.syncNow()
  }

  fun setEndpointToken(token: String?) = viewModelScope.launch {
    try {
      settingsStore.setEndpointToken(token)
    } catch (_: VaultException) {
      _services.update { it.copy(endpointCheck = CheckState.Failed("vault_unavailable")) }
    }
  }
  fun setEndpointRemoteUrl(url: String) = viewModelScope.launch { settingsStore.setEndpointRemoteUrl(url) }

  /**
   * Prova i due indirizzi nell'ordine in cui li proverebbe una trascrizione — prima casa, con due
   * secondi di pazienza, poi Tailscale — e dice **quale** ha risposto: e' l'unico modo di sapere
   * se l'indirizzo di fuori funziona mentre si e' ancora a casa a configurarlo.
   */
  fun testEndpoint(lanUrl: String, remoteUrl: String) {
    viewModelScope.launch {
      if (lanUrl.isBlank() && remoteUrl.isBlank()) {
        _services.update { it.copy(endpointCheck = CheckState.Failed("empty")) }
        return@launch
      }
      _services.update { it.copy(endpointCheck = CheckState.Running) }
      // La cache del risolutore va buttata: chi preme «prova» ha appena cambiato qualcosa.
      resolver.invalidate()
      val endpoint = resolver.resolve(lanUrl, remoteUrl) ?: return@launch
      val provider = OpenAiCompatProvider(
        http = http,
        baseUrl = endpoint.url,
        // Le stesse credenziali di una trascrizione vera: il biglietto dell'account se c'e', il
        // codice altrimenti. Una prova che ne usa altre direbbe «funziona» a un lavoro che poi no.
        auth = computerAuth,
        readTimeoutMillis = 15_000,
      )
      val health: EndpointHealth = provider.health()
      _services.update {
        if (health.reachable) {
          it.copy(
            endpointModels = health.models,
            endpointCheck = CheckState.Ok(
              detail = if (endpoint.viaLan) ENDPOINT_VIA_LAN else ENDPOINT_VIA_REMOTE,
              latencyMs = health.latencyMs,
              modelCount = health.models.size,
            ),
          )
        } else {
          it.copy(endpointCheck = CheckState.Failed(health.detail ?: "network"))
        }
      }
      // Il computer ha risposto: una fila che lo aspettava parte adesso, non al suo prossimo
      // tentativo. Era il «Prova dice che funziona, ma le lezioni restano ferme» dopo un riavvio del
      // PC. `wake` non tocca un worker che sta gia' trascrivendo.
      if (health.reachable) {
        runCatching { alignment.onApplicationOrEndpointWake() }
        runCatching {
          if (transcription.queuedCount(OpenAiCompatProvider.ID) > 0) scheduler.wake(OpenAiCompatProvider.ID)
        }
      }
      // «Prova» viene subito dopo aver salvato i campi: a prova finita sono scritti di sicuro.
      shareEndpointWithAccount()
    }
  }

  // --- Trascrizione ---
  fun setPreferredProvider(provider: TranscriptionProviderId) = viewModelScope.launch {
    settingsStore.setPreferredProvider(provider)
  }

  /**
   * «Solo il computer di casa». Accesa, vale anche per quello che c'era gia': le trascrizioni in
   * fila o fallite per Groq passano al computer, e la sua coda si sveglia. Senza, una lezione accodata
   * un minuto prima finiva nel cloud lo stesso.
   */
  fun setCustomOnly(only: Boolean) = viewModelScope.launch {
    settingsStore.setCustomOnly(only)
    if (only && runCatching { transcription.moveCloudTranscriptionsToComputer() }.getOrDefault(0) > 0) {
      scheduler.kick(dev.pampa.pampanotes.core.transcription.OpenAiCompatProvider.ID)
    }
  }

  fun setLanguage(language: String) = viewModelScope.launch { settingsStore.setLanguage(language) }
  fun setVocabulary(text: String) = viewModelScope.launch { settingsStore.setVocabulary(text) }

  fun setRefinementPreset(preset: dev.pampa.pampanotes.core.settings.RefinementPreset) =
    viewModelScope.launch { settingsStore.setRefinementPreset(preset) }

  /** Vuoto vuol dire "scegli tu": lo risolve il repository leggendo il catalogo di Groq. */
  fun setRefinementModel(model: String) = viewModelScope.launch { settingsStore.setRefinementModel(model.trim()) }

  /**
   * I modelli fra cui scegliere, dal catalogo di Groq.
   *
   * Un elenco e non un campo di testo: un nome di modello scritto a mano e' un nome sbagliato
   * mezze volte, e l'errore arriva trenta secondi dopo, dal lavoro. Senza chiave l'elenco resta
   * vuoto e la pagina lo dice.
   */
  fun loadRefinementModels() {
    viewModelScope.launch {
      // B5 · Spento da remoto (`Flags.Refinement`): niente catalogo di Groq per una scelta che non vale.
      if (!refinementEnabledNow()) return@launch
      val key = keys.key(ProviderId.GROQ) ?: return@launch
      try {
        val body = http.getJson("${GroqWhisperProvider.BASE_URL}/models", mapOf("Authorization" to "Bearer $key"))
        val chat = dev.pampa.pampanotes.core.transcription.VerboseJson.parseModels(body)
          .filterNot {
            it.contains("whisper", ignoreCase = true) ||
              it.contains("tts", ignoreCase = true) ||
              RefinementService.isRetired(it)
          }
        _services.update { it.copy(refinementModels = chat, refinementAuto = RefinementService.pickModel(chat)) }
      } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
      catch (error: Exception) { _services.update { it.copy(groqCheck = CheckState.Failed(TranscriptionError.from(error).code)) } }
    }
  }
  fun setChunkMinutes(minutes: Int) = viewModelScope.launch { settingsStore.setChunkMinutes(minutes) }
  fun setGroqMaxUploadMb(mb: Int) = viewModelScope.launch { settingsStore.setGroqMaxUploadMb(mb) }

  /** I pezzi del computer di casa: null, il file intero. */
  fun setCustomMaxMinutes(minutes: Int?) = viewModelScope.launch { settingsStore.setCustomMaxMinutes(minutes) }

  fun setCustomChunkAuto(on: Boolean) = viewModelScope.launch { settingsStore.setCustomChunkAuto(on) }

  // --- Memoria video del computer di casa ---
  private val _companion = MutableStateFlow(CompanionUiState())
  val companionState: StateFlow<CompanionUiState> = _companion.asStateFlow()
  private var estimateJob: Job? = null

  /**
   * Chiede al computer come sta: scheda, stima, impostazioni. Si chiama entrando nella pagina, e
   * non prima: e' una richiesta di rete verso un PC che puo' essere spento, e la pagina Trascrizione
   * e' l'unico posto in cui la risposta serve.
   */
  fun loadCompanion() {
    if (_companion.value.loading) return
    viewModelScope.launch {
      _companion.update { it.copy(loading = true, saveResult = null) }
      val status = companionApi.status()
      _companion.update {
        CompanionUiState(status = status, draft = (status as? CompanionStatus.Ready)?.settings)
      }
    }
  }

  /**
   * Una scelta cambiata: si ricalcola la stima col companion, senza salvare.
   *
   * La richiesta prima si annulla: chi passa da «large-v3» a «small» passando per «medium» vuole la
   * stima di «small», e una risposta di «medium» arrivata tardi la coprirebbe.
   */
  fun updateCompanionDraft(transform: (CompanionSettings) -> CompanionSettings) {
    val current = _companion.value.draft ?: return
    val next = transform(current)
    if (next == current) return
    _companion.update { it.copy(draft = next, preview = null, saveResult = null) }
    estimateJob?.cancel()
    estimateJob = viewModelScope.launch {
      val estimate = if (next == _companion.value.saved) null else companionApi.estimate(next)
      _companion.update { if (it.draft == next) it.copy(preview = estimate) else it }
    }
  }

  fun saveCompanion() {
    val draft = _companion.value.draft ?: return
    viewModelScope.launch {
      _companion.update { it.copy(saving = true, saveResult = null) }
      val result = companionApi.save(draft)
      _companion.update { state ->
        val status = state.status
        if (result is CompanionSaveResult.Saved && status is CompanionStatus.Ready) {
          // Salvato: le scelte diventano quelle del computer, e la stima quella che ha rifatto lui.
          state.copy(
            saving = false,
            saveResult = result,
            status = status.copy(settings = draft, vram = result.estimate ?: state.preview ?: status.vram),
            preview = null,
          )
        } else {
          state.copy(saving = false, saveResult = result)
        }
      }
    }
  }
  fun setAutoTranscribe(enabled: Boolean) = viewModelScope.launch { settingsStore.setAutoTranscribeOnImport(enabled) }

  fun setSpeakerSeparation(mode: dev.pampa.pampanotes.core.settings.SpeakerSeparation) =
    viewModelScope.launch { settingsStore.setSpeakerSeparation(mode) }

  /** «Testo» pulito o fedele, per dispositivo: parte con ogni richiesta al computer che lo conosce. */
  fun setTranscriptMode(mode: dev.pampa.pampanotes.core.transcription.TranscriptMode) =
    viewModelScope.launch { settingsStore.setTranscriptMode(mode) }

  fun setRecordingQuality(quality: FluidRecordingQuality) =
    viewModelScope.launch { settingsStore.setRecordingQualityId(quality.id) }

  fun setRecordingTrimSilence(enabled: Boolean) =
    viewModelScope.launch { settingsStore.setRecordingTrimSilence(enabled) }

  fun setLockRecordingsSection(enabled: Boolean) = viewModelScope.launch {
    settingsStore.setLockRecordingsSection(enabled)
    if (enabled) recordingsLock.lock() else recordingsLock.unlock()
  }

  /** La cartella dove finiscono backup ed export. La sceglie anche il primo avvio. */
  fun setBackupFolder(uri: android.net.Uri) = viewModelScope.launch {
    settingsStore.setBackupFolderUri(uri.toString())
  }

  // --- Esportazione ---
  fun setExportDefaults(options: ExportOptions) = viewModelScope.launch {
    settingsStore.setExportDefaultsJson(ExportOptionsCodec.encode(options))
  }
}
