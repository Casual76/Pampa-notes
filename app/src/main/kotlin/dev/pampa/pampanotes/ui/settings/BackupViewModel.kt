package dev.pampa.pampanotes.ui.settings

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pampa.pampanotes.BuildConfig
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.backup.BackupFailure
import dev.pampa.pampanotes.core.backup.BackupManifest
import dev.pampa.pampanotes.core.backup.BackupResult
import dev.pampa.pampanotes.core.backup.BackupService
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import dev.pampa.pampanotes.core.transcription.GroqWhisperProvider
import dev.pampa.pampanotes.core.transcription.OpenAiCompatProvider
import dev.pampa.pampanotes.quaderno.InkClipboard
import dev.pampa.pampanotes.security.RecordingsLockState
import dev.pampa.pampanotes.work.WorkScheduler
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class BackupStage {
  IDLE,
  WRITING,
  /** Il file scelto e' stato letto: si sa cosa c'e' dentro e si aspetta un si'. */
  CONFIRMING,
  RESTORING,
  /** Il ripristino e' andato: da qui in poi l'app non ha piu' un database aperto. */
  RESTARTING,
}

data class BackupUiState(
  val stage: BackupStage = BackupStage.IDLE,
  val folderUri: String = "",
  val folderName: String = "",
  val includeAudio: Boolean = true,
  val includeSources: Boolean = true,
  val lastBackupAt: Long = 0L,
  /** Cosa ci finirebbe dentro adesso: si legge prima di scrivere qualsiasi cosa. */
  val preview: BackupManifest? = null,
  val progress: Float = 0f,
  val written: BackupResult? = null,
  /** Il contenuto del file che si sta per ripristinare, letto dal suo indice. */
  val pending: BackupManifest? = null,
  val restored: BackupManifest? = null,
  val error: String? = null,
  val errorFromWrite: Boolean = false,
) {
  val busy: Boolean get() = stage == BackupStage.WRITING || stage == BackupStage.RESTORING
  val canWrite: Boolean get() = folderUri.isNotBlank() && !busy
}

/**
 * Il backup e il ripristino, dal punto di vista della schermata.
 *
 * Il ripristino non parte dal tocco: prima si legge l'indice del file e si dice cosa contiene,
 * **poi** si chiede conferma. E' l'unico momento in cui accorgersi di aver scelto il backup di
 * marzo costa un tocco invece di un mese di appunti.
 */
