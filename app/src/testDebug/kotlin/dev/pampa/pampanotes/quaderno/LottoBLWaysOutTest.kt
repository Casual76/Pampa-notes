package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.ConflictDiffSummary
import dev.pampa.pampanotes.core.quaderno.storage.ConflictSideStats
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.SideBySide
import dev.pampa.pampanotes.quaderno.library.LibraryAction
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.voiceexport.CurrentAudio
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Lotto BL · Notes on their way out, texts on their way in, and two versions of the same note. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1280dp-h1280dp-mdpi")
class LottoBLWaysOutTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
  @get:Rule val temp = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private fun text(id: Int) = app.getString(id)

  // ---------- Out ----------

  @Test fun anExportWhichFailsLeavesNoEmptyFileAndDoesNotTouchAnOldOne() {
    val shelf = Robolectric.buildContentProvider(Shelf::class.java).create(Shelf.AUTHORITY).get()
    val store = NotebookStore(temp.newFolder())
    val files = NotebookFiles(app, store, NotebookMedia(app, store))
    val open = store.save(NotebookDocument(info = NoteInfo(title = "Aperta"), pages = listOf(NotePage(text = PageText("Onde")))))
    val locked = store.save(open.copy(info = NoteInfo(title = "Protetta", locked = true), revision = 0))
    fun export(note: NotebookDocument, name: String) = runBlocking {
      files.export(ExportRequest(listOf(note.info.id), false, NotebookFormat.MARKDOWN), shelf.uri(name))
    }
    shelf.files["nuovo.md"] = ByteArray(0)
    shelf.files["vecchio.md"] = "Di prima".toByteArray()

    assertThrows(LockedNoteActionBlocked::class.java) { export(locked, "nuovo.md") }
    assertFalse("an empty file stays behind", "nuovo.md" in shelf.files)
    assertThrows(LockedNoteActionBlocked::class.java) { export(locked, "vecchio.md") }
    assertEquals("Di prima", shelf.files.getValue("vecchio.md").decodeToString())

    // A place in the cloud can say zero of a file it has not fetched yet.
    shelf.files["nuvola.md"] = "Lontano".toByteArray(); shelf.unknown = "nuvola.md"
    assertThrows(LockedNoteActionBlocked::class.java) { export(locked, "nuvola.md") }
    assertEquals("Lontano", shelf.files.getValue("nuvola.md").decodeToString())

    assertEquals(1, export(open, "vecchio.md").completed)
    until { shelf.files.getValue("vecchio.md").decodeToString() == "# Aperta\n\nOnde\n" }
  }

  /** Lotto BO · A voice of 1000,45 ms is said to last 1001, and a cut keeps that: the copy must ask its own file how long it is. */
  @Test fun aCopySaysHowLongItsCutVoiceReallyIs() {
    val shelf = Robolectric.buildContentProvider(Shelf::class.java).create(Shelf.AUTHORITY).get()
    val store = NotebookStore(temp.newFolder())
    val rate = 11_025
    val samples = rate + 5
    val voice = temp.newFile().apply {
      writeBytes(ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".encodeToByteArray()).putInt(36 + samples * 2).put("WAVEfmt ".encodeToByteArray()).putInt(16).putShort(1).putShort(1)
        .putInt(rate).putInt(rate * 2).putShort(2).putShort(16).put("data".encodeToByteArray()).putInt(samples * 2).array())
    }
    val asset = Asset(NotebookArchive.sha256(voice), voice.length(), "audio/wav")
    val part = RecordingPart("voce", asset, 1_001L, trimStartMs = 125L)
    val note = store.save(NotebookDocument(recordings = listOf(Recording(parts = listOf(part)))), mapOf(asset.sha256 to voice))
    runBlocking {
      NotebookFiles(app, store, NotebookMedia(app, store))
        .export(ExportRequest(listOf(note.info.id), false, NotebookFormat.PN), shelf.uri("copia.pn"))
    }
    until { shelf.files["copia.pn"]?.isNotEmpty() == true }
    val copy = temp.newFile().apply { writeBytes(shelf.files.getValue("copia.pn")) }
    val (lasting, file) = ZipFile(copy).use { zip ->
      val kept = NotebookArchive.readCurrent(copy).single().recordings.single().parts.single()
      kept.durationMs to temp.newFile().apply {
        zip.getInputStream(zip.entries().asSequence().single { it.name.endsWith(kept.asset.sha256) }).use { it.copyTo(outputStream()) }
      }
    }
    assertEquals(CurrentAudio.lasting(file), lasting)
    assertNotEquals("not simply what was asked for", part.effectiveDurationMs, lasting)
  }

  @Test fun twoQuickTapsOnExportAreOneAndTheNameIsOfTheRightNote() {
    SideBySide(rule, app, { ShadowLooper.idleMainLooper(it, TimeUnit.MILLISECONDS) }).run {
      openBoth()
      open(model.store.save(NotebookDocument(info = NoteInfo(id = "altra", title = "Da esportare", folderId = NoteInfo.ROOT))))
      rule.runOnUiThread { model.close() }; settle()
      open(lesson)
      rule.runOnUiThread { model.startExport(listOf("altra")) }; settle()
      rule.runOnUiThread {
        assertEquals("Da esportare.md", model.prepareExport(NotebookFormat.MARKDOWN, false))
        assertNull(model.prepareExport(NotebookFormat.MARKDOWN, false))
      }
    }
  }

  // ---------- In ----------

  private fun <T> importing(name: String, bytes: ByteArray, check: (NotebookStore, () -> NotebookDocument) -> T): T {
    val store = NotebookStore(temp.newFolder())
    val files = NotebookFiles(app, store, NotebookMedia(app, store))
    val file = File(temp.newFolder(), name).apply { writeBytes(bytes) }
    return check(store) {
      runBlocking { files.prepare(Uri.fromFile(file), NoteInfo.ROOT) }.also { it.directory.deleteRecursively() }.documents.single()
    }
  }

  @Test fun aPlainTextChosenFromTheFilesBecomesANote() {
    importing("Spesa.txt", "Perch\u00e9 s\u00ec\r\n# 3 mele".toByteArray(Charsets.ISO_8859_1)) { _, note ->
      val read = note()
      assertEquals("Spesa", read.info.title)
      // It is not Markdown: what is written stays as it is.
      assertEquals("Perch\u00e9 s\u00ec\n# 3 mele", read.pages.single().text.value)
    }
    importing("Virgolette.txt", byteArrayOf(0x93.toByte(), 'S'.code.toByte(), 0xEC.toByte(), 0x94.toByte())) { _, note ->
      assertEquals("\u201cS\u00ec\u201d", note().pages.single().text.value)
    }
  }

  @Test fun aMarkdownOfAnOldWindowsKeepsItsAccents() {
    importing("Appunti.md", "# Citt\u00e0\n\n**Perch\u00e9**".toByteArray(Charsets.ISO_8859_1)) { _, note ->
      val text = note().pages.single().text
      assertTrue(text.value, "Citt\u00e0" in text.value && "Perch\u00e9" in text.value && "*" !in text.value)
    }
  }

  @Test fun aTextWhichIsTooLongIsRefusedAndNotCut() {
    for (name in listOf("libro.md", "libro.txt")) importing(name, "parola ".repeat(80_000).toByteArray()) { store, note ->
      assertThrows(ImportTextTooLong::class.java) { note() }
      assertTrue("$name leaves no half note", store.list().isEmpty())
    }
  }

  // ---------- Two versions ----------

  @Test fun whatThrowsAVersionAwayAsksOnceMore() {
    var visible by mutableStateOf(true)
    var gone by mutableStateOf(false)
    val chosen = mutableListOf<String>()
    val side = ConflictSideStats(revision = 1, paginated = true, pageCount = 1, wordCount = 2, strokeCount = 3, recordingCount = 0,
      updatedAt = 1_700_000_000_000L, locked = false)
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            ConflictResolutionSheet(visible, "Esame", { chosen += "mine" }, { chosen += "both" }, { chosen += "other" }, {},
              diff = ConflictDiffSummary(session = side, disk = side.takeUnless { gone }, diskMissing = gone))
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    fun back() { rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }; rule.waitForIdle() }
    for ((button, loss, answer) in listOf(Triple("qconflict:use_disk", R.string.qlottobl_conflict_lose_mine, "other"),
      Triple("qconflict:keep_local", R.string.qlottobl_conflict_lose_other, "mine"))) {
      rule.onNodeWithTag(button).performScrollTo().performClick()
      assertTrue("$button asks first: $chosen", chosen.isEmpty())
      rule.onNodeWithText(text(loss)).assertExists()
      back()
      rule.onNodeWithText(text(loss)).assertDoesNotExist()
      rule.onNodeWithTag(button).performScrollTo().performClick()
      rule.onNodeWithTag("qconflict:confirm").performClick()
      assertEquals(listOf(answer), chosen); chosen.clear()
      rule.runOnIdle { visible = false }; rule.waitForIdle(); rule.runOnIdle { visible = true }; rule.waitForIdle()
    }
    // The one which loses nothing does not ask.
    rule.onNodeWithTag("qconflict:keep_both").performScrollTo().performClick()
    assertEquals(listOf("both"), chosen); chosen.clear()

    rule.runOnIdle { gone = true }; rule.waitForIdle()
    rule.onNodeWithTag("qconflict:use_disk").assertDoesNotExist()
    rule.onNodeWithTag("qconflict:keep_local").assertDoesNotExist()
    rule.onNodeWithText(text(R.string.qlottobl_conflict_save_new)).performScrollTo().performClick()
    assertEquals(listOf("both"), chosen)
  }

  // ---------- Back from the trash ----------

  @Test fun aNoteBackFromTheTrashWithItsFolderIsFoundBySearch() {
    SideBySide(rule, app, { ShadowLooper.idleMainLooper(it, TimeUnit.MILLISECONDS) }).run {
      start()
      runBlocking { app.libraryPreferences.updateData { it.put("fisica", LibraryFolder("Fisica")) } }
      val note = model.store.save(NotebookDocument(info = NoteInfo(title = "Ottica", folderId = "fisica"),
        pages = listOf(NotePage(text = PageText("quarzo")))))
      fun found() = runBlocking { model.searchDetailed("quarzo").noteHits.map { it.noteId } }
      // Another one, or an index left without notes would be read again from the files.
      open(model.store.save(NotebookDocument(info = NoteInfo(title = "Altra"), pages = listOf(NotePage(text = PageText("feldspato"))))))
      rule.runOnUiThread { model.close() }; settle()
      until("indexed") { found() == listOf(note.info.id) }
      rule.runOnUiThread { model.deleteFolder("fisica") }; settle()
      until("gone") { found().isEmpty() }
      rule.runOnUiThread { model.manage(listOf(note.info.id), LibraryAction.Restore) }; settle()
      until("found again") { found() == listOf(note.info.id) }
    }
  }

  private fun until(what: () -> Boolean) = rule.waitUntil(10_000L) { ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS); what() }
}

