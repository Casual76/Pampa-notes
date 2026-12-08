package dev.pampa.pampanotes.ui.session

import dev.pampa.pampanotes.ui.cloudrelay.lookupFiles
import dev.pampa.pampanotes.ui.cloudrelay.relayMessage
import dev.pampa.pampanotes.core.relay.RelayRepository
import dev.pampa.pampanotes.core.relay.RelayKind
import dev.pampa.pampanotes.core.relay.RelayResult
import dev.pampa.pampanotes.core.archive.RelayUnavailable
import dev.pampa.pampanotes.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import dev.pampa.pampanotes.core.settings.LastListened
import dev.pampa.pampanotes.core.archive.ArchiveFetcher
import dev.pampa.pampanotes.ui.common.archiveRecoveryMessage
import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.pampa.pampanotes.core.db.AudioPartEntity
import dev.pampa.pampanotes.core.db.JobEntity
import dev.pampa.pampanotes.core.db.JobState
import dev.pampa.pampanotes.core.db.NoteEntity
import dev.pampa.pampanotes.core.db.SegmentEntity
import dev.pampa.pampanotes.core.db.SessionEntity
import dev.pampa.pampanotes.core.db.SessionWithParts
import dev.pampa.pampanotes.core.db.TranscriptEntity
import dev.pampa.pampanotes.core.db.JobType
import dev.pampa.pampanotes.core.repo.RawTranscripts
import dev.pampa.pampanotes.core.relay.RelayFileAvailability
import dev.pampa.pampanotes.core.repo.TranscribeOptions
import dev.pampa.pampanotes.core.db.TranscriptionRunEntity
import dev.pampa.pampanotes.core.repo.StatsRepository
import dev.pampa.pampanotes.core.stats.TranscriptionStats
import dev.pampa.pampanotes.core.stats.wordsPerMinute
import dev.pampa.pampanotes.core.files.AppFiles
import dev.pampa.pampanotes.core.files.FilesInUse
import dev.pampa.pampanotes.core.repo.FailedJobs
import dev.pampa.pampanotes.core.repo.FailureStanding
import kotlinx.coroutines.flow.distinctUntilChanged
import dev.antigravity.fluidengine.ai.keys.AiKeyStore
import dev.antigravity.fluidengine.ai.provider.ProviderId
import dev.pampa.pampanotes.core.repo.NoteRepository
import dev.pampa.pampanotes.core.repo.RefinementOptions
import dev.pampa.pampanotes.core.repo.RefinementRepository
import dev.pampa.pampanotes.core.settings.RefinementPreset
import dev.pampa.pampanotes.core.repo.SessionRepository
import dev.pampa.pampanotes.core.repo.TranscriptionRepository
import dev.pampa.pampanotes.core.transcription.RemoteTranscribing
import dev.pampa.pampanotes.core.transcription.TranscribeOverrides
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import dev.pampa.pampanotes.core.spending.CloudSpending
import dev.pampa.pampanotes.core.transcription.TranscriptionError
import dev.pampa.pampanotes.ui.cloudcost.CloudPreflightUiState
import dev.pampa.pampanotes.player.PlaybackCoordinator
import dev.pampa.pampanotes.player.PlayablePart
import dev.pampa.pampanotes.player.PlaybackState
import dev.pampa.pampanotes.player.SessionPlayer
import dev.pampa.pampanotes.work.WorkScheduler
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import dev.pampa.pampanotes.core.db.FolderEntity
import dev.pampa.pampanotes.core.repo.FolderRepository
import dev.pampa.pampanotes.core.playback.SilenceSkipper
import dev.pampa.pampanotes.core.transcription.SessionAssembler
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay

/**
 * Aperta dalla ricerca di tutte le note: la parola da scrivere nella ricerca della sessione, e il
 * momento in cui la si dice (null se la grezza non la contiene: si cerca e basta).
 */
data class SearchJump(val atMs: Long?, val query: String)

/**
 * B5 · Dove va il lettore quando la sessione si apre con un momento (`at`) e magari una parola (`q`).
 *
 * Su una trascrizione del cloud il momento della ricerca dell'app e' una stima, e si verifica cercando la
 * parola: se non si trova non si salta (meglio fermi all'inizio che in un punto a caso). Un momento
 * **esplicito** — scritto da chi ha fatto il deep link — vale invece da solo: se la parola c'e' vince il suo
 * momento, piu' preciso; se non c'e', si va comunque dove il link diceva.
 */
internal object SessionJumpTarget {
  fun resolve(atMs: Long, explicitAt: Boolean, verifyWithQuery: Boolean, queryMomentMs: Long?): Long? = when {
    !verifyWithQuery -> atMs
    queryMomentMs != null -> queryMomentMs
    explicitAt -> atMs
    else -> null
  }
}

/** Un salto di silenzio appena fatto, da dire per un attimo nel lettore: quanto, e quale (per ripeterlo). */
data class SkipNotice(val skippedMs: Long, val id: Long)

/** Cosa mostrare nel pannello di raffinamento quando si apre. */
data class RefineDefaults(
  val preset: RefinementPreset = RefinementPreset.CLEAN,
  val customPrompt: String = "",
  val hasKey: Boolean = false,
)

/** Un prelievo dal computer di casa in corso, o finito male. */
data class FetchState(
  val done: Int,
  val total: Int,
  val label: String,
  val fraction: Float,
  val error: String? = null,
)

