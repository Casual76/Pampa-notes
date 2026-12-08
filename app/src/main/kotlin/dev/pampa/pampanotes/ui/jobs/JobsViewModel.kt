package dev.pampa.pampanotes.ui.jobs

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pampa.pampanotes.core.db.FolderDao
import dev.pampa.pampanotes.core.db.JobEntity
import dev.pampa.pampanotes.core.db.NoteDao
import dev.pampa.pampanotes.core.db.SessionDao
import dev.pampa.pampanotes.core.repo.FailureStanding
import dev.pampa.pampanotes.core.repo.PersonalScope
import dev.pampa.pampanotes.core.repo.TranscriptionRepository
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import dev.pampa.pampanotes.security.RecordingsLockState
import dev.pampa.pampanotes.work.WorkScheduler
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Un lavoro con il nome della nota a cui appartiene: "Lavoro 3" non dice niente a nessuno. */
data class JobRow(
  val job: JobEntity,
  val noteTitle: String,
  val sessionDate: String,
  /** La sessione c'e' ancora: la riga si apre su di lei. */
  val sessionExists: Boolean = false,
  /** Per un lavoro fallito, che cosa vale ancora: «superata», muta, orfana, o da riprovare. */
  val standing: FailureStanding? = null,
  val recoveryAvailable: Boolean = false,
  /** Vero se la nota appartiene a Registrazioni e la sezione e' attualmente bloccata (titolo oscurato). */
  val redactedPersonal: Boolean = false,
) {
  val superseded: Boolean get() = standing == FailureStanding.SUPERSEDED

  /** Una registrazione senza parole: non un guasto, e niente rosso (vedi `FailedJobs.NO_SPEECH`). */
  val silent: Boolean get() = standing == FailureStanding.NO_SPEECH

  /** Wave B · C'e' qualcosa da fare: riprovarlo, capire com'e' andata, o recuperare il testo. */
  val actionable: Boolean
    get() = recoveryAvailable || isActionableFailure(job, standing)
}

/**
 * Wave B · Un fallimento su cui c'e' qualcosa da fare: da riprovare, o dall'esito incerto. Superati, registrazioni mute
 * e lavori di una sessione che non c'e' piu' stanno nella cronologia, e non accendono niente di rosso. Pura.
 */
fun isActionableFailure(job: JobEntity, standing: FailureStanding?): Boolean =
  job.state == dev.pampa.pampanotes.core.db.JobState.FAILED &&
    (standing == FailureStanding.RETRYABLE || standing == FailureStanding.UNCERTAIN)

/**
 * Wave B · Quanti falliti mostra in vista la pagina Lavori ([JobsUiState.actionable], senza i recuperi del cloud, che non
 * sono fallimenti): e' il numero del segno rosso su «Lavori» in Altro, che prima contava anche quelli in cronologia. Pura.
 */
fun actionableFailureCount(jobs: List<JobEntity>, standings: Map<String, FailureStanding>): Int =
  jobs.count { isActionableFailure(it, standings[it.id]) }

data class JobsUiState(
  val active: List<JobRow> = emptyList(),
  val finished: List<JobRow> = emptyList(),
  val loading: Boolean = true,
  val hidePersonal: Boolean = true,
) {
  val isEmpty: Boolean get() = !loading && active.isEmpty() && finished.isEmpty()

  /** Quelli che «Riprova tutti» rimanderebbe davvero (vedi `FailedJobs`). */
  val retryable: Int get() = finished.count { it.standing == FailureStanding.RETRYABLE }

  /**
   * Wave B · I lavori finiti su cui c'e' qualcosa da fare: un fallimento da riprovare (o dall'esito incerto), o un
   * testo arrivato dal cloud da recuperare. Stanno in vista, ognuno coi suoi tasti; il resto e' [history].
   */
  val actionable: List<JobRow> get() = finished.filter { it.actionable }

  /** Wave B · La cronologia: completati, annullati, superati, registrazioni mute. Si legge se si vuole, chiusa. */
  val history: List<JobRow> get() = finished.filterNot { it.actionable }
}

@HiltViewModel
class JobsViewModel @Inject constructor(
  private val repository: TranscriptionRepository,
  private val folders: FolderDao,
  private val sessions: SessionDao,
  private val notes: NoteDao,
  private val settingsStore: PampaSettingsStore,
  private val recordingsLock: RecordingsLockState,
  private val scheduler: WorkScheduler,
) : ViewModel() {

  private val hidePersonal = combine(
    settingsStore.settings.map { it.lockRecordingsSection }.distinctUntilChanged(),
    recordingsLock.unlocked,
  ) { lock, unlocked -> lock && !unlocked }.distinctUntilChanged()

  /**
   * I titoli si cercano insieme alle righe, non dopo: prima arrivavano un attimo piu' tardi, e ogni
   * lavoro mostrava «Nota rimossa» per un istante a ogni apertura. Se Registrazioni e' bloccata,
   * i titoli delle note personali vengono oscurati.
   */
  @OptIn(ExperimentalCoroutinesApi::class)
  val uiState: StateFlow<JobsUiState> = combine(
    repository.observeAll(),
    hidePersonal,
    folders.observeAll().map { PersonalScope.folderIds(it) }.distinctUntilChanged(),
    notes.observePersonalRows().map { rows -> rows.mapTo(HashSet()) { it.note.id } }.distinctUntilChanged(),
  ) { jobs, hide, personalFolderIds, _ ->
    Triple(jobs, hide, personalFolderIds)
  }.mapLatest { (jobs, hide, personalFolderIds) ->
    val personalIds = if (hide) personalFolderIds else emptySet()
    val lookup = jobs.map { it.sessionId }.distinct().associateWith { sessionId ->
      val session = sessions.get(sessionId)
      val note = session?.let { notes.get(it.noteId) }
      val isPersonalLocked = hide && note != null && note.folderId in personalIds
      JobLookup(
        title = if (isPersonalLocked) "" else note?.title.orEmpty(),
        date = session?.date.orEmpty(),
        exists = session != null,
        redactedPersonal = isPersonalLocked,
      )
    }
    val standings = repository.failureStandings(jobs)
    val rows = jobs.map { job ->
      val info = lookup[job.sessionId] ?: JobLookup("", "", false, false)
      JobRow(
        job = job,
        noteTitle = info.title,
        sessionDate = info.date,
        sessionExists = info.exists,
        standing = standings[job.id],
        recoveryAvailable = !info.redactedPersonal && job.state.isTerminal && repository.hasRetainedCloudWork(job),
        redactedPersonal = info.redactedPersonal,
      )
    }
    JobsUiState(
      active = rows.filter { it.job.state.isActive },
      finished = rows.filter { it.job.state.isTerminal },
      loading = false,
      hidePersonal = hide,
    )
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), JobsUiState())

  private data class JobLookup(
    val title: String,
    val date: String,
    val exists: Boolean,
    val redactedPersonal: Boolean,
  )

  fun cancel(jobId: String) = viewModelScope.launch { repository.requestCancel(jobId) }

  fun retry(jobId: String) = viewModelScope.launch {
    repository.retry(jobId)?.let { scheduler.kick(it.provider) }
  }

  fun delete(jobId: String) = viewModelScope.launch { repository.delete(jobId) }

  /** Tutti i falliti in fila, e le loro code sveglie: e' quello che serve quando il computer torna. */
  fun retryAllFailed() = viewModelScope.launch { repository.retryAllFailed().forEach { scheduler.kick(it) } }

  fun clearFinished() = viewModelScope.launch { repository.clearFinished() }
}
