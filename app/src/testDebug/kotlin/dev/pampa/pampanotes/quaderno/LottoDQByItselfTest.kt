package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.backup.BackupReminder
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.library.TrashClock
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.capture.FakePcm
import dev.pampa.pampanotes.quaderno.capture.MicPhase
import dev.pampa.pampanotes.quaderno.capture.NotebookCapture
import dev.pampa.pampanotes.quaderno.capture.notebookRecorder
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import dev.pampa.pampanotes.quaderno.playback.ListeningPlaces
import dev.pampa.pampanotes.quaderno.playback.Playback
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Lotto DQ · What the app remembers by itself: backup reminders, abandoned snapshots, waiting ink, resume trash upkeep, last page format. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "it-w1280dp-h800dp-land-mdpi")
class LottoDQByItselfTest {
  @get:Rule val rule = createComposeRule()
  @get:Rule val temp = TemporaryFolder()

  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val directory get() = File(app.filesDir, "quaderno")
  private val outsideInk get() = File(app.noBackupFilesDir, "quaderno-ink")
  private val readingPrefs get() = app.getSharedPreferences("quaderno.reading", Context.MODE_PRIVATE)
  private val devicePrefs get() = app.getSharedPreferences("quaderno.device", Context.MODE_PRIVATE)
  private val sound by lazy { File(app.cacheDir, "dq-voce.m4a").apply { writeText("voce") } }
  private val auth = NoteAuthenticator { _, _ -> NoteAuthOutcome.SUCCESS }
  private var model: QuadernoViewModel? = null

  @Before fun setup() = clean()

  @After fun clean() {
    model?.player?.close()
    model = null
    directory.deleteRecursively()
    outsideInk.deleteRecursively()
    readingPrefs.edit().clear().commit()
    devicePrefs.edit().clear().commit()
    runBlocking { app.libraryPreferences.updateData { LibraryPreferences() } }
  }

  private fun ready(vm: QuadernoViewModel = requireNotNull(model)) {
    rule.waitUntil(60_000L) { ShadowLooper.idleMainLooper(); !vm.busy }
    rule.waitForIdle()
  }

  private fun start(
    now: () -> Long = System::currentTimeMillis,
    elapsed: () -> Long = android.os.SystemClock::elapsedRealtime,
    trashUpkeep: (suspend () -> Unit)? = null,
    mountUi: Boolean = true,
  ): QuadernoViewModel {
    lateinit var vm: QuadernoViewModel
    rule.runOnUiThread {
      vm = QuadernoViewModel(app, SavedStateHandle(), now = now, trashUpkeep = trashUpkeep, elapsed = elapsed)
      model = vm
    }
    if (mountUi) rule.setContent { QuadernoApp(vm, authenticator = auth) }
    ready(vm)
    return vm
  }

  private fun voiceNote(
    id: String,
    title: String,
    folderId: String = NoteInfo.ROOT,
    createdAt: Long = 1_760_000_000_000L,
    updatedAt: Long = createdAt,
    locked: Boolean = false,
  ): NotebookDocument {
    val asset = Asset(NotebookArchive.sha256(sound), sound.length(), "audio/mp4")
    val part = RecordingPart("p1-$id", asset, 600_000L)
    return NotebookDocument(
      info = NoteInfo(id = id, title = title, folderId = folderId, createdAt = createdAt, updatedAt = updatedAt, locked = locked),
      pages = listOf(NotePage(text = PageText("Appunti $id"))),
      recordings = listOf(Recording("r-$id", "Lezione $id", listOf(part))),
    )
  }

  private fun playing(part: String, at: Long, playing: Boolean = false) =
    Playback(part, at, 600_000L, playing = playing, wanted = playing, trimEndMs = 600_000L)

  // ---------- 1 · Backup reminder & DevicePreferences timestamps ----------

