package dev.pampa.pampanotes.ui.note

import dev.pampa.pampanotes.ui.cloudrelay.lookupFiles
import dev.pampa.pampanotes.ui.cloudrelay.relayMessage
import dev.pampa.pampanotes.core.relay.RelayRepository
import dev.pampa.pampanotes.core.relay.RelayFileAvailability
import dev.pampa.pampanotes.core.relay.RelayKind
import dev.pampa.pampanotes.core.archive.RelayUnavailable
import dev.pampa.pampanotes.core.files.FilesInUse
import dev.pampa.pampanotes.player.PlaybackCoordinator
import dev.pampa.pampanotes.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import dev.pampa.pampanotes.core.archive.ArchiveFetcher
import dev.pampa.pampanotes.ui.common.archiveRecoveryMessage
import dev.pampa.pampanotes.core.importing.HandwritingPages
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pampa.pampanotes.core.db.NoteEntity
import dev.pampa.pampanotes.core.db.SessionDao
import dev.pampa.pampanotes.core.db.SessionWithParts
import dev.pampa.pampanotes.core.db.SourceDao
import dev.pampa.pampanotes.core.db.SourceEntity
import dev.pampa.pampanotes.core.db.JobDao
import dev.pampa.pampanotes.core.db.JobEntity
import dev.pampa.pampanotes.core.db.TranscriptDao
import dev.pampa.pampanotes.core.db.TranscriptEntity
import dev.pampa.pampanotes.core.repo.FailedJobs
import dev.pampa.pampanotes.core.repo.FailureStanding
import dev.pampa.pampanotes.core.repo.FolderRepository
import dev.pampa.pampanotes.core.repo.SessionRepository
import dev.pampa.pampanotes.core.repo.TranscriptionRepository
import dev.pampa.pampanotes.core.transcription.RemoteTranscribing
import dev.pampa.pampanotes.core.transcription.TranscribeOverrides
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import dev.pampa.pampanotes.work.WorkScheduler
import dev.pampa.pampanotes.core.repo.NoteRepository
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import dev.pampa.pampanotes.core.db.FolderEntity
import dev.pampa.pampanotes.core.files.AppFiles
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf

enum class NoteTab { TEXT, AUDIO, SOURCES }

data class NoteUiState(
  val note: NoteEntity? = null,
  /** La materia: e' quella che colora la schermata. */
  val folder: FolderEntity? = null,
  /** La nota sta in Registrazioni: le parole della scuola («lezione») qui non valgono. */
  val personal: Boolean = false,
  val folderPath: String = "",
  val tags: List<String> = emptyList(),
  val sessions: List<SessionWithParts> = emptyList(),
  /** Le fonti importate, senza le pagine ricavate da loro: quelle stanno in [handwriting]. */
  val sources: List<SourceEntity> = emptyList(),
  /** Le pagine scritte a mano, come immagini, nell'ordine del quaderno. */
  val handwriting: List<SourceEntity> = emptyList(),
  /** I lavori attivi di questa nota, per sessione: la riga mostra a che punto sono. */
  val activeJobs: Map<String, JobEntity> = emptyMap(),
  /** Le sessioni il cui ultimo tentativo di trascrizione e' fallito, col perche'. */
  val failedJobs: Map<String, JobEntity> = emptyMap(),
  /**
   * Le sessioni che un altro dispositivo sta trascrivendo adesso, per id: al posto di «Trascrivi»
   * la riga dice dove (vedi `TranscribingMarker`). Quelle di qui stanno in [activeJobs].
   */
  val elsewhere: Map<String, RemoteTranscribing> = emptyMap(),
  /** La trascrizione mostrata di ogni sessione. */
  val transcripts: Map<String, TranscriptEntity> = emptyMap(),
  /** Le fonti con un file conservato che pero' non e' su questo dispositivo, per id. */
  val missingSources: Set<String> = emptySet(),
  /** Le parti audio il cui file non e' su questo dispositivo, per id: sul computer o altrove. */
  val missingParts: Set<String> = emptySet(),
  val relaySources: Set<String> = emptySet(),
  val relayParts: Set<String> = emptySet(),
  val lockRecordingsSection: Boolean = false,
  val loading: Boolean = true,
) {
  val audioDurationMs: Long get() = sessions.sumOf { it.durationMs }
  val partCount: Int get() = sessions.sumOf { it.parts.size }
}

