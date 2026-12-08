package dev.pampa.pampanotes.recording

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.antigravity.fluidengine.audio.FluidAudioEnvelopes
import dev.antigravity.fluidengine.audio.FluidAudioRecorder
import dev.antigravity.fluidengine.audio.FluidMicrophone
import dev.antigravity.fluidengine.audio.FluidMicrophoneFailure
import dev.antigravity.fluidengine.audio.FluidPcmSource
import dev.antigravity.fluidengine.audio.FluidRecorderConfig
import dev.antigravity.fluidengine.audio.FluidRecorderStatus
import dev.antigravity.fluidengine.audio.FluidRecording
import dev.antigravity.fluidengine.audio.FluidRecordingFormat
import dev.antigravity.fluidengine.foundation.audio.FluidAudioEnvelope
import dev.antigravity.fluidengine.foundation.audio.FluidRecordingQuality
import dev.antigravity.fluidengine.ui.fluid.FluidRecorderPhase
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.db.FolderEntity
import dev.pampa.pampanotes.core.db.SessionDao
import dev.pampa.pampanotes.core.db.SourceKind
import dev.pampa.pampanotes.core.db.SourceStatus
import dev.pampa.pampanotes.core.files.AppFiles
import dev.pampa.pampanotes.core.files.Hashing
import dev.pampa.pampanotes.core.importing.AudioImporter
import dev.pampa.pampanotes.core.importing.AudioPlacement
import dev.pampa.pampanotes.core.importing.ImportCandidate
import dev.pampa.pampanotes.core.importing.RecordingOrigin
import dev.pampa.pampanotes.core.model.Dates
import dev.pampa.pampanotes.core.model.Ids
import dev.pampa.pampanotes.core.repo.FolderRepository
import dev.pampa.pampanotes.core.repo.NoteRepository
import dev.pampa.pampanotes.core.repo.PersonalScope
import dev.pampa.pampanotes.core.repo.TranscriptionRepository
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import dev.pampa.pampanotes.core.settings.TranscriptionProviderId
import dev.pampa.pampanotes.player.PlaybackCoordinator
import dev.pampa.pampanotes.work.WorkScheduler
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Destinazione dove verra' salvata la registrazione vocale nativa. */
sealed interface RecordingTarget {
  /** Accoda come nuova sessione in una nota gia' aperta. */
  data class IntoNote(val noteId: String, val noteTitle: String) : RecordingTarget

  /** Crea una nuova nota dentro una cartella specifica (materia o Registrazioni). */
  data class IntoFolder(val folderId: String, val folderName: String, val isPersonal: Boolean) : RecordingTarget

  /** Nuova nota rapida nella sezione «Registrazioni» (crea la cartella se manca). */
  data object QuickPersonal : RecordingTarget
}

/** Esito di una registrazione appena salvata nella libreria di Pampa Notes. */
data class SavedRecordingResult(
  val noteId: String,
  val sessionId: String,
  val durationMs: Long,
  val title: String,
  val isPersonal: Boolean = false,
)

data class VoiceRecorderUiState(
  val open: Boolean = false,
  val minimized: Boolean = false,
  val phase: FluidRecorderPhase = FluidRecorderPhase.Idle,
  val target: RecordingTarget = RecordingTarget.QuickPersonal,
  val targetIsPersonal: Boolean = true,
  val title: String = "",
  val subtitle: String = "",
  val quality: FluidRecordingQuality = FluidRecordingQuality.Standard,
  val trimSilence: Boolean = false,
  val clipping: Boolean = false,
  val interrupted: Boolean = false,
  val saving: Boolean = false,
  val errorRes: Int? = null,
  val lastSaved: SavedRecordingResult? = null,
) {
  val isActive: Boolean get() = phase != FluidRecorderPhase.Idle
}

/**
 * Controllore condiviso del registratore vocale nativo (`engine-audio`, D-06).
 *
 * Tutte le transizioni di stato (`startRecording`, `pause`, `resume`, `finish`, `discard`,
 * `onForegroundServiceFailed`, `recoverOrCleanDrafts`) sono serializzate tramite [commandMutex]
 * (che resta acquisito attraverso ogni sospensione), evitando doppi avvii, corse fra recupero
 * bozze e registrazione attiva, o perdita di file in caso di errore di salvataggio.
 */
