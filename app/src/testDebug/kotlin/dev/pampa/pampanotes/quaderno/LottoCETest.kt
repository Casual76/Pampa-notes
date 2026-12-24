package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.ink.InkClip
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.InkPaster
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.library.LibraryAction
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Lotto CE · What was on its way from one place to another is not lost when Android closes the app, and comes back whole from a backup. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [32], application = Application::class, qualifiers = "it-w1280dp-h800dp-land-mdpi")
class LottoCETest {
  @get:Rule val rule = createComposeRule()
  @get:Rule val folder = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val directory = File(app.filesDir, "quaderno")
  private val store by lazy { NotebookStore(directory) }
  private lateinit var model: QuadernoViewModel
  private val authenticator = NoteAuthenticator { _, _ -> NoteAuthOutcome.SUCCESS }

  @Before fun receivers() {
    org.robolectric.Shadows.shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
    forget()
  }
  @After fun clean() {
    forget()
    directory.deleteRecursively()
    File(app.noBackupFilesDir, "quaderno-cut").deleteRecursively()
    for (name in listOf("quaderno.device", "quaderno.ink")) app.getSharedPreferences(name, Application.MODE_PRIVATE).edit().clear().commit()
  }

  /** What a new process knows of the clipboard: nothing. */
  private fun forget() {
    idle()
    InkClipboard::class.java.getDeclaredField("entry").apply { isAccessible = true }.set(InkClipboard, null)
  }
  private fun kept(id: String = "a") = KeptCut.read(app, id)
  private fun back() = rule.waitUntil(60_000L) { ShadowLooper.idleMainLooper(); InkClipboard.entry?.ready == true }
  private fun idle() = rule.waitUntil(60_000L) { ShadowLooper.idleMainLooper(); InkClipboard.idle }
  private fun text(id: Int, vararg values: Any) = app.getString(id, *values)
  private fun ready() {
    rule.waitUntil(60_000L) { ShadowLooper.idleMainLooper(); !model.busy }
    rule.mainClock.advanceTimeBy(800)
    rule.waitForIdle()
  }
  private val state get() = model.session!!.state.value
  private fun launch(open: String? = null) {
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    ready()
    if (open != null) { rule.runOnIdle { model.open(open, authenticator) }; ready() }
    assertNull(model.message)
  }
  private fun show() { rule.setContent { QuadernoApp(model) }; ready() }
  private fun sheet(): NotebookSheet {
    fun find(view: View): NotebookSheet? {
      if (view is NotebookSheet) return view
      if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
      return null
    }
    return checkNotNull(find(ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single().window.decorView))
  }