@HiltViewModel
class BackupViewModel @Inject constructor(
  @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
  private val service: BackupService,
  private val settings: PampaSettingsStore,
  private val work: WorkScheduler,
  private val alignment: dev.pampa.pampanotes.work.AlignmentScheduler,
  val recordingsLock: RecordingsLockState,
) : ViewModel() {

  @Volatile private var lockRecordingsEnabled: Boolean = false

  val recordingsLocked: StateFlow<Boolean> = combine(
    settings.settings.map { it.lockRecordingsSection }.distinctUntilChanged(),
    recordingsLock.unlocked,
  ) { lock, unlocked ->
    lockRecordingsEnabled = lock
    lock && !unlocked
  }
    .stateIn(viewModelScope, SharingStarted.Eagerly, false)

  private val _uiState = MutableStateFlow(BackupUiState())
  val uiState: StateFlow<BackupUiState> = _uiState.asStateFlow()

  private var running: Job? = null

  init {
    viewModelScope.launch {
      val current = settings.current()
      _uiState.update {
        it.copy(
          folderUri = current.backupFolderUri,
          folderName = folderNameOf(current.backupFolderUri),
          lastBackupAt = current.lastBackupAt,
        )
      }
      refreshPreview()
    }
  }

  fun setFolder(uri: Uri) {
    _uiState.update { it.copy(folderUri = uri.toString(), folderName = folderNameOf(uri.toString())) }
    viewModelScope.launch { settings.setBackupFolderUri(uri.toString()) }
  }

  fun setIncludeAudio(include: Boolean) {
    _uiState.update { it.copy(includeAudio = include) }
    refreshPreview()
  }

  fun setIncludeSources(include: Boolean) {
    _uiState.update { it.copy(includeSources = include) }
    refreshPreview()
  }

  fun dismissMessage() {
    _uiState.update { it.copy(written = null, restored = null, error = null, errorFromWrite = false) }
  }

  fun cancelRestore() {
    if (_uiState.value.stage != BackupStage.CONFIRMING) return
    pendingUri = null
    _uiState.update { it.copy(stage = BackupStage.IDLE, pending = null, progress = 0f) }
  }

  fun writeBackup() {
    val state = _uiState.value
    if (state.busy || state.stage == BackupStage.RESTARTING) return
    // Controllo diretto sullo stato vivo di `recordingsLock` (non sul `StateFlow` derivato con
    // `combine`, che puo' non aver ancora emesso nel frame immediatamente successivo a `unlock()`).
    if (lockRecordingsEnabled && !recordingsLock.isEffectivelyUnlocked()) return
    val folder = state.folderUri.takeIf { it.isNotBlank() } ?: return
    running?.cancel()
    pendingUri = null
    _uiState.update { it.copy(stage = BackupStage.WRITING, pending = null, progress = 0f, error = null, errorFromWrite = false, written = null) }
    running = viewModelScope.launch {
      try {
        val currentSettings = settings.current()
        lockRecordingsEnabled = currentSettings.lockRecordingsSection
        if (currentSettings.lockRecordingsSection && !recordingsLock.isEffectivelyUnlocked()) {
          _uiState.update { it.copy(stage = BackupStage.IDLE) }
          return@launch
        }
        val result = service.write(
          tree = Uri.parse(folder),
          app = generator(),
          includeAudio = state.includeAudio,
          includeSources = state.includeSources,
        ) { progress -> _uiState.update { it.copy(progress = progress) } }
        _uiState.update {
          it.copy(
            stage = BackupStage.IDLE,
            written = result,
            progress = 1f,
            lastBackupAt = result.manifest.createdAt,
            errorFromWrite = false,
          )
        }
      } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
      } catch (failure: Throwable) {
        _uiState.update { it.copy(stage = BackupStage.IDLE, error = messageOf(failure), errorFromWrite = true, progress = 0f) }
      }
    }
  }

  /** Legge l'indice del file scelto. Non tocca ancora niente: serve solo a poter chiedere conferma. */
  fun inspect(uri: Uri) {
    val current = _uiState.value
    if (current.busy || current.stage == BackupStage.RESTARTING) return
    running?.cancel()
    pendingUri = null
    _uiState.update { it.copy(stage = BackupStage.IDLE, pending = null, error = null, errorFromWrite = false) }
    running = viewModelScope.launch {
      try {
        val manifest = service.inspect(uri)
        pendingUri = uri
        _uiState.update { it.copy(stage = BackupStage.CONFIRMING, pending = manifest, error = null, errorFromWrite = false) }
      } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
      } catch (failure: Throwable) {
        pendingUri = null
        _uiState.update { it.copy(stage = BackupStage.IDLE, pending = null, error = messageOf(failure), errorFromWrite = false) }
      }
    }
  }

  /** Il si' definitivo. Dopo questo l'app va riavviata, e lo dice la schermata. */
  fun confirmRestore() {
    if (_uiState.value.stage != BackupStage.CONFIRMING) return
    val uri = pendingUri ?: return
    pendingUri = null
    running?.cancel()
    _uiState.update {
      it.copy(
        stage = BackupStage.RESTORING,
        pending = null,
        progress = 0f,
        error = null,
        errorFromWrite = false,
      )
    }
    running = viewModelScope.launch {
      // La coda scrive sul database che sta per essere sostituito: si ferma prima, non dopo.
      runCatching { InkClipboard.clear(context) }
      runCatching { alignment.stopAll() }
      work.stopAll()
      try {
        val manifest = service.restore(uri) { progress -> _uiState.update { it.copy(progress = progress) } }
        _uiState.update {
          it.copy(stage = BackupStage.RESTARTING, restored = manifest, pending = null, progress = 1f)
        }
      } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
      } catch (failure: Throwable) {
        _uiState.update { it.copy(stage = BackupStage.IDLE, pending = null, error = messageOf(failure), errorFromWrite = false) }
        // Il ripristino non e' andato e il database e' ancora quello di prima: quello che si era
        // fermato riparte, o sync, archivio e coda restavano spenti fino al prossimo avvio.
        if (service.databaseOpen) resumeWork()
      }
    }
  }

  /** Quello che [WorkScheduler.stopAll] ha fermato, rimesso come all'avvio dell'app. */
  private suspend fun resumeWork() {
    runCatching {
      val current = settings.current()
      work.setPeriodicArchive(current.archiveEnabled, current.archiveOnlyUnmetered)
      work.setPeriodicSync(current.syncEnabled)
      if (current.syncEnabled) work.syncNow()
      // Una coda vuota si chiude subito, senza andare in primo piano: svegliarle tutte e due costa
      // niente, e i lavori interrotti dallo stop sono tornati in fila.
      dev.pampa.pampanotes.core.settings.TranscriptionProviderId.entries.forEach { work.wake(it.id) }
    }
  }

  private fun refreshPreview() {
    viewModelScope.launch {
      val state = _uiState.value
      val card = runCatching {
        service.preview(generator(), state.includeAudio, state.includeSources)
      }.getOrNull()
      _uiState.update { it.copy(preview = card) }
    }
  }

  private var pendingUri: Uri? = null

  private fun generator(): String = "Pampa Notes ${BuildConfig.VERSION_NAME}"

  /** Il perche' di un fallimento, detto nella lingua dell'app: il modulo core da' solo un codice. */
  private fun messageOf(failure: Throwable): String {
    val reason = (failure as? BackupFailure)?.reason ?: return failure.message ?: failure.javaClass.simpleName
    return context.getString(
      when (reason) {
        BackupFailure.Reason.FOLDER_GONE -> R.string.backup_failure_folder_gone
        BackupFailure.Reason.NOT_WRITABLE -> R.string.backup_failure_not_writable
        BackupFailure.Reason.CREATE -> R.string.backup_failure_create
        BackupFailure.Reason.INTERRUPTED -> R.string.backup_failure_interrupted
        BackupFailure.Reason.OPEN -> R.string.backup_failure_open
        BackupFailure.Reason.NOT_A_BACKUP -> R.string.backup_failure_not_a_backup
        BackupFailure.Reason.NEWER -> R.string.backup_failure_newer
        BackupFailure.Reason.BAD_MANIFEST -> R.string.backup_failure_bad_manifest
        BackupFailure.Reason.NO_DATABASE -> R.string.backup_failure_no_database
        BackupFailure.Reason.INCOMPLETE -> R.string.backup_failure_incomplete
        BackupFailure.Reason.UNREADABLE -> R.string.backup_failure_unreadable
      },
    )
  }

  /** L'ultimo pezzo dell'URI di una cartella SAF e' il suo nome, quando si riesce a leggerlo. */
  private fun folderNameOf(uri: String): String {
    if (uri.isBlank()) return ""
    return runCatching {
      Uri.parse(uri).lastPathSegment?.substringAfterLast(':')?.substringAfterLast('/').orEmpty()
    }.getOrDefault("")
  }
}