@Singleton
@OptIn(ExperimentalCoroutinesApi::class)
class VoiceRecorderController internal constructor(
  private val appContext: Context,
  private val settingsStore: PampaSettingsStore,
  private val folders: FolderRepository,
  private val notes: NoteRepository,
  private val sessions: SessionDao,
  private val audioImporter: AudioImporter,
  private val transcription: TranscriptionRepository,
  private val scheduler: WorkScheduler,
  private val playbackCoordinator: PlaybackCoordinator?,
  private val files: AppFiles,
  private val recorderFactory: (FluidRecorderConfig) -> FluidAudioRecorder,
  private val serviceBridge: ServiceBridge,
  private val hasMicPermission: () -> Boolean,
  private val commandDispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
) {

  internal interface ServiceBridge {
    suspend fun startAndConfirm(token: Long, paused: Boolean): Boolean
    fun update(token: Long, paused: Boolean)
    fun stop(token: Long)
    fun isActive(token: Long): Boolean
  }

  @Inject
  constructor(
    @ApplicationContext context: Context,
    settingsStore: PampaSettingsStore,
    folders: FolderRepository,
    notes: NoteRepository,
    sessions: SessionDao,
    audioImporter: AudioImporter,
    transcription: TranscriptionRepository,
    scheduler: WorkScheduler,
    playbackCoordinator: PlaybackCoordinator,
    files: AppFiles,
  ) : this(
    appContext = context.applicationContext,
    settingsStore = settingsStore,
    folders = folders,
    notes = notes,
    sessions = sessions,
    audioImporter = audioImporter,
    transcription = transcription,
    scheduler = scheduler,
    playbackCoordinator = playbackCoordinator,
    files = files,
    recorderFactory = { config -> FluidAudioRecorder(FluidMicrophone(context.applicationContext, config.microphone), config) },
    serviceBridge = object : ServiceBridge {
      override suspend fun startAndConfirm(token: Long, paused: Boolean): Boolean =
        VoiceRecorderService.startAndConfirm(context.applicationContext, token, paused)
      override fun update(token: Long, paused: Boolean) =
        VoiceRecorderService.update(context.applicationContext, token, paused)
      override fun stop(token: Long) =
        VoiceRecorderService.stop(context.applicationContext, token)
      override fun isActive(token: Long): Boolean =
        VoiceRecorderService.isActive(token)
    },
    hasMicPermission = {
      ContextCompat.checkSelfPermission(context.applicationContext, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED
    },
  )

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val commandMutex = Mutex()
  private val tokenCounter = AtomicLong(0L)

  private val _uiState = MutableStateFlow(VoiceRecorderUiState())
  val uiState: StateFlow<VoiceRecorderUiState> = _uiState.asStateFlow()

  @Volatile
  private var activeRecorder: FluidAudioRecorder = recorderFactory(FluidRecorderConfig())
  @Volatile
  private var activeToken: Long = 0L
  @Volatile
  private var starting: Boolean = false
  @Volatile
  private var activeDraftFile: File? = null
  @Volatile
  private var activeStartedAtMs: Long = 0L

  private var statusJob: Job? = null
  private var clippingJob: Job? = null

  val envelope: FluidAudioEnvelope get() = activeRecorder.envelope

  fun elapsedMillis(): Long = activeRecorder.elapsedMillis()

  init {
    scope.launch {
      settingsStore.settings.collect { settings ->
        val quality = FluidRecordingQuality.byId(settings.recordingQualityId) ?: FluidRecordingQuality.Standard
        _uiState.update { state ->
          if (state.isActive || starting) state
          else state.copy(quality = quality, trimSilence = settings.recordingTrimSilence)
        }
      }
    }
  }

  /**
   * Apre il pannello del registratore per [target]. Se una registrazione e' gia' in avvio, in corso
   * o in salvataggio, la riporta in primo piano senza toccare la destinazione ne' perdere audio.
   */
  fun openFor(target: RecordingTarget) {
    _uiState.update { state ->
      if (state.isActive || state.saving || starting) {
        state.copy(open = true, minimized = false, errorRes = null)
      } else {
        val (title, subtitle) = labelsFor(target)
        val initialPersonal = when (target) {
          RecordingTarget.QuickPersonal -> true
          is RecordingTarget.IntoFolder -> target.isPersonal
          // Fail-closed finche' non controlliamo Room: evita di esporre il titolo di una nota personale.
          is RecordingTarget.IntoNote -> true
        }
        state.copy(
          open = true,
          minimized = false,
          target = target,
          targetIsPersonal = initialPersonal,
          title = title,
          subtitle = subtitle,
          errorRes = null,
          interrupted = false,
          clipping = false,
        )
      }
    }
    if (target is RecordingTarget.IntoNote) {
      scope.launch(Dispatchers.IO) {
        val personal = runCatching {
          val note = notes.get(target.noteId)
          note == null || PersonalScope.isPersonal(note.folderId, folders.all())
        }.getOrDefault(true)
        _uiState.update { current ->
          if (current.target == target) current.copy(targetIsPersonal = personal) else current
        }
      }
    }
  }

  fun minimize() {
    _uiState.update { state ->
      if (state.isActive) state.copy(minimized = true) else state.copy(open = false, minimized = false)
    }
  }

  fun restore() {
    _uiState.update { state -> state.copy(open = true, minimized = false) }
  }

  fun closeIfIdle() {
    _uiState.update { state ->
      if (!state.isActive && !state.saving && !starting) {
        state.copy(open = false, minimized = false, errorRes = null)
      } else {
        state
      }
    }
  }

  fun clearError() {
    _uiState.update { it.copy(errorRes = null) }
  }

  fun consumeLastSaved() {
    _uiState.update { it.copy(lastSaved = null) }
  }

  /** Avvia la cattura sul target corrente (richiede che `RECORD_AUDIO` sia gia' stato concesso). */
  fun startRecording() {
    scope.launch(commandDispatcher) {
      commandMutex.withLock {
        val snapshot = _uiState.value
        if (snapshot.isActive || snapshot.saving || starting || activeToken != 0L) return@withLock
        if (!hasMicPermission()) {
          _uiState.update { it.copy(errorRes = R.string.recorder_error_permission) }
          return@withLock
        }

        starting = true
        val reservedTarget = snapshot.target
        var token = 0L
        var targetFile: File? = null
        var startedRecorder = false
        try {
          val settings = runCatching { settingsStore.current() }.getOrNull()
          val quality = FluidRecordingQuality.byId(settings?.recordingQualityId ?: snapshot.quality.id)
            ?: FluidRecordingQuality.Standard
          val trimSilence = settings?.recordingTrimSilence ?: snapshot.trimSilence
          val config = FluidRecorderConfig(trimSilence = trimSilence).with(quality)
          val format = FluidRecordingFormat.of(quality)

          playbackCoordinator?.pauseIfPlaying()

          val draftDir = draftsDir(appContext).apply { mkdirs() }
          val draft = File(draftDir, "rec-${UUID.randomUUID()}.${format.extension}")
          targetFile = draft
          token = tokenCounter.incrementAndGet()

          // Attende la conferma effettiva di `startForeground()` prima di aprire il microfono:
          // nessuna cattura senza FGS attivo e nessun `stopService()` in corsa con `startForegroundService()`.
          val fgsConfirmed = serviceBridge.startAndConfirm(token, paused = false)
          if (!fgsConfirmed) {
            _uiState.update { it.copy(phase = FluidRecorderPhase.Idle, errorRes = R.string.recorder_error_service) }
            return@withLock
          }

          val recorder = recorderFactory(config)
          activeToken = token
          activeRecorder = recorder
          activeDraftFile = draft
          activeStartedAtMs = System.currentTimeMillis()
          attachRecorderObservers(recorder, token)

          val started = recorder.start(draft, quality)
          if (!started) {
            val failRes = failureMessageRes((recorder.status.value as? FluidRecorderStatus.Failed)?.reason)
            activeToken = 0L
            activeDraftFile = null
            detachRecorderObservers()
            runCatching { recorder.reset() }
            serviceBridge.stop(token)
            deleteWithSidecar(draft)
            _uiState.update { it.copy(phase = FluidRecorderPhase.Idle, errorRes = failRes) }
            return@withLock
          }

          startedRecorder = true
          // Persiste la destinazione scelta accanto alla bozza: in caso di crash o import fallito,
          // `recoverOrCleanDrafts()` potra' ripristinare la registrazione nella nota/cartella originale.
          writeTargetSidecar(draft, reservedTarget)
          val personal = isTargetPersonal(reservedTarget)
          _uiState.update {
            it.copy(
              open = true,
              minimized = false,
              phase = FluidRecorderPhase.Recording,
              target = reservedTarget,
              targetIsPersonal = personal,
              quality = quality,
              trimSilence = trimSilence,
              errorRes = null,
              interrupted = false,
            )
          }
        } catch (cancelled: CancellationException) {
          if (!startedRecorder && token != 0L) {
            activeToken = 0L
            activeDraftFile = null
            detachRecorderObservers()
            serviceBridge.stop(token)
            targetFile?.let(::deleteWithSidecar)
          }
          throw cancelled
        } catch (error: Exception) {
          Log.w(LOG_TAG, "Failed starting voice recording", error)
          if (!startedRecorder && token != 0L) {
            activeToken = 0L
            activeDraftFile = null
            detachRecorderObservers()
            serviceBridge.stop(token)
            targetFile?.let(::deleteWithSidecar)
          }
          _uiState.update { it.copy(phase = FluidRecorderPhase.Idle, errorRes = R.string.recorder_error_generic) }
        } finally {
          starting = false
        }
      }
    }
  }

  fun pause() {
    scope.launch(commandDispatcher) {
      commandMutex.withLock {
        val token = activeToken
        val state = _uiState.value
        if (token == 0L || state.saving) return@withLock
        if (activeRecorder.status.value !is FluidRecorderStatus.Recording) return@withLock
        activeRecorder.pause()
        _uiState.update { it.copy(phase = FluidRecorderPhase.Paused) }
        serviceBridge.update(token, paused = true)
      }
    }
  }

  fun resume() {
    scope.launch(commandDispatcher) {
      commandMutex.withLock {
        val token = activeToken
        val state = _uiState.value
        if (token == 0L || state.saving) return@withLock
        if (activeRecorder.status.value !is FluidRecorderStatus.Paused) return@withLock
        if (!hasMicPermission()) {
          _uiState.update { it.copy(errorRes = R.string.recorder_error_permission) }
          return@withLock
        }
        // Impedisce la ripresa senza servizio FGS attivo (es. servizio ucciso dal sistema in pausa).
        if (!serviceBridge.isActive(token)) {
          val restarted = serviceBridge.startAndConfirm(token, paused = false)
          if (!restarted) {
            _uiState.update { it.copy(errorRes = R.string.recorder_error_service) }
            return@withLock
          }
        }
        playbackCoordinator?.pauseIfPlaying()
        val resumed = activeRecorder.resume()
        if (resumed) {
          serviceBridge.update(token, paused = false)
          _uiState.update { it.copy(phase = FluidRecorderPhase.Recording, errorRes = null, interrupted = false) }
        } else {
          val failRes = failureMessageRes((activeRecorder.status.value as? FluidRecorderStatus.Failed)?.reason)
          _uiState.update { it.copy(errorRes = failRes) }
        }
      }
    }
  }

  /** Conclude la registrazione, verifica l'esito reale dell'import e conserva la bozza in caso di errore. */
  fun finish() {
    scope.launch(commandDispatcher) {
      commandMutex.withLock {
        val token = activeToken
        val state = _uiState.value
        if (token == 0L || !state.isActive || state.saving) return@withLock
        _uiState.update { it.copy(saving = true, errorRes = null) }
        val startedAt = activeStartedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()
        val draftFile = activeDraftFile
        val target = state.target
        var recording: FluidRecording? = null
        try {
          recording = activeRecorder.stop()
          activeToken = 0L
          activeDraftFile = null
          detachRecorderObservers()
          serviceBridge.stop(token)
          if (recording == null || !recording.file.isFile || recording.file.length() == 0L) {
            draftFile?.let(::deleteWithSidecar)
            runCatching { activeRecorder.reset() }
            _uiState.update {
              it.copy(
                saving = false,
                phase = FluidRecorderPhase.Idle,
                errorRes = R.string.recorder_error_save_failed,
              )
            }
            return@withLock
          }
          val saved = persistRecording(recording, target, startedAt)
          // Elimina bozza e sidecar temporaneo SOLO dopo che l'import ha restituito `SourceStatus.OK`.
          deleteWithSidecar(recording.file)
          runCatching { activeRecorder.reset() }
          _uiState.update {
            it.copy(
              open = false,
              minimized = false,
              phase = FluidRecorderPhase.Idle,
              saving = false,
              clipping = false,
              interrupted = false,
              errorRes = null,
              lastSaved = saved,
            )
          }
        } catch (cancelled: CancellationException) {
          activeToken = 0L
          activeDraftFile = null
          detachRecorderObservers()
          serviceBridge.stop(token)
          throw cancelled
        } catch (error: Exception) {
          activeToken = 0L
          activeDraftFile = null
          detachRecorderObservers()
          serviceBridge.stop(token)
          runCatching { activeRecorder.reset() }
          // Mantiene intatta la bozza audio su disco (`recording?.file`) per il recupero automatico al riavvio/retry.
          Log.w(LOG_TAG, "Failed saving voice recording (draft preserved for recovery)", error)
          _uiState.update {
            it.copy(
              saving = false,
              phase = FluidRecorderPhase.Idle,
              errorRes = R.string.recorder_error_save_failed,
            )
          }
        }
      }
    }
  }

  /** Scarta la registrazione corrente e cancella subito i file temporanei. */
  fun discard() {
    scope.launch(commandDispatcher) {
      commandMutex.withLock {
        if (_uiState.value.saving) return@withLock
        val token = activeToken
        val draft = activeDraftFile
        activeToken = 0L
        activeDraftFile = null
        detachRecorderObservers()
        runCatching { activeRecorder.discard() }
        runCatching { activeRecorder.reset() }
        if (token != 0L) serviceBridge.stop(token)
        draft?.let(::deleteWithSidecar)
        _uiState.update {
          it.copy(
            open = false,
            minimized = false,
            phase = FluidRecorderPhase.Idle,
            clipping = false,
            interrupted = false,
            errorRes = null,
          )
        }
      }
    }
  }

  /** Segnalato da [VoiceRecorderService] se la promozione a foreground service fallisce dopo l'avvio. */
  internal fun onForegroundServiceFailed(token: Long, @Suppress("UNUSED_PARAMETER") error: Throwable) {
    scope.launch(commandDispatcher) {
      commandMutex.withLock {
        if (token != 0L && activeToken != token) return@withLock
        if (activeRecorder.status.value is FluidRecorderStatus.Recording) {
          runCatching { activeRecorder.pause() }
        }
        _uiState.update {
          it.copy(
            phase = if (it.isActive) FluidRecorderPhase.Paused else FluidRecorderPhase.Idle,
            errorRes = R.string.recorder_error_service,
          )
        }
      }
    }
  }

  /**
   * Recupera eventuali bozze audio valide rimaste in `recordings-draft` (sia WAV da crash improvvisi
   * con header RIFF/data a zero, sia M4A finalizzati rimasti dopo un errore di salvataggio) e
   * cancella solo i file effettivamente irrecuperabili o gia' importati con successo.
   *
   * Coordinata tramite [commandMutex] con [startRecording] per non interferire mai con una bozza viva.
   */
  suspend fun recoverOrCleanDrafts(): Int = commandMutex.withLock {
    withContext(Dispatchers.IO) {
      val dir = draftsDir(appContext)
      if (!dir.isDirectory) return@withContext 0
      val activePath = activeDraftFile?.let { runCatching { it.canonicalPath }.getOrNull() }
      val entries = dir.listFiles().orEmpty()
      var recoveredCount = 0
      for (file in entries) {
        if (!file.isFile) continue
        if (activePath != null && runCatching { file.canonicalPath }.getOrNull() == activePath) continue
        if (file.name.endsWith(".fluidwave") || file.name.endsWith(TARGET_SIDECAR_SUFFIX)) continue

        // Acquisisce la data originale PRIMA di qualunque riparazione d'header WAV.
        val originalModifiedAt = file.lastModified().takeIf { it > 0L } ?: System.currentTimeMillis()
        val isWav = file.extension.equals("wav", ignoreCase = true)
        val isM4a = file.extension.equals("m4a", ignoreCase = true)

        val format: FluidRecordingFormat? = when {
          isWav -> FluidRecordingFormat.Wav
          isM4a -> FluidRecordingFormat.Aac
          else -> null
        }

        val durationMs = when {
          isWav && file.length() > WAV_MIN_RECOVERABLE_BYTES ->
            repairAndMeasureWavDurationMs(file).takeIf { it > 0L } ?: audioImporter.probeDuration(file)
          isM4a && file.length() > 0L ->
            audioImporter.probeDuration(file)
          else -> 0L
        }

        if (format != null && durationMs >= MIN_RECOVERABLE_MS) {
          // Se un errore tardivo (es. transazione metadati finale) ha lasciato la bozza su disco
          // dopo aver gia' persistito la parte audio in Room, completa eventuale sidecar `.fluidwave`
          // e rimuove la bozza senza creare un duplicato (conservandola se la copia del sidecar fallisce).
          val draftSha = runCatching { file.inputStream().use(Hashing::sha256) }.getOrNull()
          val alreadyPersisted = draftSha?.let { sha ->
            runCatching { audioImporter.findPartsBySha256(sha) }.getOrDefault(emptyList())
          }?.firstOrNull { part -> files.audioFile(part.fileName).isFile }
          if (alreadyPersisted != null) {
            val targetAudio = files.audioFile(alreadyPersisted.fileName)
            val draftWave = FluidAudioEnvelopes.sidecar(file)
            val targetWave = FluidAudioEnvelopes.sidecar(targetAudio)
            val draftWaveReadable = draftWave.isFile &&
              runCatching { draftWave.inputStream().buffered().use { FluidAudioEnvelope.read(it) } }.isSuccess
            val targetWaveValid = isValidSidecar(targetWave, targetAudio)
            val waveCopiedOrNotNeeded = !draftWaveReadable || targetWaveValid ||
              copySidecarAtomically(draftWave, targetWave, targetAudio)
            if (waveCopiedOrNotNeeded) {
              deleteWithSidecar(file)
            }
            continue
          }
          val recoveredTarget = readRecoveredTarget(file)
          // `lastModified()` coincide con la fine della scrittura prima del crash: sottraiamo la
          // durata effettiva per ottenere l'istante di inizio registrazione.
          val estimatedStartedAt = (originalModifiedAt - durationMs).coerceAtLeast(0L)
          val importedOk = runCatching {
            val envelope = FluidAudioEnvelopes.load(file)
            val rec = FluidRecording(
              file = file,
              durationMillis = durationMs,
              envelope = envelope ?: FluidAudioEnvelope.Empty,
              format = format,
              trimmed = false,
            )
            persistRecording(
              recording = rec,
              target = recoveredTarget,
              startedAtMs = estimatedStartedAt,
              recovered = true,
            )
            true
          }.onFailure { error ->
            if (error is CancellationException) throw error
            Log.w(LOG_TAG, "Unable to recover orphan recording ${file.name}; preserving draft", error)
          }.getOrDefault(false)

          if (importedOk) {
            recoveredCount++
            deleteWithSidecar(file)
          }
        } else {
          // File troncato, vuoto o non leggibile: davvero irrecuperabile, rimuovilo.
          deleteWithSidecar(file)
        }
      }
      // Elimina eventuali sidecar `.fluidwave` e `.target.json` rimasti senza il file audio corrispondente.
      dir.listFiles()?.forEach { sidecar ->
        if (!sidecar.isFile) return@forEach
        val suffix = when {
          sidecar.name.endsWith(".fluidwave") -> ".fluidwave"
          sidecar.name.endsWith(TARGET_SIDECAR_SUFFIX) -> TARGET_SIDECAR_SUFFIX
          else -> return@forEach
        }
        val audio = File(sidecar.parentFile, sidecar.name.removeSuffix(suffix))
        if (!audio.exists()) runCatching { sidecar.delete() }
      }
      recoveredCount
    }
  }

  private fun detachRecorderObservers() {
    statusJob?.cancel()
    statusJob = null
    clippingJob?.cancel()
    clippingJob = null
  }

  private fun attachRecorderObservers(recorder: FluidAudioRecorder, token: Long) {
    detachRecorderObservers()
    statusJob = scope.launch {
      recorder.status.collect { status ->
        if (activeToken != token) return@collect
        when (status) {
          FluidRecorderStatus.Idle -> {
            _uiState.update { s -> if (s.saving) s else s.copy(phase = FluidRecorderPhase.Idle, interrupted = false) }
          }
          is FluidRecorderStatus.Recording -> {
            _uiState.update { it.copy(phase = FluidRecorderPhase.Recording, interrupted = false) }
            serviceBridge.update(token, paused = false)
          }
          is FluidRecorderStatus.Paused -> {
            _uiState.update { it.copy(phase = FluidRecorderPhase.Paused, interrupted = status.interrupted) }
            serviceBridge.update(token, paused = true)
          }
          is FluidRecorderStatus.Finished -> Unit
          is FluidRecorderStatus.Failed -> {
            val res = failureMessageRes(status.reason)
            _uiState.update { state ->
              if (state.saving) state else state.copy(errorRes = res)
            }
          }
        }
      }
    }
    clippingJob = scope.launch {
      recorder.clipping.collect { clip ->
        if (activeToken != token) return@collect
        _uiState.update { it.copy(clipping = clip) }
      }
    }
  }

  private suspend fun isTargetPersonal(target: RecordingTarget): Boolean = withContext(Dispatchers.IO) {
    when (target) {
      RecordingTarget.QuickPersonal -> true
      is RecordingTarget.IntoFolder -> target.isPersonal
      is RecordingTarget.IntoNote -> {
        val note = notes.get(target.noteId) ?: return@withContext true
        PersonalScope.isPersonal(note.folderId, folders.all())
      }
    }
  }

  private suspend fun persistRecording(
    recording: FluidRecording,
    target: RecordingTarget,
    startedAtMs: Long,
    recovered: Boolean = false,
  ): SavedRecordingResult = withContext(Dispatchers.IO) {
    val zone = ZoneId.systemDefault()
    val localDateTime = Instant.ofEpochMilli(startedAtMs).atZone(zone).toLocalDateTime().truncatedTo(ChronoUnit.MILLIS)
    val timeStampLabel = TIME_LABEL.format(localDateTime)
    val defaultTitle = if (recovered) {
      appContext.getString(R.string.recorder_recovered_title, timeStampLabel)
    } else {
      appContext.getString(R.string.recorder_saved_note_title, timeStampLabel)
    }
    val sessionTitle = if (recovered) {
      appContext.getString(R.string.recorder_recovered_session, timeStampLabel)
    } else {
      appContext.getString(R.string.recorder_session_title, timeStampLabel)
    }

    var createdNoteId: String? = null
    val (noteId, noteTitle, noteFolderId) = when (target) {
      is RecordingTarget.IntoNote -> {
        val existing = notes.get(target.noteId)
        if (existing != null) {
          Triple(existing.id, existing.title, existing.folderId)
        } else {
          val folderId = ensurePersonalFolder()
          val created = notes.create(folderId = folderId, title = defaultTitle)
          createdNoteId = created.id
          Triple(created.id, created.title, created.folderId)
        }
      }
      is RecordingTarget.IntoFolder -> {
        val folderId = folders.get(target.folderId)?.id ?: ensurePersonalFolder()
        val created = notes.create(folderId = folderId, title = defaultTitle)
        createdNoteId = created.id
        Triple(created.id, created.title, created.folderId)
      }
      RecordingTarget.QuickPersonal -> {
        val folderId = ensurePersonalFolder()
        val created = notes.create(folderId = folderId, title = defaultTitle)
        createdNoteId = created.id
        Triple(created.id, created.title, created.folderId)
      }
    }

    val item = try {
      val sha256 = recording.file.inputStream().use(Hashing::sha256)
      val displayName = "${sessionTitle.replace('/', '-')}.${recording.format.extension}"
      val candidate = ImportCandidate(
        id = Ids.newId(),
        uri = null,
        file = recording.file,
        displayName = displayName,
        kind = SourceKind.AUDIO,
        mime = recording.format.mimeType,
        sizeBytes = recording.file.length(),
        sha256 = sha256,
        durationMs = recording.durationMillis,
        recordedAtMillis = startedAtMs,
        recordingOrigin = RecordingOrigin(
          epochMs = startedAtMs,
          local = localDateTime.toString(),
          zoneId = zone.id,
          source = "in_app_recorder",
          precision = "millisecond",
        ),
      )

      val dayString = localDateTime.toLocalDate().toString()
      val imported = audioImporter.importAll(
        candidates = listOf(candidate),
        noteId = noteId,
        placement = AudioPlacement.NewSession(date = dayString.ifBlank { Dates.today() }, title = sessionTitle),
      )
      val first = imported.firstOrNull()
      if (first == null || first.status != SourceStatus.OK || first.sessionId.isNullOrBlank()) {
        throw IOException(first?.detail ?: "Audio import failed (${first?.status})")
      }
      first
    } catch (t: Throwable) {
      // Evita di lasciare note vuote in libreria se l'import fallisce prima di salvare l'audio,
      // ma NON elimina mai la nota se una parte audio e' gia' stata persistita (errore tardivo).
      createdNoteId?.let { id ->
        runCatching {
          val hasPersistedAudio = sessions.byNote(id).any { it.parts.isNotEmpty() }
          if (!hasPersistedAudio) notes.delete(id)
        }
      }
      throw t
    }

    val sessionId = item.sessionId!!
    runCatching { notes.touch(noteId) }

    // Copia il sidecar `.fluidwave` accanto al file finale archiviato usando il nome esatto restituito dall'importer.
    val storedAudioName = item.storedFileName
    val draftSidecar = FluidAudioEnvelopes.sidecar(recording.file)
    if (!storedAudioName.isNullOrBlank() && draftSidecar.isFile) {
      val storedAudio = files.audioFile(storedAudioName)
      runCatching { draftSidecar.copyTo(FluidAudioEnvelopes.sidecar(storedAudio), overwrite = true) }
    }

    val isPersonal = runCatching { PersonalScope.isPersonal(noteFolderId, folders.all()) }.getOrDefault(true)
    schedulePostSaveWork(noteId, sessionId, isPersonal)
    SavedRecordingResult(
      noteId = noteId,
      sessionId = sessionId,
      durationMs = recording.durationMillis,
      title = noteTitle,
      isPersonal = isPersonal,
    )
  }

  private suspend fun ensurePersonalFolder(): String {
    val all = folders.all()
    val existing = all.firstOrNull { it.isPersonal }
    if (existing != null) return existing.id
    val fallback = appContext.getString(R.string.recordings_title)
    return folders.create(name = fallback, untitled = fallback, kind = FolderEntity.KIND_PERSONAL).id
  }

  private suspend fun schedulePostSaveWork(noteId: String, sessionId: String, isPersonal: Boolean) {
    runCatching {
      val settings = settingsStore.current()
      if (settings.archiveEnabled) scheduler.archiveNow(settings.archiveOnlyUnmetered)
      if (settings.syncEnabled) scheduler.syncNow()
      if (!settings.autoTranscribeOnImport || sessionId.isBlank()) return
      // Stessa tutela privacy dell'import: le registrazioni personali si trascrivono in automatico
      // solo verso il computer di casa (`CUSTOM`), mai sul cloud a pagamento senza conferma.
      if (isPersonal && settings.transcriptionProvider != TranscriptionProviderId.CUSTOM) return
      val provider = settings.transcriptionProvider
      val job = transcription.enqueue(sessionId, provider)
      if (job != null) {
        scheduler.kick(provider.id)
      }
    }.onFailure { error ->
      if (error is CancellationException) throw error
      Log.w(LOG_TAG, "Post-save scheduling skipped for recording $noteId/$sessionId", error)
    }
  }

  private fun labelsFor(target: RecordingTarget): Pair<String, String> = when (target) {
    is RecordingTarget.IntoNote -> target.noteTitle.ifBlank { appContext.getString(R.string.recorder_default_title) } to
      appContext.getString(R.string.recorder_target_note)
    is RecordingTarget.IntoFolder -> appContext.getString(R.string.recorder_default_title) to
      appContext.getString(R.string.recorder_target_folder, target.folderName)
    RecordingTarget.QuickPersonal -> appContext.getString(R.string.recorder_default_title) to
      appContext.getString(R.string.recordings_title)
  }

  private fun targetSidecar(audioFile: File): File =
    File(audioFile.parentFile, "${audioFile.name}$TARGET_SIDECAR_SUFFIX")

  private fun writeTargetSidecar(audioFile: File, target: RecordingTarget) {
    runCatching {
      val json = JSONObject().apply {
        when (target) {
          RecordingTarget.QuickPersonal -> put("kind", "quick")
          is RecordingTarget.IntoNote -> {
            put("kind", "note")
            put("noteId", target.noteId)
            put("noteTitle", target.noteTitle)
          }
          is RecordingTarget.IntoFolder -> {
            put("kind", "folder")
            put("folderId", target.folderId)
            put("folderName", target.folderName)
            put("isPersonal", target.isPersonal)
          }
        }
      }
      targetSidecar(audioFile).writeText(json.toString())
    }
  }

  private suspend fun readRecoveredTarget(audioFile: File): RecordingTarget {
    val sidecar = targetSidecar(audioFile)
    if (!sidecar.isFile) return RecordingTarget.QuickPersonal
    val parsed = runCatching { JSONObject(sidecar.readText()) }.getOrNull() ?: return RecordingTarget.QuickPersonal
    return when (parsed.optString("kind")) {
      "note" -> {
        val noteId = parsed.optString("noteId")
        val existing = noteId.takeIf { it.isNotBlank() }?.let { runCatching { notes.get(it) }.getOrNull() }
        if (existing != null) {
          RecordingTarget.IntoNote(existing.id, existing.title.ifBlank { parsed.optString("noteTitle") })
        } else {
          RecordingTarget.QuickPersonal
        }
      }
      "folder" -> {
        val folderId = parsed.optString("folderId")
        val existing = folderId.takeIf { it.isNotBlank() }?.let { runCatching { folders.get(it) }.getOrNull() }
        if (existing != null) {
          val personal = runCatching { PersonalScope.isPersonal(existing.id, folders.all()) }
            .getOrDefault(parsed.optBoolean("isPersonal", false))
          RecordingTarget.IntoFolder(existing.id, existing.name.ifBlank { parsed.optString("folderName") }, personal)
        } else {
          RecordingTarget.QuickPersonal
        }
      }
      else -> RecordingTarget.QuickPersonal
    }
  }

  private fun isValidSidecar(sidecar: File, audio: File): Boolean =
    sidecar.isFile &&
      sidecar.lastModified() >= audio.lastModified() &&
      runCatching { sidecar.inputStream().buffered().use { FluidAudioEnvelope.read(it) } }.isSuccess

  private fun copySidecarAtomically(sourceWave: File, targetWave: File, targetAudio: File): Boolean {
    val tmp = File(targetWave.parentFile, "${targetWave.name}.${UUID.randomUUID()}.tmp")
    return try {
      sourceWave.copyTo(tmp, overwrite = true)
      if (tmp.lastModified() < targetAudio.lastModified()) {
        val minMtime = maxOf(System.currentTimeMillis(), targetAudio.lastModified())
        tmp.setLastModified(minMtime)
      }
      if (!isValidSidecar(tmp, targetAudio)) {
        runCatching { tmp.delete() }
        return false
      }
      Files.move(
        tmp.toPath(),
        targetWave.toPath(),
        StandardCopyOption.REPLACE_EXISTING,
        StandardCopyOption.ATOMIC_MOVE,
      )
      isValidSidecar(targetWave, targetAudio)
    } catch (_: Throwable) {
      runCatching { tmp.delete() }
      false
    }
  }

  private fun deleteWithSidecar(file: File) {
    runCatching { file.delete() }
    runCatching { FluidAudioEnvelopes.sidecar(file).delete() }
    runCatching { targetSidecar(file).delete() }
  }

  /**
   * Ripara eventuali dimensioni RIFF/data rimaste a zero in un WAV interrotto da un crash improvviso
   * e restituisce la durata effettiva in millisecondi calcolata dall'header PCM.
   */
  private fun repairAndMeasureWavDurationMs(file: File): Long = runCatching {
    if (file.length() <= 44L) return 0L
    RandomAccessFile(file, "rw").use { raf ->
      val header = ByteArray(44)
      if (raf.read(header) != 44) return 0L
      val riff = String(header, 0, 4, Charsets.US_ASCII)
      val wave = String(header, 8, 4, Charsets.US_ASCII)
      val fmt = String(header, 12, 4, Charsets.US_ASCII)
      val data = String(header, 36, 4, Charsets.US_ASCII)
      if (riff != "RIFF" || wave != "WAVE" || fmt != "fmt " || data != "data") return 0L
      val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
      val audioFormat = buf.getShort(20).toInt() and 0xFFFF
      val channels = buf.getShort(22).toInt() and 0xFFFF
      val sampleRate = buf.getInt(24)
      val bitsPerSample = buf.getShort(34).toInt() and 0xFFFF
      if (audioFormat != 1 || channels !in 1..2 || sampleRate !in 8_000..192_000 || bitsPerSample !in setOf(8, 16, 24, 32)) {
        return 0L
      }
      val blockAlign = channels * (bitsPerSample / 8)
      val rawPayload = (raf.length() - 44L).coerceAtLeast(0L)
      val alignedPayload = (rawPayload / blockAlign) * blockAlign
      if (alignedPayload <= 0L) return 0L
      val maxChunk = Int.MAX_VALUE.toLong() - 36L
      val safePayload = alignedPayload.coerceAtMost(maxChunk)
      if (raf.length() != 44L + safePayload) {
        raf.setLength(44L + safePayload)
      }
      val recordedRiff = buf.getInt(4).toLong() and 0xFFFFFFFFL
      val recordedData = buf.getInt(40).toLong() and 0xFFFFFFFFL
      if (recordedRiff != 36L + safePayload || recordedData != safePayload) {
        val patch = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        raf.seek(4L)
        patch.putInt(0, (36L + safePayload).toInt())
        raf.write(patch.array())
        raf.seek(40L)
        patch.putInt(0, safePayload.toInt())
        raf.write(patch.array())
      }
      val byteRate = sampleRate.toLong() * blockAlign
      (safePayload * 1_000L) / byteRate
    }
  }.getOrDefault(0L)

  private fun failureMessageRes(reason: FluidMicrophoneFailure?): Int = when (reason) {
    FluidMicrophoneFailure.Unavailable -> R.string.recorder_error_permission
    FluidMicrophoneFailure.Busy -> R.string.recorder_error_busy
    else -> R.string.recorder_error_generic
  }

  companion object {
    private const val LOG_TAG = "PampaNotes"
    private const val DRAFTS_DIR_NAME = "recordings-draft"
    private const val TARGET_SIDECAR_SUFFIX = ".target.json"
    private const val WAV_MIN_RECOVERABLE_BYTES = 4_096L
    private const val MIN_RECOVERABLE_MS = 500L
    private val TIME_LABEL: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())

    fun draftsDir(context: Context): File = File(context.filesDir, DRAFTS_DIR_NAME)

    internal fun forTests(
      context: Context,
      settingsStore: PampaSettingsStore,
      folders: FolderRepository,
      notes: NoteRepository,
      sessions: SessionDao,
      audioImporter: AudioImporter,
      transcription: TranscriptionRepository,
      scheduler: WorkScheduler,
      files: AppFiles,
      pcmSourceFactory: (FluidRecorderConfig) -> FluidPcmSource,
      serviceBridge: ServiceBridge,
      hasMicPermission: () -> Boolean = { true },
      commandDispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
    ): VoiceRecorderController = VoiceRecorderController(
      appContext = context.applicationContext,
      settingsStore = settingsStore,
      folders = folders,
      notes = notes,
      sessions = sessions,
      audioImporter = audioImporter,
      transcription = transcription,
      scheduler = scheduler,
      playbackCoordinator = null,
      files = files,
      recorderFactory = { config -> FluidAudioRecorder(pcmSourceFactory(config), config) },
      serviceBridge = serviceBridge,
      hasMicPermission = hasMicPermission,
      commandDispatcher = commandDispatcher,
    )
  }
}
