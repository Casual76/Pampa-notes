package dev.pampa.pampanotes.ui

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.TokenResult
import dev.antigravity.fluidengine.ai.keys.SecretCipher
import dev.antigravity.fluidengine.foundation.AccentMode
import dev.antigravity.fluidengine.sharein.FluidShareInContent
import dev.antigravity.fluidengine.sharein.FluidShareInDestination
import dev.antigravity.fluidengine.ui.fluid.FluidContextAction
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.db.FolderEntity
import dev.pampa.pampanotes.core.db.JobEntity
import dev.pampa.pampanotes.core.db.JobState
import dev.pampa.pampanotes.core.db.JobType
import dev.pampa.pampanotes.core.db.NoteEntity
import dev.pampa.pampanotes.core.db.PampaDatabase
import dev.pampa.pampanotes.core.db.SegmentEntity
import dev.pampa.pampanotes.core.files.AppFiles
import dev.pampa.pampanotes.core.importing.ImportCoordinator
import dev.pampa.pampanotes.core.importing.PampaBundleImporter
import dev.pampa.pampanotes.core.repo.FolderRepository
import dev.pampa.pampanotes.core.repo.NoteRepository
import dev.pampa.pampanotes.core.repo.StorageRepository
import dev.pampa.pampanotes.core.settings.PampaSettings
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import dev.pampa.pampanotes.core.settings.SyncErrorKind
import dev.pampa.pampanotes.core.sync.SyncApi
import dev.pampa.pampanotes.core.sync.SyncReport
import dev.pampa.pampanotes.core.sync.SyncRepository
import dev.pampa.pampanotes.core.transcription.ComputerAuth
import dev.pampa.pampanotes.diagnostics.PampaReportSection
import dev.pampa.pampanotes.search.PampaSearchEngine
import dev.pampa.pampanotes.ui.editor.EditorTitles
import dev.pampa.pampanotes.ui.folder.FolderMenuCallbacks
import dev.pampa.pampanotes.ui.folder.FolderMenuLabels
import dev.pampa.pampanotes.ui.folder.FolderMenuState
import dev.pampa.pampanotes.ui.folder.folderOverflowMenu
import dev.pampa.pampanotes.ui.home.SyncAttention
import dev.pampa.pampanotes.ui.home.SyncHealth
import dev.pampa.pampanotes.ui.home.SyncOfferState
import dev.pampa.pampanotes.ui.nav.Routes
import dev.pampa.pampanotes.ui.nav.SettingsSection
import dev.pampa.pampanotes.ui.session.SessionJumpTarget
import dev.pampa.pampanotes.ui.settings.GuestsUiState
import dev.pampa.pampanotes.ui.importing.ImportRequestHolder
import dev.pampa.pampanotes.ui.note.NoteMenuCallbacks
import dev.pampa.pampanotes.ui.note.NoteMenuLabels
import dev.pampa.pampanotes.ui.note.NoteMenuState
import dev.pampa.pampanotes.ui.note.noteOverflowMenu
import dev.pampa.pampanotes.ui.note.noteShareMenu
import dev.pampa.pampanotes.ui.settings.AccountSignIn
import dev.pampa.pampanotes.ui.settings.SyncUiState
import dev.pampa.pampanotes.ui.sharein.ShareInSaveResult
import dev.pampa.pampanotes.ui.sharein.ShareInSaver
import dev.pampa.pampanotes.ui.theme.subjectAccentApplies
import dev.pampa.pampanotes.work.CloudRelayScheduler
import dev.pampa.pampanotes.work.SyncWorker
import dev.pampa.pampanotes.work.WorkScheduler
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Wave A · i bug critici B1–B5 e la dieta del testo / menu 4.0.
 *
 * - B1: Share-In propone le cartelle prima delle note recenti e, per `.sdocx`/`.pn`/audio, la voce «Automatico»
 *   che consegna al wizard nota e cartella nulle; mai come scorciatoia; la privacy di Registrazioni resta.
 * - B2: l'uscita da remoto toglie il computer dell'account (token, archivio, mirror, biglietto) e lascia intatto
 *   quello collegato a mano.
 * - B4: rinnovo silenzioso solo per 401 di una sessione Account Pampa; la riga della home.
 * - B5: deep link `?at=`/`?q=`, link della ricerca col minuto, sezione diagnostica senza segreti, colore materia.
 * - Parte 2: «1 Materia», menu a strati di nota e cartella, titolo ricavato dalla prima riga.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveAFixesTest {

  private lateinit var context: Context
  private lateinit var db: PampaDatabase
  private lateinit var tempRoot: File
  private lateinit var scope: CoroutineScope

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    db = Room.inMemoryDatabaseBuilder(context, PampaDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    tempRoot = File(context.cacheDir, "wave-a-${UUID.randomUUID()}").apply { mkdirs() }
    scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  }

  @After
  fun tearDown() {
    scope.cancel()
    db.close()
    tempRoot.deleteRecursively()
  }

  // -----------------------------------------------------------------------------------------------
  // B1 · Share-In
  // -----------------------------------------------------------------------------------------------

  @Test
  fun shareIn_foldersComeBeforeRecentNotes_andAutoLeadsForWizardFiles(): Unit = runBlocking {
    seedSchoolAndPersonal()
    val holder = ImportRequestHolder()
    val saver = saver(holder)

    val plain = saver.loadDestinations(newNoteInFolderLabel = "Nuova nota", defaultFolderLabel = "Importati")
    val firstNote = plain.indexOfFirst { it.id.startsWith(ShareInSaver.PREFIX_NOTE) }
    val lastFolder = plain.indexOfLast { it.id.startsWith(ShareInSaver.PREFIX_FOLDER) }
    assertTrue("Ci sono cartelle e note", firstNote >= 0 && lastFolder >= 0)
    assertTrue("Le cartelle vengono prima delle note recenti", lastFolder < firstNote)
    assertFalse("Senza file del wizard niente «Automatico»", plain.any { it.id == ShareInSaver.DEST_AUTO })

    val wizard = saver.loadDestinations(
      newNoteInFolderLabel = "Nuova nota",
      defaultFolderLabel = "Importati",
      autoLabel = "Automatico",
      autoSubtitle = "Scegli nell'importazione",
    )
    assertEquals(ShareInSaver.DEST_AUTO, wizard.first().id)
    assertEquals("Automatico", wizard.first().title)

    // Privacy: con Registrazioni protetta niente note o cartelle personali, nemmeno con «Automatico».
    val locked = saver.loadDestinations(
      newNoteInFolderLabel = "Nuova nota",
      defaultFolderLabel = "Importati",
      excludePersonal = true,
      autoLabel = "Automatico",
    )
    assertEquals(ShareInSaver.DEST_AUTO, locked.first().id)
    assertFalse(locked.any { it.id == "note:n-personal" || it.id == "folder:f-personal" })
    assertFalse(saver.isPersonalDestination(ShareInSaver.DEST_AUTO))
  }

  @Test
  fun shareIn_autoIsPreselectedOnlyWithoutShortcut_andNeverPublished() {
    assertEquals(ShareInSaver.DEST_AUTO, ShareInSaver.initialDestinationFor(null, needsWizard = true))
    assertEquals("folder:f-school", ShareInSaver.initialDestinationFor("folder:f-school", needsWizard = true))
    assertNull(ShareInSaver.initialDestinationFor(null, needsWizard = false))
    assertFalse(ShareInSaver.isPublishableShortcut(ShareInSaver.DEST_AUTO))
    assertTrue(ShareInSaver.isPublishableShortcut("folder:f-school"))
  }

  @Test
  fun shareIn_autoHandsSdocxToWizardWithoutNoteOrFolder(): Unit = runBlocking {
    seedSchoolAndPersonal()
    for (name in listOf("Lezione.sdocx", "pacchetto.pn", "voce.m4a")) {
      // Un holder per file: la coda tiene in testa la prima richiesta.
      val holder = ImportRequestHolder()
      val saver = saver(holder)
      val incoming = File(tempRoot, name).apply { writeBytes(ByteArray(64) { it.toByte() }) }
      val content = FluidShareInContent(text = null, link = null, subject = null, files = listOf(incoming), selection = false)
      assertTrue(ShareInSaver.needsFullWizard(content))
      val result = saver.save(
        destination = FluidShareInDestination(id = ShareInSaver.DEST_AUTO, title = "Automatico"),
        content = content,
        sessionFolder = null,
        untitledNote = "Senza titolo",
        defaultFolderName = "Importati",
      )
      assertTrue("$name va al wizard", result is ShareInSaveResult.OpenWizard)
      val request = holder.pending.value
      assertNotNull(request)
      assertNull("Il wizard sceglie la nota ($name)", request!!.intoNoteId)
      assertNull("Il wizard sceglie la cartella ($name)", request.intoFolderId)
      request.cleanupDirPath?.let { File(it).deleteRecursively() }
    }
  }

  @Test
  fun shareIn_pinnedShortcutIsListedEvenBeyondTheTopRows_butNeverAHiddenPersonalOne(): Unit = runBlocking {
    seedSchoolAndPersonal()
    val now = System.currentTimeMillis()
    // Una nota vecchia (oltre le ultime cinque) e una cartella in fondo (oltre le prime otto).
    db.notes().upsert(NoteEntity(id = "n-old", folderId = "f-school", title = "Vecchia", body = "", createdAt = 1L, updatedAt = 1L))
    for (i in 0 until 7) db.notes().upsert(NoteEntity(id = "n$i", folderId = "f-school", title = "N$i", body = "", createdAt = now + i, updatedAt = now + i))
    for (i in 0 until 10) db.folders().upsert(FolderEntity(id = "f$i", name = "Materia $i", sortOrder = i + 1, createdAt = now, updatedAt = now))
    val saver = saver(ImportRequestHolder())

    val withNote = saver.loadDestinations("Nuova nota", "Importati", pinnedDestinationId = "note:n-old")
    assertEquals("note:n-old", withNote.first { it.id.startsWith(ShareInSaver.PREFIX_NOTE) }.id)
    assertEquals(1, withNote.count { it.id == "note:n-old" })

    val withFolder = saver.loadDestinations("Nuova nota", "Importati", pinnedDestinationId = "folder:f9")
    assertEquals("folder:f9", withFolder.first().id)

    val locked = saver.loadDestinations("Nuova nota", "Importati", excludePersonal = true, pinnedDestinationId = "note:n-personal")
    assertFalse(locked.any { it.id == "note:n-personal" })
    val missing = saver.loadDestinations("Nuova nota", "Importati", pinnedDestinationId = "note:sparita")
    assertFalse(missing.any { it.id == "note:sparita" })
  }

  @Test
  fun shareIn_defaultDestinationIsAlwaysASchoolFolder(): Unit = runBlocking {
    val now = System.currentTimeMillis()
    db.folders().upsert(FolderEntity(id = "f-personal", name = "Diario", kind = FolderEntity.KIND_PERSONAL, createdAt = now, updatedAt = now))
    val saver = saver(ImportRequestHolder())
    val content = FluidShareInContent(text = "Un appunto", link = null, subject = null, files = emptyList(), selection = false)

    for (id in listOf(ShareInSaver.DEST_DEFAULT, "note:sparita", "folder:sparita")) {
      val result = saver.save(
        destination = FluidShareInDestination(id = id, title = "Importati"),
        content = content,
        sessionFolder = null,
        untitledNote = "Senza titolo",
        defaultFolderName = "Importati",
      ) as ShareInSaveResult.Saved
      val folderId = db.notes().get(result.noteId)!!.folderId
      assertTrue("$id: mai in Registrazioni", folderId != "f-personal")
      assertEquals(FolderEntity.KIND_SCHOOL, db.folders().get(folderId)!!.kind)
    }
    assertEquals("Una materia sola, creata la prima volta", 1, db.folders().all().count { it.kind == FolderEntity.KIND_SCHOOL })
  }

  @Test
  fun shareIn_mixedBatchIsSplitIntoOneWizardRequestPerBundleOrSamsungNote(): Unit = runBlocking {
    seedSchoolAndPersonal()
    val holder = ImportRequestHolder()
    val saver = saver(holder)
    val files = listOf("voce.oga", "Kant.sdocx", "pacchetto.pn", "voce2.wma").map { name ->
      File(tempRoot, name).apply { writeBytes(ByteArray(32) { it.toByte() }) }
    }
    val content = FluidShareInContent(text = null, link = null, subject = null, files = files, selection = false)
    assertTrue("`.oga` e `.wma` vanno al wizard", ShareInSaver.needsFullWizard(content, listOf(files[0])) && ShareInSaver.needsFullWizard(content, listOf(files[3])))
    val result = saver.save(
      destination = FluidShareInDestination(id = "note:n-school", title = "Acidi"),
      content = content,
      sessionFolder = null,
      untitledNote = "Senza titolo",
      defaultFolderName = "Importati",
    )
    assertTrue(result is ShareInSaveResult.OpenWizard)
    val requests = generateSequence { holder.take() }.toList()
    assertEquals(3, requests.size)
    assertEquals(listOf(2, 1, 1), requests.map { it.uris.size })
    // Il pacchetto non ha una nota fissa: va nella cartella di quella nota.
    val bundle = requests[2]
    assertNull(bundle.intoNoteId)
    assertEquals("f-school", bundle.intoFolderId)
    assertEquals("n-school", requests[1].intoNoteId)
    assertEquals("Ogni passaggio ha la sua cartella", 3, requests.mapNotNull { it.cleanupDirPath }.toSet().size)
    requests.forEach { request -> request.cleanupDirPath?.let { File(it).deleteRecursively() } }
  }

  // -----------------------------------------------------------------------------------------------
  // B2 · uscita da remoto
  // -----------------------------------------------------------------------------------------------

  @Test
  fun wipeRemoteSession_revokesAccountComputer_andInvalidatesTicket(): Unit = runBlocking {
    val store = settingsStore("wipe-account")
    assertTrue(store.setSyncPampaSession("sess", "pampa:acc_1", "acc_1", "Alessio", "https://sync.example", enable = true))
    assertTrue(store.applyRemoteEndpoint("http://192.168.1.2:8765", "http://100.64.0.2:8765", "PC", "", "pc-token", updatedAt = 10L))
    store.setArchiveEnabled(true)
    store.setMirrorEnabled(true)
    assertTrue(store.current().endpointFromAccount)

    val scheduler = mockk<WorkScheduler>(relaxed = true)
    val computerAuth = mockk<ComputerAuth>(relaxed = true)
    val api = mockk<SyncApi>(relaxed = true)
    val signIn = accountSignIn(store, api, scheduler, computerAuth)

    signIn.wipeRemoteSession()

    val after = store.current()
    assertFalse(after.syncViaPampa)
    assertFalse(after.syncEnabled)
    assertFalse("Il token del computer dell'account se ne va", after.endpointHasToken)
    assertFalse(after.endpointFromAccount)
    assertFalse(after.archiveEnabled)
    assertFalse(after.mirrorEnabled)
    assertEquals("Gli indirizzi restano: senza token non aprono niente", "http://192.168.1.2:8765", after.endpointUrl)
    verify { computerAuth.invalidateAll() }
    verify { scheduler.setPeriodicSync(false) }
    // B2 · Archivio e mirror verso quel computer: periodici, in coda e al lavoro.
    verify { scheduler.cancelArchiveAndMirror() }
    coVerify { api.logout("https://sync.example", "sess") }
  }

  @Test
  fun wipeRemoteSession_leavesManualComputerUntouched(): Unit = runBlocking {
    val store = settingsStore("wipe-manual")
    assertTrue(store.setSyncPampaSession("sess", "pampa:acc_1", "acc_1", "Alessio", "https://sync.example", enable = true))
    store.setEndpoint("http://192.168.1.3:8765", "PC di casa", "")
    store.setEndpointToken("codice-a-mano")
    store.setArchiveEnabled(true)
    assertFalse(store.current().endpointFromAccount)

    val scheduler = mockk<WorkScheduler>(relaxed = true)
    val signIn = accountSignIn(store, mockk<SyncApi>(relaxed = true), scheduler, mockk<ComputerAuth>(relaxed = true))
    signIn.wipeRemoteSession()

    val after = store.current()
    assertFalse(after.syncViaPampa)
    assertTrue("Il codice scritto a mano resta", after.endpointHasToken)
    assertTrue("L'archivio del computer a mano resta acceso", after.archiveEnabled)
    assertEquals("codice-a-mano", store.endpointToken())
    verify(exactly = 0) { scheduler.cancelArchiveAndMirror() }
  }

  @Test
  fun wipeAccountSession_isNoOpForManualComputer(): Unit = runBlocking {
    val store = settingsStore("clear-manual")
    store.setEndpoint("http://192.168.1.3:8765", "PC", "")
    store.setEndpointToken("manuale")
    val wipe = store.wipeAccountSession()
    assertFalse(wipe.revokedComputerSecret)
    assertFalse(wipe.revokedAccountEndpoint)
    assertTrue(store.current().endpointHasToken)
  }

  @Test
  fun wipeRemoteSession_withoutPampaSession_cleansResidues_andIsIdempotent(): Unit = runBlocking {
    val store = settingsStore("wipe-residue")
    // Un'uscita interrotta a meta': la sessione del sync non c'e' piu', il token del PC dell'account si'.
    assertTrue(store.applyRemoteEndpoint("http://192.168.1.2:8765", "", "PC", "", "pc-token", updatedAt = 10L))
    store.setArchiveEnabled(true)
    assertFalse(store.current().syncViaPampa)

    val scheduler = mockk<WorkScheduler>(relaxed = true)
    val computerAuth = mockk<ComputerAuth>(relaxed = true)
    val api = mockk<SyncApi>(relaxed = true)
    val signIn = accountSignIn(store, api, scheduler, computerAuth)

    val first = signIn.wipeRemoteSession()
    assertTrue(first.revokedComputerSecret)
    assertFalse(first.clearedSyncSession)
    assertFalse(store.current().endpointHasToken)
    assertFalse(store.current().archiveEnabled)

    val second = signIn.wipeRemoteSession()
    assertFalse(second.revokedComputerSecret)
    // Il biglietto si butta tutte e due le volte; archivio e mirror si fermano quando c'era qualcosa da togliere.
    verify(exactly = 2) { computerAuth.invalidateAll() }
    verify(exactly = 1) { scheduler.cancelArchiveAndMirror() }
    verify(exactly = 0) { scheduler.setPeriodicSync(any()) }
    coVerify(exactly = 0) { api.logout(any(), any()) }
  }

  @Test
  fun reconcileStoreState_signedOut_cleansAnOrphanAccountComputer(): Unit = runBlocking {
    val store = settingsStore("reconcile-orphan")
    assertTrue(store.applyRemoteEndpoint("http://192.168.1.2:8765", "", "PC", "", "pc-token", updatedAt = 10L))
    val computerAuth = mockk<ComputerAuth>(relaxed = true)
    val signIn = accountSignIn(store, mockk(relaxed = true), mockk(relaxed = true), computerAuth)
    signIn.reconcileStoreState(AccountState.SignedOut)
    assertFalse(store.current().endpointHasToken)
    verify { computerAuth.invalidateAll() }
  }

  // -----------------------------------------------------------------------------------------------
  // B4 · sync
  // -----------------------------------------------------------------------------------------------

  @Test
  fun syncWorker_refreshesOnlyPampaSessionsRejectedWith401() {
    val unauthorized = SyncReport(error = "token non riconosciuto", unauthorized = true)
    assertTrue(SyncWorker.shouldRefreshSession(unauthorized, syncViaPampa = true))
    assertFalse("Un codice scritto a mano non si rinnova", SyncWorker.shouldRefreshSession(unauthorized, syncViaPampa = false))
    assertFalse(
      "Un altro account aspetta una scelta",
      SyncWorker.shouldRefreshSession(SyncReport(error = "altro account", foreignAccount = true, unauthorized = true), syncViaPampa = true),
    )
    assertFalse(SyncWorker.shouldRefreshSession(SyncReport(error = "risposta 503"), syncViaPampa = true))
    assertTrue("Server di prima: il 401 sta nel testo", SyncWorker.shouldRefreshSession(SyncReport(error = "risposta 401"), syncViaPampa = true))
    assertFalse(SyncWorker.shouldRefreshSession(SyncReport(), syncViaPampa = true))
  }

  @Test
  fun refreshPampaSession_replacesTokenWithoutChangingDevice(): Unit = runBlocking {
    val store = settingsStore("refresh")
    assertTrue(store.setSyncPampaSession("vecchio", "pampa:acc_1", "acc_1", "Alessio", "https://sync.example", enable = true))
    val deviceId = store.syncDeviceId()
    val api = mockk<SyncApi>(relaxed = true)
    coEvery { api.loginWithPampa("https://sync.example", "jwt", deviceId, any(), any()) } returns
      dev.pampa.pampanotes.core.sync.LoginResponse(token = "nuovo", ownerId = "pampa:acc_1")
    val computerAuth = mockk<ComputerAuth>(relaxed = true)
    val signIn = AccountSignIn(
      settingsStore = store,
      api = api,
      repository = mockk<SyncRepository>(relaxed = true),
      scheduler = mockk<WorkScheduler>(relaxed = true),
      notes = db.notes(),
      relayScheduler = mockk<CloudRelayScheduler>(relaxed = true),
      requestToken = { _, _, _ -> TokenResult.Ok("jwt", expiresAtElapsed = Long.MAX_VALUE) },
      readAccountState = { AccountState.SignedOut },
      defaultSyncUrl = "https://sync.example",
      computerAuth = computerAuth,
    )
    assertTrue(signIn.refreshPampaSessionIfNeeded(context))
    assertEquals("nuovo", store.syncToken())
    assertEquals(deviceId, store.syncDeviceId())
    assertTrue(store.current().syncViaPampa)
    verify { computerAuth.invalidateAll() }

    // B4 · La sessione cambia mentre il login e' in volo (cambio di server): non si scrive niente, e la sessione
    // appena aperta si chiude subito sul server.
    coEvery { api.loginWithPampa("https://sync.example", "jwt", any(), any(), any()) } coAnswers {
      store.saveSyncConfig(url = "https://altro.example")
      dev.pampa.pampanotes.core.sync.LoginResponse(token = "orfano", ownerId = "pampa:acc_1")
    }
    assertFalse(signIn.refreshPampaSessionIfNeeded(context))
    assertNull(store.syncToken())
    assertEquals("https://altro.example", store.current().syncServerUrl)
    coVerify { api.logout("https://sync.example", "orfano") }

    // Con lo Store uscito non si rinnova niente.
    val signedOut = AccountSignIn(
      settingsStore = store,
      api = api,
      repository = mockk<SyncRepository>(relaxed = true),
      scheduler = mockk<WorkScheduler>(relaxed = true),
      notes = db.notes(),
      relayScheduler = mockk<CloudRelayScheduler>(relaxed = true),
      requestToken = { _, _, _ -> TokenResult.SignedOut },
      readAccountState = { AccountState.SignedOut },
      defaultSyncUrl = "https://sync.example",
    )
    assertFalse(signedOut.refreshPampaSessionIfNeeded(context))
  }

  @Test
  fun refreshPampaSession_skipsLoginWhenTheRejectedSessionWasAlreadyReplaced(): Unit = runBlocking {
    val store = settingsStore("refresh-replaced")
    assertTrue(store.setSyncPampaSession("vecchio", "pampa:acc_1", "acc_1", "Alessio", "https://sync.example", enable = true))
    val rejected = store.syncSessionSnapshot().generation
    // Un altro giro l'ha gia' rinnovata.
    assertTrue(store.commitRefreshedSyncSession(store.syncSessionSnapshot(), "rinnovato", "pampa:acc_1", "acc_1", "Alessio"))
    val api = mockk<SyncApi>(relaxed = true)
    val signIn = AccountSignIn(
      settingsStore = store,
      api = api,
      repository = mockk<SyncRepository>(relaxed = true),
      scheduler = mockk<WorkScheduler>(relaxed = true),
      notes = db.notes(),
      relayScheduler = mockk<CloudRelayScheduler>(relaxed = true),
      requestToken = { _, _, _ -> TokenResult.Ok("jwt", expiresAtElapsed = Long.MAX_VALUE) },
      readAccountState = { AccountState.SignedOut },
      defaultSyncUrl = "https://sync.example",
    )
    assertTrue("Vale la pena riprovare con quella di adesso", signIn.refreshPampaSessionIfNeeded(context, rejectedGeneration = rejected))
    coVerify(exactly = 0) { api.loginWithPampa(any(), any(), any(), any(), any()) }
    assertEquals("rinnovato", store.syncToken())
  }

  @Test
  fun applySyncServerConfig_logsOutTheOldServerBeforeCommitting(): Unit = runBlocking {
    val store = settingsStore("server-change")
    assertTrue(store.setSyncPampaSession("vecchia", "pampa:acc_1", "acc_1", "Alessio", "https://sync.example", enable = true))
    val api = mockk<SyncApi>(relaxed = true)
    var urlAtLogout: String? = null
    coEvery { api.logout("https://sync.example", "vecchia") } coAnswers { urlAtLogout = store.current().syncServerUrl }
    val scheduler = mockk<WorkScheduler>(relaxed = true)
    val signIn = accountSignIn(store, api, scheduler, mockk(relaxed = true))

    val change = signIn.applySyncServerConfig(url = "https://mio.server", token = null, deviceName = "Telefono")
    assertTrue(change.serverChanged)
    assertEquals("Il logout parte quando il server di prima e' ancora quello salvato", "https://sync.example", urlAtLogout)
    assertEquals("https://mio.server", store.current().syncServerUrl)
    assertNull(store.syncToken())
    // Senza un accesso sul server nuovo il giro periodico si spegne.
    verify { scheduler.setPeriodicSync(false) }

    // Con un codice e la sincronizzazione accesa (il link confermato) parte subito.
    signIn.applySyncServerConfig(url = "https://mio.server", token = "codice", deviceName = null, enable = true)
    verify { scheduler.setPeriodicSync(true) }
    verify { scheduler.syncNow(force = true) }
    coVerify(exactly = 1) { api.logout(any(), any()) }
  }

  @Test
  fun keystoreFailure_keepsOldServerSessionAliveOnServerChange_andRevokesFresh401Token(): Unit = runBlocking {
    val failingCipher = object : SecretCipher {
      var failEncrypt = false
      override fun encrypt(plain: String): String {
        if (failEncrypt) throw dev.antigravity.fluidengine.vault.VaultException.Corrupt("keystore locked")
        return plain
      }
      override fun decrypt(blob: String): String? = blob
    }
    val ds = PreferenceDataStoreFactory.create(
      scope = scope,
      produceFile = { File(tempRoot, "vault-fail-${UUID.randomUUID()}.preferences_pb") },
    )
    val store = PampaSettingsStore(store = ds, cipher = failingCipher, syncCipher = failingCipher)
    assertTrue(store.setSyncPampaSession("vecchia", "pampa:acc_1", "acc_1", "Alessio", "https://sync.example", enable = true))
    val api = mockk<SyncApi>(relaxed = true)
    coEvery { api.loginWithPampa("https://sync.example", "jwt", any(), any(), any()) } returns
      dev.pampa.pampanotes.core.sync.LoginResponse(token = "nuova-401", ownerId = "pampa:acc_1")
    val signIn = AccountSignIn(
      settingsStore = store,
      api = api,
      repository = mockk<SyncRepository>(relaxed = true),
      scheduler = mockk<WorkScheduler>(relaxed = true),
      notes = db.notes(),
      relayScheduler = mockk<CloudRelayScheduler>(relaxed = true),
      requestToken = { _, _, _ -> TokenResult.Ok("jwt", expiresAtElapsed = Long.MAX_VALUE) },
      readAccountState = { AccountState.SignedOut },
      defaultSyncUrl = "https://sync.example",
    )

    // #8 · Se il Keystore fallisce cifrando il token del nuovo server, il vecchio server NON viene sloggato.
    failingCipher.failEncrypt = true
    var threw = false
    try {
      signIn.applySyncServerConfig(url = "https://altro.server", token = "nuovo-codice", deviceName = null, enable = true)
    } catch (_: dev.antigravity.fluidengine.vault.VaultException) {
      threw = true
    }
    assertTrue(threw)
    assertEquals("https://sync.example", store.current().syncServerUrl)
    assertEquals("vecchia", store.syncToken())
    coVerify(exactly = 0) { api.logout("https://sync.example", "vecchia") }

    // #3 · Se il Keystore fallisce durante il rinnovo 401, la sessione appena emessa viene revocata e torna false.
    assertFalse(signIn.refreshPampaSessionIfNeeded(context))
    coVerify(exactly = 1) { api.logout("https://sync.example", "nuova-401") }
    assertEquals("vecchia", store.syncToken())
  }

  @Test
  fun splitInFlight_isAtomicAndRejectsStaleOwner_andStageSplitKeepsOriginalsUntilPrune() {
    val holder = ImportRequestHolder()
    val orig = dev.pampa.pampanotes.ui.importing.ImportRequest(
      uris = listOf(Uri.parse("file:///a.sdocx"), Uri.parse("file:///b.pn")),
      intoNoteId = null,
      intoFolderId = "f1",
    )
    holder.offer(orig)
    val owned = holder.takeOwned()!!
    val extra = dev.pampa.pampanotes.ui.importing.ImportRequest(
      uris = listOf(Uri.parse("file:///b.pn")),
      intoNoteId = null,
      intoFolderId = "f1",
    )
    val narrowed = holder.splitInFlight(owned, listOf(Uri.parse("file:///a.sdocx")), null, "f1", listOf(extra))
    assertNotNull(narrowed)
    assertEquals(listOf(Uri.parse("file:///a.sdocx")), narrowed!!.request.uris)
    assertTrue(holder.hasPending())

    // Dopo un cambio pannello il vecchio proprietario non puo' piu' dividere o duplicare in coda.
    holder.transferInFlightForPaneMove()
    assertNull(holder.splitInFlight(owned, listOf(Uri.parse("file:///a.sdocx")), null, "f1", listOf(extra)))

    // Copia sicura su disco: `stageSplitHandoff` non cancella l'originale prima di `rewritePendingManifestAndPrune`,
    // e in caso di crash prima della riscrittura del padre `loadPersistedPendingImports` deduplica tramite `splitFromDir`.
    val pendingRoot = ShareInSaver.pendingImportsDir(context).apply { deleteRecursively(); mkdirs() }
    val parent = File(pendingRoot, "sharein-parent").apply { mkdirs() }
    val payload = File(parent, "files").apply { mkdirs() }
    val fileA = File(payload, "a.sdocx").apply { writeText("AAA") }
    val fileB = File(payload, "b.pn").apply { writeText("BBB") }
    File(parent, "manifest.json").writeText("""{"fileNames":["a.sdocx","b.pn"],"intoFolderId":"f1","createdAt":1}""")
    val splitReq = ShareInSaver.stageSplitHandoff(context, listOf(fileB), null, "f1", splitFromDir = parent.name)
    assertTrue("L'originale resta intatto finche' il vecchio manifesto non e' riscritto", fileB.exists())
    assertTrue(File(splitReq.cleanupDirPath!!, "manifest.json").exists())
    // Simula un crash PRIMA di `rewritePendingManifestAndPrune`: recupero senza duplicati ne' perdite,
    // e deduplica persistita subito su disco cosi' un riavvio successivo (dopo che il figlio e' sparito) non duplica.
    val recovered = ShareInSaver.loadPersistedPendingImports(context)
    val recoveredNames = recovered.flatMap { req -> req.uris.map { uri -> File(uri.path!!).name } }.sorted()
    assertEquals(listOf("a.sdocx", "b.pn"), recoveredNames)
    assertTrue(fileA.exists())
    assertFalse("Il duplicato e' stato potato anche dal padre su disco", fileB.exists())
    assertTrue(File(parent, "manifest.json").readText().contains("a.sdocx"))
    assertFalse(File(parent, "manifest.json").readText().contains("b.pn"))
    // Anche dopo che il figlio viene importato e rimosso, il padre recupera solo `a.sdocx`.
    File(splitReq.cleanupDirPath!!).deleteRecursively()
    val afterChildConsumed = ShareInSaver.loadPersistedPendingImports(context)
    assertEquals(listOf("a.sdocx"), afterChildConsumed.flatMap { req -> req.uris.map { File(it.path!!).name } })
    pendingRoot.deleteRecursively()
  }

  @Test
  fun homeSyncAttention_followsTheStructuredErrorKind() {
    val official: (String) -> Boolean = { it.isBlank() || it == "https://sync.example" }
    assertEquals(
      "Un 401 dice AUTH anche con parole che non lo nominano",
      SyncAttention.AUTH_FAILED,
      SyncHealth(enabled = true, hasToken = true, lastError = "Unauthorized", lastErrorKind = SyncErrorKind.AUTH).attention(false, official),
    )
    assertNull(
      "Un errore di rete che nomina un token non e' un problema d'accesso",
      SyncHealth(enabled = true, hasToken = true, lastError = "timeout leggendo il token", lastErrorKind = SyncErrorKind.OTHER).attention(false, official),
    )
    assertTrue(SyncOfferState(failure = dev.pampa.pampanotes.ui.settings.PampaSignInFailure.OFFLINE).failed)
    assertFalse(SyncOfferState(working = true).failed)
  }

  @Test
  fun homeSyncAttention_isOneLineOnlyWhenItMatters() {
    val official: (String) -> Boolean = { it.isBlank() || it == "https://sync.example" }
    assertEquals(SyncAttention.FOREIGN_ACCOUNT, SyncHealth(enabled = true, foreignAccount = true).attention(true, official))
    assertEquals(SyncAttention.AUTH_FAILED, SyncHealth(enabled = true, hasToken = true, lastError = "risposta 401").attention(false, official))
    assertEquals(SyncAttention.OFFER_ENABLE, SyncHealth().attention(storeSignedIn = true, isOfficialUrl = official))
    assertNull("Senza Store niente offerta", SyncHealth().attention(storeSignedIn = false, isOfficialUrl = official))
    assertNull("Nascosta resta nascosta", SyncHealth(offerDismissed = true).attention(true, official))
    assertNull("Un server personalizzato non riceve l'offerta", SyncHealth(serverUrl = "https://mio.server").attention(true, official))
    assertNull("Tutto bene, niente riga", SyncHealth(enabled = true, hasToken = true).attention(true, official))
  }

  @Test
  fun syncScreen_detectsRealServerChanges() {
    assertTrue(SyncUiState.changesServer("https://a.example", "https://b.example"))
    assertFalse(SyncUiState.changesServer("https://a.example/", " https://a.example "))
    assertFalse("Il primo indirizzo non e' un cambio", SyncUiState.changesServer("", "https://a.example"))
  }

  // -----------------------------------------------------------------------------------------------
  // B5 · deep link, ricerca, diagnostica, colore materia
  // -----------------------------------------------------------------------------------------------

  @Test
  fun sessionDeepLink_carriesMomentAndQuery() {
    assertEquals(
      IntentOutcome.OpenSession(sessionId = "s1", atMs = 12_345L, query = "storia"),
      entityDeepLinkOutcome(Uri.parse("pampanotes://session/s1?at=12345&q=storia")),
    )
    assertEquals(IntentOutcome.OpenSession("s1", atMs = 500L), entityDeepLinkOutcome(Uri.parse("pampanotes://session/s1?at=500")))
    assertEquals(IntentOutcome.OpenSession("s1"), entityDeepLinkOutcome(Uri.parse("pampanotes://session/s1?at=-3&q=%20")))
    assertEquals(IntentOutcome.OpenSession("s1"), entityDeepLinkOutcome(Uri.parse("pampanotes://session/s1?at=abc")))
    assertEquals(IntentOutcome.OpenNote("n1", "fonti"), entityDeepLinkOutcome(Uri.parse("pampanotes://note/n1?tab=fonti")))
    assertNull(entityDeepLinkOutcome(Uri.parse("https://example.com/session/s1")))
    assertNull(entityDeepLinkOutcome(Uri.parse("pampanotes://sync?url=x")))
  }

  @Test
  fun sessionDeepLink_isExplicit_andWinsWhenTheQueryIsNotFound() {
    assertEquals("session/s1?at=500&q=kant&exact=1", Routes.session("s1", atMs = 500L, query = "kant", exactAt = true))
    assertEquals("session/s1?at=500", Routes.session("s1", atMs = 500L))
    // A2 · L'editor di una bozza porta la cartella; quello di una nota che c'e' no.
    assertEquals("editor/n1?draftFolder=f1", Routes.editor("n1", draftFolderId = "f1"))
    assertEquals("editor/n1", Routes.editor("n1"))
    assertEquals("Senza momento niente exact", "session/s1?q=kant", Routes.session("s1", query = "kant", exactAt = true))
    // Trascrizione del cloud, parola trovata: vince il suo momento, piu' preciso.
    assertEquals(9_000L, SessionJumpTarget.resolve(atMs = 500L, explicitAt = true, verifyWithQuery = true, queryMomentMs = 9_000L))
    // Parola non trovata: il momento del link vale lo stesso...
    assertEquals(500L, SessionJumpTarget.resolve(atMs = 500L, explicitAt = true, verifyWithQuery = true, queryMomentMs = null))
    // ...quello stimato dalla ricerca dell'app no.
    assertNull(SessionJumpTarget.resolve(atMs = 500L, explicitAt = false, verifyWithQuery = true, queryMomentMs = null))
    assertEquals(500L, SessionJumpTarget.resolve(atMs = 500L, explicitAt = false, verifyWithQuery = false, queryMomentMs = null))
  }

  @Test
  fun transcriptStamps_areVersioned_soOldDocumentsAreReindexed() {
    val stamp = PampaSearchEngine.transcriptStampOf("t1", 10L, "Lezione", "2026-09-28", 100, 600, "Kant", "Filosofia", false)
    assertTrue(stamp.startsWith("t${PampaSearchEngine.TRANSCRIPT_STAMP_VERSION}:"))
    assertTrue(PampaSearchEngine.TRANSCRIPT_STAMP_VERSION >= 2)
    // Lo stamp di prima (`t:<id>:…`) non e' mai uguale: il primo giro incrementale riscrive il documento.
    assertFalse(stamp.startsWith("t:"))
  }

  @Test
  fun settingsIndex_hidesRefinementWhenTheFlagIsOff() {
    assertTrue(SettingsSection.REFINEMENT in dev.pampa.pampanotes.ui.settings.visibleSettingsSections(refinementAvailable = true))
    assertFalse(SettingsSection.REFINEMENT in dev.pampa.pampanotes.ui.settings.visibleSettingsSections(refinementAvailable = false))
  }

  @Test
  fun guestsConfig_isDrivenByTheCompanionCapability() {
    assertFalse("Il computer accetta gia' ospiti", GuestsUiState.showsCompanionConfig(true, companionGuests = true, endpointFromAccount = false))
    assertTrue("Dall'account ma senza owner nel config.json", GuestsUiState.showsCompanionConfig(true, companionGuests = false, endpointFromAccount = true))
    assertTrue("Non risponde, collegato a mano", GuestsUiState.showsCompanionConfig(true, companionGuests = null, endpointFromAccount = false))
    assertFalse("Non risponde, dall'account", GuestsUiState.showsCompanionConfig(true, companionGuests = null, endpointFromAccount = true))
    assertFalse(GuestsUiState.showsCompanionConfig(false, companionGuests = false, endpointFromAccount = false))
  }

  @Test
  fun searchLinks_jumpToTheMinuteOfLongTranscriptChunks() {
    assertEquals("pampanotes://session/s1", PampaSearchEngine.sessionLink("s1", null))
    assertEquals("pampanotes://session/s1", PampaSearchEngine.sessionLink("s1", 0L))
    assertEquals("pampanotes://session/s1?at=61000", PampaSearchEngine.sessionLink("s1", 61_000L))

    val first = "Prima parte della lezione sulla rivoluzione francese."
    val second = "Seconda parte: il Terrore e Robespierre."
    val text = "$first\n\n$second"
    val segments = listOf(
      segment(0, first, 0L),
      segment(1, second, 61_000L),
    )
    val starts = PampaSearchEngine.chunkStartTimes(text, listOf(first, second), segments)
    assertEquals(listOf<Long?>(null, 61_000L), starts)
    assertEquals(listOf<Long?>(null), PampaSearchEngine.chunkStartTimes(text, listOf(text), segments))

    assertEquals("Transcripts", PampaSearchEngine.kindLabels(english = true)[PampaSearchEngine.KIND_TRANSCRIPT])
    assertEquals("Trascrizioni", PampaSearchEngine.kindLabels(english = false)[PampaSearchEngine.KIND_TRANSCRIPT])
  }

  @Test
  fun reportSection_carriesShapesNotSecrets() {
    val settings = PampaSettings(
      syncEnabled = true,
      syncServerUrl = "https://mio-server-personale.example",
      syncHasToken = true,
      syncAccount = "Alessio Rossi",
      syncDeviceName = "Telefono di Alessio",
      lastSyncError = "token non riconosciuto su https://mio-server-personale.example",
      endpointUrl = "http://192.168.1.2:8765",
      endpointHasToken = true,
    )
    val jobs = listOf(
      JobEntity(id = "j1", sessionId = "s-segreta", type = JobType.TRANSCRIBE, provider = "custom", state = JobState.QUEUED,
        phase = "elsewhere:Tablet di Alessio", createdAt = 1L, updatedAt = 1L),
      JobEntity(id = "j2", sessionId = "s2", type = JobType.TRANSCRIBE, provider = "groq", state = JobState.FAILED,
        errorCode = "no_speech", errorMessage = "Lezione di Storia: niente audio", createdAt = 1L, updatedAt = 1L),
    )
    val text = PampaReportSection.render(settings, jobs, foreignAccount = false, now = 10L)
    assertTrue(text.contains("server: custom"))
    assertTrue(text.contains("last_error: auth"))
    assertTrue(text.contains("no_speech: 1"))
    for (secret in listOf("mio-server-personale", "192.168", "Alessio", "Tablet", "s-segreta", "Lezione di Storia")) {
      assertFalse("Nel rapporto non deve esserci «$secret»", text.contains(secret))
    }
  }

  @Test
  fun subjectAccent_winsWithBrandOrSharedThemeOnly() {
    assertTrue(subjectAccentApplies(AccentMode.BRAND, subjectOverShared = false))
    assertTrue("Tema condiviso dallo Store + preferenza accesa", subjectAccentApplies(AccentMode.CUSTOM_PRESET, subjectOverShared = true))
    assertFalse("Tinta scelta qui: resta", subjectAccentApplies(AccentMode.CUSTOM_PRESET, subjectOverShared = false))
    assertFalse(subjectAccentApplies(AccentMode.DYNAMIC, subjectOverShared = false))
    assertTrue("Di serie acceso", PampaSettings().subjectAccentOverride)
  }

  // -----------------------------------------------------------------------------------------------
  // Parte 2 · testi, menu, titolo
  // -----------------------------------------------------------------------------------------------

  @Test
  @Config(qualifiers = "it")
  fun homeMetricFolders_isPluralInItalian() {
    assertEquals("Materia", context.resources.getQuantityString(R.plurals.home_metric_folders, 1))
    assertEquals("Materie", context.resources.getQuantityString(R.plurals.home_metric_folders, 3))
  }

  @Test
  @Config(qualifiers = "en")
  fun homeMetricFolders_isPluralInEnglish() {
    assertEquals("Subject", context.resources.getQuantityString(R.plurals.home_metric_folders, 1))
    assertEquals("Subjects", context.resources.getQuantityString(R.plurals.home_metric_folders, 3))
  }

  @Test
  fun noteMenu_isLayeredWithoutDuplicates() {
    val menu = noteOverflowMenu(
      labels = noteLabels(),
      state = NoteMenuState(
        pinned = false,
        computerOnly = FluidContextAction(label = "Solo sul computer") {},
        canRepair = true,
        canRederive = true,
        canRetranscribeAll = false,
        canChooseSessions = false,
      ),
      callbacks = noteCallbacks(),
    )
    assertEquals(listOf("Aggiungi", "Fissa", "Statistiche", "Solo sul computer", "Strumenti", "Elimina"), menu.map { it.label })
    assertEquals(listOf("Registra", "Nuovo schizzo", "Scansiona", "Importa"), menu.first().children.map { it.label })
    assertEquals(listOf("Ripara", "Ricava pagine"), menu.first { it.label == "Strumenti" }.children.map { it.label })
    assertTrue(menu.first { it.label == "Fissa" }.startsSection)
    val delete = menu.last()
    assertTrue(delete.destructive && delete.startsSection)
    val all = menu.flatMap { listOf(it) + it.children }.map { it.label }
    assertEquals("Nessuna voce ripetuta", all.size, all.toSet().size)
    assertFalse("Condividere sta nel tasto della barra", all.any { it == "Condividi con un link" || it == "Invia ai dispositivi" })

    val noTools = noteOverflowMenu(
      labels = noteLabels(),
      state = NoteMenuState(pinned = true, computerOnly = null, canRepair = false, canRederive = false, canRetranscribeAll = false, canChooseSessions = false),
      callbacks = noteCallbacks(),
    )
    assertEquals(listOf("Aggiungi", "Togli", "Statistiche", "Elimina"), noTools.map { it.label })
    assertEquals(listOf("Condividi con un link", "Invia ai dispositivi"), noteShareMenu(noteLabels(), {}, {}).map { it.label })
  }

  @Test
  fun folderMenu_hasFewTopLevelItems() {
    var moved = false
    val menu = folderOverflowMenu(
      labels = FolderMenuLabels(
        add = "Aggiungi", record = "Registra", importFile = "Importa", newSubfolder = "Nuova sottocartella",
        select = "Seleziona", folder = "Cartella", edit = "Modifica", cloud = "Cloud", toRecordings = "In Registrazioni",
        toSchool = "Fra le materie", delete = "Elimina cartella",
      ),
      state = FolderMenuState(hasFolder = true, hasNotes = true, personal = false, canChangeSection = true, computerOnly = null),
      callbacks = FolderMenuCallbacks({}, {}, {}, {}, {}, {}, { moved = true }, {}),
    )
    assertEquals(listOf("Aggiungi", "Seleziona", "Cartella", "Elimina cartella"), menu.map { it.label })
    assertTrue(menu.size <= 5)
    val folderGroup = menu.first { it.label == "Cartella" }
    assertEquals(listOf("Modifica", "Cloud", "In Registrazioni"), folderGroup.children.map { it.label })
    folderGroup.children.last().onClick()
    assertTrue(moved)
    assertTrue(menu.last().destructive)
  }

  @Test
  fun editorTitles_deriveFromFirstLineOnlyForPlaceholders() {
    assertTrue(EditorTitles.isPlaceholder("Senza titolo"))
    assertTrue(EditorTitles.isPlaceholder("  "))
    assertTrue(EditorTitles.isPlaceholder("Untitled"))
    assertFalse(EditorTitles.isPlaceholder("Kant"))
    assertEquals("La critica della ragion pura", EditorTitles.fromBody("\n\n# La critica della ragion pura\nTesto"))
    assertEquals("Comprare il pane", EditorTitles.fromBody("- [ ] Comprare il pane"))
    assertNull(EditorTitles.fromBody("   \n  "))
    val long = EditorTitles.fromBody("parola ".repeat(30))!!
    assertTrue(long.length <= EditorTitles.MAX_CHARS + 1 && long.endsWith("…"))
  }

  // -----------------------------------------------------------------------------------------------

  private suspend fun seedSchoolAndPersonal() {
    val now = System.currentTimeMillis()
    db.folders().upsert(FolderEntity(id = "f-school", name = "Chimica", kind = FolderEntity.KIND_SCHOOL, createdAt = now, updatedAt = now))
    db.folders().upsert(FolderEntity(id = "f-personal", name = "Diario", kind = FolderEntity.KIND_PERSONAL, createdAt = now, updatedAt = now))
    db.notes().upsert(NoteEntity(id = "n-school", folderId = "f-school", title = "Acidi", body = "", createdAt = now, updatedAt = now))
    db.notes().upsert(NoteEntity(id = "n-personal", folderId = "f-personal", title = "Memo", body = "", createdAt = now, updatedAt = now))
  }

  private fun saver(holder: ImportRequestHolder): ShareInSaver {
    val storage = mockk<StorageRepository>(relaxed = true)
    return ShareInSaver(
      context = context,
      folders = FolderRepository(db.folders(), storage),
      notes = NoteRepository(db.notes(), db.tags(), storage),
      sources = db.sources(),
      files = AppFiles(context),
      coordinator = mockk<ImportCoordinator>(relaxed = true),
      bundleImporter = mockk<PampaBundleImporter>(relaxed = true),
      importRequests = holder,
      settingsStore = settingsStore("sharein"),
      scheduler = mockk<WorkScheduler>(relaxed = true),
    )
  }

  private fun accountSignIn(
    store: PampaSettingsStore,
    api: SyncApi,
    scheduler: WorkScheduler,
    computerAuth: ComputerAuth,
  ): AccountSignIn = AccountSignIn(
    settingsStore = store,
    api = api,
    repository = mockk<SyncRepository>(relaxed = true),
    scheduler = scheduler,
    notes = db.notes(),
    relayScheduler = mockk<CloudRelayScheduler>(relaxed = true),
    requestToken = { _, _, _ -> TokenResult.SignedOut },
    readAccountState = { AccountState.SignedOut },
    defaultSyncUrl = "https://sync.example",
    computerAuth = computerAuth,
  )

  private fun settingsStore(name: String): PampaSettingsStore {
    val ds = PreferenceDataStoreFactory.create(
      scope = scope,
      produceFile = { File(tempRoot, "$name-${UUID.randomUUID()}.preferences_pb") },
    )
    val plainCipher = object : SecretCipher {
      override fun encrypt(plain: String): String = plain
      override fun decrypt(blob: String): String? = blob
    }
    return PampaSettingsStore(store = ds, cipher = plainCipher, syncCipher = plainCipher)
  }

  private fun segment(index: Int, text: String, startMs: Long) = SegmentEntity(
    transcriptId = "t1",
    partId = "p1",
    indexInPart = index,
    partStartMs = startMs,
    partEndMs = startMs + 5_000L,
    sessionStartMs = startMs,
    sessionEndMs = startMs + 5_000L,
    text = text,
  )

  private fun noteLabels() = NoteMenuLabels(
    add = "Aggiungi", record = "Registra", sketch = "Nuovo schizzo", scan = "Scansiona", importFile = "Importa",
    pin = "Fissa", unpin = "Togli", stats = "Statistiche", tools = "Strumenti", repair = "Ripara",
    rederive = "Ricava pagine", retranscribeAll = "Ritrascrivi tutte", chooseSessions = "Scegli sessioni",
    delete = "Elimina", shareLink = "Condividi con un link", sendToDevices = "Invia ai dispositivi",
  )

  private fun noteCallbacks() = NoteMenuCallbacks({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
}
