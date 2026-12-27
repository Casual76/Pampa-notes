package dev.pampa.pampanotes

import android.annotation.SuppressLint
import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import dagger.hilt.android.HiltAndroidApp
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.config.EngineRemoteConfig
import dev.antigravity.fluidengine.diagnostics.FluidDiagnostics
import dev.antigravity.fluidengine.diagnostics.FluidDiagnosticsConfig
import dev.antigravity.fluidengine.foundation.EngineFlag
import dev.antigravity.fluidengine.playback.FluidPlayback
import dev.antigravity.fluidengine.playback.FluidPlaybackConfig
import dev.antigravity.fluidengine.search.FluidSearchHost
import dev.antigravity.fluidengine.search.FluidSearchJob
import dev.antigravity.fluidengine.search.FluidSearchWork
import dev.antigravity.fluidengine.sharein.FluidShareInFiles
import dev.antigravity.fluidengine.viewer.pdf.FluidPdfIsolation
import dev.pampa.pampanotes.core.db.NoteDao
import dev.pampa.pampanotes.core.files.AppFiles
import dev.pampa.pampanotes.core.importing.HandwritingPages
import dev.pampa.pampanotes.core.importing.StartupRepairs
import dev.pampa.pampanotes.core.repo.TranscriptionRepository
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import dev.pampa.pampanotes.core.transcription.GroqWhisperProvider
import dev.pampa.pampanotes.core.transcription.OpenAiCompatProvider
import dev.pampa.pampanotes.player.PlaybackCoordinator
import dev.pampa.pampanotes.player.SessionPlayer
import dev.pampa.pampanotes.quaderno.InkClipboard
import dev.pampa.pampanotes.work.AppNotifications
import dev.pampa.pampanotes.work.WorkScheduler
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** I flag remoti, dichiarati con il valore con cui la build e' stata provata. */
object Flags {
  /** Il raffinamento via LLM, spegnibile da remoto se un modello sparisce o cambia comportamento. */
  val Refinement = EngineFlag(key = "refinement", default = true)
}

@HiltAndroidApp
class PampaNotesApp : Application(), Configuration.Provider, FluidSearchHost {
  @Inject lateinit var workerFactory: HiltWorkerFactory
  @Inject lateinit var remoteConfig: EngineRemoteConfig
  @Inject lateinit var settingsStore: PampaSettingsStore
  @Inject lateinit var relayScheduler: dev.pampa.pampanotes.work.CloudRelayScheduler
  @Inject lateinit var scheduler: WorkScheduler
  @Inject lateinit var alignment: dev.pampa.pampanotes.work.AlignmentScheduler
  @Inject lateinit var transcription: TranscriptionRepository
  @Inject lateinit var handwriting: HandwritingPages
  @Inject lateinit var folderDao: dev.pampa.pampanotes.core.db.FolderDao
  @Inject lateinit var notes: NoteDao
  @Inject lateinit var files: AppFiles
  @Inject lateinit var repairs: StartupRepairs
  @Inject lateinit var storage: dev.pampa.pampanotes.core.repo.StorageRepository
  @Inject lateinit var sessionRepository: dev.pampa.pampanotes.core.repo.SessionRepository
  @Inject lateinit var syncApplier: dev.pampa.pampanotes.core.sync.SyncApplier
  @Inject lateinit var playbackCoordinator: PlaybackCoordinator
  @Inject lateinit var updates: dev.pampa.pampanotes.update.UpdateController
  @Inject lateinit var damagedDatabase: dev.pampa.pampanotes.core.db.DamagedDatabase
  @Inject lateinit var transcribingMarkers: dev.pampa.pampanotes.work.TranscribingMarkers
  @Inject lateinit var accountSignIn: dev.pampa.pampanotes.ui.settings.AccountSignIn
  @Inject lateinit var searchEngine: dev.pampa.pampanotes.search.PampaSearchEngine
  @Inject lateinit var appLock: dev.antigravity.fluidengine.security.FluidAppLock
  @Inject lateinit var recordingsLock: dev.pampa.pampanotes.security.RecordingsLockState
  @Inject lateinit var voiceRecorder: dev.pampa.pampanotes.recording.VoiceRecorderController
  @Inject lateinit var shareInSaver: dev.pampa.pampanotes.ui.sharein.ShareInSaver
  @Inject lateinit var jobDao: dev.pampa.pampanotes.core.db.JobDao

