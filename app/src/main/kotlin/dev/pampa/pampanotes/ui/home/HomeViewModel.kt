package dev.pampa.pampanotes.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pampa.pampanotes.core.db.AudioPartDao
import dev.pampa.pampanotes.core.db.FolderDao
import dev.pampa.pampanotes.core.db.FolderEntity
import dev.pampa.pampanotes.core.db.JobDao
import dev.pampa.pampanotes.core.db.JobEntity
import dev.pampa.pampanotes.core.db.NoteDao
import dev.pampa.pampanotes.core.db.NoteRow
import dev.pampa.pampanotes.core.db.SessionDao
import dev.pampa.pampanotes.core.db.SubjectMinutes
import dev.pampa.pampanotes.core.db.TranscriptDao
import dev.pampa.pampanotes.core.repo.FolderRepository
import dev.pampa.pampanotes.core.repo.NoteRepository
import dev.pampa.pampanotes.core.repo.PersonalScope
import dev.pampa.pampanotes.core.repo.StatsRepository
import dev.pampa.pampanotes.core.repo.TranscriptionRepository
import dev.pampa.pampanotes.core.settings.LastListened
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import dev.pampa.pampanotes.core.settings.SyncErrorKind
import dev.pampa.pampanotes.core.stats.TranscriptionStats
import dev.pampa.pampanotes.core.transcription.NoteTranscribingElsewhere
import dev.pampa.pampanotes.core.transcription.TranscribingMarker
import dev.pampa.pampanotes.work.WorkScheduler
import dev.pampa.pampanotes.security.RecordingsLockState
import dev.pampa.pampanotes.ui.common.LocalAudioPart
import dev.pampa.pampanotes.ui.common.LocalWaveforms
import dev.pampa.pampanotes.ui.common.NoteBulkActions
import dev.pampa.pampanotes.core.files.AppFiles
import dev.antigravity.fluidengine.foundation.audio.FluidAudioEnvelope
import dev.pampa.pampanotes.ui.settings.AccountSignIn
import dev.pampa.pampanotes.ui.settings.PampaAccountSignInException
import dev.pampa.pampanotes.ui.settings.PampaSignInFailure
import android.content.Context
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Una nota della home insieme alla cartella da cui viene — la riga prende il colore della materia —
 * e al lavoro in corso su una sua sessione, se c'e': il badge dice a che punto e'.
 */
data class RecentNote(
  val row: NoteRow,
  val folder: FolderEntity?,
  val job: JobEntity? = null,
  /** Lezioni della nota che un altro dispositivo sta trascrivendo: in corso, non da fare. */
  val elsewhere: NoteTranscribingElsewhere? = null,
) {
  /** Le sessioni senza trascrizione che nessuno sta trascrivendo, ne' qui ne' altrove. */
  val toTranscribe: Int get() = row.untranscribedSessions - (elsewhere?.untranscribed ?: 0)
}

/**
 * La scheda «Riprendi ad ascoltare»: la sessione ascoltata per ultima su questo dispositivo, e il
 * punto in cui ci si era fermati.
 */