data class SessionUiState(
  val session: SessionEntity? = null,
  val note: NoteEntity? = null,
  /** La materia della nota: e' quella che colora la schermata. */
  val folder: FolderEntity? = null,
  val parts: List<AudioPartEntity> = emptyList(),
  /** Tutte le versioni: la grezza e le raffinate che ne discendono. */
  val transcripts: List<TranscriptEntity> = emptyList(),
  val activeTranscript: TranscriptEntity? = null,
  val segments: List<SegmentEntity> = emptyList(),
  val job: JobEntity? = null,
  /** L'ultimo lavoro di questa sessione, se e' fallito: senza, la sessione tornava a «Trascrivi» senza dire perche'. */
  val failedJob: JobEntity? = null,
  /** Un altro dispositivo la sta trascrivendo adesso: qui niente «Trascrivi» (vedi `TranscribingMarker`). */
  val elsewhere: RemoteTranscribing? = null,
  /** Le altre sessioni della stessa nota: dove una parte puo' andare. */
  val siblings: List<SessionEntity> = emptyList(),
  /**
   * Le parti il cui file non e' su questo dispositivo: righe arrivate dall'indice in cloud. Null
   * finche' non si e' guardato su disco — il lettore non parte su una lista che non si conosce.
   */
  val missing: List<AudioPartEntity>? = null,
  val fetch: FetchState? = null,
  val relayParts: Set<String> = emptySet(),
  val relayProblem: RelayResult? = null,
  /** L'ultima trascrizione fatta da questo dispositivo per questa sessione, coi suoi numeri. */
  val lastRun: TranscriptionRunEntity? = null,
  /**
   * «Il testo che arriva a pezzi»: quello che il computer di casa ha gia' trascritto mentre fa il
   * resto. Solo in memoria, mai salvato; null quando non c'e' (vedi `PartialTranscripts`).
   */
  val partial: dev.pampa.pampanotes.core.transcription.SessionPartial? = null,
  /**
   * Le registrazioni che l'ultima trascrizione finita ha riportato senza parole mentre le altre le
   * avevano (`TranscribeOptions.emptyParts`). Non sono «arrivate dopo»: sono tornate vuote, e la
   * schermata lo dice con parole sue.
   */
  val emptyPartIds: Set<String> = emptySet(),
  val personal: Boolean = false,
  val lockRecordingsSection: Boolean = false,
  val loading: Boolean = true,
) {
  val durationMs: Long get() = parts.sumOf { it.durationMs }

  /** Tutti i file ci sono: il lettore ha qualcosa da suonare. */
  val playable: Boolean get() = parts.isNotEmpty() && missing?.isEmpty() == true

  /** Every missing file has a durable computer copy or a live temporary transfer. */
  val fetchable: Boolean get() = !missing.isNullOrEmpty() &&
    missing.all { it.archivedAt > 0 || it.id in relayParts }

  /**
   * Da qui si puo' trascrivere: i file ci sono, o il computer di casa li ha (la coda li scarica da
   * sola). Una registrazione che sta solo sull'altro dispositivo si trascrive da li': offrire il
   * tasto qui vuol dire un lavoro che fallisce per forza.
   */
  val transcribableHere: Boolean get() = missing != null && (missing.isEmpty() || fetchable)
  /** La grezza selezionata, o il genitore della raffinata che si sta leggendo. */
  val raw: TranscriptEntity? get() = RawTranscripts.forSelection(transcripts, session?.activeTranscriptId)

  /** Le parti di cui la trascrizione non dice niente: importate dopo, o arrivate da un'altra sessione. */
  val untranscribed: List<AudioPartEntity>
    get() {
      if (segments.isEmpty()) return emptyList()
      val covered = segments.mapTo(mutableSetOf()) { it.partId }
      return parts.filterNot { it.id in covered }
    }

  /** Fra quelle senza testo, le registrazioni tornate vuote dall'ultima trascrizione ([emptyPartIds]). */
  val returnedEmpty: List<AudioPartEntity> get() = untranscribed.filter { it.id in emptyPartIds }

  /** Fra quelle senza testo, le altre: importate dopo, o arrivate da un'altra sessione. */
  val missingText: List<AudioPartEntity> get() = untranscribed.filterNot { it.id in emptyPartIds }

  val canMerge: Boolean get() = session != null && siblings.any { it.position < session.position }

  /**
   * «Ritrascrivi» si puo' offrire: c'e' una grezza da rifare, nessun lavoro qui o altrove, e i file si
   * possono avere. Una regola sola per il menu e per il tasto nell'avviso «Manca un pezzo».
   */
  val canRetranscribe: Boolean get() = raw != null && job == null && elsewhere == null && parts.isNotEmpty() && transcribableHere

  /**
   * I numeri della grezza che si vede, se e' nata qui. Una grezza arrivata dopo — ritrascritta da un
   * altro dispositivo e scesa col sync — e' piu' recente dell'ultima corsa, e quei numeri non sono
   * suoi.
   */
  val runOfRaw: TranscriptionRunEntity?
    get() {
      val raw = raw ?: return null
      return lastRun?.takeIf { it.finishedAt >= raw.createdAt }
    }

  /**
   * Le parole al minuto della lezione, sull'audio che la trascrizione copre. Dalla trascrizione e
   * non dalle statistiche: vale anche per una lezione trascritta altrove.
   */
  val pace: Int?
    get() {
      val raw = raw ?: return null
      if (segments.isEmpty()) return null
      val covered = segments.mapTo(mutableSetOf()) { it.partId }
      val ms = parts.filter { it.id in covered }.sumOf { it.durationMs }.takeIf { it > 0 }
        ?: segments.maxOf { it.sessionEndMs }
      // Sotto il minuto il ritmo e' una frase sola, e una frase sola non ha un ritmo.
      if (ms < 60_000) return null
      return wordsPerMinute(raw.wordCount, ms)?.takeIf { it <= TranscriptionStats.MAX_PLAUSIBLE_WPM }
    }
}