@HiltViewModel
class NoteViewModel @Inject constructor(
  @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
  savedStateHandle: SavedStateHandle,
  private val notes: NoteRepository,
  private val folders: FolderRepository,
  private val sessionDao: SessionDao,
  private val sessionRepository: SessionRepository,
  private val sources: SourceDao,
  private val relay: RelayRepository,
  private val relayScheduler: dev.pampa.pampanotes.work.CloudRelayScheduler,
  private val inUse: FilesInUse,
  private val transcriptDao: TranscriptDao,
  private val transcription: TranscriptionRepository,
  private val settingsStore: PampaSettingsStore,
  private val scheduler: WorkScheduler,
  private val files: AppFiles,
  private val fetcher: ArchiveFetcher,
  private val handwriting: HandwritingPages,
  private val repairer: dev.pampa.pampanotes.core.importing.SdocxRepairer,
  private val jobDao: JobDao,
  private val fileAvailability: RelayFileAvailability,
  private val playbackCoordinator: PlaybackCoordinator,
  val recordingsLock: dev.pampa.pampanotes.security.RecordingsLockState,
  ariaClient: dev.pampa.pampanotes.ui.aria.AskAriaClientBridge,
) : ViewModel() {

  val recordingsUnlocked: StateFlow<Boolean> = recordingsLock.unlocked

  val aria: dev.pampa.pampanotes.ui.aria.AskAriaSession =
    dev.pampa.pampanotes.ui.aria.AskAriaSession(ariaClient, viewModelScope)

  private val noteId: String = savedStateHandle.get<String>("noteId").orEmpty()
  private val folderPath = MutableStateFlow("")
  private val missingSources = MutableStateFlow<Set<String>>(emptySet())
  private val missingParts = MutableStateFlow<Set<String>>(emptySet())
  private val relaySources = MutableStateFlow<Set<String>>(emptySet())
  private val relayParts = MutableStateFlow<Set<String>>(emptySet())
  private var availabilityJob: kotlinx.coroutines.Job? = null
  private var expiryJob: kotlinx.coroutines.Job? = null

  /** La materia della nota, e se la nota sta in Registrazioni. */
  @OptIn(ExperimentalCoroutinesApi::class)
  private val folderFlow: Flow<Pair<FolderEntity?, Boolean>> = notes.observe(noteId).flatMapLatest { note ->
    // Una nota di Registrazioni non ha una materia: la schermata resta dell'accento dell'app, come
    // la sezione da cui si arriva (vedi `PersonalScope`).
    note?.let { n ->
      folders.observeAll().map { all ->
        val personal = dev.pampa.pampanotes.core.repo.PersonalScope.isPersonal(n.folderId, all)
        all.firstOrNull { it.id == n.folderId }?.takeUnless { personal } to personal
      }
    } ?: flowOf(null to false)
  }

  /**
   * Le trascrizioni mostrate, una per sessione.
   *
   * Ricaricate quando le sessioni cambiano — cioe' anche quando un lavoro ne scrive una nuova e
   * aggiorna `activeTranscriptId`, che e' il segnale con cui la schermata si accorge che il testo
   * e' arrivato senza dover osservare ogni trascrizione una per una.
   */
  private val transcriptTexts: Flow<Map<String, TranscriptEntity>> = sessionDao.observeByNote(noteId)
    .map { sessions ->
      sessions.mapNotNull { session ->
        val id = session.session.activeTranscriptId ?: return@mapNotNull null
        transcriptDao.get(id)?.let { session.session.id to it }
      }.toMap()
    }

  val uiState: StateFlow<NoteUiState> = combine(
    notes.observe(noteId),
    notes.observeTags(noteId),
    sessionDao.observeByNote(noteId),
    sources.observeByNote(noteId),
    folderPath,
    transcription.observeActive(),
    transcriptTexts,
    folderFlow,
    missingSources,
    missingParts,
    transcription.observeElsewhere(),
    jobDao.observeLatestFailed(),
    relaySources,
    relayParts,
    settingsStore.settings.map { it.lockRecordingsSection }.distinctUntilChanged(),
  ) { values ->
    @Suppress("UNCHECKED_CAST")
    NoteUiState(
      note = values[0] as NoteEntity?,
      folder = (values[7] as Pair<FolderEntity?, Boolean>).first,
      personal = (values[7] as Pair<FolderEntity?, Boolean>).second,
      tags = values[1] as List<String>,
      sessions = values[2] as List<SessionWithParts>,
      sources = (values[3] as List<SourceEntity>).filter { it.derivedFromId == null },
      handwriting = (values[3] as List<SourceEntity>).filter { it.derivedFromId != null }.sortedWith(compareBy({ it.importedAt }, { it.originalName })),
      folderPath = values[4] as String,
      activeJobs = (values[5] as List<JobEntity>).associateBy { it.sessionId },
      transcripts = values[6] as Map<String, TranscriptEntity>,
      missingSources = values[8] as Set<String>,
      missingParts = values[9] as Set<String>,
      elsewhere = values[10] as Map<String, RemoteTranscribing>,
      // Un fallimento che una trascrizione arrivata dopo ha gia' rimediato (dal sync, da un altro
      // tentativo) non si mostra: la stessa regola della sessione e di «Riprova tutti» (FailedJobs).
      failedJobs = (values[11] as List<JobEntity>).filter { failed ->
        val transcript = (values[6] as Map<String, TranscriptEntity>)[failed.sessionId]
        FailedJobs.standing(failed, sessionExists = true, listOfNotNull(transcript), emptyList()) != FailureStanding.SUPERSEDED
      }.associateBy { it.sessionId },
      relaySources = values[12] as Set<String>,
      relayParts = values[13] as Set<String>,
      lockRecordingsSection = values[14] as Boolean,
      loading = false,
    )
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), NoteUiState())


  init {
    aria.refreshStatus()
    viewModelScope.launch {
      fileAvailability.changes.collect { refreshAvailability() }
    }
    viewModelScope.launch {
      settingsStore.settings.map { listOf(it.syncServerUrl, it.syncDeviceId, it.syncAccount, it.syncEnabled.toString()) }
        .distinctUntilChanged().collect { refreshAvailability() }
    }
    viewModelScope.launch {
      relayScheduler.observe().map { infos -> infos.map { it.id to it.state } }.distinctUntilChanged().collect { refreshAvailability() }
    }
    viewModelScope.launch {
      // Quali originali ci sono davvero: con l'indice in cloud una fonte puo' avere la riga e non il file.
      sources.observeByNote(noteId).distinctUntilChanged().collect { list ->
        missingSources.value = withContext(Dispatchers.IO) { list.filter { fetcher.isMissing(it) }.map { it.id }.toSet() }
        refreshAvailability()
      }
    }
    viewModelScope.launch {
      // Dove sta ogni registrazione: la riga lo dice, perche' «il file non c'e'» e' uno stato normale
      // con l'indice in cloud, e senza dirlo non si capisce perche' una lezione non parte.
      sessionDao.observeByNote(noteId).map { list -> list.flatMap { it.parts } }.distinctUntilChanged().collect { parts ->
        missingParts.value = withContext(Dispatchers.IO) { fetcher.missing(parts).map { it.id }.toSet() }
      }
    }
    viewModelScope.launch {
      notes.get(noteId)?.let { folderPath.value = folders.pathString(it.folderId) }
    }
  }

  /** Triggered by row changes, foreground return and completed relay work, never recomposition. */
  fun refreshAvailability() {
    availabilityJob?.cancel()
    expiryJob?.cancel()
    relaySources.value = emptySet()
    relayParts.value = emptySet()
    availabilityJob = viewModelScope.launch {
      val list = sources.byNote(noteId)
      missingSources.value = withContext(Dispatchers.IO) { list.filter { fetcher.isMissing(it) }.map { it.id }.toSet() }
      missingParts.value = withContext(Dispatchers.IO) { fetcher.missing(sessionDao.byNote(noteId).flatMap { it.parts }).map { it.id }.toSet() }
      val available = relay.lookupFiles(RelayKind.SOURCE, missingSources.value)
      val audio = relay.lookupFiles(RelayKind.AUDIO, missingParts.value)
      relaySources.value = available.live()
      relayParts.value = audio.live()
      expiryJob?.cancel()
      expiryJob = viewModelScope.launch {
        while (relaySources.value.isNotEmpty() || relayParts.value.isNotEmpty()) {
          val next = (available.readyUntil.values + audio.readyUntil.values).filter { it > android.os.SystemClock.elapsedRealtime() }.minOrNull() ?: break
          kotlinx.coroutines.delay((next - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(1))
          relaySources.value = available.live()
          relayParts.value = audio.live()
        }
        relaySources.value = emptySet()
        relayParts.value = emptySet()
      }
    }
  }

  fun rename(title: String) = viewModelScope.launch { notes.setTitle(noteId, title) }

  fun setTags(values: List<String>) = viewModelScope.launch { notes.setTags(noteId, values) }

  fun togglePinned() = viewModelScope.launch {
    val current = notes.get(noteId) ?: return@launch
    notes.setPinned(noteId, !current.pinned)
  }

  fun delete(onDone: () -> Unit) = viewModelScope.launch {
    val sessionIds = sessionRepository.byNote(noteId).map { it.session.id }
    playbackCoordinator.invalidateSessions(sessionIds)
    notes.delete(noteId)
    onDone()
  }

  /**
   * Mette in coda la trascrizione di una sessione.
   *
   * Il provider e' quello scelto nelle impostazioni: chiederlo ogni volta sarebbe una domanda a cui
   * la risposta e' sempre la stessa.
   */
  fun transcribe(sessionId: String) = viewModelScope.launch {
    val provider = settingsStore.current().transcriptionProvider
    transcription.enqueue(sessionId, provider)
    scheduler.kick(provider.id)
  }

  fun cancelJob(jobId: String) = viewModelScope.launch { transcription.requestCancel(jobId) }

  /** «Nascondi»: toglie la riga del lavoro fallito, come nella scheda della sessione. */
  fun dismissJob(jobId: String) = viewModelScope.launch { transcription.delete(jobId) }

  /**
   * Rifa' da capo le trascrizioni di piu' sessioni. Ognuna sostituira' la sua grezza e le raffinate
   * che ne venivano ([TranscriptionRepository.saveTranscript]); una che ha gia' un lavoro in corso
   * non ne prende un secondo.
   */
  fun retranscribe(sessionIds: Collection<String>, overrides: TranscribeOverrides? = null) = viewModelScope.launch {
    val provider = overrides?.provider?.let { id -> dev.pampa.pampanotes.core.settings.TranscriptionProviderId.entries.firstOrNull { it.id == id } }
      ?: settingsStore.current().transcriptionProvider
    sessionIds.forEach { transcription.enqueue(it, provider, overrides) }
    scheduler.kick(provider.id)
  }

  fun deleteSessions(sessionIds: Collection<String>) = viewModelScope.launch {
    // Ricontrolla per ogni sessione subito prima di cancellare: una trascrizione locale o remota
    // comparsa mentre una cancellazione precedente era sospesa non deve essere eliminata.
    sessionIds.forEach { id ->
      val activeLocal = jobDao.activeForSession(id) != null
      val current = uiState.value
      val busyLocally = activeLocal || current.activeJobs[id] != null
      val busyRemotely = current.elsewhere[id] != null
      if (!busyLocally && !busyRemotely) {
        playbackCoordinator.invalidateSessions(listOf(id))
        sessionRepository.deleteSession(id)
      }
    }
  }

  /**
   * Rifa' le pagine scritte a mano dai `.sdocx` della nota: per una nota importata prima che l'app
   * sapesse disegnarle, o il cui originale stava solo sul computer quando e' passato il giro unico.
   *
   * Gira in [workScope] (che sopravvive all'uscita dalla nota, come [HandwritingPages]): cosi'
   * anche se l'utente esce mentre sta elaborando, il lavoro finisce, l'eventuale sync parte e
   * l'esito sostituisce comunque il banner di avanzamento.
   */
  fun rederiveHandwriting(onDone: (Int) -> Unit, onError: (String) -> Unit) = workScope.launch {
    try {
      val title = notes.get(noteId)?.title.orEmpty()
      val count = handwriting.rederive(noteId, title)
      withContext(Dispatchers.Main.immediate) { onDone(count) }
      if (settingsStore.current().syncEnabled) scheduler.syncNow()
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (error: Exception) {
      val message = error.message ?: error::class.java.simpleName
      withContext(Dispatchers.Main.immediate) { onError(message) }
    }
  }

  /**
   * «Ripara registrazioni»: ogni registrazione di Samsung Notes col suo nome e nella sessione del
   * giorno in cui e' stata fatta ([dev.pampa.pampanotes.core.importing.SdocxRepairer]). Puo'
   * scaricare il `.sdocx` dal computer. Senza [allowRefined] non sposta parti dove una versione
   * ripulita andrebbe rifatta: lo dice l'esito, e la schermata chiede.
   *
   * Gira in [workScope] cosi' l'esito sostituisce sempre il banner di avanzamento anche uscendo.
   */
  fun repairRecordings(
    allowRefined: Boolean,
    onDone: (dev.pampa.pampanotes.core.importing.SdocxRepairer.Report) -> Unit,
    onError: (String) -> Unit,
  ) = workScope.launch {
    try {
      val report = repairer.repairNote(noteId, allowRefined)
      withContext(Dispatchers.Main.immediate) { onDone(report) }
      if (report.renamed + report.moved + report.redated > 0 && settingsStore.current().syncEnabled) scheduler.syncNow()
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (error: Exception) {
      val message = error.message ?: error::class.java.simpleName
      withContext(Dispatchers.Main.immediate) { onError(message) }
    }
  }

  private var openSourceJob: kotlinx.coroutines.Job? = null

  /**
   * L'originale conservato di una fonte, da riaprire; niente per il testo incollato, che un file
   * non l'ha. Se il file sta sul computer di casa e non qui, prima si scarica: [onReady] arriva
   * dopo, e [onError] se non si e' riusciti. Anche un originale senza archivio puo' arrivare dal
   * relay temporaneo: non si deduce la disponibilita' dal solo marker del computer.
   */
  fun openSource(source: SourceEntity, onReady: (File) -> Unit, onError: (String) -> Unit) {
    openSourceJob?.cancel()
    openSourceJob = null
    val file = source.storedFileName?.let(files::sourceFile) ?: return
    inUse.hold(listOf(FilesInUse.source(file.name)), 15 * 60_000L, owner = this)
    if (file.exists()) {
      onReady(file)
      return
    }
    openSourceJob = viewModelScope.launch {
      try {
        val got = fetcher.fetchSource(source)
        missingSources.update { it - source.id }
        onReady(got)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: RelayUnavailable) {
        val message = if (error.result.code == "no_ready_transfer" || error.result.state == dev.pampa.pampanotes.core.relay.RelayState.UNMATCHED)
          R.string.relay_send_from_original else relayMessage(error.result)
        onError(context.getString(message))
      } catch (error: Exception) {
        android.util.Log.w("PampaArchive", "Source recovery failed", error)
        onError(context.getString(archiveRecoveryMessage(error)))
      }
    }
  }

  private companion object {
    /** Operazioni lunghe sulla nota che continuano anche dopo l'uscita dalla schermata. */
    val workScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  }
}