data class ResumeCard(
  val sessionId: String,
  val noteTitle: String,
  val folderId: String,
  val sessionTitle: String,
  /** yyyy-MM-dd, come la sessione. */
  val sessionDate: String,
  val positionMs: Long,
  val durationMs: Long,
  /** Quando ci si e' fermati. */
  val at: Long,
  /** La materia, per il colore della riga: la mette la home, che ha gia' tutte le cartelle. */
  val folder: FolderEntity? = null,
  /**
   * Wave B · Dove starebbero qui i file della sessione, in ordine, con la loro durata: il mini-lettore ne disegna l'onda
   * se i `.fluidwave` ci sono gia' (vedi [HomeViewModel.resumeWave]). Mai una richiesta di rete per questo.
   */
  val audio: List<LocalAudioPart> = emptyList(),
) {
  /** Quanto manca alla fine, mai sotto zero. */
  val remainingMs: Long get() = (durationMs - positionMs).coerceAtLeast(0L)

  /** Dove si e' arrivati, da 0 a 1 (0 se la durata non si sa). */
  val progress: Float get() = if (durationMs > 0L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
}

/**
 * I numeri della scheda in cima alla home, contati su **tutto** l'archivio della scuola.
 *
 * Prima l'audio si sommava sulle dodici note recenti e diceva «63′» a chi aveva quattordici ore di
 * lezione: un numero che mente e' peggio di nessun numero. Questi vengono dal database con una
 * query ciascuno, e si aggiornano da soli. La sezione Registrazioni ne resta fuori — diciannove ore
 * di una registrazione personale non sono ore di lezione — e ha i suoi (`RecordingsViewModel`).
 */
data class HomeStats(
  val audioMs: Long = 0,
  /** Le parole trascritte, solo delle grezze: una raffinata e' la stessa lezione detta di nuovo. */
  val words: Long = 0,
  /** In quanti giorni distinti si e' stati a lezione. */
  val lessonDays: Int = 0,
  val topSubject: SubjectMinutes? = null,
  /** Velocita', ritmo, record: la sezione «Le tue trascrizioni». Vedi [TranscriptionStats.aggregate]. */
  val transcription: TranscriptionStats = TranscriptionStats(),
)

/**
 * B4 · Quello che la home dice della sincronizzazione, in una riga che apre la pagina Sincronizzazione.
 * Niente quando va tutto bene: la home non e' un pannello di controllo.
 */
enum class SyncAttention {
  /** Il giro si e' fermato: su questo telefono ci sono note di un altro account. */
  FOREIGN_ACCOUNT,

  /** Il server non accetta piu' l'accesso di questo dispositivo, e il rinnovo silenzioso non e' bastato. */
  AUTH_FAILED,

  /** Pampa Store e' collegato, la sincronizzazione non e' mai stata accesa: un tocco per farlo. */
  OFFER_ENABLE,
}

/** I pezzi di impostazioni da cui la home ricava [SyncAttention]. */
data class SyncHealth(
  val enabled: Boolean = false,
  val serverUrl: String = "",
  val hasToken: Boolean = false,
  val lastError: String = "",
  /**
   * B4 · Il tipo dell'ultimo errore, come l'ha scritto `SyncRepository` ([SyncErrorKind.AUTH] per un 401 o un
   * accesso che manca). Null per un errore scritto da una versione di prima: allora decide il testo.
   */
  val lastErrorKind: SyncErrorKind? = null,
  val foreignAccount: Boolean = false,
  val offerDismissed: Boolean = false,
) {
  /** L'accesso non vale piu': dal tipo dell'errore, o dal testo per un errore di prima che il tipo non l'ha. */
  val authFailed: Boolean
    get() = when (lastErrorKind) {
      SyncErrorKind.AUTH -> true
      SyncErrorKind.OTHER -> false
      null -> isAuthError(lastError)
    }

  /**
   * La riga da mostrare, o null. [storeSignedIn]: Pampa Store ha un account; [isOfficialUrl]: l'indirizzo e'
   * quello ufficiale (l'offerta non vale per chi ha un proprio server).
   */
  fun attention(storeSignedIn: Boolean, isOfficialUrl: (String) -> Boolean): SyncAttention? = when {
    foreignAccount -> SyncAttention.FOREIGN_ACCOUNT
    enabled && authFailed -> SyncAttention.AUTH_FAILED
    storeSignedIn && !enabled && !hasToken && !offerDismissed && (serverUrl.isBlank() || isOfficialUrl(serverUrl)) ->
      SyncAttention.OFFER_ENABLE
    else -> null
  }

  companion object {
    /** Un errore d'accesso, come lo lascia `SyncRepository` nell'ultimo giro (401, token, accesso). */
    fun isAuthError(error: String): Boolean {
      if (error.isBlank()) return false
      val e = error.lowercase()
      return "401" in e || "token" in e || "accesso non configurato" in e || "non riconosciuto" in e ||
        "app scollegata" in e || "account eliminato" in e || "ambito richiesto" in e
    }
  }
}

/** I pezzi di impostazioni da cui la Home e la pagina Altro ricavano [SyncAttention]. */
internal fun PampaSettingsStore.observeSyncHealth(): Flow<SyncHealth> = combine(
  settings,
  syncForeignOwner,
  syncOfferDismissed,
) { s, foreign, dismissed ->
  SyncHealth(
    enabled = s.syncEnabled,
    serverUrl = s.syncServerUrl,
    hasToken = s.syncHasToken,
    lastError = s.lastSyncError,
    lastErrorKind = s.lastSyncErrorKind,
    foreignAccount = foreign.isNotBlank(),
    offerDismissed = dismissed,
  )
}.distinctUntilChanged()

/**
 * B4 · «Sincronizza le note con Account Pampa», con un tocco: la stessa strada della pagina Sincronizzazione
 * ([AccountSignIn.signIn]: sessione, sync acceso, primo giro al worker). L'esito va in [publish]: vuoto se e' andata,
 * col perche' se no. Un annullamento pulisce e passa oltre. La usano la Home e (Wave B) la pagina Altro.
 */
internal suspend fun runSyncOffer(accountSignIn: AccountSignIn, context: Context, publish: (SyncOfferState) -> Unit) {
  try {
    accountSignIn.signIn(context, waitForFirstSync = false)
    publish(SyncOfferState())
  } catch (cancelled: CancellationException) {
    publish(SyncOfferState())
    throw cancelled
  } catch (error: PampaAccountSignInException) {
    publish(SyncOfferState(failure = error.failure, detail = error.detail))
  } catch (error: Exception) {
    publish(SyncOfferState(detail = error.message ?: error::class.java.simpleName))
  }
}

/**
 * B4 · L'offerta della home accende la sincronizzazione con un tocco ([HomeViewModel.enableSync]): mentre
 * lavora lo dice, e se non va la riga stessa dice perche' (senza un secondo giro in Impostazioni).
 */
data class SyncOfferState(
  val working: Boolean = false,
  val failure: PampaSignInFailure? = null,
  val detail: String? = null,
) {
  val failed: Boolean get() = failure != null || !detail.isNullOrBlank()
}

data class HomeUiState(
  val recent: List<RecentNote> = emptyList(),
  /** «Da fare»: le prime [HomeViewModel.TODO_SHOWN] note con qualcosa da trascrivere o in corso. */
  val todo: List<RecentNote> = emptyList(),
  /** Quante sono in tutto, anche oltre quelle mostrate. */
  val todoCount: Int = 0,
  /** Le altre da fare, per «Mostra tutte»: prima oltre le prime cinque non c'era modo di vederle. */
  val todoRest: List<RecentNote> = emptyList(),
  /** C'e' almeno una sessione da trascrivere che non e' gia' in coda: «Trascrivi tutte» serve. */
  val canTranscribeAll: Boolean = false,
  val resume: ResumeCard? = null,
  val noteCount: Int = 0,
  val folderCount: Int = 0,
  /** Wave B · Le note di Registrazioni, per il foglio Statistiche (la Home non le mostra altrove). */
  val recordingCount: Int = 0,
  val stats: HomeStats = HomeStats(),
  val activeJobs: Int = 0,
  val sync: SyncHealth = SyncHealth(),
  val loading: Boolean = true,
) {
  val isEmpty: Boolean get() = !loading && recent.isEmpty() && todo.isEmpty()
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class HomeViewModel @Inject constructor(
  private val notes: NoteRepository,
  private val folders: FolderRepository,
  private val noteDao: NoteDao,
  jobs: JobDao,
  audioParts: AudioPartDao,
  transcripts: TranscriptDao,
  private val sessions: SessionDao,
  folderDao: FolderDao,
  transcriptionStats: StatsRepository,
  private val transcription: TranscriptionRepository,
  private val settingsStore: PampaSettingsStore,
  private val scheduler: WorkScheduler,
  private val bulk: NoteBulkActions,
  private val recordingsLock: RecordingsLockState,
  private val accountSignIn: AccountSignIn,
  private val files: AppFiles,
) : ViewModel() {

  private val personalLocked: Flow<Boolean> = combine(
    settingsStore.settings.map { it.lockRecordingsSection }.distinctUntilChanged(),
    recordingsLock.unlocked,
  ) { lock, unlocked -> lock && !unlocked }

  private val stats = combine(
    audioParts.observeDurationIn(personal = false),
    transcripts.observeWordTotalIn(personal = false),
    sessions.observeLessonDays(),
    folderDao.observeTopSubject(),
    transcriptionStats.observe(personal = false),
  ) { audioMs, words, days, top, transcription ->
    HomeStats(audioMs = audioMs, words = words, lessonDays = days, topSubject = top, transcription = transcription)
  }

  /** I lavori in corso, per nota: un lavoro guarda una sessione, la home ragiona per note. */
  private val jobsByNote: Flow<Map<String, List<JobEntity>>> = jobs.observeActive().map { active ->
    active.mapNotNull { job -> sessions.get(job.sessionId)?.noteId?.let { it to job } }
      .groupBy({ it.first }, { it.second })
  }

  /** I lavori di qui e quelli degli altri dispositivi, per nota: tutti e due fanno «in corso». */
  private val workByNote: Flow<Pair<Map<String, List<JobEntity>>, Map<String, NoteTranscribingElsewhere>>> = combine(
    jobsByNote,
    transcription.observeElsewhere().map { TranscribingMarker.byNote(it.values) },
  ) { jobs, elsewhere -> jobs to elsewhere }

  /** L'ultima sessione ascoltata, con quello che la scheda mostra; null se finita o cancellata. */
  private val resume: Flow<ResumeCard?> = settingsStore.lastListened.flatMapLatest { last ->
    if (last == null || last.finished) return@flatMapLatest flowOf(null)
    sessions.observe(last.sessionId).flatMapLatest { withParts ->
      val session = withParts?.session ?: return@flatMapLatest flowOf(null)
      val duration = withParts.durationMs.takeIf { it > 0 } ?: last.durationMs
      // Rifatta la sessione da quando la si ascoltava — una parte tolta — il punto puo' cadere oltre
      // la fine, o quasi: e' finita anche cosi'.
      if (duration > 0 && last.positionMs >= duration * LastListened.FINISHED_FRACTION) return@flatMapLatest flowOf(null)
      notes.observe(session.noteId).map { note ->
        note?.let {
          ResumeCard(
            sessionId = session.id,
            noteTitle = it.title,
            folderId = it.folderId,
            sessionTitle = session.title,
            sessionDate = session.date,
            positionMs = last.positionMs,
            durationMs = duration,
            at = last.at,
            audio = withParts.partsSorted.map { LocalAudioPart(files.audioFile(it.fileName), it.durationMs) },
          )
        }
      }
    }
  }

  private val home = combine(
    notes.observeRecent(RECENT_FETCHED),
    noteDao.observeTodo(TODO_FETCHED),
    folders.observeAll(),
    workByNote,
    combine(resume, personalLocked) { r, locked -> r to locked },
  ) { recent, todo, allFolders, work, resumeState ->
    val (resume, hidePersonal) = resumeState
    val (byNote, elsewhere) = work
    val byId = allFolders.associateBy { it.id }
    val personalIds = PersonalScope.folderIds(allFolders)
    fun wrap(row: NoteRow) = RecentNote(row, byId[row.note.folderId], byNote[row.note.id]?.firstOrNull(), elsewhere[row.note.id])
    val shownTodo = todo.take(TODO_SHOWN).map(::wrap)
    val shownIds = shownTodo.mapTo(mutableSetOf()) { it.row.note.id }
    val safeResume = resume?.takeUnless { hidePersonal && it.folderId in personalIds }
    HomeUiState(
      // Una nota che sta gia' in «Da fare» non si ripete sotto: sono le stesse righe, due volte.
      recent = recent.filterNot { it.note.id in shownIds }.take(RECENT_SHOWN).map(::wrap),
      todo = shownTodo,
      todoCount = todo.size,
      todoRest = todo.drop(TODO_SHOWN).take(TODO_EXPANDED - TODO_SHOWN).map(::wrap),
      canTranscribeAll = todo.any { row -> wrap(row).toTranscribe > byNote[row.note.id].orEmpty().size },
      resume = safeResume?.copy(folder = byId[safeResume.folderId]),
      // Le cartelle delle materie: quelle di Registrazioni hanno la loro scheda.
      folderCount = allFolders.size - personalIds.size,
      loading = false,
    )
  }

  private val syncHealth: Flow<SyncHealth> = settingsStore.observeSyncHealth()

  val uiState: StateFlow<HomeUiState> = combine(
    home,
    combine(noteDao.observeCountIn(personal = false), noteDao.observeCountIn(personal = true)) { school, personal -> school to personal },
    jobs.observeActiveCount(),
    stats,
    syncHealth,
  ) { home, counts, activeJobs, stats, sync ->
    home.copy(noteCount = counts.first, recordingCount = counts.second, activeJobs = activeJobs, stats = stats, sync = sync)
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState())

  /**
   * Wave B · L'onda del mini-lettore «Riprendi»: solo dai `.fluidwave` gia' salvati qui accanto ai file
   * ([LocalWaveforms.load] senza decodifica). Una lezione che sta solo sul computer di casa non ha onda, e il
   * mini-lettore mostra la barra dell'avanzamento: nessuno scarica niente per un disegno.
   */
  val resumeWave: StateFlow<FluidAudioEnvelope?> = uiState
    .map { it.resume?.audio.orEmpty() }
    .distinctUntilChanged()
    .mapLatest { parts -> LocalWaveforms.load(parts, decode = false, requireAudio = false) }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

  /** «Nascondi» sulla riga che propone la sincronizzazione: non torna. */
  fun dismissSyncOffer() {
    viewModelScope.launch { settingsStore.setSyncOfferDismissed() }
  }

  private val _syncOffer = MutableStateFlow(SyncOfferState())

  /** B4 · Come sta andando l'accensione con un tocco dalla home. */
  val syncOffer: StateFlow<SyncOfferState> = _syncOffer.asStateFlow()

  /**
   * B4 · «Sincronizza le note con Account Pampa», con un tocco: la stessa strada della pagina Sincronizzazione
   * ([AccountSignIn.signIn]: sessione, sync acceso, primo giro al worker). L'esito resta sulla riga.
   */
  fun enableSync(context: Context) {
    if (_syncOffer.value.working || !accountSignIn.available) return
    _syncOffer.value = SyncOfferState(working = true)
    viewModelScope.launch { runSyncOffer(accountSignIn, context) { _syncOffer.value = it } }
  }

  fun togglePinned(noteId: String, pinned: Boolean) {
    viewModelScope.launch { notes.setPinned(noteId, pinned) }
  }

  fun deleteNote(noteId: String) {
    viewModelScope.launch { notes.delete(noteId) }
  }

  /**
   * «Trascrivi tutte»: in coda le sessioni senza trascrizione di tutte le note da fare, anche di
   * quelle oltre le cinque mostrate — il tasto dice «tutte». Solo della scuola, come «Da fare»: una
   * registrazione personale da diciannove ore non parte da un tasto che parla di lezioni. Col servizio delle impostazioni, come
   * la selezione nella cartella; una sessione gia' in coda non si accoda due volte.
   */
  fun transcribeAll() {
    viewModelScope.launch {
      val provider = settingsStore.current().transcriptionProvider
      var any = false
      noteDao.observeTodo(TODO_FETCHED).first().forEach { row ->
        sessions.byNote(row.note.id)
          .filter { it.parts.isNotEmpty() && it.session.activeTranscriptId == null }
          // Quelle che un altro dispositivo sta trascrivendo le salta `enqueue`.
          .forEach { if (transcription.enqueue(it.session.id, provider) != null) any = true }
      }
      if (any) scheduler.kick(provider.id)
    }
  }

  // --- la selezione: note di materie diverse, scelte dalla home ---

  fun transcribeSelected(ids: Collection<String>) {
    viewModelScope.launch { bulk.transcribePending(ids) }
  }

  fun deleteNotes(ids: Collection<String>) {
    viewModelScope.launch { bulk.delete(ids) }
  }

  /** «Nascondi» sulla scheda: la sessione non si riprende piu' da qui. */
  fun dismissResume() {
    viewModelScope.launch { settingsStore.clearLastListened() }
  }

  companion object {
    const val RECENT_SHOWN = 20
    const val TODO_SHOWN = 5
    const val TODO_EXPANDED = 60

    /** Le recenti chieste in piu' di quelle mostrate: le note gia' in «Da fare» si tolgono. */
    private const val RECENT_FETCHED = RECENT_SHOWN + TODO_SHOWN
    private const val TODO_FETCHED = 200
  }
}