@HiltViewModel
class SessionViewModel @Inject constructor(
  @ApplicationContext private val context: Context,
  savedStateHandle: SavedStateHandle,
  private val repository: SessionRepository,
  private val notes: NoteRepository,
  private val folders: FolderRepository,
  private val transcription: TranscriptionRepository,
  private val refinement: RefinementRepository,
  remoteConfig: dev.antigravity.fluidengine.config.EngineRemoteConfig,
  private val keys: AiKeyStore,
  private val settingsStore: PampaSettingsStore,
  private val scheduler: WorkScheduler,
  private val files: AppFiles,
  private val fetcher: ArchiveFetcher,
  private val relay: RelayRepository,
  private val relayScheduler: dev.pampa.pampanotes.work.CloudRelayScheduler,
  private val stats: StatsRepository,
  private val inUse: FilesInUse,
  private val partials: dev.pampa.pampanotes.core.transcription.PartialTranscripts,
  private val spending: CloudSpending,
  private val cloudTranscription: dev.pampa.pampanotes.ui.cloudcost.SessionCloudTranscription,
  private val fileAvailability: RelayFileAvailability,
  private val alignment: dev.pampa.pampanotes.work.AlignmentScheduler,
  private val playbackCoordinator: PlaybackCoordinator,
  val recordingsLock: dev.pampa.pampanotes.security.RecordingsLockState,
  ariaClient: dev.pampa.pampanotes.ui.aria.AskAriaClientBridge,
) : ViewModel() {

  val recordingsUnlocked: StateFlow<Boolean> = recordingsLock.unlocked

  val aria: dev.pampa.pampanotes.ui.aria.AskAriaSession =
    dev.pampa.pampanotes.ui.aria.AskAriaSession(ariaClient, viewModelScope)

  private val sessionId: String = savedStateHandle.get<String>("sessionId").orEmpty()

  val cloudPreflight: StateFlow<CloudPreflightUiState> = spending.observePreflight(sessionId)
    .map { CloudPreflightUiState(items = listOf(it), loading = false) }
    .catch { emit(CloudPreflightUiState(loading = false, failed = true)) }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CloudPreflightUiState())
  /**
   * Wave B · Chi trascrive questa sessione e' un servizio cloud: lo stesso `PampaSettings.transcriptionProvider` che
   * usano `enqueue` e la stima dei costi (con «solo il computer» e' sempre il computer). Finche' non si sa vale «si'»:
   * un tocco su «Trascrivi» appena aperta la pagina, con la stima non ancora pronta, passa dalla conferma.
   */
  val transcribesInCloud: StateFlow<Boolean> = settingsStore.settings
    .map { it.transcriptionProvider != dev.pampa.pampanotes.core.settings.TranscriptionProviderId.CUSTOM }
    .distinctUntilChanged()
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)
  private val checkingCloud = MutableStateFlow(false)
  val transcribeChecking: StateFlow<Boolean> = checkingCloud
  private val cloudError = MutableStateFlow<String?>(null)
  val transcribeError: StateFlow<String?> = cloudError

  private val savedState = savedStateHandle
  private val dismissedJobs = savedStateHandle.getStateFlow<List<String>>(DISMISSED_JOBS, emptyList())

  /** Aperta da «Riprendi ad ascoltare» o da «Ascolta»: il lettore parte da solo ([resumeIfAsked]). */
  private val resumeRequested: Boolean = savedStateHandle.get<String>("play") == "1"

  // --- La ricerca che salta al minuto ---------------------------------------------------------
  //
  // `at` e `q` della rotta (vedi `Routes.SESSION`): il lettore va al momento appena la playlist e'
  // caricata, la schermata apre la ricerca con la parola. Ognuna delle due cose una volta sola, con il
  // segno in [savedState]: una rotazione, o la morte del processo, non riportano indietro chi nel
  // frattempo si e' spostato.
  private val jumpAtMs: Long? = savedStateHandle.get<String>("at")?.toLongOrNull()?.coerceAtLeast(0L)
  private val jumpQuery: String? = savedStateHandle.get<String>("q")?.takeIf { it.isNotBlank() }

  /**
   * B5 · [jumpAtMs] l'ha scritto chi ha fatto il link (`?at=` di un deep link, `exact=1`), non e' la stima della
   * ricerca dell'app: se [jumpQuery] non si trova nella trascrizione il lettore va lo stesso li'.
   */
  private val jumpAtExplicit: Boolean = savedStateHandle.get<String>("exact") == "1"

  /** La pagina e' stata aperta dalla ricerca: solo allora c'e' un salto da segnare come usato. */
  val openedWithJump: Boolean = jumpAtMs != null || jumpQuery != null

  private val _seekPending = MutableStateFlow(jumpAtMs != null && savedStateHandle.get<Boolean>(JUMP_SEEK_USED) != true)

  private val _searchJump = MutableStateFlow(
    jumpQuery?.takeIf { savedStateHandle.get<Boolean>(JUMP_SEARCH_USED) != true }?.let { SearchJump(jumpAtMs, it) },
  )

  /** La ricerca da aprire gia' scritta, finche' la schermata non l'ha aperta ([searchJumpApplied]). */
  val searchJump: StateFlow<SearchJump?> = _searchJump

  /**
   * C'e' ancora qualcosa del salto da fare: la shell lo guarda per sapere se, spostando la pagina da
   * un pannello all'altro, la rotta nuova deve ancora portare `at` e `q` (vedi `syncPanes`).
   */
  val jumpPending: StateFlow<Boolean> = combine(_seekPending, _searchJump) { seek, search -> seek || search != null }
    .stateIn(viewModelScope, SharingStarted.Eagerly, _seekPending.value || _searchJump.value != null)

  fun searchJumpApplied() {
    savedState[JUMP_SEARCH_USED] = true
    _searchJump.value = null
  }

  /** Si e' ascoltato qualcosa in questa pagina: solo allora l'uscita salva il punto. */
  @Volatile private var listened = false

  /** Cosa e' in mano a questa pagina, in [FilesInUse] (vedi [holdFiles]). */
  @Volatile private var heldFiles: Set<String> = emptySet()

  private val player = SessionPlayer(viewModelScope, sessionId, playbackCoordinator)

  val playback: StateFlow<PlaybackState> = player.state

  /** Il segmento che si sta ascoltando, se ce n'e' uno: la riga che si illumina e a cui la lista va. */
  private val _followPlayback = MutableStateFlow(true)
  val followPlayback: StateFlow<Boolean> = _followPlayback

  /** Quello che il pannello di raffinamento deve sapere prima di aprirsi. */
  private val _refineDefaults = MutableStateFlow(RefineDefaults())
  val refineDefaults: StateFlow<RefineDefaults> = _refineDefaults

  /**
   * B5 · Il raffinamento con un modello si puo' spegnere da remoto (`Flags.Refinement`): se un modello sparisce o
   * cambia comportamento, la pagina non offre piu' «Ripulisci». La grezza e le ripulite gia' fatte restano.
   */
  val refinementAvailable: StateFlow<Boolean> = remoteConfig.flag(dev.pampa.pampanotes.Flags.Refinement)
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), dev.pampa.pampanotes.Flags.Refinement.default)

  /** «Salta i silenzi», di questo dispositivo (vedi [SilenceSkipper]). */
  val skipSilence: StateFlow<Boolean> =
    settingsStore.skipSilence.stateIn(viewModelScope, SharingStarted.Eagerly, false)

  /** L'ultimo salto, per il «saltati 16 min» nel lettore; torna null da solo dopo un paio di secondi. */
  private val _skipNotice = MutableStateFlow<SkipNotice?>(null)
  val skipNotice: StateFlow<SkipNotice?> = _skipNotice
  private var noticeJob: Job? = null

  /**
   * I silenzi della sessione, rifatti quando cambiano segmenti o parti. Un riordino li sposta tutti,
   * e con loro il ricordo del silenzio rispettato: si ricomincia da un [SilenceSkipper] nuovo.
   */
  @Volatile private var skipper = SilenceSkipper(emptyList())

  /** Le parti senza file qui; null finche' il disco non e' stato guardato. */
  private val _missing = MutableStateFlow<List<AudioPartEntity>?>(null)
  private val _fetch = MutableStateFlow<FetchState?>(null)
  private val _relayParts = MutableStateFlow<Set<String>>(emptySet())
  private val _relayProblem = MutableStateFlow<RelayResult?>(null)
  private var availabilityJob: Job? = null
  private var availabilityExpiry: Job? = null

  /**
   * Wave B · L'onda della sessione per il lettore: c'e' solo quando **tutte** le parti sono su questo dispositivo
   * (`_missing` vuoto) e si e' potuta leggere dal `.fluidwave` o dal file stesso, su `Dispatchers.IO`
   * ([LocalWaveforms.load]). Una parte sul computer di casa: null, e il lettore tiene lo scrubber. Mai un download.
   */
  private val _envelope = MutableStateFlow<dev.antigravity.fluidengine.foundation.audio.FluidAudioEnvelope?>(null)
  val envelope: StateFlow<dev.antigravity.fluidengine.foundation.audio.FluidAudioEnvelope?> = _envelope
  private var envelopeJob: Job? = null
  private var envelopeKey: List<Pair<String, Long>>? = null

  private val sessionFlow: Flow<SessionWithParts?> = repository.observe(sessionId)

  @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
  private val noteFlow: Flow<NoteEntity?> = sessionFlow.flatMapLatest { withParts ->
    withParts?.session?.noteId?.let { notes.observe(it) } ?: flowOf(null)
  }

  @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
  private val folderFlow: Flow<Pair<FolderEntity?, Boolean>> = noteFlow.flatMapLatest { note ->
    // Una nota di Registrazioni non ha una materia: la schermata resta dell'accento dell'app, come
    // la sezione da cui si arriva (vedi `PersonalScope`).
    note?.let { n ->
      folders.observeAll().map { all ->
        val personal = dev.pampa.pampanotes.core.repo.PersonalScope.isPersonal(n.folderId, all)
        all.firstOrNull { it.id == n.folderId }?.takeUnless { personal } to personal
      }
    } ?: flowOf(null to false)
  }

  @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
  private val siblingsFlow: Flow<List<SessionEntity>> = sessionFlow.flatMapLatest { withParts ->
    val noteId = withParts?.session?.noteId ?: return@flatMapLatest flowOf(emptyList())
    repository.observeByNote(noteId).map { all -> all.map { it.session }.filter { it.id != sessionId } }
  }

  @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
  private val transcriptsFlow: Flow<List<TranscriptEntity>> = repository.observeTranscripts(sessionId)

  /**
   * I segmenti della trascrizione mostrata.
   *
   * Solo la grezza ne ha: i tempi vengono dal modello che ha ascoltato l'audio, e un testo ripulito
   * da un LLM non ha piu' un cronometro suo. Per questo il lettore segue sempre la grezza, anche
   * quando a schermo c'e' la versione raffinata.
   */
  private val segmentsFlow: Flow<SessionTranscriptSelection> = sessionTranscriptSelection(
    sessionFlow.map { it?.session }, transcriptsFlow, repository::observeSegments,
  )

  val uiState: StateFlow<SessionUiState> = combine(
    sessionFlow,
    noteFlow,
    segmentsFlow,
    transcription.observeBySession(sessionId),
    siblingsFlow,
    folderFlow,
    _missing,
    _fetch,
    stats.observeLatest(sessionId),
    transcription.observeElsewhere().map { it[sessionId] },
    partials.bySession.map { it[sessionId] }.distinctUntilChanged(),
    _relayParts,
    _relayProblem,
    dismissedJobs,
    settingsStore.settings.map { it.lockRecordingsSection }.distinctUntilChanged(),
  ) { values ->
    @Suppress("UNCHECKED_CAST")
    val withParts = values[0] as SessionWithParts?
    val session = withParts?.session
    val selection = (values[2] as SessionTranscriptSelection).takeIf {
      it.sessionId == session?.id && it.requestedActiveId == session?.activeTranscriptId
    }
    val transcripts = selection?.transcripts.orEmpty()
    val folderPair = values[5] as Pair<FolderEntity?, Boolean>
    SessionUiState(
      session = session,
      note = values[1] as NoteEntity?,
      folder = folderPair.first,
      personal = folderPair.second,
      lockRecordingsSection = values[14] as Boolean,
      parts = withParts?.partsSorted.orEmpty(),
      transcripts = transcripts,
      activeTranscript = selection?.active,
      segments = selection?.segments.orEmpty(),
      job = (values[3] as List<JobEntity>).firstOrNull { it.state.isActive },
      // Una grezza (o una raffinata) arrivata dopo il fallimento — dal sync, da un altro dispositivo,
      // da un altro tentativo — lo supera: la stessa regola di «Riprova tutti» (FailedJobs).
      failedJob = (values[3] as List<JobEntity>).firstOrNull { failed ->
        failed.id !in (values[13] as List<String>) && ((failed.state == JobState.FAILED &&
          FailedJobs.standing(failed, sessionExists = true, transcripts, values[3] as List<JobEntity>) != FailureStanding.SUPERSEDED) ||
          (failed.state == JobState.CANCELLED && transcription.hasRetainedCloudWork(failed)))
      },
      siblings = values[4] as List<SessionEntity>,
      missing = values[6] as List<AudioPartEntity>?,
      relayParts = values[11] as Set<String>,
      relayProblem = values[12] as RelayResult?,
      fetch = values[7] as FetchState?,
      lastRun = values[8] as TranscriptionRunEntity?,
      elsewhere = values[9] as RemoteTranscribing?,
      partial = values[10] as dev.pampa.pampanotes.core.transcription.SessionPartial?,
      // Dall'ultima trascrizione finita qui: una piu' vecchia parlava di parti che nel frattempo
      // possono essere state rifatte (e allora non sono piu' senza testo, e non si mostrano).
      emptyPartIds = (values[3] as List<JobEntity>)
        .firstOrNull { it.type == JobType.TRANSCRIBE && it.state == JobState.DONE }
        ?.let { TranscribeOptions.decode(it.optionsJson).emptyParts.toSet() }
        .orEmpty(),
      loading = false,
    )
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SessionUiState())

  init {
    aria.refreshStatus()
    viewModelScope.launch {
      fileAvailability.changes.collect { refreshAvailability() }
    }
    viewModelScope.launch {
      uiState.collect { state -> if (!state.loading && playback.value.durationMs > 0) seekIfAsked() }
    }
    viewModelScope.launch {
      settingsStore.settings.map { listOf(it.syncServerUrl, it.syncDeviceId, it.syncAccount, it.syncEnabled.toString()) }
        .distinctUntilChanged().collect { refreshAvailability() }
    }
    viewModelScope.launch {
      relayScheduler.observe().map { infos -> infos.map { it.id to it.state } }.distinctUntilChanged().collect { refreshAvailability() }
    }
    viewModelScope.launch {
      // Quali file ci sono davvero: si guarda su disco ogni volta che le parti cambiano, e finche'
      // non si e' guardato il lettore aspetta — caricare un file che non c'e' e' un errore a schermo.
      // Si riguarda anche quando i lavori cambiano: la coda di trascrizione scarica da sola il file
      // che le manca, e la scheda «sta sul computer» deve sparire senza riaprire la pagina.
      combine(sessionFlow.map { it?.partsSorted.orEmpty() }, transcription.observeBySession(sessionId)) { parts, _ -> parts }
        .collect { parts ->
          holdFiles(parts)
          refreshMissing(parts)
        }
    }
    viewModelScope.launch {
      // Il lettore non riesce ad aprire un file: di solito e' sparito da sotto (tolto per fare
      // spazio mentre la pagina era aperta). Si riguarda su disco, e la pagina offre «Scarica» invece
      // di un lettore rotto.
      playback.map { it.error }.distinctUntilChanged().collect { error ->
        if (error) refreshMissing(uiState.value.parts, refreshRelay = true)
      }
    }
    viewModelScope.launch {
      // La playlist segue le parti: riordinarle mentre si ascolta non ferma l'ascolto.
      uiState.collect { state ->
        if (!state.playable) return@collect
        val notificationTitle = state.session?.let { s ->
          listOf(s.title, s.date).filter { it.isNotBlank() }.joinToString(" · ")
        }.orEmpty()
        player.load(
          playable = state.parts.map { PlayablePart(id = it.id, file = files.audioFile(it.fileName), durationMs = it.durationMs) },
          title = notificationTitle,
          subtitle = state.note?.title,
          personal = state.personal,
        )
        seekIfAsked()
        resumeIfAsked()
      }
    }
    viewModelScope.launch { rememberListening() }
    viewModelScope.launch {
      uiState
        .map { state -> SilenceSkipper.gapsOf(state.segments, state.parts.map { SessionAssembler.Part(it.id, it.durationMs) }) }
        .distinctUntilChanged()
        .collect { gaps -> skipper = SilenceSkipper(gaps) }
    }
    viewModelScope.launch { skipSilences() }
  }

  // ---------------------------------------------------------------------------------------------
  // Salta i silenzi
  // ---------------------------------------------------------------------------------------------

  /**
   * A ogni battito del lettore, se l'interruttore e' acceso, si chiede a [SilenceSkipper] se si e'
   * entrati in un silenzio lungo, e in quel caso si salta dove si ricomincia a parlare.
   *
   * Il salto passa da [SessionPlayer.seekTo] e non da [seekTo]: non e' una scelta dell'utente, e il
   * silenzio dopo va saltato come questo. Le scelte dell'utente (scrubber, frecce, tocchi sul testo)
   * passano invece da [seekTo] e [skip], che lo dicono al saltatore: un silenzio in cui si va apposta
   * si ascolta. Funziona attraverso i confini fra parti perche' tutto e' in tempo di sessione.
   */
  private suspend fun skipSilences() {
    playback.collect { state ->
      if (!skipSilence.value || !state.ready) return@collect
      val jump = skipper.onTick(state.positionMs, state.playing) ?: return@collect
      // Con il timer «a fine parte» armato non saltiamo oltre il confine della parte corrente.
      if (state.sleepAtEndOfItem) {
        val currentParts = uiState.value.parts.map { SessionAssembler.Part(it.id, it.durationMs) }
        val targetPart = SessionAssembler.locate(currentParts, jump.toMs)?.partIndex
        if (targetPart != null && targetPart != state.partIndex) return@collect
      }
      player.seekTo(jump.toMs)
      showNotice(jump.skippedMs)
    }
  }

  private fun showNotice(skippedMs: Long) {
    _skipNotice.value = SkipNotice(skippedMs, System.nanoTime())
    noticeJob?.cancel()
    noticeJob = viewModelScope.launch {
      delay(NOTICE_MS)
      _skipNotice.value = null
    }
  }

  fun setSkipSilence(on: Boolean) = viewModelScope.launch { settingsStore.setSkipSilence(on) }

  // ---------------------------------------------------------------------------------------------
  // Riprendi ad ascoltare
  // ---------------------------------------------------------------------------------------------

  /**
   * Aperta dalla scheda «Riprendi ad ascoltare» della home: si torna dove ci si era fermati e si
   * riparte. Una volta sola — la rotta porta il segno anche dopo una rotazione, e ripartire a ogni
   * ricreazione della pagina sarebbe un lettore che non si lascia mettere in pausa.
   */
  private suspend fun resumeIfAsked() {
    if (!resumeRequested || savedState.get<Boolean>(RESUME_CONSUMED) == true) return
    savedState[RESUME_CONSUMED] = true
    // Il punto salvato, se e' di questa sessione e non e' finita; altrimenti dall'inizio. «Ascolta»
    // della scheda Registrazioni apre cosi' anche una sessione mai ascoltata qui. Con un momento
    // chiesto dalla ricerca vale quello: il lettore c'e' gia' ([seekIfAsked]) e parte da li'.
    if (jumpAtMs == null) {
      val saved = settingsStore.lastListened.first()?.takeIf { it.sessionId == sessionId }
      val fallback = saved?.takeIf { !it.finished }?.positionMs
      player.resumeFrom(fallbackPositionMs = fallback, fallbackFinished = saved?.finished == true)
    } else {
      player.play()
    }
  }

  /**
   * Aperta dalla ricerca: il lettore va nel momento in cui si dice la parola, fermo (parte da solo
   * solo con `play=1`). Passa da [seekTo], perche' e' un posto scelto: se capita dentro un silenzio
   * lungo, «Salta i silenzi» non lo porta via. Aspetta che la playlist sia caricata — con i file sul
   * computer di casa, fino a dopo «Scarica» — e poi non torna piu'.
   */
  private fun seekIfAsked() {
    val at = jumpAtMs ?: return
    if (!_seekPending.value) return
    val current = uiState.value
    if (current.loading) return
    savedState[JUMP_SEEK_USED] = true
    _seekPending.value = false
    val raw = current.raw
    val verifyWithQuery = raw != null && jumpQuery != null &&
      dev.pampa.pampanotes.core.alignment.CloudTranscriptMoments.usesCloudEvidence(raw)
    val found = if (verifyWithQuery) {
      dev.pampa.pampanotes.core.alignment.CloudTranscriptMoments.moment(raw!!, current.parts, jumpQuery!!)?.timeMs
    } else {
      null
    }
    val verified = SessionJumpTarget.resolve(atMs = at, explicitAt = jumpAtExplicit, verifyWithQuery = verifyWithQuery, queryMomentMs = found)
    verified?.let { targetMs ->
      // Posiziona solo la vista locale (o la testina se questa sessione possiede gia' la coda)
      // senza sostituire un'altra sessione attiva/in pausa nel servizio; `resumeIfAsked` o il
      // prossimo tocco su Play prenderanno il controllo a partire da `targetMs`.
      skipper.onUserSeek(targetMs)
      player.primePosition(targetMs)
      _followPlayback.value = true
    }
  }

  /**
   * Il punto in cui si e' arrivati, per la home: alla pausa, ogni quindici secondi mentre suona, e
   * all'uscita dalla pagina ([onCleared]). Il lettore pubblica la posizione cinque volte al secondo;
   * qui si scrive solo quando serve, perche' ogni scrittura e' un file di DataStore riscritto.
   */
  private suspend fun rememberListening() {
    var wasPlaying = false
    var lastSaved = 0L
    playback.collect { state ->
      val now = System.currentTimeMillis()
      val due = state.playing && now - lastSaved >= SAVE_EVERY_MS
      val paused = !state.playing && wasPlaying
      if (state.playing) listened = true
      if ((due || paused) && state.durationMs > 0) {
        lastSaved = now
        settingsStore.setLastListened(LastListened(sessionId, state.positionMs, now, state.durationMs))
      }
      wasPlaying = state.playing
    }
  }

  /**
   * I file di questa sessione restano qui finche' la pagina e' aperta: «Libera spazio», «solo sul
   * computer» e il giro d'archivio dopo una trascrizione li saltano ([FilesInUse]). Senza, una lezione
   * finita di trascrivere mentre la si ascoltava se ne andava da sotto il lettore, e la pagina teneva
   * in mano percorsi che non c'erano piu'. La presa e' di questa pagina (un export della stessa nota ha
   * la sua), si rinnova a ogni cambio di parti e si lascia in [onCleared].
   */
  private fun holdFiles(parts: List<AudioPartEntity>) {
    val names = parts.mapTo(HashSet()) { FilesInUse.audio(it.fileName) }
    inUse.release(heldFiles - names, owner = this)
    inUse.hold(names, HOLD_MS, owner = this)
    heldFiles = names
  }

  private suspend fun refreshMissing(parts: List<AudioPartEntity>, refreshRelay: Boolean = false) {
    val missing = withContext(Dispatchers.IO) { fetcher.missing(parts) }
    val changed = missing != _missing.value
    _missing.value = missing
    refreshEnvelope(parts, missing)
    if (changed || refreshRelay) refreshRelayAvailability()
  }

  /** Wave B · Rilegge l'onda quando cambiano le parti (riordino, unione) o quando arrivano tutte qui. */
  private fun refreshEnvelope(parts: List<AudioPartEntity>, missing: List<AudioPartEntity>) {
    val key = parts.map { it.fileName to it.durationMs }
    if (parts.isEmpty() || missing.isNotEmpty()) {
      envelopeJob?.cancel()
      envelopeKey = null
      _envelope.value = null
      return
    }
    if (key == envelopeKey) return
    envelopeKey = key
    envelopeJob?.cancel()
    // Le parti sono cambiate (riordino, separazione, unione): l'onda di prima non e' piu' allineata al tempo della
    // sessione, quindi via subito, e il lettore tiene lo scrubber finche' quella nuova non e' pronta.
    _envelope.value = null
    envelopeJob = viewModelScope.launch {
      _envelope.value = dev.pampa.pampanotes.ui.common.LocalWaveforms.load(
        parts.map { dev.pampa.pampanotes.ui.common.LocalAudioPart(files.audioFile(it.fileName), it.durationMs) },
        decode = true,
      )
    }
  }

  fun refreshAvailability() = viewModelScope.launch {
    refreshMissing(sessionFlow.first()?.partsSorted.orEmpty(), refreshRelay = true)
  }

  private fun refreshRelayAvailability() {
    availabilityJob?.cancel()
    availabilityExpiry?.cancel()
    _relayParts.value = emptySet()
    _relayProblem.value = null
    availabilityJob = viewModelScope.launch {
      val available = relay.lookupFiles(RelayKind.AUDIO, _missing.value.orEmpty().map { it.id })
      _relayParts.value = available.live()
      _relayProblem.value = available.problem
      availabilityExpiry?.cancel()
      availabilityExpiry = viewModelScope.launch {
        while (_relayParts.value.isNotEmpty()) {
          val next = available.readyUntil.values.filter { it > android.os.SystemClock.elapsedRealtime() }.minOrNull() ?: break
          delay((next - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(1))
          _relayParts.value = available.live()
        }
        _relayParts.value = emptySet()
      }
    }
  }

  /** Prende dal computer di casa le parti che qui non ci sono; alla fine il lettore parte da solo. */
  fun fetchMissing() = viewModelScope.launch {
    val wanted = uiState.value.missing.orEmpty()
    val current = _fetch.value
    if (wanted.isEmpty() || (current != null && current.error == null)) return@launch
    _fetch.value = FetchState(0, wanted.size, wanted.first().originalName, 0f)
    try {
      fetcher.fetchParts(wanted) { p -> _fetch.value = FetchState(p.done, p.total, p.label, p.fraction) }
      _fetch.value = null
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (error: RelayUnavailable) {
      val message = if (error.result.code == "no_ready_transfer" || error.result.state == dev.pampa.pampanotes.core.relay.RelayState.UNMATCHED)
        R.string.relay_send_from_original else relayMessage(error.result)
      _fetch.value = FetchState(0, wanted.size, "", 0f, error = context.getString(message))
    } catch (error: Exception) {
      android.util.Log.w("PampaArchive", "Recording recovery failed", error)
      _fetch.value = FetchState(0, wanted.size, "", 0f, error = context.getString(archiveRecoveryMessage(error)))
    }
    refreshMissing(uiState.value.parts, refreshRelay = true)
  }

  // ---------------------------------------------------------------------------------------------
  // Il lettore
  // ---------------------------------------------------------------------------------------------

  fun playPause() = player.playPause()

  /** Ferma il servizio di riproduzione e toglie subito la notifica (mantenendo coda e punto). */
  fun stopPlayback() = player.stop()

  fun setSleepTimer(minutes: Int) = player.setSleepTimer(minutes)

  fun sleepAtEndOfItem() = player.sleepAtEndOfItem()

  fun cancelSleepTimer() = player.cancelSleepTimer()

  fun skip(deltaMs: Long) {
    val state = playback.value
    skipper.onUserSeek((state.positionMs + deltaMs).coerceIn(0L, state.durationMs))
    player.skip(deltaMs)
  }

  fun seekTo(sessionMs: Long) {
    skipper.onUserSeek(sessionMs)
    player.seekTo(sessionMs)
    _followPlayback.value = true
  }

  fun cycleSpeed() {
    val speeds = SessionPlayer.SPEEDS
    val next = speeds[(speeds.indexOf(playback.value.speed).coerceAtLeast(0) + 1) % speeds.size]
    player.setSpeed(next)
  }

  /** L'utente ha scorso via da solo: la lista smette di inseguire finche' non tocca un segmento o «Torna alla voce». */
  fun stopFollowing() {
    _followPlayback.value = false
  }

  /** «Torna alla voce»: riprende a tenere in vista la riga che si sta ascoltando. */
  fun followPlayback() {
    _followPlayback.value = true
  }

  // ---------------------------------------------------------------------------------------------
  // La sessione
  // ---------------------------------------------------------------------------------------------

  fun rename(title: String, date: String) = viewModelScope.launch { repository.rename(sessionId, title, date) }

  /** «Rinomina le voci»: il nome della voce [key], o null per tornare a «Voce N». */
  fun renameVoice(key: String, name: String?) = viewModelScope.launch { repository.renameVoice(sessionId, key, name) }

  fun showTranscript(transcriptId: String) = viewModelScope.launch { repository.setActiveTranscript(sessionId, transcriptId) }

  /** [overrides]: «Ritrascrivi con le tue impostazioni», valide per questo solo lavoro. */
  fun transcribe(overrides: TranscribeOverrides? = null) = viewModelScope.launch {
    if (!checkingCloud.compareAndSet(false, true)) return@launch
    cloudError.value = null
    try {
      cloudError.value = cloudTranscription.enqueue(sessionId, overrides)
    } catch (cancel: CancellationException) { throw cancel }
    catch (error: Exception) { cloudError.value = if (error is TranscriptionError) error.code else "cloud_cost_storage" }
    finally { checkingCloud.value = false }
  }

  fun cancelJob(jobId: String) = viewModelScope.launch {
    runCatching { alignment.cancelSession(sessionId) }
    transcription.requestCancel(jobId)
  }

  fun retryJob(jobId: String) = viewModelScope.launch {
    transcription.retry(jobId)?.let { scheduler.kick(it.provider) }
  }

  fun cancelAlignment() = viewModelScope.launch { runCatching { alignment.cancelSession(sessionId) } }

  /** Prepara il pannello: il preset di default e se la chiave c'e'. */
  fun prepareRefinement() = viewModelScope.launch {
    val settings = settingsStore.current()
    _refineDefaults.value = RefineDefaults(
      preset = settings.refinementPreset,
      customPrompt = settings.refinementCustomPrompt,
      hasKey = !keys.key(ProviderId.GROQ).isNullOrBlank(),
    )
  }

  /**
   * Mette in coda la ripulitura.
   *
   * Il preset scelto qui diventa anche quello di default: chi ne sceglie uno diverso da quello
   * salvato quasi sempre sta correggendo la sua preferenza, non facendo un'eccezione.
   */
  fun refine(preset: RefinementPreset, customPrompt: String) = viewModelScope.launch {
    if (!refinementAvailable.value) return@launch
    settingsStore.setRefinementPreset(preset)
    if (preset == RefinementPreset.CUSTOM) settingsStore.setRefinementCustomPrompt(customPrompt)
    val options = RefinementOptions(preset = preset.name, customPrompt = customPrompt)
    transcription.enqueueRefinement(sessionId, refinement.encode(options))
    scheduler.kick(dev.pampa.pampanotes.core.transcription.GroqWhisperProvider.ID)
  }

  fun movePart(partId: String, delta: Int) = viewModelScope.launch { repository.movePart(partId, delta) }

  fun movePartTo(partId: String, targetSessionId: String) = viewModelScope.launch { repository.movePartTo(partId, targetSessionId) }

  /** Separa da questa parte in poi; la sessione nuova si apre subito, perche' va quasi sempre datata. */
  fun splitAt(partId: String, onSplit: (String) -> Unit) = viewModelScope.launch {
    repository.splitAt(partId)?.let { onSplit(it.id) }
  }

  fun mergeIntoPrevious(onMerged: (String) -> Unit) = viewModelScope.launch {
    playbackCoordinator.invalidateSessions(listOf(sessionId))
    repository.mergeIntoPrevious(sessionId)?.let { onMerged(it.id) }
  }

  fun deletePart(partId: String, onEmpty: () -> Unit) = viewModelScope.launch {
    runCatching { alignment.cancelSession(sessionId) }
    val remaining = uiState.value.parts.size - 1
    // Ferma e svuota la coda attraverso il proprietario condiviso prima di toccare i file su disco,
    // anche se il controller di questa schermata non si e' ancora collegato.
    playbackCoordinator.invalidatePart(partId)
    if (remaining <= 0) player.stopAndClear() else player.pause()
    repository.deletePart(partId)
    if (remaining <= 0) onEmpty()
  }

  fun deleteSession(onDone: () -> Unit) = viewModelScope.launch {
    runCatching { alignment.cancelSession(sessionId) }
    playbackCoordinator.invalidateSessions(listOf(sessionId))
    player.stopAndClear()
    repository.deleteSession(sessionId)
    onDone()
  }

  override fun onCleared() {
    // L'ultimo punto, prima che il controller se ne vada: lo scope del ViewModel e' gia' chiuso, e
    // la scrittura va su uno che le sopravvive. La riproduzione in sottofondo nel servizio continua.
    val state = playback.value
    if ((listened || state.playing) && state.durationMs > 0) {
      val last = LastListened(sessionId, state.positionMs, System.currentTimeMillis(), state.durationMs)
      if (state.playing && heldFiles.isNotEmpty()) {
        // Breve ponte di protezione mentre `LastListened` si salva su DataStore (poi vale `protectedSessionIds`).
        inUse.hold(heldFiles, BACKGROUND_HANDOFF_HOLD_MS, owner = BACKGROUND_HANDOFF_OWNER)
      }
      CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { runCatching { settingsStore.setLastListened(last) } }
    }
    player.release()
    inUse.release(heldFiles, owner = this)
    super.onCleared()
  }

  /** Hides this card only. Jobs and its local recovery remain available in the Jobs page. */
  fun dismissJob(jobId: String) {
    savedState[DISMISSED_JOBS] = (dismissedJobs.value + jobId).distinct()
  }

  private companion object {
    /**
     * Quanto dura la presa sui file della pagina aperta: lunga, perche' si lascia in [onCleared]; la
     * scadenza serve solo se il processo non arriva a chiamarlo.
     */
    const val HOLD_MS = 12 * 60 * 60 * 1000L
    const val BACKGROUND_HANDOFF_HOLD_MS = 15_000L
    val BACKGROUND_HANDOFF_OWNER = Any()
    /** Ogni quanto si salva il punto mentre suona: abbastanza da non perdere piu' di una frase. */
    const val SAVE_EVERY_MS = 15_000L
    const val RESUME_CONSUMED = "resumeConsumed"
    const val JUMP_SEEK_USED = "jumpSeekUsed"
    const val JUMP_SEARCH_USED = "jumpSearchUsed"
    const val DISMISSED_JOBS = "dismissedJobs"
    /** Quanto resta a schermo «saltati 16 min»: il tempo di leggerlo, non di aspettarlo. */
    const val NOTICE_MS = 2_500L
  }
}