  private val minute = AudioAnchor("voce", 61_000, 62_000)
  private fun picture() = File(folder.root, "foto.png").apply {
    outputStream().use { Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
  }
  /** Two pages: on the first a formula written during the lesson, and a photo. */
  private fun lesson(locked: Boolean = false): Asset {
    val voice = File(folder.root, "voce.m4a").apply { writeText("una lezione") }
    val audio = Asset(NotebookArchive.sha256(voice), voice.length(), "audio/mp4")
    val photo = picture()
    val image = Asset(NotebookArchive.sha256(photo), photo.length(), "image/png")
    val ink = PenStroke(id = "formula", points = InkPoints.Builder().apply { add(100f, 200f, 0); add(300f, 240f, 20) }.build(), audio = minute)
    store.save(NotebookDocument(info = NoteInfo(id = "a", title = "Fisica", locked = locked), paginated = true,
      pages = listOf(NotePage(id = "p0", strokes = listOf(ink), images = listOf(PageImage("foto", image, 400f, 200f, 200f, 150f))), NotePage(id = "p1")),
      recordings = listOf(Recording("lezione", parts = listOf(RecordingPart("voce", audio, 100_000))))),
      mapOf(audio.sha256 to voice, image.sha256 to photo))
    return image
  }
  /** As the lasso does: into the clipboard, and then away from the page. */
  private fun cut(image: Asset, locked: Boolean = false) {
    val page = state.page
    val entry = rule.runOnUiThread { InkClipboard.copy(app, "a", InkClip.capture(page, setOf("formula", "foto"))!!, null, protectedNote = locked) }
    InkClipboard.fill(app, entry) { asset, file -> file.outputStream().use { store.copyAsset("a", asset, it) } }
    rule.waitUntil(60_000L) { ShadowLooper.idleMainLooper(); entry.settled }
    rule.runOnUiThread {
      assertTrue(InkClipboard.cutIfCurrent(entry, setOf(image)) {
        model.session!!.edit(page.copy(strokes = emptyList(), images = emptyList()))
        true
      })
    }
    assertTrue(runBlocking { model.session!!.flush() })
    idle()
  }

  private fun paste(page: Int) {
    rule.runOnIdle { model.session!!.showPage(page) }
    ready()
    rule.onNodeWithContentDescription(text(R.string.qn_insert)).performClick()
    rule.onNodeWithText(text(R.string.qn_paste_ink)).performScrollTo().performClick()
    rule.waitUntil(60_000L) { ShadowLooper.idleMainLooper(); store.load("a").pages[page].strokes.isNotEmpty() }
  }

  @Test fun whatWasCutIsStillThereAfterAndroidClosedTheApp() {
    val image = lesson()
    store.save(NotebookDocument(info = NoteInfo(id = "b", title = "Chimica")))
    launch(open = "a")
    cut(image)
    assertTrue(store.load("a").pages.all { it.strokes.isEmpty() && it.images.isEmpty() })
    forget()
    File(app.cacheDir, "clipboard-originals").deleteRecursively()
    // Another note does not even know of it.
    launch(open = "b")
    idle()
    assertNull(InkClipboard.entry)
    rule.runOnIdle { model.switchTo("a") }
    ready()
    back()
    show()
    paste(1)
    val page = store.load("a").pages[1]
    assertEquals("CD10: it is the minute in which it was written", minute, page.strokes.single().audio)
    assertEquals(image, page.images.single().asset)
    // From here on it is in the note, and only there.
    rule.waitUntil(60_000L) { ShadowLooper.idleMainLooper(); InkClipboard.idle && kept() == null }
    assertNotNull("and it can still be pasted again, as before", InkClipboard.entry)
    rule.runOnIdle { model.switchTo("b") }
    ready()
    assertNull("not elsewhere", InkClipboard.entry)
  }

  @Test fun theCutIsForgottenWhenItIsNotLostAnyMore() {
    val image = lesson()
    launch(open = "a")
    cut(image)
    assertEquals(1, kept()!!.content.strokes.size)
    // A cut which the page refuses takes nothing away, and neither the one before it.
    val before = kept()!!.name
    val refused = rule.runOnUiThread { InkClipboard.copy(app, "a", kept()!!.content, null) }
    InkClipboard.fill(app, refused) { asset, file -> file.outputStream().use { store.copyAsset("a", asset, it) } }
    rule.waitUntil(60_000L) { ShadowLooper.idleMainLooper(); refused.settled }
    rule.runOnUiThread { assertTrue(InkClipboard.cutIfCurrent(refused, setOf(image)) { false }) }
    idle()
    assertEquals(before, kept()!!.name)
    // An undo has put it back in its place: after a restart it is not offered twice.
    rule.runOnUiThread { model.session!!.undo() }
    assertTrue(runBlocking { model.session!!.flush() })
    forget()
    launch(open = "a")
    idle()
    ready()
    assertNull(InkClipboard.entry)
    // Older than a week, or of a note which has gone.
    cut(image)
    val week = 7 * 24 * 3_600_000L
    assertNull(KeptCut.read(app, "a", System.currentTimeMillis() + week + 60_000))
    KeptCut.sweep(app, System.currentTimeMillis() - 1_000) { true }
    KeptCut.sweep(app, System.currentTimeMillis() + week - 60_000) { it == "a" }
    assertNotNull(kept())
    KeptCut.sweep(app, System.currentTimeMillis() + week + 60_000) { true }
    assertNull(kept())
    rule.runOnUiThread { model.session!!.undo() }
    cut(image)
    KeptCut.sweep(app) { it != "a" }
    assertNull(kept())
  }

  /** The paste has been taken back before the note could be saved with it: the cut is still the only copy. */
  @Test fun aPasteWhichWasUndoneAtOnceDoesNotForgetTheCut() {
    val image = lesson()
    launch(open = "a")
    cut(image)
    val entry = InkClipboard.entry!!
    rule.runOnUiThread { model.session!!.showPage(1) }
    val pasted = runBlocking { InkPaster(app.cacheDir).paste(entry, model.session!!, "p1", SheetPoint(400.0, 400.0)) } as InkPaster.Outcome.Pasted
    assertEquals(2, pasted.ids.size)
    assertEquals(minute, state.page.strokes.single().audio)
    rule.runOnUiThread { model.session!!.undo() }
    assertTrue(runBlocking { model.session!!.flush() })
    assertNotNull(kept())
    // An older one does not take away the one which came after it.
    rule.runOnUiThread { model.session!!.undo(); model.session!!.showPage(0) }
    cut(image)
    rule.runOnUiThread { InkClipboard.placed(entry) }
    idle()
    assertNotNull(kept())
    rule.runOnUiThread { InkClipboard.placed(InkClipboard.entry!!) }
    idle()
    assertNull(kept())
  }

  /** D54 · It comes back only inside of its note, and only when that can be seen. */
  @Test fun theCutOfANoteWhichIsProtectedWaitsInsideOfIt() {
    val image = lesson()
    store.save(NotebookDocument(info = NoteInfo(id = "b", title = "Chimica")))
    launch(open = "a")
    cut(image)
    // Protected after the cut: the clipboard has it no more, and the note still does.
    rule.runOnUiThread { model.toggleActiveNoteLock(authenticator) }
    ready()
    rule.runOnUiThread { model.dismissMessage() }
    assertTrue(store.inspect("a").info.locked)
    back()
    assertTrue(InkClipboard.entry!!.own)
    rule.runOnUiThread { model.onAppBackground(); model.onAppResume() }
    idle()
    assertNull(InkClipboard.entry)
    forget()
    launch(open = "b")
    idle()
    assertNull("another note does not even know", InkClipboard.entry)
    rule.runOnUiThread { model.close() }
    ready()
    rule.runOnIdle { model.open("a", authenticator) }
    ready()
    back()
    rule.runOnUiThread { model.onAppBackground(); model.onAppResume() }
    idle()
    assertNull(InkClipboard.entry)
    rule.runOnUiThread { model.unlockActiveNote(authenticator) }
    ready()
    back()
    // And it is not lost either when the protection goes away.
    rule.runOnUiThread { model.toggleActiveNoteLock(authenticator) }
    ready()
    rule.runOnUiThread { model.dismissMessage() }
    assertFalse(store.inspect("a").info.locked)
    back()
    val refused = runBlocking { InkPaster(app.cacheDir).paste(InkClipboard.entry, dev.pampa.pampanotes.core.quaderno.editing.NotebookSession(store.load("b"), store::save), store.load("b").pages[0].id, SheetPoint(400.0, 400.0)) }
    assertEquals(InkPaster.Outcome.Refused, refused)
  }

  @Test fun aNoteDeletedForGoodTakesItsCutWithIt() {
    val image = lesson()
    launch(open = "a")
    cut(image)
    rule.runOnUiThread { model.close() }
    ready()
    rule.runOnIdle { model.manage(listOf("a"), LibraryAction.Trash) }
    ready()
    assertNotNull("from the trash it can still come back", kept())
    rule.runOnIdle { model.manage(listOf("a"), LibraryAction.Purge) }
    ready()
    rule.waitUntil(60_000L) { ShadowLooper.idleMainLooper(); InkClipboard.idle && kept() == null }
    assertNull("nor from the clipboard", InkClipboard.entry)
  }

  /** D54 · The window goes away while the photo is still being written: the cut is whole all the same. */
  @Test fun goingAwayAtOnceDoesNotTakeThePhotoFromTheCut() {
    val image = lesson(locked = true)
    launch(open = "a")
    val page = state.page
    val entry = rule.runOnUiThread { InkClipboard.copy(app, "a", InkClip.capture(page, setOf("formula", "foto"))!!, null, protectedNote = true) }
    InkClipboard.fill(app, entry) { asset, file -> file.outputStream().use { store.copyAsset("a", asset, it) } }
    rule.waitUntil(60_000L) { ShadowLooper.idleMainLooper(); entry.settled }
    rule.runOnUiThread {
      InkClipboard.cutIfCurrent(entry, setOf(image)) { model.session!!.edit(page.copy(strokes = emptyList(), images = emptyList())); true }
      model.onAppBackground()
      model.onAppResume()
    }
    idle()
    assertNull(InkClipboard.entry)
    val cut = kept()!!
    assertEquals(setOf("formula", "foto"), cut.ids)
    val copy = folder.newFile()
    cut.copy(image, copy)
    assertEquals(image.sha256, NotebookArchive.sha256(copy))
  }

  private val fruit = TextTable(id = "t", offset = 0, rows = listOf(listOf("mela", "rossa"), listOf("pera", "")))
  private fun table(locked: Boolean = false) {
    store.save(NotebookDocument(info = NoteInfo(id = "a", title = "Fisica", locked = locked), pages = listOf(NotePage(id = "p", text = PageText("\n", tables = listOf(fruit))))))
    launch(open = "a")
    show()
    write()
  }
  private fun write() {
    rule.runOnUiThread { sheet().onEditTable("p", "t") }
    ready()
    cell("pera").performScrollTo().performTextReplacement("pesca")
    rule.waitForIdle()
  }
  private fun cell(words: String) = rule.onNode(hasSetTextAction() and hasText(words))
  private val rows get() = state.page.text.tables.single().rows

  @Test fun theCellsWhichWereBeingWrittenAreInTheNoteWhenACallComes() {
    table(locked = true)
    rule.runOnUiThread { model.onAppBackground(); model.onAppResume() }
    ready()
    assertTrue(model.relocked)
    assertEquals("pesca", rows[1][0])
    assertTrue(runBlocking { model.session!!.flush() })
    assertEquals("pesca", store.load("a").pages.single().text.tables.single().rows[1][0])
    rule.runOnIdle { model.session!!.undo() }
    assertEquals("one step", fruit.rows, rows)
  }

  /** They do not fit in the page: they are not thrown away because the note has been covered. */
  @Test fun cellsWhichCannotEnterAreAskedAboutAgain() {
    val page = NotePage(id = "p", height = 900f, text = PageText("\n", tables = listOf(fruit)))
    store.save(NotebookDocument(info = NoteInfo(id = "a", title = "Fisica", locked = true), paginated = true, pages = listOf(page)))
    launch(open = "a")
    show()
    write()
    rule.runOnUiThread { model.editorDrafts.table!!.let { it.change(it.rows + List(30) { i -> listOf("riga $i", "") }) } }
    rule.waitForIdle()
    rule.runOnUiThread { model.onAppBackground(); model.onAppResume() }
    ready()
    assertEquals("the note is as it was", fruit.rows, rows)
    // Also going away and coming back, as from a shortcut.
    rule.runOnUiThread { model.close() }
    ready()
    rule.runOnIdle { model.open("a", authenticator) }
    ready()
    cell("pesca").assertExists()
    // The same reason twice: the sheet does not close over the cells.
    rule.onNodeWithText(text(R.string.qn_apply)).performClick()
    ready()
    cell("pesca").performScrollTo().performTextReplacement("pescx")
    cell("pescx").performScrollTo().performTextReplacement("pesca")
    rule.onNodeWithText(text(R.string.qn_apply)).performClick()
    ready()
    cell("pesca").assertExists()
    rule.runOnUiThread { model.onAppBackground(); model.onAppResume() }
    ready()
    cell("pesca").assertDoesNotExist()
    assertNull("and nothing of it is on the screen", model.editorDrafts.editingTable)
    rule.runOnUiThread { model.unlockActiveNote(authenticator) }
    ready()
    cell("pesca").assertExists()
    rule.onNodeWithTag("qtable:problem").assertExists()
    assertEquals(32, model.editorDrafts.table!!.rows.size)
  }

  @Test fun inAnotherNoteTheSheetIsStillOpenAndNothingIsWrittenTwice() {
    table()
    rule.runOnUiThread { model.onAppBackground(); model.onAppResume() }
    ready()
    assertEquals("pesca", rows[1][0])
    cell("pesca").assertExists()
    rule.onNodeWithText(text(R.string.qlottobs_table_changed)).assertDoesNotExist()
    val before = state.document
    rule.runOnUiThread { model.onAppBackground(); model.onAppResume() }
    ready()
    assertSame(before.pages, state.document.pages)
  }

  @Test fun goingBackKeepsTheCellsAndCancelThrowsThemAway() {
    table()
    rule.runOnUiThread { (ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single() as androidx.activity.ComponentActivity).onBackPressedDispatcher.onBackPressed() }
    ready()
    cell("pesca").assertDoesNotExist()
    assertEquals("pesca", rows[1][0])
    rule.runOnIdle { model.session!!.undo() }
    ready()
    write()
    rule.onNodeWithText(text(R.string.qn_cancel)).performClick()
    ready()
    assertEquals(fruit.rows, rows)
  }

  private val pass = "parole segrete".toCharArray()
  private fun restore(backup: File) = LocalBackupManager.restoreFromDirectory(backup, folder.newFolder(), store, pass.copyOf()) { true }

  /** The card and the text of the note can be read. Its photo cannot, and has the size it had. */
  @Test fun aRuinedPhotoComesBackFromTheBackup() {
    val image = lesson()
    val backup = folder.newFolder()
    LocalBackupManager.captureToDirectory(backup, folder.newFolder(), store, LibraryPreferences(), pass.copyOf())
    assertEquals(setOf("a"), restore(backup).noteIds)
    assertEquals("whole, nothing is added", 1, store.list().size)
    val file = File(directory, "a.pn")
    val voice = store.load("a").recordings.single().parts.single().asset
    val ruined = folder.newFile()
    ZipFile(file).use { zip ->
      ZipOutputStream(ruined.outputStream()).use { out ->
        for (entry in zip.entries()) {
          val bytes = zip.getInputStream(entry).use { it.readBytes() }
          if (voice.sha256 in entry.name) bytes[0] = 'U'.code.toByte()
          out.putNextEntry(ZipEntry(entry.name).apply {
            method = entry.method
            if (method == ZipEntry.STORED) { size = bytes.size.toLong(); compressedSize = size; crc = CRC32().apply { update(bytes) }.value }
          })
          out.write(bytes)
        }
      }
    }
    ruined.copyTo(file, overwrite = true)
    store.load("a")
    assertThrows(Exception::class.java) { store.verifyAsset("a", voice) }
    val back = restore(backup).noteIds.single()
    assertNotEquals("the one which is here is not touched", "a", back)
    store.verifyAsset(back, voice)
    store.verifyAsset(back, image)
    assertEquals(setOf(back), restore(backup).noteIds)
    assertEquals("the same copy, not another one", 2, store.list().size)
    // Thrown away, it is not this version come back.
    store.save(store.load(back).let { it.copy(info = it.info.copy(trashedAt = 5L)) })
    val again = restore(backup).noteIds.single()
    assertNotEquals(back, again)
    assertNull(store.load(again).info.trashedAt)
  }

  @Test fun aRestoreWhichStopsHalfwaySaysWhatHasArrived() {
    for (id in listOf("a", "b", "c")) store.save(NotebookDocument(info = NoteInfo(id = id, title = id)))
    val backup = folder.newFolder()
    LocalBackupManager.captureToDirectory(backup, folder.newFolder(), store, LibraryPreferences(), pass.copyOf())
    val other = NotebookStore(folder.newFolder())
    val arrived = mutableListOf<String>()
    assertThrows(java.util.concurrent.CancellationException::class.java) {
      LocalBackupManager.restoreFromDirectory(backup, folder.newFolder(), other, pass.copyOf(), onArrival = arrived::add,
        check = { if (arrived.size == 2) throw java.util.concurrent.CancellationException() }) { true }
    }
    assertEquals(listOf("a", "b"), arrived)
    assertEquals(setOf("a", "b"), other.list().map { it.id }.toSet())
  }

  @Test fun whatComesBackSaysWhereItIsSoThatItsFolderCanBeShown() {
    store.save(NotebookDocument(info = NoteInfo(id = "a", title = "Fisica", folderId = "scuola")))
    val folders = LibraryPreferences(folders = mapOf("scuola" to LibraryFolder("Scuola")))
    val backup = folder.newFolder()
    LocalBackupManager.captureToDirectory(backup, folder.newFolder(), store, folders, pass.copyOf())
    store.save(store.load("a").let { it.copy(info = it.info.copy(trashedAt = 5L)) })
    val id = restore(backup).noteIds.single()
    val note = store.load(id)
    assertNull(note.info.trashedAt)
    val here = folders.copy(folders = mapOf("scuola" to LibraryFolder("Scuola", trashedAt = 5L)))
    assertTrue(here.inTrash(note.info.folderId))
    assertFalse(here.reviveAncestors(note.info.folderId).inTrash(note.info.folderId))
  }
}
