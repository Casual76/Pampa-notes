package dev.pampa.pampanotes.ui

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.annotation.OptIn
import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dev.antigravity.fluidengine.ai.keys.SecretCipher
import dev.antigravity.fluidengine.ai.tools.ToolOutcome
import dev.antigravity.fluidengine.audio.FluidAudioEnvelopes
import dev.antigravity.fluidengine.audio.FluidPcmSource
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.audio.FluidRecordingQuality
import dev.antigravity.fluidengine.playback.FluidPlaybackController
import dev.antigravity.fluidengine.qr.FluidZxingQr
import dev.antigravity.fluidengine.qr.ProvideFluidQr
import dev.antigravity.fluidengine.search.FluidSearchBridge
import dev.antigravity.fluidengine.search.FluidSearchDocument
import dev.antigravity.fluidengine.search.FluidSearchIndex
import dev.antigravity.fluidengine.security.FluidAppLock
import dev.antigravity.fluidengine.security.FluidAppLockHost
import dev.antigravity.fluidengine.security.FluidAppLockState
import dev.antigravity.fluidengine.security.FluidAppLockTags
import dev.antigravity.fluidengine.security.FluidAuthCapability
import dev.antigravity.fluidengine.security.FluidLockedContent
import dev.antigravity.fluidengine.security.FluidLockedContentTags
import dev.antigravity.fluidengine.security.FluidSecurityLabels
import dev.antigravity.fluidengine.sharein.FluidShareInContent
import dev.antigravity.fluidengine.sharein.FluidShareInDestination
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalPortal
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalPresentation
import dev.antigravity.fluidengine.ui.fluid.FluidRecorderPhase
import dev.antigravity.fluidengine.ui.fluid.share.LocalFluidQrEncoder
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.antigravity.fluidengine.vault.FluidVault
import dev.antigravity.fluidengine.vault.MemoryVaultKeystore
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.bridge.NotesBridgeTools
import dev.pampa.pampanotes.bridge.NotesToolContext
import dev.pampa.pampanotes.core.backup.BackupManifest
import dev.pampa.pampanotes.core.backup.BackupResult
import dev.pampa.pampanotes.core.backup.BackupService
import dev.pampa.pampanotes.core.db.AudioPartEntity
import dev.pampa.pampanotes.core.db.FolderEntity
import dev.pampa.pampanotes.core.db.NoteEntity
import dev.pampa.pampanotes.core.db.PampaDatabase
import dev.pampa.pampanotes.core.db.SessionEntity
import dev.pampa.pampanotes.core.db.SourceKind
import dev.pampa.pampanotes.core.db.SourceStatus
import dev.pampa.pampanotes.core.db.TranscriptEntity
import dev.pampa.pampanotes.core.db.TranscriptKind
import dev.pampa.pampanotes.core.files.AppFiles
import dev.pampa.pampanotes.core.files.FilesInUse
import dev.pampa.pampanotes.core.importing.AudioImporter
import dev.pampa.pampanotes.core.importing.ImportCoordinator
import dev.pampa.pampanotes.core.importing.ImportedItem
import dev.pampa.pampanotes.core.importing.PampaBundleImporter
import dev.pampa.pampanotes.core.importing.RecordingOrigin
import dev.pampa.pampanotes.core.repo.FolderRepository
import dev.pampa.pampanotes.core.repo.NoteRepository
import dev.pampa.pampanotes.core.repo.SessionRepository
import dev.pampa.pampanotes.core.repo.StorageRepository
import dev.pampa.pampanotes.core.repo.TranscriptionRepository
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import dev.pampa.pampanotes.player.PlaybackCoordinator
import dev.pampa.pampanotes.player.encodePartMediaId
import dev.pampa.pampanotes.recording.RecordingTarget
import dev.pampa.pampanotes.recording.VoiceRecorderController
import dev.pampa.pampanotes.search.PampaSearchEngine
import dev.pampa.pampanotes.security.PersonalNoteLockOverlay
import dev.pampa.pampanotes.security.RecordingsLockState
import dev.pampa.pampanotes.ui.importing.ImportRequestHolder
import dev.pampa.pampanotes.ui.settings.BackupViewModel
import dev.pampa.pampanotes.ui.settings.PampaLicenses
import dev.pampa.pampanotes.ui.sharein.ShareInSaver
import dev.pampa.pampanotes.work.AlignmentScheduler
import dev.pampa.pampanotes.work.WorkScheduler
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.sin
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * Suite di verifica Fase 5:
 * - `engine-qr` (`FluidZxingQr`, `ProvideFluidQr`, licenze IT/EN);
 * - `engine-security` (`FluidAppLock`, `RecordingsLockState`, `FluidLockedContent`, `FluidAppLockHost`,
 *   isolamento ponte Aria / «Cerca in Pampa» / ricerca locale);
 * - `engine-audio` (`VoiceRecorderController` ciclo start/pause/resume/finish/discard, permesso negato,
 *   sidecar `.fluidwave`, `RecordingOrigin`, recupero bozze WAV orfane anche con header RIFF a 0 e
 *   pulizia M4A troncati).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Fase5AudioQrSecurityTest {

  @get:Rule
  val compose = createComposeRule()

  private lateinit var context: Context
  private lateinit var db: PampaDatabase
  private lateinit var searchIndex: FluidSearchIndex
  private lateinit var searchEngine: PampaSearchEngine
  private lateinit var tempRoot: File

  @Before
  fun setUp() {
    runBlocking {
      context = ApplicationProvider.getApplicationContext()
      db = Room.inMemoryDatabaseBuilder(context, PampaDatabase::class.java)
        .allowMainThreadQueries()
        .build()
      searchIndex = FluidSearchIndex.inMemory(PampaSearchEngine.Schema)
      searchEngine = PampaSearchEngine(
        folders = db.folders(),
        notes = db.notes(),
        sessions = db.sessions(),
        transcripts = db.transcripts(),
        sources = db.sources(),
        index = searchIndex,
      )
      tempRoot = File(context.cacheDir, "fase5-test-${UUID.randomUUID()}").apply { mkdirs() }
      VoiceRecorderController.draftsDir(context).deleteRecursively()
    }
  }

  @After
  fun tearDown() {
    searchIndex.close()
    db.close()
    tempRoot.deleteRecursively()
    VoiceRecorderController.draftsDir(context).deleteRecursively()
  }

  // -----------------------------------------------------------------------------------------------
  // engine-qr
  // -----------------------------------------------------------------------------------------------

  @Test
  fun qrEncodesShareUrlAndCompanionInviteLink() {
    val shareMatrix = FluidZxingQr.encode("https://sync.pampa.dev/s/abcd1234efgh")
    assertNotNull(shareMatrix)
    assertTrue("QR matrix deve avere almeno 21 moduli", shareMatrix!!.size >= 21)
    assertTrue("Finder pattern top-left presente", shareMatrix[0, 0])

    val inviteMatrix = FluidZxingQr.encode("pampanotes://endpoint?url=http://100.64.0.10:8787&token=abc")
    assertNotNull(inviteMatrix)
    assertTrue(inviteMatrix!!.size >= 21)

    assertNull("Testo vuoto deve restituire null", FluidZxingQr.encode(""))
    assertNull("Testo troppo lungo deve restituire null", FluidZxingQr.encode("x".repeat(4_000)))
  }

  @Test
  fun provideFluidQrSuppliesLocalEncoder() {
    var provided = false
    var encodedSize = 0
    compose.setContent {
      FluidTheme(settings = EngineSettings()) {
        ProvideFluidQr {
          val encoder = LocalFluidQrEncoder.current
          provided = encoder != null
          encodedSize = encoder?.encode("https://sync.pampa.dev/s/test")?.size ?: 0
        }
      }
    }
    compose.waitForIdle()
    assertTrue("ProvideFluidQr deve fornire LocalFluidQrEncoder", provided)
    assertTrue("L'encoder fornito deve produrre una matrice valida", encodedSize >= 21)
  }

  @Test
  fun pampaLicensesIncludesZxingInItalianAndEnglishWithoutLeak() {
    val previousLocale = Locale.getDefault()
    try {
      Locale.setDefault(Locale.ITALIAN)
      val itLicenses = PampaLicenses
      assertTrue("ZXing deve apparire in PampaLicenses (IT)", itLicenses.any { it.name.contains("ZXing", ignoreCase = true) })

      Locale.setDefault(Locale.ENGLISH)
      val enLicenses = PampaLicenses
      val zxingEn = enLicenses.firstOrNull { it.name.contains("ZXing", ignoreCase = true) }
      assertNotNull("ZXing deve apparire in PampaLicenses (EN)", zxingEn)
      assertFalse("Nessun testo italiano residuo nel ruolo ZXing EN", zxingEn!!.role.contains("codici", ignoreCase = true))
      assertFalse("Nessun testo italiano residuo nel ruolo ZXing EN", zxingEn.role.contains("generazione", ignoreCase = true))
    } finally {
      Locale.setDefault(previousLocale)
    }
  }

  // -----------------------------------------------------------------------------------------------
  // engine-security
  // -----------------------------------------------------------------------------------------------

  @Test
  fun recordingsLockStateLifecycleAndAppLockBinding(): Unit = runBlocking {
    var nowMs = 1_000L
    val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    val appLock = createTestAppLock("rec-lock-binding", testScope)
    try {
      awaitUntil { appLock.state.value != FluidAppLockState.Loading }
      appLock.setEnabled(true)
      appLock.unlock()

      val recLock = RecordingsLockState(
        appLock = appLock,
        clock = { nowMs },
        scope = testScope,
      )
      assertFalse("RecordingsLockState parte bloccato", recLock.unlocked.value)

      recLock.unlock()
      assertTrue(recLock.unlocked.value)

      // Uscita senza allowLeaving richiude subito.
      recLock.onAppHidden()
      assertFalse("Uscita normale deve richiudere Registrazioni", recLock.unlocked.value)

      // Uscita con allowLeaving entro la finestra lascia sbloccato.
      recLock.unlock()
      recLock.allowLeaving(within = 2.minutes)
      recLock.onAppHidden()
      nowMs += 30_000L
      recLock.onAppShown()
      assertTrue("Rientro entro allowLeaving deve lasciare sbloccato", recLock.unlocked.value)

      // Uscita oltre la finestra richiude.
      recLock.allowLeaving(within = 1.minutes)
      recLock.onAppHidden()
      nowMs += 90_000L
      recLock.onAppShown()
      assertFalse("Rientro dopo scadenza allowLeaving deve richiudere", recLock.unlocked.value)

      // Permesso d'uscita inutilizzato viene revocato al resume.
      recLock.unlock()
      recLock.allowLeaving(within = 5.minutes)
      recLock.onAppResumed()
      recLock.onAppHidden()
      assertFalse("Permesso inutilizzato non deve restare valido dopo onAppResumed", recLock.unlocked.value)

      // Il blocco globale dell'app richiude immediatamente anche Registrazioni.
      recLock.unlock()
      assertTrue(recLock.unlocked.value)
      appLock.lock()
      assertEquals(FluidAppLockState.Locked, appLock.state.value)
      assertFalse("FluidAppLock.lock() deve richiudere anche RecordingsLockState", recLock.unlocked.value)
    } finally {
      appLock.close()
      testScope.cancel()
    }
  }

  @Test
  fun notesBridgeAndSearchRespectAppLockAndRecordingsLock(): Unit = runBlocking {
    val now = System.currentTimeMillis()
    db.folders().upsert(FolderEntity(id = "f-school", name = "Storia", kind = FolderEntity.KIND_SCHOOL, createdAt = now, updatedAt = now))
    db.folders().upsert(FolderEntity(id = "f-personal", name = "Registrazioni", kind = FolderEntity.KIND_PERSONAL, createdAt = now, updatedAt = now))
    db.notes().upsert(
      NoteEntity(
        id = "n-school",
        folderId = "f-school",
        title = "Impero Romano",
        body = "Appunti sulla caduta dell'impero romano d'occidente.",
        createdAt = now,
        updatedAt = now,
      ),
    )
    db.notes().upsert(
      NoteEntity(
        id = "n-personal",
        folderId = "f-personal",
        title = "Diario Segreto",
        body = "Codice segreto confidenziale xyzzy.",
        createdAt = now,
        updatedAt = now,
      ),
    )
    db.sessions().upsert(
      SessionEntity(
        id = "s-personal",
        noteId = "n-personal",
        title = "Memo Privato",
        date = "2026-12-08",
        position = 0,
        activeTranscriptId = "t-personal",
        createdAt = now,
        updatedAt = now,
      ),
    )
    db.transcripts().upsert(
      TranscriptEntity(
        id = "t-personal",
        sessionId = "s-personal",
        kind = TranscriptKind.RAW,
        provider = "custom",
        text = "Trascrizione privata riservatissima xyzzy.",
        wordCount = 4,
        model = "whisper",
        createdAt = now,
      ),
    )
    searchEngine.refreshForeground()

    var appLocked = true
    var recLocked = true
    val registry = NotesBridgeTools.buildRegistry(
      searchEngine = searchEngine,
      locked = { appLocked },
      recordingsLocked = { recLocked },
    )
    val ctx = NotesToolContext(
      language = "it",
      folders = db.folders(),
      notes = db.notes(),
      sessions = db.sessions(),
      transcripts = db.transcripts(),
      sources = db.sources(),
    )

    // 1. App bloccata: nessun tool restituisce dati.
    val listFoldersLocked = registry.find("elenca_materie")!!.run(buildJsonObject {}, ctx)
    assertEquals("elenca_materie deve rifiutare quando bloccata", ToolOutcome.ERROR, listFoldersLocked.result?.outcome)
    assertFalse(listFoldersLocked.text.contains("Storia"))
    assertFalse(listFoldersLocked.text.contains("Registrazioni"))

    val readNoteLocked = registry.find("leggi_nota")!!.run(buildJsonObject { put("nota_id", "n-school") }, ctx)
    assertEquals("leggi_nota deve rifiutare quando bloccata", ToolOutcome.ERROR, readNoteLocked.result?.outcome)
    assertFalse(readNoteLocked.text.contains("Impero Romano"))

    val searchLocked = registry.find(FluidSearchBridge.ToolName)!!.run(buildJsonObject { put("query", "Romano") }, ctx)
    assertTrue("cerca_in_pampa deve rispondere bloccata", searchLocked.text.contains("bloccata", ignoreCase = true))
    assertFalse(searchLocked.text.contains("Impero Romano"))

    // 2. App sbloccata ma Registrazioni bloccata: scuola visibile, personale nascosto ovunque.
    appLocked = false
    recLocked = true

    val foldersSchoolOnly = registry.find("elenca_materie")!!.run(buildJsonObject {}, ctx)
    assertFalse(foldersSchoolOnly.result?.outcome == ToolOutcome.ERROR)
    assertTrue(foldersSchoolOnly.text.contains("Storia"))
    assertFalse("Cartella personale deve essere esclusa", foldersSchoolOnly.text.contains("Registrazioni"))

    val recentSchoolOnly = registry.find("elenca_note_recenti")!!.run(buildJsonObject {}, ctx)
    assertTrue(recentSchoolOnly.text.contains("Impero Romano"))
    assertFalse("Nota personale deve essere esclusa", recentSchoolOnly.text.contains("Diario Segreto"))

    val readPersonalBlocked = registry.find("leggi_nota")!!.run(buildJsonObject { put("nota_id", "n-personal") }, ctx)
    assertEquals("leggi_nota personale deve risultare non trovata", ToolOutcome.ERROR, readPersonalBlocked.result?.outcome)
    assertFalse(readPersonalBlocked.text.contains("xyzzy"))

    val readTxPersonalBlocked = registry.find("leggi_trascrizione")!!.run(buildJsonObject { put("sessione_id", "s-personal") }, ctx)
    assertEquals("leggi_trascrizione personale deve risultare non trovata", ToolOutcome.ERROR, readTxPersonalBlocked.result?.outcome)
    assertFalse(readTxPersonalBlocked.text.contains("xyzzy"))

    val bridgeSearchPersonalBlocked = registry.find(FluidSearchBridge.ToolName)!!.run(buildJsonObject { put("query", "xyzzy") }, ctx)
    assertFalse("cerca_in_pampa non deve esporre note personali bloccate", bridgeSearchPersonalBlocked.text.contains("Diario Segreto"))
    assertFalse("cerca_in_pampa non deve esporre trascrizioni personali bloccate", bridgeSearchPersonalBlocked.text.contains("riservatissima"))

    val localSearchFiltered = searchEngine.searchGrouped("xyzzy", excludePersonal = true)
    assertTrue("Ricerca locale con excludePersonal non deve trovare note personali", localSearchFiltered.results.isEmpty())

    val localSearchSchool = searchEngine.searchGrouped("Romano", excludePersonal = true)
    assertEquals(1, localSearchSchool.results.size)
    assertEquals("n-school", localSearchSchool.results.first().note.id)

    // 3. Registrazioni sbloccata: anche il contenuto personale torna visibile.
    recLocked = false
    val localSearchAll = searchEngine.searchGrouped("xyzzy", excludePersonal = false)
    assertEquals(1, localSearchAll.results.size)
    assertEquals("n-personal", localSearchAll.results.first().note.id)

    val bridgeSearchAll = registry.find(FluidSearchBridge.ToolName)!!.run(buildJsonObject { put("query", "xyzzy") }, ctx)
    assertTrue(
      "Dopo lo sblocco di Registrazioni i risultati personali riappaiono",
      bridgeSearchAll.text.contains("Diario Segreto") || bridgeSearchAll.text.contains("Memo Privato"),
    )
  }

  @Test
  fun fluidLockedContentHidesProtectedChildrenUntilUnlocked() {
    var unlocked by mutableStateOf(false)
    compose.setContent {
      FluidTheme(settings = EngineSettings()) {
        FluidLockedContent(
          unlocked = unlocked,
          title = "Registrazioni",
          onView = { unlocked = true },
          labels = FluidSecurityLabels(),
        ) {
          Text("Contenuto segreto")
        }
      }
    }
    compose.onNodeWithTag(FluidLockedContentTags.Placeholder).assertIsDisplayed()
    compose.onNodeWithText("Contenuto segreto").assertDoesNotExist()
    compose.onNodeWithTag(FluidLockedContentTags.View).performClick()
    compose.waitForIdle()
    compose.onNodeWithText("Contenuto segreto").assertIsDisplayed()
  }

  @Test
  fun fluidAppLockHostCoversContentWhenLockedAndRevealsOnUnlock(): Unit = runBlocking {
    val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    val appLock = createTestAppLock("host-lock-test", testScope)
    try {
      awaitUntil { appLock.state.value != FluidAppLockState.Loading }
      appLock.setEnabled(true)
      appLock.lock()

      compose.setContent {
        FluidTheme(settings = EngineSettings()) {
          FluidAppLockHost(
            lock = appLock,
            appName = "Pampa Notes",
            authenticator = null,
            capability = FluidAuthCapability(strongBiometrics = false, anyBiometrics = false, deviceCredential = false),
            labels = FluidSecurityLabels(),
          ) {
            Text("Area riservata")
          }
        }
      }
      compose.waitForIdle()
      compose.onNodeWithTag(FluidAppLockTags.Screen).assertIsDisplayed()

      appLock.unlock()
      compose.waitForIdle()
      compose.onNodeWithText("Area riservata").assertIsDisplayed()
    } finally {
      appLock.close()
      testScope.cancel()
    }
  }

  // -----------------------------------------------------------------------------------------------
  // engine-audio & PampaSettingsStore
  // -----------------------------------------------------------------------------------------------

  @Test
  fun settingsStorePersistsRecordingAndSecurityPreferences(): Unit = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    try {
      val store = createTestSettingsStore("settings", scope)
      val initial = store.current()
      assertEquals("standard", initial.recordingQualityId)
      assertFalse(initial.recordingTrimSilence)
      assertFalse(initial.lockRecordingsSection)

      store.setRecordingQualityId(FluidRecordingQuality.High.id)
      store.setRecordingTrimSilence(true)
      store.setLockRecordingsSection(true)

      val updated = store.current()
      assertEquals(FluidRecordingQuality.High.id, updated.recordingQualityId)
      assertTrue(updated.recordingTrimSilence)
      assertTrue(updated.lockRecordingsSection)
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun voiceRecorderFullLifecycleStartPauseResumeFinishPersistsAudioAndSidecar(): Unit = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    try {
      val now = System.currentTimeMillis()
      db.folders().upsert(FolderEntity(id = "f-phys", name = "Fisica", kind = FolderEntity.KIND_SCHOOL, createdAt = now, updatedAt = now))
      db.notes().upsert(
        NoteEntity(id = "n-phys", folderId = "f-phys", title = "Meccanica", body = "", createdAt = now, updatedAt = now),
      )

      val settingsStore = createTestSettingsStore("rec-full", scope)
      // Usiamo Lossless (WAV PCM puro Java) per eseguire l'intera pipeline di registrazione reale
      // senza richiedere MediaCodec hardware su Robolectric JVM.
      settingsStore.setRecordingQualityId(FluidRecordingQuality.Lossless.id)
      settingsStore.setRecordingTrimSilence(false)

      val appFiles = AppFiles(context)
      val bridge = FakeServiceBridge()
      val controller = createRecorderController(settingsStore, appFiles, bridge, hasPermission = { true })

      controller.openFor(RecordingTarget.IntoNote("n-phys", "Meccanica"))
      assertTrue(controller.uiState.value.open)
      assertEquals("Meccanica", controller.uiState.value.title)

      controller.startRecording()
      awaitUntil { controller.uiState.value.phase == FluidRecorderPhase.Recording }
      assertEquals(1, bridge.startCalls)
      delay(150)

      controller.pause()
      awaitUntil { controller.uiState.value.phase == FluidRecorderPhase.Paused }
      assertTrue("ServiceBridge deve ricevere pausa", bridge.lastPaused == true)

      controller.resume()
      awaitUntil { controller.uiState.value.phase == FluidRecorderPhase.Recording }
      assertTrue("ServiceBridge deve ricevere ripresa", bridge.lastPaused == false)
      delay(150)

      controller.finish()
      awaitUntil { controller.uiState.value.lastSaved != null }

      val saved = controller.uiState.value.lastSaved!!
      assertEquals("n-phys", saved.noteId)
      assertTrue(saved.sessionId.isNotBlank())
      assertTrue("Durata registrata positiva", saved.durationMs > 0L)
      assertEquals(FluidRecorderPhase.Idle, controller.uiState.value.phase)
      assertFalse(controller.uiState.value.open)
      assertEquals(1, bridge.stopCalls)

      val sessions = db.sessions().plainByNote("n-phys")
      assertEquals(1, sessions.size)
      val parts = db.audioParts().bySession(sessions.first().id)
      assertEquals(1, parts.size)
      val part = parts.first()
      assertEquals("in_app_recorder", part.recordedAtSource)
      assertEquals("millisecond", part.recordedAtPrecision)
      val storedAudio = appFiles.audioFile(part.fileName)
      assertTrue("File audio salvato su disco", storedAudio.isFile && storedAudio.length() > 44L)
      assertTrue("Sidecar .fluidwave copiato accanto all'audio", FluidAudioEnvelopes.sidecar(storedAudio).isFile)
      assertTrue(
        "La directory bozze deve essere pulita dopo il salvataggio",
        VoiceRecorderController.draftsDir(context).listFiles().orEmpty().isEmpty(),
      )
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun voiceRecorderDiscardStopsServiceAndDeletesDraft(): Unit = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    try {
      val settingsStore = createTestSettingsStore("rec-discard", scope)
      settingsStore.setRecordingQualityId(FluidRecordingQuality.Lossless.id)
      val appFiles = AppFiles(context)
      val bridge = FakeServiceBridge()
      val controller = createRecorderController(settingsStore, appFiles, bridge, hasPermission = { true })

      controller.openFor(RecordingTarget.QuickPersonal)
      controller.startRecording()
      awaitUntil { controller.uiState.value.phase == FluidRecorderPhase.Recording }
      delay(120)

      controller.discard()
      awaitUntil { controller.uiState.value.phase == FluidRecorderPhase.Idle && !controller.uiState.value.open }

      assertEquals(1, bridge.stopCalls)
      assertNull(controller.uiState.value.lastSaved)
      assertTrue("Nessuna sessione salvata dopo scarta", db.sessions().all().isEmpty())
      assertTrue(
        "Nessun file bozza residuo dopo scarta",
        VoiceRecorderController.draftsDir(context).listFiles().orEmpty().isEmpty(),
      )
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun voiceRecorderWithoutPermissionFailsCleanlyWithoutStartingService(): Unit = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    try {
      val settingsStore = createTestSettingsStore("rec-noperm", scope)
      val appFiles = AppFiles(context)
      val bridge = FakeServiceBridge()
      val controller = createRecorderController(settingsStore, appFiles, bridge, hasPermission = { false })

      controller.openFor(RecordingTarget.QuickPersonal)
      controller.startRecording()
      awaitUntil { controller.uiState.value.errorRes == R.string.recorder_error_permission }

      assertEquals(0, bridge.startCalls)
      assertEquals(FluidRecorderPhase.Idle, controller.uiState.value.phase)
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun voiceRecorderRecoverOrCleanDraftsRecoversCrashedWavWithZeroHeaderAndDeletesTruncatedM4a(): Unit = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    try {
      val settingsStore = createTestSettingsStore("rec-recover", scope)
      val appFiles = AppFiles(context)
      val bridge = FakeServiceBridge()
      val controller = createRecorderController(settingsStore, appFiles, bridge, hasPermission = { true })

      val draftsDir = VoiceRecorderController.draftsDir(context).apply { mkdirs() }
      val crashedWav = File(draftsDir, "rec-orphan-crashed.wav")
      // Simula un crash durante la registrazione: PCM valido su disco ma dimensioni RIFF/data ancora a 0.
      writeSineWav(crashedWav, sampleRate = 16_000, durationSeconds = 1, zeroHeaderSizes = true)
      val truncatedM4a = File(draftsDir, "rec-orphan-broken.m4a").apply {
        writeBytes(byteArrayOf(0, 0, 0, 24, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte()))
      }

      val recovered = controller.recoverOrCleanDrafts()
      assertEquals("Deve recuperare 1 WAV orfano riparando l'header", 1, recovered)
      assertFalse("M4A troncato deve essere rimosso", truncatedM4a.exists())
      assertFalse("WAV recuperato deve essere rimosso dalle bozze", crashedWav.exists())

      val sessions = db.sessions().all()
      assertEquals(1, sessions.size)
      val parts = db.audioParts().bySession(sessions.first().id)
      assertEquals(1, parts.size)
      assertTrue("Durata riparata deve essere ~1000 ms", parts.first().durationMs in 900L..1_100L)
      val note = db.notes().get(sessions.first().noteId)
      assertNotNull(note)
      val folder = db.folders().get(note!!.folderId)
      assertNotNull(folder)
      assertTrue("Le registrazioni recuperate vanno nella sezione personale Registrazioni", folder!!.isPersonal)
    } finally {
      scope.cancel()
    }
  }

  // -----------------------------------------------------------------------------------------------
  // Regressioni R1: timeout app-lock in background, live Room check, Share-In, Playback, Recorder
  // -----------------------------------------------------------------------------------------------

  @Test
  fun recordingsLockStateEffectiveAppLockTimeoutInBackground(): Unit = runBlocking {
    var nowMs = 10_000L
    val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    val appLock = createTestAppLock("rec-effective-bg", testScope)
    try {
      awaitUntil { appLock.state.value != FluidAppLockState.Loading }
      appLock.setEnabled(true)
      appLock.setTimeout(30.seconds)
      appLock.unlock()

      val recLock = RecordingsLockState(
        appLock = appLock,
        clock = { nowMs },
        scope = testScope,
      )
      assertFalse("In primo piano e sbloccata non e' bloccata", recLock.isAppEffectivelyLocked())

      // Passa in sottofondo: entro il timeout (20s < 30s) resta utilizzabile.
      recLock.onAppHidden()
      nowMs += 20_000L
      assertFalse("Sotto il timeout l'app non e' ancora bloccata", recLock.isAppEffectivelyLocked())

      // Scaduto il timeout in background (35s >= 30s): effettivamente bloccata anche senza onAppShown().
      nowMs += 15_000L
      assertTrue(
        "Dopo il timeout in background isAppEffectivelyLocked() deve essere true",
        recLock.isAppEffectivelyLocked(),
      )

      // Rientro e uscita consentita (es. avvio chat PampAI): non blocca entro la finestra allowLeaving.
      recLock.onAppShown()
      assertFalse(recLock.isAppEffectivelyLocked())
      recLock.allowLeaving(within = 2.minutes)
      recLock.onAppHidden()
      nowMs += 60_000L
      assertFalse("Durante allowLeaving attivo non deve risultare bloccata", recLock.isAppEffectivelyLocked())

      // Oltre la finestra allowLeaving e oltre il timeout: torna bloccata.
      nowMs += 90_000L
      assertTrue("Scaduta allowLeaving oltre il timeout deve risultare bloccata", recLock.isAppEffectivelyLocked())
    } finally {
      appLock.close()
      testScope.cancel()
    }
  }

  @Test
  fun bridgeSearchStripsStalePersonalHitViaLiveRoomCheck(): Unit = runBlocking {
    val now = System.currentTimeMillis()
    db.folders().upsert(FolderEntity(id = "f-school", name = "Storia", kind = FolderEntity.KIND_SCHOOL, createdAt = now, updatedAt = now))
    db.folders().upsert(FolderEntity(id = "f-personal", name = "Registrazioni", kind = FolderEntity.KIND_PERSONAL, createdAt = now, updatedAt = now))
    db.notes().upsert(
      NoteEntity(
        id = "n-school",
        folderId = "f-school",
        title = "Appunti Pubblici",
        body = "Parola chiave condivisa zaffiro.",
        createdAt = now,
        updatedAt = now,
      ),
    )
    db.notes().upsert(
      NoteEntity(
        id = "n-moved-personal",
        folderId = "f-personal",
        title = "Segreto Spostato",
        body = "Contenuto riservato zaffiro.",
        createdAt = now,
        updatedAt = now,
      ),
    )
    // Allinea l'indice e cache del fingerprint, poi inietta un documento FTS STANTIO marcato come
    // `note` (scuola) per la nota personale: simula il caso di refresh incrementale incompleto.
    searchEngine.refreshForeground()
    searchIndex.put(
      FluidSearchDocument(
        id = "note:n-moved-personal",
        kind = "note",
        fields = mapOf(
          "title" to "Segreto Spostato",
          "body" to "Contenuto riservato zaffiro.",
          "folder" to "Storia",
        ),
        timestamp = now,
      ),
    )

    val tool = searchEngine.searchTool<Unit>(
      locked = { false },
      recordingsLocked = { true },
    )
    val output = tool.run(buildJsonObject { put("query", "zaffiro") }, Unit)
    assertTrue("La nota scolastica deve comparire", output.text.contains("Appunti Pubblici"))
    assertFalse("Il hit stantio della nota personale deve essere filtrato dal testo", output.text.contains("Segreto Spostato"))
    val hits = output.result?.data?.get("hits") as? JsonArray
    assertNotNull(hits)
    assertEquals("Solo 1 risultato scolastico deve sopravvivere nei dati JSON", 1, hits!!.size)
  }

  @Test
  fun shareInSaverHidesAndRejectsPersonalDestinationsWhenLocked(): Unit = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    try {
      val now = System.currentTimeMillis()
      db.folders().upsert(FolderEntity(id = "f-school", name = "Chimica", kind = FolderEntity.KIND_SCHOOL, createdAt = now, updatedAt = now))
      db.folders().upsert(FolderEntity(id = "f-personal", name = "Registrazioni", kind = FolderEntity.KIND_PERSONAL, createdAt = now, updatedAt = now))
      db.notes().upsert(NoteEntity(id = "n-school", folderId = "f-school", title = "Acidi", body = "", createdAt = now, updatedAt = now))
      db.notes().upsert(NoteEntity(id = "n-personal", folderId = "f-personal", title = "Memo Personale", body = "", createdAt = now, updatedAt = now))

      val storage = mockk<StorageRepository>(relaxed = true)
      val saver = ShareInSaver(
        context = context,
        folders = FolderRepository(db.folders(), storage),
        notes = NoteRepository(db.notes(), db.tags(), storage),
        sources = db.sources(),
        files = AppFiles(context),
        coordinator = mockk<ImportCoordinator>(relaxed = true),
        bundleImporter = mockk<PampaBundleImporter>(relaxed = true),
        importRequests = ImportRequestHolder(),
        settingsStore = createTestSettingsStore("sharein-sec", scope),
        scheduler = mockk<WorkScheduler>(relaxed = true),
      )

      val filtered = saver.loadDestinations(
        newNoteInFolderLabel = "Nuova nota",
        defaultFolderLabel = "Importati",
        excludePersonal = true,
      )
      assertTrue(filtered.any { it.id == "note:n-school" })
      assertTrue(filtered.any { it.id == "folder:f-school" })
      assertFalse("Nota personale deve essere nascosta", filtered.any { it.id == "note:n-personal" })
      assertFalse("Cartella personale deve essere nascosta", filtered.any { it.id == "folder:f-personal" })
      assertTrue(saver.isPersonalDestination("note:n-personal"))
      assertTrue(saver.isPersonalDestination("folder:f-personal"))
      assertFalse(saver.isPersonalDestination("note:n-school"))

      var rejected = false
      try {
        saver.save(
          destination = FluidShareInDestination(id = "note:n-personal", title = "Memo Personale"),
          content = FluidShareInContent(
            text = "Appunto da fuori",
            link = null,
            subject = null,
            files = emptyList(),
            selection = false,
          ),
          sessionFolder = null,
          untitledNote = "Senza titolo",
          defaultFolderName = "Importati",
          excludePersonal = true,
        )
      } catch (_: SecurityException) {
        rejected = true
      }
      assertTrue("Salvataggio su destinazione personale bloccata deve lanciare SecurityException", rejected)
      assertEquals("", db.notes().get("n-personal")!!.body)
    } finally {
      scope.cancel()
    }
  }

  @Test
  @OptIn(UnstableApi::class)
  fun playbackCoordinatorStopsAndClearsPersonalSessionWhenRecordingsLockEngages(): Unit = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    try {
      val now = System.currentTimeMillis()
      db.folders().upsert(FolderEntity(id = "f-personal", name = "Registrazioni", kind = FolderEntity.KIND_PERSONAL, createdAt = now, updatedAt = now))
      db.notes().upsert(NoteEntity(id = "n-personal", folderId = "f-personal", title = "Nota Privata", body = "", createdAt = now, updatedAt = now))
      db.sessions().upsert(
        SessionEntity(id = "s-priv", noteId = "n-personal", title = "Privata", date = "2026-12-08", position = 0, createdAt = now, updatedAt = now),
      )
      db.audioParts().upsert(
        AudioPartEntity(
          id = "p-priv",
          sessionId = "s-priv",
          position = 0,
          fileName = "priv.wav",
          originalName = "priv.wav",
          mime = "audio/wav",
          sizeBytes = 1024L,
          durationMs = 10_000L,
          sha256 = "0".repeat(64),
          createdAt = now,
        ),
      )

      val settingsStore = createTestSettingsStore("pb-lock", scope)
      settingsStore.setLockRecordingsSection(true)
      val appLock = createTestAppLock("pb-app-lock", scope)
      try {
        awaitUntil { appLock.state.value != FluidAppLockState.Loading }
        appLock.unlock()

        val recLock = RecordingsLockState(appLock = appLock, clock = { 1_000L }, scope = scope)
        recLock.unlock()

        val fakePlayer = SimpleFakeMediaPlayer()
        val mediaId = encodePartMediaId("s-priv", "p-priv")
        fakePlayer.setMediaItems(listOf(MediaItem.Builder().setMediaId(mediaId).setUri(Uri.parse("file:///tmp/priv.wav")).build()))
        fakePlayer.prepare()
        fakePlayer.play()
        ShadowLooper.idleMainLooper()
        assertEquals(1, fakePlayer.mediaItemCount)

        // Popola anche le preferenze della coda ricordata usate da Media3 onPlaybackResumption.
        val rememberedJson = JSONArray().put(JSONObject().put("id", mediaId).put("uri", "file:///tmp/priv.wav")).toString()
        context.getSharedPreferences("fluid-playback-coda", Context.MODE_PRIVATE).edit().putString("queue", rememberedJson).commit()
        context.getSharedPreferences("fluid-playback", Context.MODE_PRIVATE).edit().putInt("index", 0).commit()

        val sessionRepo = SessionRepository(
          sessions = db.sessions(),
          parts = db.audioParts(),
          transcripts = db.transcripts(),
          segments = db.segments(),
          notes = db.notes(),
          files = AppFiles(context),
          db = db,
        )
        val coordinator = PlaybackCoordinator.forTesting(
          sessionRepository = sessionRepo,
          settingsStore = settingsStore,
          inUse = FilesInUse(),
          controller = FluidPlaybackController.forTesting(fakePlayer),
          appContext = context,
          appLock = appLock,
          recordingsLock = recLock,
          folderDao = db.folders(),
          noteDao = db.notes(),
        )
        try {
          coordinator.acquireController()
          ShadowLooper.idleMainLooper()

          // Richiude Registrazioni: deve fermare, svuotare il player e ripulire la coda ricordata.
          recLock.lock()
          awaitUntil {
            fakePlayer.mediaItemCount == 0 &&
              !context.getSharedPreferences("fluid-playback-coda", Context.MODE_PRIVATE).contains("queue")
          }
          assertFalse(fakePlayer.isPlaying)
          assertEquals(0, fakePlayer.mediaItemCount)
          assertFalse(context.getSharedPreferences("fluid-playback-coda", Context.MODE_PRIVATE).contains("queue"))
          assertFalse(context.getSharedPreferences("fluid-playback", Context.MODE_PRIVATE).contains("index"))
        } finally {
          coordinator.closeForTesting()
        }
      } finally {
        appLock.close()
      }
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun voiceRecorderFgsHandshakeDoubleStartAndResumeGuard(): Unit = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    try {
      val settingsStore = createTestSettingsStore("rec-hardening", scope)
      settingsStore.setRecordingQualityId(FluidRecordingQuality.Lossless.id)
      val appFiles = AppFiles(context)

      // 1. Se startAndConfirm fallisce, il microfono non viene mai aperto.
      val micStartsFailed = AtomicInteger(0)
      val failingBridge = FakeServiceBridge(confirmResult = false)
      val controllerFail = createRecorderController(
        settingsStore = settingsStore,
        appFiles = appFiles,
        bridge = failingBridge,
        hasPermission = { true },
        pcmSourceFactory = { FakeTonePcmSource(onStart = { micStartsFailed.incrementAndGet() }) },
      )
      controllerFail.openFor(RecordingTarget.QuickPersonal)
      controllerFail.startRecording()
      awaitUntil { controllerFail.uiState.value.errorRes == R.string.recorder_error_service }
      assertEquals("Microfono non deve aprirsi senza FGS confermato", 0, micStartsFailed.get())
      assertEquals(FluidRecorderPhase.Idle, controllerFail.uiState.value.phase)

      // 2. Doppio startRecording ravvicinato: serializzato da commandMutex, un solo avvio FGS/mic.
      val micStartsOk = AtomicInteger(0)
      val okBridge = FakeServiceBridge(confirmResult = true, startDelayMs = 60L)
      val controller = createRecorderController(
        settingsStore = settingsStore,
        appFiles = appFiles,
        bridge = okBridge,
        hasPermission = { true },
        pcmSourceFactory = { FakeTonePcmSource(onStart = { micStartsOk.incrementAndGet() }) },
      )
      controller.openFor(RecordingTarget.QuickPersonal)
      controller.startRecording()
      controller.startRecording()
      awaitUntil { controller.uiState.value.phase == FluidRecorderPhase.Recording }
      delay(120)
      assertEquals("Doppio start deve avviare un solo FGS", 1, okBridge.startCalls)
      assertEquals("Doppio start deve aprire il microfono una sola volta", 1, micStartsOk.get())

      // 3. Pausa + uccisione FGS da parte del sistema + fallimento riavvio su resume(): resta in pausa con errore.
      controller.pause()
      awaitUntil { controller.uiState.value.phase == FluidRecorderPhase.Paused }
      okBridge.simulateServiceKilled()
      okBridge.confirmResult = false
      controller.resume()
      awaitUntil { controller.uiState.value.errorRes == R.string.recorder_error_service }
      assertEquals("Senza FGS attivo resume() deve restare in pausa", FluidRecorderPhase.Paused, controller.uiState.value.phase)

      controller.discard()
      awaitUntil { controller.uiState.value.phase == FluidRecorderPhase.Idle && !controller.uiState.value.open }
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun voiceRecorderFailedImportPreservesDraftAndRecoveryPreservesTimestamp(): Unit = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    try {
      val settingsStore = createTestSettingsStore("rec-draft-safe", scope)
      settingsStore.setRecordingQualityId(FluidRecordingQuality.Lossless.id)
      val appFiles = AppFiles(context)

      // 1. Se AudioImporter restituisce FAILED su finish(), il file bozza NON deve essere cancellato.
      val failingImporter = mockk<AudioImporter>()
      coEvery { failingImporter.importAll(any(), any(), any()) } returns listOf(
        ImportedItem(
          candidateId = "c-fail",
          displayName = "rec.wav",
          kind = SourceKind.AUDIO,
          status = SourceStatus.FAILED,
          detail = "Spazio insufficiente",
        ),
      )
      val bridge = FakeServiceBridge()
      val controllerFailSave = createRecorderController(
        settingsStore = settingsStore,
        appFiles = appFiles,
        bridge = bridge,
        hasPermission = { true },
        audioImporterOverride = failingImporter,
      )
      controllerFailSave.openFor(RecordingTarget.QuickPersonal)
      controllerFailSave.startRecording()
      awaitUntil { controllerFailSave.uiState.value.phase == FluidRecorderPhase.Recording }
      delay(150)
      controllerFailSave.finish()
      awaitUntil { controllerFailSave.uiState.value.errorRes == R.string.recorder_error_save_failed }
      val remainingDrafts = VoiceRecorderController.draftsDir(context).listFiles().orEmpty().filter { it.extension == "wav" }
      assertEquals("La bozza WAV deve sopravvivere su disco se l'import fallisce", 1, remainingDrafts.size)
      assertTrue("Nessuna nota vuota deve restare in libreria dopo import fallito", db.notes().all().isEmpty())
      assertTrue("Nessuna sessione vuota deve restare in libreria dopo import fallito", db.sessions().all().isEmpty())
      VoiceRecorderController.draftsDir(context).deleteRecursively()

      // 2. Su recoverOrCleanDrafts(), il timestamp originale lastModified() viene catturato PRIMA
      // della riparazione header WAV e sottratto di durationMs per stimare l'inizio registrazione.
      val controllerOk = createRecorderController(settingsStore, appFiles, FakeServiceBridge(), hasPermission = { true })
      val draftsDir = VoiceRecorderController.draftsDir(context).apply { mkdirs() }
      val originalTimestampMs = 1_700_000_000_000L
      val crashedWav = File(draftsDir, "rec-old-timestamp.wav")
      writeSineWav(crashedWav, sampleRate = 16_000, durationSeconds = 1, zeroHeaderSizes = true)
      assertTrue(crashedWav.setLastModified(originalTimestampMs))

      val recovered = controllerOk.recoverOrCleanDrafts()
      assertEquals(1, recovered)
      val parts = db.audioParts().bySession(db.sessions().all().single().id)
      assertEquals(1, parts.size)
      val part = parts.single()
      assertEquals(
        "recordedAtEpochMs deve stimare l'inizio (lastModified - durationMs) prima della riparazione WAV",
        originalTimestampMs - part.durationMs,
        part.recordedAtEpochMs,
      )
    } finally {
      scope.cancel()
    }
  }

  // -----------------------------------------------------------------------------------------------
  // Regressioni R2: scadenza allowLeaving in background, purge sincrono Media3, target sidecar, backup
  // -----------------------------------------------------------------------------------------------

  @Test
  fun recordingsLockStateExpiresAllowLeavingInBackgroundWithoutAppLock(): Unit = runBlocking {
    var nowMs = 5_000L
    val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    val appLock = createTestAppLock("rec-bg-expiry-no-applock", testScope)
    try {
      awaitUntil { appLock.state.value != FluidAppLockState.Loading }
      appLock.setEnabled(false)

      val recLock = RecordingsLockState(appLock = appLock, clock = { nowMs }, scope = testScope)
      recLock.unlock()
      recLock.allowLeaving(within = 45.seconds)
      recLock.onAppHidden()

      nowMs += 20_000L
      assertTrue("Entro 45s di allowLeaving Registrazioni resta sbloccata", recLock.isEffectivelyUnlocked())

      nowMs += 30_000L // 50s > 45s, senza onAppShown()
      assertFalse("Scaduta allowLeaving in background isEffectivelyUnlocked() deve tornare false", recLock.isEffectivelyUnlocked())
      assertFalse("unlocked deve essere azzerato alla scadenza in background", recLock.unlocked.value)
    } finally {
      appLock.close()
      testScope.cancel()
    }
  }

  @Test
  fun playbackCoordinatorPurgeProtectedRememberedQueueSyncWipesPersonalAndKeepsSchool() {
    val codaPrefs = context.getSharedPreferences("fluid-playback-coda", Context.MODE_PRIVATE)
    val legacyPrefs = context.getSharedPreferences("fluid-playback", Context.MODE_PRIVATE)
    val personalQueue = JSONArray().put(JSONObject().put("id", encodePartMediaId("s-priv", "p1")).put("uri", "file:///tmp/priv.wav")).toString()
    val schoolQueue = JSONArray().put(JSONObject().put("id", encodePartMediaId("s-school", "p1")).put("uri", "file:///tmp/school.wav")).toString()

    // 1. Coda personale con lockRecordings=true -> rimossa SINCRONAMENTE prima di Media3.
    codaPrefs.edit().putString("queue", personalQueue).commit()
    legacyPrefs.edit().putInt("index", 0).commit()
    PlaybackCoordinator.mirrorLockRecordingsSync(context, true)
    PlaybackCoordinator.recordAllowedSchoolSessionSync(context, null)

    PlaybackCoordinator.purgeProtectedRememberedQueueSync(context)
    assertFalse("fluid-playback-coda deve essere svuotata a freddo per sessione personale", codaPrefs.contains("queue"))
    assertFalse("fluid-playback deve essere svuotata a freddo per sessione personale", legacyPrefs.contains("index"))

    // 2. Scrittura asincrona ritardata del Writer: l'app ha autorizzato `s-school`, ma su disco e'
    // rimasta/riapparsa `s-priv` -> la verifica dell'ID effettivo deve comunque cancellarla!
    codaPrefs.edit().putString("queue", personalQueue).commit()
    PlaybackCoordinator.recordAllowedSchoolSessionSync(context, "s-school")
    PlaybackCoordinator.purgeProtectedRememberedQueueSync(context)
    assertFalse("Una coda personale riscritta in ritardo dal Writer deve essere comunque eliminata", codaPrefs.contains("queue"))

    // 3. Coda scolastica coerente (`s-school` == `allowed_school_session_id`) -> preservata.
    codaPrefs.edit().putString("queue", schoolQueue).commit()
    PlaybackCoordinator.recordAllowedSchoolSessionSync(context, "s-school")

    PlaybackCoordinator.purgeProtectedRememberedQueueSync(context)
    assertTrue("Una lezione scolastica autorizzata deve restare intatta", codaPrefs.contains("queue"))
    codaPrefs.edit().clear().commit()
    legacyPrefs.edit().clear().commit()
  }

  @Test
  fun voiceRecorderRecoveryPreservesOriginalNoteTargetViaSidecar(): Unit = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    try {
      val now = System.currentTimeMillis()
      db.folders().upsert(FolderEntity(id = "f-math", name = "Matematica", kind = FolderEntity.KIND_SCHOOL, createdAt = now, updatedAt = now))
      db.notes().upsert(NoteEntity(id = "n-math", folderId = "f-math", title = "Integrali", body = "", createdAt = now, updatedAt = now))

      val settingsStore = createTestSettingsStore("rec-target-sidecar", scope)
      settingsStore.setRecordingQualityId(FluidRecordingQuality.Lossless.id)
      val appFiles = AppFiles(context)

      // Fallisce l'import su finish(): la bozza WAV + sidecar `.target.json` devono sopravvivere.
      val failingImporter = mockk<AudioImporter>()
      coEvery { failingImporter.importAll(any(), any(), any()) } returns listOf(
        ImportedItem(
          candidateId = "c-fail",
          displayName = "rec.wav",
          kind = SourceKind.AUDIO,
          status = SourceStatus.FAILED,
          detail = "Disco pieno",
        ),
      )
      val controllerFail = createRecorderController(
        settingsStore = settingsStore,
        appFiles = appFiles,
        bridge = FakeServiceBridge(),
        hasPermission = { true },
        audioImporterOverride = failingImporter,
      )
      controllerFail.openFor(RecordingTarget.IntoNote("n-math", "Integrali"))
      controllerFail.startRecording()
      awaitUntil { controllerFail.uiState.value.phase == FluidRecorderPhase.Recording }
      delay(650) // >= MIN_RECOVERABLE_MS (500ms)
      controllerFail.finish()
      awaitUntil { controllerFail.uiState.value.errorRes == R.string.recorder_error_save_failed }

      val draftFiles = VoiceRecorderController.draftsDir(context).listFiles().orEmpty()
      assertTrue("Bozza WAV preservata", draftFiles.any { it.extension == "wav" })
      assertTrue("Sidecar .target.json preservato", draftFiles.any { it.name.endsWith(".target.json") })

      // Al riavvio `recoverOrCleanDrafts()` deve ripristinare la registrazione dentro `n-math`.
      val controllerRecover = createRecorderController(settingsStore, appFiles, FakeServiceBridge(), hasPermission = { true })
      val recovered = controllerRecover.recoverOrCleanDrafts()
      assertEquals(1, recovered)
      val mathSessions = db.sessions().plainByNote("n-math")
      assertEquals("La registrazione recuperata deve finire nella nota originale n-math", 1, mathSessions.size)
      assertTrue(
        "Dopo il recupero la cartella bozze deve essere vuota (incluso .target.json)",
        VoiceRecorderController.draftsDir(context).listFiles().orEmpty().isEmpty(),
      )

      // Anti-duplicazione: se una copia identica (stesso SHA-256) ricompare nelle bozze dopo un
      // errore tardivo post-persistenza, `recoverOrCleanDrafts()` la pulisce senza creare duplicati.
      val existingPart = db.audioParts().bySession(mathSessions.single().id).single()
      val dupDraft = File(VoiceRecorderController.draftsDir(context).apply { mkdirs() }, "rec-dup.wav")
      appFiles.audioFile(existingPart.fileName).copyTo(dupDraft, overwrite = true)
      val recoveredDup = controllerRecover.recoverOrCleanDrafts()
      assertEquals("Una bozza con SHA-256 gia' persistito non deve essere duplicata", 0, recoveredDup)
      assertEquals("Nessuna sessione duplicata deve essere creata", 1, db.sessions().plainByNote("n-math").size)
      assertFalse("La bozza gia' importata va rimossa", dupDraft.exists())
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun backupViewModelWriteBackupSucceedsImmediatelyAfterUnlock(): Unit = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    try {
      val settingsStore = createTestSettingsStore("backup-unlock-immediate", scope)
      settingsStore.setLockRecordingsSection(true)
      settingsStore.setBackupFolderUri("content://com.android.externalstorage.documents/tree/primary%3ABackup")
      val appLock = createTestAppLock("backup-app-lock", scope)
      try {
        awaitUntil { appLock.state.value != FluidAppLockState.Loading }
        appLock.unlock()
        val recLock = RecordingsLockState(appLock = appLock, clock = { 1_000L }, scope = scope)
        val service = mockk<BackupService>(relaxed = true)
        val manifest = BackupManifest(createdAt = 1_700_000_000_000L, app = "Pampa Notes", databaseVersion = 1)
        coEvery { service.preview(any(), any(), any()) } returns manifest
        coEvery { service.write(any(), any(), any(), any(), any()) } returns BackupResult(
          uri = Uri.parse("content://com.android.externalstorage.documents/document/backup.pampabackup"),
          displayName = "backup.pampabackup",
          sizeBytes = 1024L,
          manifest = manifest,
        )

        val vm = BackupViewModel(
          context = context,
          service = service,
          settings = settingsStore,
          work = mockk<WorkScheduler>(relaxed = true),
          alignment = mockk<AlignmentScheduler>(relaxed = true),
          recordingsLock = recLock,
        )
        awaitUntil { vm.uiState.value.folderUri.isNotBlank() && vm.recordingsLocked.value }

        // Finche' bloccata, writeBackup() rifiuta.
        vm.writeBackup()
        delay(50)
        coVerify(exactly = 0) { service.write(any(), any(), any(), any(), any()) }

        // Subito dopo unlock(), writeBackup() nella stessa chiamata deve partire senza secondo tocco.
        recLock.unlock()
        vm.writeBackup()
        awaitUntil { vm.uiState.value.written != null }
        coVerify(exactly = 1) { service.write(any(), any(), any(), any(), any()) }
      } finally {
        appLock.close()
      }
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun personalNoteLockOverlayPreservesUnsavedInkStateAcrossLockUnlock() {
    val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    try {
      val recLock = RecordingsLockState(appLock = null, clock = { 1_000L }, scope = testScope)
      var locked by mutableStateOf(true)
      var preserve by mutableStateOf(false)

      compose.setContent {
        FluidTheme(settings = EngineSettings()) {
          PersonalNoteLockOverlay(
            locked = locked,
            resolving = false,
            preserveContent = preserve,
            recordingsLock = recLock,
            onBack = {},
          ) {
            var strokes by remember { mutableIntStateOf(0) }
            Text(
              text = "Tratti non salvati: $strokes",
              modifier = Modifier.clickable { strokes++ },
            )
          }
        }
      }

      // 1. Prima del primo sblocco: il contenuto non e' composto e lo schermo e' bloccato.
      compose.onNodeWithTag(FluidLockedContentTags.Placeholder).assertIsDisplayed()
      compose.onNodeWithText("Tratti non salvati: 0").assertDoesNotExist()

      // 2. Sblocco iniziale: entra in Ink/Scan e disegna un tratto non ancora salvato.
      preserve = true
      locked = false
      compose.waitForIdle()
      compose.onNodeWithText("Tratti non salvati: 0").assertIsDisplayed().performClick()
      compose.waitForIdle()
      compose.onNodeWithText("Tratti non salvati: 1").assertIsDisplayed()

      // 3. Uscita dall'app e blocco: semantica/visibilita' rimosse, schermata di blocco sopra.
      locked = true
      compose.waitForIdle()
      compose.onNodeWithTag(FluidLockedContentTags.Placeholder).assertIsDisplayed()
      compose.onNodeWithText("Tratti non salvati: 1").assertDoesNotExist()

      // 4. Rientro e sblocco: il tratto non salvato e' ancora intatto (nessuno smontaggio).
      locked = false
      compose.waitForIdle()
      compose.onNodeWithText("Tratti non salvati: 1").assertIsDisplayed()
    } finally {
      testScope.cancel()
    }
  }

  @Test
  fun personalNoteLockOverlayTrapsHostedModalsInsideHiddenLayerWhenLocked() {
    val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    try {
      val recLock = RecordingsLockState(appLock = null, clock = { 1_000L }, scope = testScope)
      var locked by mutableStateOf(false)

      compose.setContent {
        FluidTheme(settings = EngineSettings()) {
          PersonalNoteLockOverlay(
            locked = locked,
            resolving = false,
            preserveContent = true,
            recordingsLock = recLock,
            onBack = {},
          ) {
            Text("Editor aperto")
            FluidGlassModalPortal(
              visible = true,
              onDismissRequest = {},
              presentation = FluidGlassModalPresentation.Sheet,
            ) {
              Text("Confronto revisioni riservato")
            }
          }
        }
      }

      compose.waitForIdle()
      compose.onNodeWithText("Confronto revisioni riservato").assertIsDisplayed()

      // Quando Registrazioni si blocca, anche la modale aperta viene oscurata e rimossa dalla semantica.
      locked = true
      compose.waitForIdle()
      compose.onNodeWithTag(FluidLockedContentTags.Placeholder).assertIsDisplayed()
      compose.onNodeWithText("Confronto revisioni riservato").assertDoesNotExist()

      // Allo sblocco riappare intatta.
      locked = false
      compose.waitForIdle()
      compose.onNodeWithText("Confronto revisioni riservato").assertIsDisplayed()
    } finally {
      testScope.cancel()
    }
  }

  @Test
  @OptIn(UnstableApi::class)
  fun playbackCoordinatorPersonalToSchoolWipesOldQueueSyncAndReconcilesFromIo(): Unit = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    try {
      val now = System.currentTimeMillis()
      db.folders().upsert(FolderEntity(id = "f-school", name = "Storia", kind = FolderEntity.KIND_SCHOOL, createdAt = now, updatedAt = now))
      db.folders().upsert(FolderEntity(id = "f-personal", name = "Registrazioni", kind = FolderEntity.KIND_PERSONAL, createdAt = now, updatedAt = now))
      db.notes().upsert(NoteEntity(id = "n-move", folderId = "f-school", title = "Nota Spostata", body = "", createdAt = now, updatedAt = now))
      db.sessions().upsert(
        SessionEntity(id = "s-move", noteId = "n-move", title = "Audio", date = "2026-12-08", position = 0, createdAt = now, updatedAt = now),
      )
      db.audioParts().upsert(
        AudioPartEntity(
          id = "p-move",
          sessionId = "s-move",
          position = 0,
          fileName = "move.wav",
          originalName = "move.wav",
          mime = "audio/wav",
          sizeBytes = 1024L,
          durationMs = 10_000L,
          sha256 = "1".repeat(64),
          createdAt = now,
        ),
      )

      val settingsStore = createTestSettingsStore("pb-r3-sync", scope)
      settingsStore.setLockRecordingsSection(true)
      val appLock = createTestAppLock("pb-r3-applock", scope)
      try {
        awaitUntil { appLock.state.value != FluidAppLockState.Loading }
        appLock.unlock()
        val recLock = RecordingsLockState(appLock = appLock, clock = { 1_000L }, scope = scope)

        val fakePlayer = SimpleFakeMediaPlayer()
        val mediaId = encodePartMediaId("s-move", "p-move")
        fakePlayer.setMediaItems(listOf(MediaItem.Builder().setMediaId(mediaId).setUri(Uri.parse("file:///tmp/move.wav")).build()))
        fakePlayer.prepare()
        fakePlayer.play()
        ShadowLooper.idleMainLooper()

        val sessionRepo = SessionRepository(
          sessions = db.sessions(),
          parts = db.audioParts(),
          transcripts = db.transcripts(),
          segments = db.segments(),
          notes = db.notes(),
          files = AppFiles(context),
          db = db,
        )
        val coordinator = PlaybackCoordinator.forTesting(
          sessionRepository = sessionRepo,
          settingsStore = settingsStore,
          inUse = FilesInUse(),
          controller = FluidPlaybackController.forTesting(fakePlayer),
          appContext = context,
          appLock = appLock,
          recordingsLock = recLock,
          folderDao = db.folders(),
          noteDao = db.notes(),
        )
        try {
          coordinator.acquireController()
          ShadowLooper.idleMainLooper()

          // 1. Transizione personale -> scolastica: deve svuotare SINCRONAMENTE la vecchia coda personale.
          val codaPrefs = context.getSharedPreferences("fluid-playback-coda", Context.MODE_PRIVATE)
          val sampleQueue = JSONArray().put(JSONObject().put("id", encodePartMediaId("s-old", "p-old")).put("uri", "file:///tmp/old.wav")).toString()
          codaPrefs.edit().putString("queue", sampleQueue).commit()
          PlaybackCoordinator.recordAllowedSchoolSessionSync(context, null)
          coordinator.recordRememberedSessionPrivacy("s-move", false)
          assertFalse(
            "Passando da coda personale a scolastica la vecchia coda personale su disco va svuotata subito",
            codaPrefs.contains("queue"),
          )

          // 2. Sposta la nota scolastica in Registrazioni mentre Registrazioni e' bloccata e riconcilia da Dispatchers.IO.
          db.notes().upsert(NoteEntity(id = "n-move", folderId = "f-personal", title = "Nota Spostata", body = "", createdAt = now, updatedAt = now))
          var reconcileError: Throwable? = null
          val reconcileJob = CoroutineScope(Dispatchers.IO).launch {
            runCatching { coordinator.reconcileProtectedPlayback() }.onFailure { reconcileError = it }
          }
          awaitUntil { reconcileJob.isCompleted && fakePlayer.mediaItemCount == 0 }
          assertNull("reconcileProtectedPlayback da Dispatchers.IO non deve fallire: $reconcileError", reconcileError)
          assertFalse(fakePlayer.isPlaying)
          assertEquals(0, fakePlayer.mediaItemCount)
        } finally {
          coordinator.closeForTesting()
        }
      } finally {
        appLock.close()
      }
    } finally {
      scope.cancel()
    }
  }

  // -----------------------------------------------------------------------------------------------
  // Helpers
  // -----------------------------------------------------------------------------------------------

  private fun createTestAppLock(name: String, scope: CoroutineScope): FluidAppLock {
    val vault = FluidVault.create(
      dir = File(tempRoot, "vault-$name").apply { mkdirs() },
      keystore = MemoryVaultKeystore(),
      name = name,
      scope = scope,
      secretIterations = 1_000,
    )
    return FluidAppLock(context = context, vault = vault, name = name, lockVaultOnLock = false)
  }

  private fun createTestSettingsStore(name: String, scope: CoroutineScope): PampaSettingsStore {
    val ds = PreferenceDataStoreFactory.create(
      scope = scope,
      produceFile = { File(tempRoot, "$name.preferences_pb") },
    )
    val plainCipher = object : SecretCipher {
      override fun encrypt(plain: String): String = plain
      override fun decrypt(blob: String): String? = blob
    }
    return PampaSettingsStore(store = ds, cipher = plainCipher, syncCipher = plainCipher)
  }

  private fun createRecorderController(
    settingsStore: PampaSettingsStore,
    appFiles: AppFiles,
    bridge: FakeServiceBridge,
    hasPermission: () -> Boolean,
    pcmSourceFactory: () -> FluidPcmSource = { FakeTonePcmSource() },
    audioImporterOverride: AudioImporter? = null,
  ): VoiceRecorderController {
    val storage = mockk<StorageRepository>(relaxed = true)
    val folderRepo = FolderRepository(db.folders(), storage)
    val noteRepo = NoteRepository(db.notes(), db.tags(), storage)
    val txRepo = mockk<TranscriptionRepository>(relaxed = true)
    val scheduler = mockk<WorkScheduler>(relaxed = true)
    val audioImporter = audioImporterOverride ?: AudioImporter(
      files = appFiles,
      sessions = db.sessions(),
      parts = db.audioParts(),
      db = db,
    )
    return VoiceRecorderController.forTests(
      context = context,
      settingsStore = settingsStore,
      folders = folderRepo,
      notes = noteRepo,
      sessions = db.sessions(),
      audioImporter = audioImporter,
      transcription = txRepo,
      scheduler = scheduler,
      files = appFiles,
      pcmSourceFactory = { pcmSourceFactory() },
      serviceBridge = bridge,
      hasMicPermission = hasPermission,
    )
  }

  private suspend fun awaitUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
    withTimeout(timeoutMs) {
      while (!predicate()) {
        runCatching { ShadowLooper.idleMainLooper() }
        delay(20)
      }
    }
  }

  private class FakeServiceBridge(
    @Volatile var confirmResult: Boolean = true,
    @Volatile var startDelayMs: Long = 0L,
  ) : VoiceRecorderController.ServiceBridge {
    @Volatile var startCalls: Int = 0
    @Volatile var updateCalls: Int = 0
    @Volatile var stopCalls: Int = 0
    @Volatile var lastPaused: Boolean? = null
    @Volatile private var activeToken: Long? = null

    fun simulateServiceKilled() {
      activeToken = null
    }

    override suspend fun startAndConfirm(token: Long, paused: Boolean): Boolean {
      startCalls++
      lastPaused = paused
      if (startDelayMs > 0L) delay(startDelayMs)
      if (!confirmResult) return false
      activeToken = token
      return true
    }

    override fun update(token: Long, paused: Boolean) {
      if (activeToken == token) {
        updateCalls++
        lastPaused = paused
      }
    }

    override fun stop(token: Long) {
      stopCalls++
      if (activeToken == token) activeToken = null
    }

    override fun isActive(token: Long): Boolean = activeToken == token
  }

  /** Sorgente PCM sintetica a 440 Hz per testare `FluidAudioRecorder` in JVM senza microfono fisico. */
  private class FakeTonePcmSource(
    private val onStart: () -> Unit = {},
  ) : FluidPcmSource {
    private val running = AtomicBoolean(false)
    private var sampleRate = 48_000
    private var phase = 0L
    override var onInterrupted: (() -> Unit)? = null

    override fun start(sampleRate: Int): Boolean {
      onStart()
      this.sampleRate = sampleRate
      running.set(true)
      return true
    }

    override fun read(frame: ShortArray): Int {
      if (!running.get()) return -1
      val freq = 440.0
      for (i in frame.indices) {
        val sample = (sin(2.0 * PI * freq * phase / sampleRate) * 12_000.0).toInt().toShort()
        frame[i] = sample
        phase++
      }
      Thread.sleep(10)
      return frame.size
    }

    override fun stop() {
      running.set(false)
    }
  }

  @OptIn(UnstableApi::class)
  private class SimpleFakeMediaPlayer : SimpleBasePlayer(Looper.getMainLooper()) {
    private var playlist: List<MediaItemData> = emptyList()
    private var playWhenReadyFlag = false
    private var pbState = STATE_IDLE

    override fun getState(): State {
      val commands = Player.Commands.Builder()
        .addAll(
          COMMAND_PLAY_PAUSE,
          COMMAND_STOP,
          COMMAND_PREPARE,
          COMMAND_SET_MEDIA_ITEM,
          COMMAND_CHANGE_MEDIA_ITEMS,
          COMMAND_GET_CURRENT_MEDIA_ITEM,
          COMMAND_GET_TIMELINE,
        )
        .build()
      return State.Builder()
        .setAvailableCommands(commands)
        .setPlaylist(playlist)
        .setCurrentMediaItemIndex(0)
        .setPlayWhenReady(playWhenReadyFlag, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        .setPlaybackState(pbState)
        .build()
    }

    override fun handleSetMediaItems(
      mediaItems: MutableList<MediaItem>,
      startIndex: Int,
      startPositionMs: Long,
    ): ListenableFuture<*> {
      playlist = mediaItems.mapIndexed { i, item ->
        MediaItemData.Builder(item.mediaId.ifEmpty { "item-$i" })
          .setMediaItem(item)
          .setDurationUs(10_000_000L)
          .build()
      }
      if (playlist.isEmpty()) {
        pbState = STATE_IDLE
        playWhenReadyFlag = false
      }
      return Futures.immediateVoidFuture()
    }

    override fun handleReplaceMediaItems(
      fromIndex: Int,
      toIndex: Int,
      mediaItems: MutableList<MediaItem>,
    ): ListenableFuture<*> {
      val updated = playlist.toMutableList()
      val from = fromIndex.coerceIn(0, updated.size)
      val to = toIndex.coerceIn(from, updated.size)
      updated.subList(from, to).clear()
      updated.addAll(
        from,
        mediaItems.mapIndexed { i, item ->
          MediaItemData.Builder(item.mediaId.ifEmpty { "item-${from + i}" })
            .setMediaItem(item)
            .setDurationUs(10_000_000L)
            .build()
        },
      )
      playlist = updated
      if (playlist.isEmpty()) {
        pbState = STATE_IDLE
        playWhenReadyFlag = false
      }
      return Futures.immediateVoidFuture()
    }

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
      val from = fromIndex.coerceIn(0, playlist.size)
      val to = toIndex.coerceIn(from, playlist.size)
      playlist = playlist.take(from) + playlist.drop(to)
      if (playlist.isEmpty()) {
        pbState = STATE_IDLE
        playWhenReadyFlag = false
      }
      return Futures.immediateVoidFuture()
    }

    override fun handlePrepare(): ListenableFuture<*> {
      pbState = if (playlist.isEmpty()) STATE_ENDED else STATE_READY
      return Futures.immediateVoidFuture()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
      playWhenReadyFlag = playWhenReady
      return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
      pbState = STATE_IDLE
      playWhenReadyFlag = false
      return Futures.immediateVoidFuture()
    }
  }

  private fun writeSineWav(
    target: File,
    sampleRate: Int,
    durationSeconds: Int,
    zeroHeaderSizes: Boolean = false,
  ) {
    val totalSamples = sampleRate * durationSeconds
    val dataBytes = totalSamples * 2
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
      put("RIFF".toByteArray(Charsets.US_ASCII))
      putInt(if (zeroHeaderSizes) 0 else 36 + dataBytes)
      put("WAVE".toByteArray(Charsets.US_ASCII))
      put("fmt ".toByteArray(Charsets.US_ASCII))
      putInt(16)
      putShort(1)
      putShort(1)
      putInt(sampleRate)
      putInt(sampleRate * 2)
      putShort(2)
      putShort(16)
      put("data".toByteArray(Charsets.US_ASCII))
      putInt(if (zeroHeaderSizes) 0 else dataBytes)
    }
    FileOutputStream(target).use { out ->
      out.write(header.array())
      val pcm = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
      for (i in 0 until totalSamples) {
        val sample = (sin(2.0 * PI * 440.0 * i / sampleRate) * 10_000.0).toInt().toShort()
        pcm.putShort(sample)
      }
      out.write(pcm.array())
    }
  }
}