  @Test fun backupTimestampsUpdateOnCreateAndOnlyWhenNewerOnVerifyOrRestore() {
    val device = DevicePreferences(devicePrefs)
    assertNull(device.lastBackupAt)
    device.recordBackupVerified("10 nov 2026")
    assertNull(device.lastBackupAt)

    device.recordBackupSeen("12 nov 2026", 2_000L)
    assertEquals(2_000L, device.lastBackupAt)

    device.recordBackupSeen("1 nov 2026", 1_000L)
    assertEquals(2_000L, device.lastBackupAt)

    device.recordBackupSeen("20 nov 2026", 5_000L)
    assertEquals(5_000L, device.lastBackupAt)

    device.snoozeBackupReminder(now = 10_000L)
    assertTrue(device.backupReminderSnoozedUntil > 10_000L)
    device.recordBackupCreated("25 nov 2026", 4_000L)
    assertEquals(4_000L, device.lastBackupAt)
    assertEquals(0L, device.backupReminderSnoozedUntil)

    val reloaded = DevicePreferences(devicePrefs)
    assertEquals(4_000L, reloaded.lastBackupAt)
    assertEquals(0L, reloaded.backupReminderSnoozedUntil)
  }

  @Test fun backupReminderAppearsQuietlyInRootAndAllNotesAndRespectsSnoozeAndGuards() {
    val day = BackupReminder.DAY_MS
    val clock = System.currentTimeMillis()
    val backupAt = clock - 35 * day
    val store = NotebookStore(directory)
    val subId = "matematica"
    runBlocking {
      app.libraryPreferences.updateData {
        it.copy(folders = mapOf(subId to LibraryFolder("Matematica")))
      }
    }
    val openNote = store.save(voiceNote("a", "Fisica", createdAt = backupAt - day, updatedAt = backupAt + 2 * day), mapOf(NotebookArchive.sha256(sound) to sound))
    store.save(NotebookDocument(info = NoteInfo("secret", "Diario segreto", createdAt = backupAt - day, updatedAt = backupAt + 3 * day, locked = true)))
    DevicePreferences(devicePrefs).recordBackupCreated("vecchio", backupAt)
    ListeningPlaces(readingPrefs) { clock - 5_000L }.follow(openNote, playing("p1-a", 120_000L))

    val vm = start(now = { clock })
    // Root folder shows the backup reminder with plural count 2 (including protected note, never naming it).
    rule.onNodeWithTag("qlib:backup-reminder").assertIsDisplayed()
    rule.onNodeWithText(app.resources.getQuantityString(R.plurals.qlottodq_backup_outdated_subtitle, 2, 2)).assertIsDisplayed()
    assertTrue(rule.onAllNodesWithText("Diario segreto", substring = true).fetchSemanticsNodes().all {
      it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.TestTag) { null } != "qlib:backup-reminder"
    })

    // Inside a subfolder: backup reminder does NOT appear.
    rule.onAllNodesWithText("Matematica").onFirst().performClick()
    ready(vm)
    rule.onNodeWithTag("qlib:backup-reminder").assertDoesNotExist()

    // In «Tutte le note»: both resume and backup reminder appear, with backup reminder below resume.
    rule.onAllNodesWithText(app.getString(R.string.qnav_all)).onFirst().performClick()
    ready(vm)
    rule.onNodeWithTag("qlib:resume").assertIsDisplayed()
    rule.onNodeWithTag("qlib:backup-reminder").assertIsDisplayed()
    val resumeTop = rule.onNodeWithTag("qlib:resume").getUnclippedBoundsInRoot().top
    val reminderTop = rule.onNodeWithTag("qlib:backup-reminder").getUnclippedBoundsInRoot().top
    assertTrue("backup reminder must sit below resume listening", reminderTop > resumeTop)

    // In Trash: backup reminder does NOT appear.
    rule.onAllNodesWithText(app.getString(R.string.qlibrary_trash)).onFirst().performClick()
    ready(vm)
    rule.onNodeWithTag("qlib:backup-reminder").assertDoesNotExist()

    // Back to All notes: with a granted backup folder, tapping the reminder opens LocalBackupSheet directly.
    val grantedTree = DocumentsContract.buildTreeDocumentUri("dq.backup", "root")
    app.contentResolver.takePersistableUriPermission(
      grantedTree,
      android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
    )
    rule.runOnUiThread { vm.device.rememberBackupTree(grantedTree.toString(), "Chiavetta") }
    rule.onAllNodesWithText(app.getString(R.string.qnav_all)).onFirst().performClick()
    ready(vm)
    rule.onNodeWithTag("qlib:backup-reminder").performClick()
    rule.waitForIdle()
    assertEquals("tapping reminder should open LocalBackupSheet", grantedTree, vm.activeBackupTreeUri)
    rule.onNodeWithText(app.getString(R.string.qlottob_backup_title)).assertIsDisplayed()
    rule.runOnUiThread { vm.dismissLocalBackupSheet() }
    rule.waitForIdle()