  /** Vive quanto il processo: niente di quello che parte qui ha qualcosa da cui essere cancellato. */
  private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  @SuppressLint("MissingSuperCall")
  override fun onCreate() {
    // PRIMA RIGA ASSOLUTA (anche prima di `super.onCreate()` / Hilt): il processo isolato di
    // `engine-viewer-pdf` non ha accesso a file, DataStore, Room ne' rete.
    if (FluidPdfIsolation.isIsolatedProcess()) return
    super.onCreate()
    // Un database scoperto rovinato mentre era aperto non si riapre: si riparte, e da li' in poi e' da parte.
    applicationScope.launch {
      damagedDatabase.mustRestart.first { it }
      // Solo se qualcuno la sta guardando: da un lavoro in sottofondo non si apre sopra quello che uno sta facendo.
      val state = android.app.ActivityManager.RunningAppProcessInfo().also(android.app.ActivityManager::getMyMemoryState)
      if (state.importance == android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) runCatching {
        packageManager.getLaunchIntentForPackage(packageName)?.let {
          startActivity(it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK))
        }
      }
      Runtime.getRuntime().exit(0)
    }
    // Diagnostica locale (crash, chiusure di sistema, JankStats per pagina): endpoint nullo,
    // quindi i rapporti restano solo su questo dispositivo e non aprono mai la rete.
    FluidDiagnostics.install(
      this,
      FluidDiagnosticsConfig(
        appName = "Pampa Notes",
        endpoint = null,
      ),
    )
    // B5 · «Segnala un problema» porta anche lo stato dell'app: sync, coda dei lavori, computer di casa. Solo
    // forme e conteggi (`PampaReportSection`): nessun titolo, indirizzo, token o nome. Il testo si compone solo
    // quando l'utente manda il rapporto.
    FluidDiagnostics.addSection(
      dev.pampa.pampanotes.diagnostics.PampaReportSection.KEY,
      title = dev.pampa.pampanotes.diagnostics.PampaReportSection.TITLE,
      titleItalian = dev.pampa.pampanotes.diagnostics.PampaReportSection.TITLE_ITALIAN,
    ) {
      dev.pampa.pampanotes.diagnostics.PampaReportSection.render(
        settings = settingsStore.current(),
        jobs = jobDao.observeAll().first(),
        foreignAccount = settingsStore.syncForeignOwner.first().isNotBlank(),
      )
    }
    // Prima che `FluidPlaybackService` possa nascere o rispondere a `onPlaybackResumption()` a
    // processo freddo (cuffie/notifiche), elimina SINCRONAMENTE ogni coda ricordata personale se
    // la protezione di «Registrazioni» e' attiva.
    PlaybackCoordinator.purgeProtectedRememberedQueueSync(this)
    // Configura il servizio di riproduzione prima che una notifica o le cuffie lo risveglino:
    // parlato (mette in pausa su chiamate), salti da 10 s come i tasti della barra, coda ricordata.
    FluidPlayback.configure(
      FluidPlaybackConfig(
        speech = true,
        skipBackMillis = SessionPlayer.SKIP_MS,
        skipForwardMillis = SessionPlayer.SKIP_MS,
        restoreOnStart = true,
      ),
    )
    AppNotifications.createChannels(this)
    // Uscita da remoto dall'Account Pampa: ferma la sincronizzazione e revoca la sessione locale
    // (solo se autenticata con Account Pampa) senza cancellare le note custodite sul telefono.
    PampaAccount.onWiped(this) {
      runCatching { InkClipboard.clear(this) }
      accountSignIn.wipeRemoteSession()
    }
    // Osserva i blocchi di sicurezza E l'appartenenza a «Registrazioni» (cartelle e note personali)
    // per ritirare subito le scorciatoie Direct Share protette dal chooser Android anche quando
    // una nota o una cartella viene spostata dentro Registrazioni, e per riallineare la privacy
    // della coda di riproduzione Media3.
    applicationScope.launch(Dispatchers.IO) {
      combine(
        appLock.settings.map { it.enabled }.distinctUntilChanged(),
        settingsStore.settings.map { it.lockRecordingsSection }.distinctUntilChanged(),
        folderDao.observeAll().map { dev.pampa.pampanotes.core.repo.PersonalScope.folderIds(it) }.distinctUntilChanged(),
        notes.observePersonalRows().map { rows -> rows.mapTo(HashSet()) { it.note.id } }.distinctUntilChanged(),
      ) { appLockOn, recLockOn, _, _ -> appLockOn to recLockOn }
        .collect { (appLockOn, recLockOn) ->
          PlaybackCoordinator.mirrorLockRecordingsSync(this@PampaNotesApp, recLockOn)
          runCatching { shareInSaver.pruneProtectedShortcuts(appLockOn, recLockOn) }
          runCatching { playbackCoordinator.reconcileProtectedPlayback() }
        }
    }
    // Osserva anche uscite locali o cambi account in Pampa Store per chiudere la sessione precedente.
    applicationScope.launch {
      var seenAccount: String? = null
      PampaAccount.state(this@PampaNotesApp).collect { state ->
        val currentAccount = (state as? AccountState.SignedIn)?.profile?.id
        if (seenAccount != null && currentAccount != seenAccount) {
          runCatching { InkClipboard.clear(this@PampaNotesApp) }
        }
        if (currentAccount != null) seenAccount = currentAccount
        else if (state is AccountState.SignedOut) seenAccount = null
        runCatching { accountSignIn.reconcileStoreState(state) }
      }
    }
    // Una versione nuova su GitHub: in silenzio, al massimo una volta all'ora (vedi UpdateController).
    updates.checkIfDue()
    // «Solo sul computer» non toglie la lezione che si sta ascoltando: chi la riapre dal «Riprendi»
    // della home si aspetta di ritrovarla qui, non di riscaricarla.
    storage.protectedSessionIds = {
      val last = settingsStore.lastListened.first()
      if (last != null && System.currentTimeMillis() - last.at < PROTECT_LISTENED_MS) setOf(last.sessionId) else emptySet()
    }
    // Prima che una cancellazione (nota, cartella, sessione, sync) tolga file audio su disco,
    // il servizio di riproduzione ferma e svuota l'eventuale coda che punta a quei file.
    storage.beforeDeleteAudioFiles = { names -> playbackCoordinator.invalidateAudioFiles(names) }
    sessionRepository.beforeDeleteAudioFiles = { names -> playbackCoordinator.invalidateAudioFiles(names) }
    syncApplier.beforeQuarantineAudioFiles = { names -> playbackCoordinator.invalidateAudioFiles(names) }
    playbackCoordinator.startIfRememberedQueueExists()
    // Il file di controllo, se la copia in cache e' vecchia. Non blocca niente: finche' non arriva,
    // l'app usa l'ultima risposta valida (o i default compilati).
    applicationScope.launch { runCatching { remoteConfig.refreshIfStale() } }
    // Il giro periodico dell'archivio segue l'impostazione: dirlo a ogni avvio e' idempotente, ed
    // e' l'unico modo per cui un'app aggiornata con l'archivio gia' acceso lo ritrovi in coda.
    applicationScope.launch {
      runCatching {
        // Un lavoro «in corso» all'avvio del processo e' un lavoro il cui processo e' morto: Android
        // ha ucciso l'app, o un aggiornamento l'ha sostituita a meta' trascrizione. Torna in coda;
        // senza, restava «in caricamento» per sempre e la fila si fermava dietro di lui. Non piu'
        // con un `runBlocking` qui sopra — un disco lento all'avvio e' un ANR — ma una volta per
        // processo, e prima che qualunque worker prenda un lavoro: ogni worker la chiama a sua
        // volta, e chi arriva secondo aspetta che il primo abbia finito (vedi il repository).
        transcription.requeueInterruptedOnce()
        relayScheduler.kick() // Resume saved transfers; receiving still requires the opt-in.
      }
      runCatching { alignment.onApplicationOrEndpointWake() }
      runCatching {
        val settings = settingsStore.current()
        scheduler.setPeriodicArchive(settings.archiveEnabled, settings.archiveOnlyUnmetered)
        scheduler.setPeriodicSync(settings.syncEnabled)
        // Un giro all'apertura: e' il momento in cui si vuole vedere quello che si e' scritto altrove.
        if (settings.syncEnabled) scheduler.syncNow()
        // Una fila che aspetta il computer di casa: aprire l'app e' un buon momento per riprovare,
        // prima del tentativo rimandato. Il worker guarda se risponde, e se no torna ad aspettare.
        for (provider in dev.pampa.pampanotes.core.settings.TranscriptionProviderId.entries) {
          if (transcription.queuedCount(provider.id) > 0) scheduler.wake(provider.id)
        }
      }
    }
    // Il segno «in trascrizione su» segue la coda di questo dispositivo, e al primo giro toglie
    // quello che un processo ucciso ha lasciato: gli altri dispositivi non offrono una lezione che
    // si sta trascrivendo qui, e tornano a offrirla appena qui si smette.
    transcribingMarkers.start(applicationScope)
    // Quello che un prelievo dal computer, un import, una scansione o un arrivo condiviso hanno lasciato.
    applicationScope.launch(Dispatchers.IO) {
      runCatching { files.sweepTemp() }
      runCatching { files.sweepCaptureCaches() }
      runCatching { InkClipboard.sweepOnce(this@PampaNotesApp) }
      // Pulizia `engine-share-in`: 30 giorni nelle cartelle private, preservando sempre `copiesToReview`,
      // e 7 giorni per eventuali `pending-imports` abbandonati.
      runCatching {
        FluidShareInFiles.clean(
          dev.pampa.pampanotes.ui.sharein.ShareInSaver.arrivalsDir(this@PampaNotesApp),
          olderThanMillis = dev.pampa.pampanotes.ui.sharein.ShareInSaver.ARRIVALS_KEEP_MS,
        )
        dev.pampa.pampanotes.ui.sharein.ShareInSaver.cleanStalePendingImports(this@PampaNotesApp)
      }
      // Pulizia bozze del registratore vocale e recupero di eventuali WAV orfani da crash improvvisi.
      runCatching { voiceRecorder.recoverOrCleanDrafts() }
      // Aggiorna l'indice FTS4 italiano in primo piano (lavoro leggero) e accoda eventuali code in carica.
      runCatching {
        searchEngine.refreshForeground()
        FluidSearchWork.schedule(this@PampaNotesApp)
      }
    }
    // Le pagine scritte a mano delle note importate prima che l'app le sapesse disegnare: una volta
    // sola, e solo dai `.sdocx` che stanno qui. Se il giro si interrompe si rifa' al prossimo avvio,
    // e salta i file che hanno gia' le loro pagine.
    applicationScope.launch {
      runCatching {
        if (!settingsStore.handwritingBackfillDone()) {
          handwriting.backfill { noteId -> notes.get(noteId)?.title }
          settingsStore.setHandwritingBackfillDone()
          if (settingsStore.current().syncEnabled) scheduler.syncNow()
        }
      }
    }
    // Le registrazioni dei `.sdocx` al loro posto e le date vere delle note importate prima che
    // l'app le sapesse leggere ([StartupRepairs]). Col sync acceso li fa il giro di sync che parte
    // all'apertura, dopo il pull; senza, qui. Si ripetono ai prossimi avvii solo per quello che
    // aspettava il computer di casa spento; un errore su una nota non ferma le altre.
    applicationScope.launch {
      if (!settingsStore.current().syncEnabled) repairs.run()
    }
  }

  override suspend fun fluidSearchJobs(): List<FluidSearchJob> = listOf(searchEngine.heavyJob())

  override val workManagerConfiguration: Configuration
    get() = Configuration.Builder()
      .setWorkerFactory(workerFactory)
      .build()

  private companion object {
    /** Un giorno: abbastanza per finire di ascoltare, non tanto da tenere una lezione per sempre. */
    const val PROTECT_LISTENED_MS = 24L * 60 * 60 * 1000
  }
}