/** A place chosen with the system picker, which has already made the file. */
internal class Shelf : ContentProvider() {
  val files: MutableMap<String, ByteArray> = java.util.concurrent.ConcurrentHashMap()
  var unknown = ""
  fun uri(name: String): Uri = DocumentsContract.buildDocumentUri(AUTHORITY, name)

  override fun onCreate() = true
  override fun getType(uri: Uri) = "text/markdown"
  override fun query(uri: Uri, columns: Array<String>?, where: String?, values: Array<String>?, order: String?) =
    files[uri.lastPathSegment]?.let { MatrixCursor(arrayOf(OpenableColumns.SIZE)).apply { addRow(arrayOf<Any>(if (uri.lastPathSegment == unknown) 0L else it.size.toLong())) } }

  override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
    val name = requireNotNull(uri.lastPathSegment)
    val file = File.createTempFile("shelf", null)
    if ('t' in mode) files[name] = ByteArray(0) else file.writeBytes(files.getValue(name))
    return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE, android.os.Handler(android.os.Looper.getMainLooper())) {
      files[name] = file.readBytes()
      file.delete()
    }
  }

  override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
    if (method != "android:deleteDocument") return null
    @Suppress("DEPRECATION") val uri = extras?.getParcelable<Uri>("uri")
    files.remove(uri?.lastPathSegment)
    return Bundle()
  }

  override fun insert(uri: Uri, values: ContentValues?) = null
  override fun delete(uri: Uri, where: String?, values: Array<String>?) = 0
  override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<String>?) = 0

  companion object { const val AUTHORITY = "com.altra.cartella" }
}