    // During selection: backup reminder does NOT appear.
    rule.onNode(hasText("Fisica") and SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.OnLongClick))
      .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnLongClick)
    rule.waitForIdle()
    rule.onNodeWithTag("qlib:backup-reminder").assertDoesNotExist()
    val cancelSelection = app.getString(R.string.qlibrary_cancel)
    rule.onNode(hasText(cancelSelection) or hasContentDescription(cancelSelection)).performClick()
    rule.waitForIdle()
    rule.onNodeWithTag("qlib:backup-reminder").assertIsDisplayed()

    // Tapping «Non ora» snoozes for 14 days and hides the reminder immediately.
    rule.onNodeWithTag("qlib:backup-snooze").performClick()
    rule.waitForIdle()
    rule.onNodeWithTag("qlib:backup-reminder").assertDoesNotExist()
    assertEquals(clock + 14 * day, vm.device.backupReminderSnoozedUntil)
  }

  @Test fun neverBackedUpReminderIsHiddenWhenLegacyLabelExists() {
    val day = BackupReminder.DAY_MS
    val base = 1_760_000_000_000L
    val clock = base + 20 * day
    val store = NotebookStore(directory)
    for (i in 1..10) {
      store.save(NotebookDocument(info = NoteInfo("n$i", "Nota $i", createdAt = base + i * 1_000L, updatedAt = base + i * 1_000L)))
    }
    DevicePreferences(devicePrefs).recordBackupVerified("vecchio backup")
    start(now = { clock })
    rule.onNodeWithTag("qlib:backup-reminder").assertDoesNotExist()
  }

  @Test fun neverBackedUpReminderAppearsInUiWhenTenOldNotesExist() {
    val day = BackupReminder.DAY_MS
    val base = 1_760_000_000_000L
    val clock = base + 20 * day
    val store = NotebookStore(directory)
    for (i in 1..10) {
      store.save(NotebookDocument(info = NoteInfo("n$i", "Nota $i", createdAt = base + i * 1_000L, updatedAt = base + i * 1_000L)))
    }
    start(now = { clock })
    rule.onNodeWithTag("qlib:backup-reminder").assertIsDisplayed()
    rule.onNodeWithText(app.getString(R.string.qlottodq_backup_never_title)).assertIsDisplayed()
    rule.onNodeWithText(app.getString(R.string.qlottodq_backup_never_subtitle)).assertIsDisplayed()
  }

  // ---------- 2 · What an interrupted copy leaves on the stick ----------

  private fun stick(name: String) = Robolectric.buildContentProvider(WritableBackupStick::class.java).create(WritableBackupStick.AUTHORITY).get()
    .also { it.root = temp.newFolder(name) }

  /** The stick is pulled out while the objects are being written: nothing can be put back in order, and `size` is not there. */
  private fun interrupted(provider: WritableBackupStick, copy: () -> Unit): File {
    val before = provider.root.list().orEmpty().toSet()
    provider.createsLeft = 3
    provider.failDelete = true
    assertThrows(IOException::class.java) { copy() }
    provider.createsLeft = Int.MAX_VALUE
    provider.failDelete = false
    return provider.root.listFiles().orEmpty().single { it.isDirectory && it.name !in before }
  }

  @Test fun theRestOfACopyWhichWasInterruptedLeavesWithTheNextOne() {
    val provider = stick("dq-stick")
    val tree = DocumentsContract.buildTreeDocumentUri(WritableBackupStick.AUTHORITY, provider.root.name)
    val pass = "frase-segreta-dq"
    val device = DevicePreferences(devicePrefs)
    val store = NotebookStore(temp.newFolder("dq-source"))
    val still = store.save(NotebookDocument(info = NoteInfo("ferma", "Fissa"), pages = listOf(NotePage(text = PageText("Sempre")))))
    val edited = store.save(NotebookDocument(info = NoteInfo("lezione", "Lezione"), pages = listOf(NotePage(text = PageText("Prima")))))
    fun copy() = LocalBackupManager.captureToTree(app, tree, store, LibraryPreferences(), pass.toCharArray(), device.unfinishedBackups)

    // Known before the stick has anything of it: the app can die at the first byte.
    var known = false
    provider.beforeCreate = { if (it.endsWith(".snapshot")) known = DevicePreferences(devicePrefs).unfinishedBackups.of(tree.toString()).any { id -> it == "$id.snapshot" } }
    val first = copy()
    assertTrue(known)
    provider.beforeCreate = {}
    assertTrue("a whole one is not remembered", device.unfinishedBackups.of(tree.toString()).isEmpty())
    store.save(edited.copy(pages = listOf(edited.pages.single().copy(text = PageText("Dopo")))))
    val rest = interrupted(provider) { copy() }
    assertFalse(File(rest, "size").exists())
    assertEquals("known also by the next start of the app", setOf(rest.name.removeSuffix(".snapshot")),
      DevicePreferences(devicePrefs).unfinishedBackups.of(tree.toString()).mapTo(hashSetOf()) { it.toString() })
    // Of another device, which is copying now or was stopped: nobody here knows, and it stays.
    val other = File(provider.root, "${UUID.randomUUID()}.snapshot").apply { mkdirs(); File(this, "${UUID.randomUUID()}.obj").writeText("dati") }

    val second = copy()
    assertFalse("gone", rest.exists())
    assertTrue("not ours", other.isDirectory)
    assertTrue(File(provider.root, "${first.id}.snapshot/size").isFile)
    assertTrue(File(provider.root, "${second.id}.snapshot/size").isFile)
    assertTrue(device.unfinishedBackups.of(tree.toString()).isEmpty())
    val restored = NotebookStore(temp.newFolder("dq-restored"))
    val result = runBlocking { LocalBackupManager.restoreFromTree(app, tree, restored, pass.toCharArray(), generationId = second.id) { true } }
    assertEquals(2, result.restoredNotes)
    assertEquals("Sempre", restored.load(still.info.id).pages.single().text.value)
    assertEquals("Dopo", restored.load(edited.info.id).pages.single().text.value)
  }

  /** The copy is good also if the rest does not want to go away, and what turns out to be whole is never touched. */
  @Test fun theRestWaitsIfTheStickRefusesAndAWholeCopyIsNeverTaken() {
    val provider = stick("dq-stick")
    val tree = DocumentsContract.buildTreeDocumentUri(WritableBackupStick.AUTHORITY, provider.root.name)
    val device = DevicePreferences(devicePrefs)
    val store = NotebookStore(temp.newFolder("dq-source"))
    store.save(NotebookDocument(info = NoteInfo("lezione", "Lezione"), pages = listOf(NotePage(text = PageText("Prima")))))
    fun copy() = LocalBackupManager.captureToTree(app, tree, store, LibraryPreferences(), "frase-segreta-dq".toCharArray(), device.unfinishedBackups)
    val rest = interrupted(provider) { copy() }
    provider.failDelete = true
    val whole = copy()
    assertTrue(File(provider.root, "${whole.id}.snapshot/size").isFile)
    assertTrue(rest.exists())
    provider.failDelete = false
    // As if the app had died between the last object and the moment of forgetting it.
    device.unfinishedBackups.begun(tree.toString(), whole.id)
    copy()
    assertFalse("the next one tries again", rest.exists())
    assertTrue("it says that it is whole", File(provider.root, "${whole.id}.snapshot/size").isFile)
    assertTrue(device.unfinishedBackups.of(tree.toString()).isEmpty())
  }

  // ---------- 3 · Postponed recovered ink quiet label in library ----------

  private fun createDivergentInk(title: String): String = runBlocking {
    val store = NotebookStore(directory)
    store.recoverInk(outsideInk) { true }
    val base = store.save(NotebookDocument(info = NoteInfo(title = title)))
    val session = store.editSession(base, { page, _ -> page }, {})
    val page = session.state.value.page
    val stroke = PenStroke(id = "s-$title", points = InkPoints.Builder().apply { add(80f, 120f, 0) }.buildOwned())
    val obstruction = directory.resolve("${base.info.id}.pn.next")
    check(obstruction.mkdir())
    val marker = obstruction.resolve("busy")
    check(marker.createNewFile())
    try {
      session.edit(page.copy(strokes = StrokeAppend(page.strokes, stroke)))
      assertFalse(session.flush())
      session.releaseInk()
    } finally {
      marker.delete()
      obstruction.delete()
    }
    val reloaded = store.load(base.info.id)
    store.save(reloaded.copy(info = reloaded.info.copy(title = "$title v2")))
    base.info.id
  }

  @Test fun postponedRecoveredInkShowsQuietLabelInGridAndListExceptProtectedAndReoffersOnReopen() {
    val openId = createDivergentInk("Geometria")
    val secretId = createDivergentInk("Privata")
    val disk = NotebookStore(directory)
    disk.save(disk.load(secretId).let { it.copy(info = it.info.copy(locked = true)) })

    val vm = start()
    assertTrue(openId in vm.waitingInkNotes)
    val badge = app.getString(R.string.qlottodq_waiting_ink)

    // Open note -> prompt appears -> tap «Più tardi» -> close note -> return to library.
    rule.runOnUiThread { vm.open(openId, auth) }
    ready(vm)
    assertNotNull(vm.separateInk)
    rule.onNodeWithText(app.getString(R.string.qn_ink_copy_later)).performClick()
    rule.waitForIdle()
    assertNull(vm.separateInk)
    rule.runOnUiThread { vm.close() }
    ready(vm)

    // Grid layout: quiet label shown ONCE (for openId, NEVER for protected secretId).
    assertEquals(LibraryLayout.GRID, vm.device.layout)
    assertEquals(1, rule.onAllNodesWithText(badge).fetchSemanticsNodes().size)

    // List layout: quiet label shown ONCE as well.
    rule.runOnUiThread { vm.device.chooseLayout(LibraryLayout.LIST) }
    rule.waitForIdle()
    assertEquals(1, rule.onAllNodesWithText(badge).fetchSemanticsNodes().size)

    // Reopening the note brings back the recovery prompt.
    rule.runOnUiThread { vm.open(openId, auth) }
    ready(vm)
    assertNotNull("prompt must reappear on reopen", vm.separateInk)
    rule.onNodeWithText(app.getString(R.string.qn_ink_copy_save)).performClick()
    ready(vm)
    rule.runOnUiThread { vm.close() }
    ready(vm)

    // Once saved, the label is gone from the library.
    assertFalse(openId in vm.waitingInkNotes)
    assertEquals(0, rule.onAllNodesWithText(badge).fetchSemanticsNodes().size)
  }

  // ---------- 4 · The trash on a tablet which is never turned off ----------

  private val dayMs = 24L * 60L * 60L * 1000L

  /** Lets the wait of the library pass, and what comes of it. */
  private fun aMoment(vm: QuadernoViewModel) {
    ShadowLooper.idleMainLooper(3, TimeUnit.SECONDS)
    val watch = QuadernoViewModel::class.java.getDeclaredField("trashWatch").apply { isAccessible = true }
    rule.waitUntil(20_000) { ShadowLooper.idleMainLooper(); (watch.get(vm) as Job?)?.isActive != true }
    ready(vm)
  }

  /** In the trash, and its thirty days are over since the app was opened. */
  private fun expired(vm: QuadernoViewModel, id: String): String {
    val at = 1_760_000_000_000L
    vm.store.save(NotebookDocument(info = NoteInfo(id, "Vecchia", trashedAt = at), pages = listOf(NotePage(text = PageText("Testo")))))
    rule.runOnUiThread { vm.device.updateTrash(TrashClock(elapsed = 40 * dayMs, wall = System.currentTimeMillis(), seen = mapOf(TrashClock.noteKey(id, at) to 0L))) }
    return id
  }
  private fun kept(vm: QuadernoViewModel, id: String) = vm.store.catalog().notes.any { it.id == id }
  /** The library knows what is on the disk. */
  private fun looksAgain(vm: QuadernoViewModel) { rule.runOnUiThread { vm.renameNote("altra", "Altra ${System.nanoTime()}") }; ready(vm) }

  @Test fun theTrashOfATabletWhichIsNeverTurnedOffIsLookedAtOnceADay() {
    var monotonic = 10_000L
    NotebookStore(directory).save(NotebookDocument(info = NoteInfo("altra", "Altra"), pages = listOf(NotePage(text = PageText("Testo")))))
    val vm = start(elapsed = { monotonic }, mountUi = false)
    fun back(hours: Int) { monotonic += hours * 3_600_000L; rule.runOnUiThread { vm.onAppResume() }; aMoment(vm) }

    var id = expired(vm, "prima"); looksAgain(vm)
    back(1)
    assertTrue("looked at an hour ago", kept(vm, id))

    // While a note is being written nobody touches the library. Leaving it is enough.
    rule.runOnUiThread { vm.open("altra", auth) }
    ready(vm)
    back(24)
    assertTrue(kept(vm, id))
    rule.runOnUiThread { vm.close() }
    ready(vm); aMoment(vm)
    assertFalse("the thirty days were over", kept(vm, id))

    id = expired(vm, "seconda"); looksAgain(vm)
    back(23)
    assertTrue(kept(vm, id))
    back(2)
    assertFalse(kept(vm, id))
    assertNull(vm.message)
  }

  /** Whoever comes back and touches a note at once opens it, and is not told to wait. */
  @Test fun theTrashIsNeverInTheWay() {
    var monotonic = 10_000L
    NotebookStore(directory).save(NotebookDocument(info = NoteInfo("altra", "Altra"), pages = listOf(NotePage(text = PageText("Testo")))))
    val vm = start(elapsed = { monotonic }, mountUi = false)
    val id = expired(vm, "prima"); looksAgain(vm)
    monotonic += dayMs + 1
    rule.runOnUiThread {
      vm.onAppResume()
      assertFalse(vm.busy)
      vm.open("altra", auth)
    }
    ready(vm); aMoment(vm)
    assertEquals("altra", vm.session?.noteId)
    assertNull(vm.message)
    assertTrue("with a note open it waits", kept(vm, id))
  }

  @Test fun theTrashWaitsForTheEndOfARecording() {
    var monotonic = 10_000L
    NotebookStore(directory).save(NotebookDocument(info = NoteInfo("altra", "Altra"), pages = listOf(NotePage(text = PageText("Testo")))))
    val vm = start(elapsed = { monotonic }, mountUi = false)
    val id = expired(vm, "prima"); looksAgain(vm)
    fun until(what: String, done: () -> Boolean) {
      val end = System.nanoTime() + 20_000_000_000L
      while (!done()) { assertTrue(what, System.nanoTime() < end); ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS); Thread.sleep(2) }
    }
    val wave = File(File(app.filesDir, "voice-drafts").apply { mkdirs() }, "voce.wav")
    val mic = FakePcm()
    val started = CoroutineScope(Dispatchers.IO).async { notebookRecorder.start("voce", wave, app.filesDir, { true }, { it.confirm {} }) { mic } }
    try {
      until("recording") { NotebookCapture.state.value.phase == MicPhase.RECORDING }
      monotonic += dayMs + 1
      rule.runOnUiThread { vm.onAppResume() }
      aMoment(vm)
      assertTrue("not while a voice is being written", kept(vm, id))
    } finally {
      until("begun") { started.isCompleted }
      NotebookCapture.finish("voce")
      until("stopped") { NotebookCapture.state.value.terminal }
      NotebookCapture.release("voce")
      wave.delete()
    }
    rule.runOnUiThread { vm.onAppResume() }
    aMoment(vm)
    assertFalse(kept(vm, id))
  }

  // ---------- 7 · Last used page format in «Nuova nota a pagine» ----------

  @Test fun pagedFormatDialogRemembersLastUsedWithoutChangingOrderAndMainPlusUnchanged() {
    val vm = start()
    rule.runOnUiThread { vm.requestPaged(NoteInfo.ROOT, Paper.PLAIN) }
    rule.waitForIdle()
    val a4 = app.getString(R.string.qpage_a4_portrait)
    val a5 = app.getString(R.string.qpage_a5_portrait)
    val lastUsed = app.getString(R.string.qlottodq_last_used)
    rule.onNodeWithText(lastUsed).assertDoesNotExist()
    rule.onNodeWithText(a5).performClick()
    ready(vm)
    assertEquals(PageFormat.A5 to PageOrientation.PORTRAIT, vm.device.lastPagedFormat)
    assertTrue(vm.session!!.state.value.document.paginated)
    assertEquals(pageSize(PageFormat.A5, PageOrientation.PORTRAIT), PageSize(vm.session!!.state.value.page.width, vm.session!!.state.value.page.height))

    // Close and open dialog again: A5 verticale is marked «Usato l'ultima volta», and A4 verticale is still above it.
    rule.runOnUiThread { vm.close() }
    ready(vm)
    rule.runOnUiThread { vm.requestPaged(NoteInfo.ROOT, Paper.PLAIN) }
    rule.waitForIdle()
    rule.onNodeWithText(lastUsed).assertIsDisplayed()
    val a4Top = rule.onNodeWithText(a4).getUnclippedBoundsInRoot().top
    val a5Top = rule.onNodeWithText(a5).getUnclippedBoundsInRoot().top
    assertTrue("order must stay A4 before A5", a4Top < a5Top)
    rule.runOnUiThread { vm.choosePagedFormat(null) }
    rule.waitForIdle()

    // Persisted in DevicePreferences.
    assertEquals(PageFormat.A5 to PageOrientation.PORTRAIT, DevicePreferences(devicePrefs).lastPagedFormat)

    // Main «+» still creates a non-paginated note unchanged.
    rule.runOnUiThread { vm.create(NoteInfo.ROOT, Paper.PLAIN) }
    ready(vm)
    assertFalse(vm.session!!.state.value.document.paginated)
  }
}

/** Writable SAF provider backed by a temporary directory for testing `captureToTree` cleanup. */
internal class WritableBackupStick : ContentProvider() {
  lateinit var root: File
  var failDelete = false
  /** Then the stick is not there any more. */
  var createsLeft = Int.MAX_VALUE
  var beforeCreate: (String) -> Unit = {}

  override fun onCreate() = true
  override fun getType(uri: Uri): String? = null
  override fun insert(uri: Uri, values: ContentValues?): Uri? = null
  override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
  override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0

  private fun docFile(documentId: String): File = File(root.parentFile, documentId)

  private fun docId(file: File): String = file.relativeTo(root.parentFile!!).path

  @Suppress("DEPRECATION")
  override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
    val result = Bundle()
    when (method) {
      "android:createDocument" -> {
        if (createsLeft-- <= 0) throw SecurityException("unplugged")
        val parentUri = extras?.getParcelable<Uri>("uri") ?: return null
        val mime = extras.getString(Document.COLUMN_MIME_TYPE) ?: "application/octet-stream"
        val name = extras.getString(Document.COLUMN_DISPLAY_NAME) ?: return null
        beforeCreate(name)
        val parent = docFile(DocumentsContract.getDocumentId(parentUri))
        val target = File(parent, name)
        if (mime == Document.MIME_TYPE_DIR) target.mkdirs() else {
          target.parentFile?.mkdirs()
          target.createNewFile()
        }
        result.putParcelable("uri", DocumentsContract.buildDocumentUriUsingTree(parentUri, docId(target)))
        return result
      }
      "android:deleteDocument" -> {
        if (failDelete) throw SecurityException("delete refused")
        val targetUri = extras?.getParcelable<Uri>("uri") ?: return null
        val target = docFile(DocumentsContract.getDocumentId(targetUri))
        val ok = target.deleteRecursively()
        result.putBoolean("result", ok)
        return result
      }
    }
    return super.call(method, arg, extras)
  }

  override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
    val file = docFile(DocumentsContract.getDocumentId(uri))
    val flags = when {
      'w' in mode -> ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE
      else -> ParcelFileDescriptor.MODE_READ_ONLY
    }
    if (flags == ParcelFileDescriptor.MODE_READ_ONLY && !file.exists()) throw FileNotFoundException(file.path)
    return ParcelFileDescriptor.open(file, flags)
  }

  override fun query(
    uri: Uri,
    projection: Array<out String>?,
    selection: String?,
    args: Array<out String>?,
    order: String?,
  ): Cursor {
    val target = docFile(DocumentsContract.getDocumentId(uri))
    val children = uri.lastPathSegment == "children"
    val columns = (projection ?: arrayOf(
      Document.COLUMN_DOCUMENT_ID,
      Document.COLUMN_DISPLAY_NAME,
      Document.COLUMN_MIME_TYPE,
      Document.COLUMN_SIZE,
      Document.COLUMN_LAST_MODIFIED,
    ))
    return MatrixCursor(columns).apply {
      val items = if (children) target.listFiles().orEmpty().toList() else listOf(target)
      for (item in items) {
        addRow(columns.map { col ->
          when (col) {
            Document.COLUMN_DOCUMENT_ID -> docId(item)
            Document.COLUMN_DISPLAY_NAME -> item.name
            Document.COLUMN_MIME_TYPE -> if (item.isDirectory) Document.MIME_TYPE_DIR else "application/octet-stream"
            Document.COLUMN_SIZE -> item.length()
            Document.COLUMN_LAST_MODIFIED -> item.lastModified()
            else -> null
          }
        })
      }
    }
  }

  companion object {
    const val AUTHORITY = "dq.chiavetta"
  }
}
