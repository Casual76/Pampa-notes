package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.text.SpannableString
import android.text.style.StyleSpan
import android.view.DragEvent
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.createBitmap
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.backup.BackupArchive
import dev.pampa.pampanotes.core.backup.BackupCounts
import dev.pampa.pampanotes.core.backup.BackupManifest
import dev.pampa.pampanotes.core.db.FolderEntity
import dev.pampa.pampanotes.core.db.NoteEntity
import dev.pampa.pampanotes.core.db.PAMPA_DATABASE_VERSION
import dev.pampa.pampanotes.core.db.PampaDatabase
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.text.TextLinks
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.quaderno.aria.AriaFocus
import dev.pampa.pampanotes.quaderno.capture.FakePcm
import dev.pampa.pampanotes.quaderno.capture.MicPhase
import dev.pampa.pampanotes.quaderno.output.NotebookShare
import dev.pampa.pampanotes.quaderno.output.PreparedShare
import dev.pampa.pampanotes.quaderno.capture.NotebookCapture
import dev.pampa.pampanotes.quaderno.capture.notebookRecorder
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.NotebookPdf
import dev.pampa.pampanotes.quaderno.text.LinkStyleSpan
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.DragEventBuilder
import org.robolectric.shadows.ShadowLooper

/** Lotto AZ · Text, links and files from another app, through the Intent which really reaches the activity. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// ImageDecoder reads files on this SDK.
@Config(sdk = [34], application = Application::class, qualifiers = "it-w1220dp-h780dp-land-mdpi")
class OtherAppsTest {
  @get:Rule val rule = createEmptyComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val store = NotebookStore(File(app.filesDir, "quaderno"))
  private val other = Robolectric.buildContentProvider(OtherApp::class.java).create(OtherApp.AUTHORITY).get()
  private lateinit var controller: ActivityController<QuadernoActivity>
  private lateinit var model: QuadernoViewModel
  private val link = "https://it.wikipedia.org/wiki/Fotosintesi"

  @After fun close() {
    other.gate.countDown()
    if (::controller.isInitialized) runCatching { controller.close() }
    runBlocking { app.libraryPreferences.updateData { LibraryPreferences() } }
  }

  // ---------- Another app ----------

  private fun send(text: CharSequence? = null, vararg files: Uri, type: String = "text/plain", extras: Intent.() -> Unit = {}) =
    Intent(if (files.size > 1) Intent.ACTION_SEND_MULTIPLE else Intent.ACTION_SEND).apply {
      setClass(app, QuadernoActivity::class.java)
      this.type = type
      if (text != null) putExtra(Intent.EXTRA_TEXT, text)
      if (files.size > 1) putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(*files))
      else files.singleOrNull()?.let { putExtra(Intent.EXTRA_STREAM, it) }
      extras()
    }

  private fun view(file: Uri, type: String? = null) =
    Intent(Intent.ACTION_VIEW).setClass(app, QuadernoActivity::class.java).setDataAndType(file, type)

  private fun photo() = ByteArrayOutputStream().also { out ->
    createBitmap(240, 160).apply { eraseColor(Color.BLUE) }.compress(Bitmap.CompressFormat.PNG, 100, out)
  }.toByteArray()

  private fun samsung(words: String = "Onde", title: String = "Ottica"): ByteArray {
    val file = File.createTempFile("samsung", null, app.cacheDir)
    return try { syntheticSamsung(file, newId(), words, title); file.readBytes() } finally { file.delete() }
  }

  private fun portable(title: String = "Portata"): ByteArray {
    val file = File.createTempFile("portable", null, app.cacheDir)
    val directory = File(app.cacheDir, "altra-app").apply { deleteRecursively() }
    return try {
      val source = NotebookStore(directory)
      val note = source.save(NotebookDocument(info = NoteInfo(title = title), pages = listOf(NotePage(text = PageText("Da fuori")))))
      source.export(listOf(note.info.id), file)
      file.readBytes()
    } finally { file.delete(); directory.deleteRecursively() }
  }

  /** The backup made by the Pampa Notes of before. */
  private fun oldBackup(): ByteArray {
    val name = "pampa-di-prima.db"
    val file = File(app.cacheDir, "di-prima.zip")
    return try {
      runBlocking {
        val db = PampaDatabase.build(app, name)
        db.folders().upsertAll(listOf(FolderEntity("f", "Fisica", createdAt = 1, updatedAt = 1)))
        db.notes().upsertAll(listOf(NoteEntity("n", "f", "Lezione 7", "La luce", createdAt = 1, updatedAt = 2)))
        db.close()
        val database = app.getDatabasePath(name)
        val manifest = BackupManifest(createdAt = 9, app = "Pampa Notes 1.4.3", databaseVersion = PAMPA_DATABASE_VERSION, includesAudio = true,
          includesSources = true, databaseBytes = database.length(), counts = BackupCounts(folders = 1, notes = 1))
        file.outputStream().use { BackupArchive.write(it, manifest, database, emptyList(), emptyList()) }
      }
      file.readBytes()
    } finally { file.delete(); app.deleteDatabase(name) }
  }

  private fun voice(ms: Int = 1_000) = ByteBuffer.allocate(44 + ms * 32).order(ByteOrder.LITTLE_ENDIAN)
    .put("RIFF".encodeToByteArray()).putInt(36 + ms * 32).put("WAVEfmt ".encodeToByteArray()).putInt(16).putShort(1).putShort(1)
    .putInt(16000).putInt(32000).putShort(2).putShort(16).put("data".encodeToByteArray()).putInt(ms * 32).array()

  // ---------- Quaderno ----------

  private fun note(id: String, text: String = "", title: String = id, pages: List<NotePage>? = null, info: NoteInfo.() -> NoteInfo = { this }) =
    store.save(NotebookDocument(info = NoteInfo(id = id, title = title).info(), pages = pages ?: listOf(NotePage(text = PageText(text)))))

  /** A kind of document which this version does not know yet. */
  private fun futureNote(id: String) {
    val body = """{"kind":"whiteboard","payload":[1,2,3]}""".encodeToByteArray()
    val hash = MessageDigest.getInstance("SHA-256").digest(body).joinToString("") { "%02x".format(it) }
    ZipOutputStream(File(app.filesDir, "quaderno/$id.pn").outputStream()).use { zip ->
      for ((name, bytes) in listOf(
        "records/00000000.jsonl" to ("""{"info":{"id":"$id","title":"$id","folderId":"${NoteInfo.ROOT}","createdAt":1000,"updatedAt":2000,""" +
          """"pinned":false,"tags":[],"cover":null,"conversion":null,"kind":"whiteboard"},"revision":2,"content":"$hash"}""" + "\n").encodeToByteArray(),
        "blobs/$hash" to body,
        "pampa-note.json" to """{"format":"pampa-notes","version":2,"profile":"PRIVATE","notes":1,"blobs":1,"kind":"whiteboard"}""".encodeToByteArray(),
      )) { zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() }
    }
  }

  private fun start(intent: Intent = Intent(app, QuadernoActivity::class.java).setAction(Intent.ACTION_MAIN), open: String? = null) {
    controller = Robolectric.buildActivity(QuadernoActivity::class.java, intent).setup()
    rule.runOnUiThread { model = ViewModelProvider(controller.get())[QuadernoViewModel::class.java] }
    ready()
    if (open != null) { rule.runOnIdle { model.open(open) }; ready(); assertEquals(open, model.session!!.noteId) }
  }

  private fun tick() = ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS)
  private fun until(what: () -> Boolean) = rule.waitUntil(20_000L) { tick(); what() }

  private fun ready(message: String? = null) {
    until { !model.busy && model.session?.state?.value?.save != SaveState.SAVING }
    rule.waitForIdle()
    assertEquals(message, model.message)
  }

  private fun arrive(intent: Intent, message: String? = null) {
    rule.runOnIdle { controller.newIntent(intent) }
    ready(message)
  }

  private fun awayAndBack() { controller.pause().stop().restart().start().resume(); ready() }
  private fun sheetText() = rule.onNodeWithText(app.getString(R.string.qnav_share_title))
  private fun choose(target: String, message: String? = null) {
    rule.onNodeWithText(target).performClick()
    ready(message)
    rule.runOnIdle { model.dismissMessage() }
  }
  private fun newNote() = choose(app.getString(R.string.qnav_share_new_note_detail))
  private fun openNote(message: String? = null) = choose(app.getString(R.string.qnav_share_current_note), message)

  private val addedPhoto get() = app.resources.getQuantityString(R.plurals.qnav_share_added, 1, 1)
  private val page get() = model.session!!.state.value.page
  private fun canvas(): NotebookSheet {
    fun find(view: View): NotebookSheet? = view as? NotebookSheet
      ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { find(group.getChildAt(it)) } }
    return checkNotNull(find(controller.get().window.decorView))
  }
  private fun nothingLeftBehind() {
    assertTrue(File(app.cacheDir, "incoming-share").listFiles().isNullOrEmpty())
    if (model.preview == null) until { app.cacheDir.listFiles()!!.none { it.name.startsWith("quaderno-import-") } }
  }

  // ---------- 1 · Text ----------

  @Test fun aSentenceBecomesANewNoteWhichTakesItsTitleFromTheText() {
    start(send("La luce è un'onda\r\ne anche una particella\u0007"))
    sheetText().assertIsDisplayed()
    newNote()
    assertEquals("La luce è un'onda\ne anche una particella", page.text.value)
    val id = model.session!!.noteId
    rule.runOnIdle { model.close() }
    ready()
    val saved = store.load(id)
    assertEquals("La luce è un'onda", saved.info.title)
    assertEquals("La luce è un'onda\ne anche una particella", saved.pages.single().text.value)
    nothingLeftBehind()
  }

  @Test fun theSubjectIsTheTitleOfANewNoteOnly() {
    note("aperta", "Appunti")
    start(send("Un passo") { putExtra(Intent.EXTRA_SUBJECT, "Capitolo 3\nLa luce") })
    newNote()
    val fresh = model.session!!.noteId
    assertEquals("Capitolo 3 La luce", model.session!!.state.value.document.info.title)
    rule.runOnIdle { model.close() }; ready()
    assertEquals("Capitolo 3 La luce", store.load(fresh).info.title)
    rule.runOnIdle { model.open("aperta") }; ready()
    arrive(send("Un passo") { putExtra(Intent.EXTRA_SUBJECT, "Altro titolo") })
    openNote()
    assertEquals("aperta", model.session!!.state.value.document.info.title)
    assertEquals("Appunti\nUn passo", page.text.value)
  }

  @Test fun aLinkGoesAfterTheOpenNoteInOneUndoAndCanBeTouched() {
    note("aperta", "Appunti di biologia")
    start(open = "aperta")
    arrive(send(link))
    sheetText().assertIsDisplayed()
    assertEquals("nothing moves before the choice", "Appunti di biologia", page.text.value)
    openNote()
    assertEquals("Appunti di biologia\n$link", page.text.value)
    assertEquals(link, TextLinks.find(page.text.value).single().url)
    val shown = canvas().editor.text
    assertEquals(shown.toString(), page.text.value)
    assertEquals(link, shown.getSpans(0, shown.length, LinkStyleSpan::class.java).single().url)
    rule.runOnIdle { model.session!!.undo() }
    ready()
    assertEquals("Appunti di biologia", page.text.value)
    rule.runOnIdle { model.session!!.redo() }
    ready()
    assertEquals("Appunti di biologia\n$link", page.text.value)
    rule.runOnIdle { model.close() }; ready()
    assertEquals("Appunti di biologia\n$link", store.load("aperta").pages.single().text.value)
  }

  @Test fun aWordStillBeingTypedStaysBeforeWhatArrives() {
    note("aperta", "un ")
    start(open = "aperta")
    rule.onNodeWithContentDescription(app.getString(R.string.qtools_keyboard)).performScrollTo().performClick()
    rule.runOnIdle {
      val field = canvas().editor
      assertTrue(field.requestFocus())
      val input = checkNotNull(field.onCreateInputConnection(EditorInfo()))
      assertTrue(input.setSelection(3, 3))
      assertTrue(input.setComposingText("fiore", 1))
    }
    arrive(send("Da fuori"))
    openNote()
    assertEquals("un fiore\nDa fuori", page.text.value)
    rule.runOnIdle { model.session!!.undo() }; ready()
    assertEquals("un fiore", page.text.value)
  }

  @Test fun theOpenNoteIsSavedBeforeTheTextGoesIntoAnotherOne() {
    note("aperta", "un ")
    note("recente", "Già qui")
    start(open = "aperta")
    rule.runOnIdle { model.session!!.edit(page.copy(text = PageText("un fiore"))) }
    arrive(send("Da fuori"))
    choose("recente")
    assertEquals("recente", model.session!!.noteId)
    assertEquals("Già qui\nDa fuori", page.text.value)
    assertEquals("un fiore", store.load("aperta").pages.single().text.value)
    rule.runOnIdle { model.session!!.undo() }; ready()
    assertEquals("Già qui", page.text.value)
  }

  @Test fun theTextNeverLandsOnTheHandwriting() {
    val ink = PenStroke(points = InkPoints.Builder().apply { add(200f, 300f, 0); add(400f, 1_460f, 20) }.build())
    note("aperta", pages = listOf(NotePage(text = PageText("Titolo"), strokes = listOf(ink))))
    start(open = "aperta")
    arrive(send("Da fuori"))
    openNote()
    assertTrue(page.text.value.endsWith("Da fuori"))
    assertEquals(listOf(ink), page.strokes)
    rule.runOnIdle {
      val field = canvas().editor
      val line = field.layout.getLineForOffset(page.text.value.length)
      assertTrue("${field.layout.getLineTop(line)} ${field.totalPaddingTop} ${field.layout.height}", field.totalPaddingTop + field.layout.getLineTop(line) >= 1_460)
      // And the page is there, not at its beginning.
      val view = checkNotNull(canvas().transform)
      assertTrue("${view.readingPoint}", view.readingPoint.y > 700)
    }
    rule.runOnIdle { model.session!!.undo() }; ready()
    assertEquals("Titolo", page.text.value)
  }

  @Test fun aNoteInPagesGetsTheTextOnTheLastPageOrOnANewOneAfterAFullPage() {
    val full = NotePage(strokes = listOf(PenStroke(points = InkPoints.Builder().apply { add(200f, 1_500f, 0) }.build())))
    store.save(NotebookDocument(info = NoteInfo(id = "pagine", title = "pagine"), pages = listOf(NotePage(text = PageText("Uno")),
      NotePage(text = PageText("Due"))), paginated = true))
    store.save(NotebookDocument(info = NoteInfo(id = "piena", title = "piena"), pages = listOf(full), paginated = true))
    start(open = "pagine")
    arrive(send("Da fuori"))
    openNote()
    assertEquals(listOf("Uno", "Due\nDa fuori"), model.session!!.state.value.document.pages.map { it.text.value })
    assertEquals(1, model.session!!.state.value.index)
    arrive(send("Ancora"))
    choose("piena")
    assertEquals(listOf("", "Ancora"), model.session!!.state.value.document.pages.map { it.text.value })
    assertEquals(full.strokes, model.session!!.state.value.document.pages.first().strokes)
    rule.runOnIdle { model.session!!.undo() }; ready()
    assertEquals("the new page goes with its text", listOf(full.strokes), model.session!!.state.value.document.pages.map { it.strokes })
    rule.runOnIdle { model.session!!.redo() }; ready()
    assertEquals(listOf("", "Ancora"), model.session!!.state.value.document.pages.map { it.text.value })
  }

  /** Also into a note which was closed: it takes as many pages as it needs, and one Undo takes them all away. */
  @Test fun aLongTextGoesThroughItsPages() {
    val full = NotePage(strokes = listOf(PenStroke(points = InkPoints.Builder().apply { add(200f, 1_500f, 0) }.build())))
    store.save(NotebookDocument(info = NoteInfo(id = "piena", title = "piena"), pages = listOf(full), paginated = true))
    store.save(NotebookDocument(info = NoteInfo(id = "altra", title = "altra")))
    start(open = "altra")
    val body = (1..120).joinToString("\n") { "riga $it" }
    arrive(send(body))
    choose("piena")
    val pages = model.session!!.state.value.document.pages
    assertTrue("${pages.size}", pages.size in 4..6)
    assertEquals(body, pages.drop(1).joinToString("") { it.text.value })
    assertEquals("where it begins", 1, model.session!!.state.value.index)
    rule.runOnIdle { model.session!!.undo() }; ready()
    assertEquals(1, model.session!!.state.value.document.pages.size)
  }

  /** Shared, then back to the browser for another one, and only then a choice: the first used to disappear. */
  @Test fun twoSharesInARowGoTogether() {
    start(send("Primo") { putExtra(Intent.EXTRA_SUBJECT, "Capitolo") })
    arrive(send("Secondo", other.offer("sole.png", "image/png", photo()), type = "image/png") { putExtra(Intent.EXTRA_SUBJECT, "Altro") })
    rule.onNodeWithText(app.getString(R.string.qnav_share_together), substring = true).assertIsDisplayed()
    arrive(send(null, other.offer("luna.png", "image/png", photo()), type = "image/png"))
    assertEquals(2, model.incomingShare!!.files.size)
    assertTrue(model.incomingShare!!.files.all { it.isFile })
    choose(app.getString(R.string.qnav_share_new_note_detail), app.resources.getQuantityString(R.plurals.qnav_share_added, 2, 2))
    // Each photo has a line of its own, after the words.
    assertEquals("Primo\nSecondo", page.text.value.trimEnd('\n'))
    assertEquals(2, page.images.size)
    assertEquals("Capitolo", model.session!!.state.value.document.info.title)
    nothingLeftBehind()
  }

  @Test fun theSameThingSharedAgainComesInOnce() {
    start(send("Primo", other.offer("sole.png", "image/png", photo()), type = "image/png"))
    arrive(send("Primo", other.offer("sole.png", "image/png", photo()), type = "image/png"))
    assertFalse(model.incomingShare!!.together)
    assertEquals(1, model.incomingShare!!.files.size)
    assertTrue(model.incomingShare!!.files.single().isFile)
    choose(app.getString(R.string.qnav_share_new_note_detail), addedPhoto)
    assertEquals("Primo", page.text.value.trimEnd('\n'))
    assertEquals(1, page.images.size)
    nothingLeftBehind()
  }

  /** The photo has its place all the same, as when the text is too long by itself. */
  @Test fun twoSharesWhichAreTooLongTogetherLeaveTheFirst() {
    start(send("a".repeat(60_000)))
    arrive(send("b".repeat(60_000), other.offer("sole.png", "image/png", photo()), type = "image/png"),
      app.getString(R.string.qnav_share_text_long))
    assertEquals("a".repeat(60_000), model.incomingShare!!.text!!.value)
    assertEquals("the photo is not lost in silence", 1, model.incomingShare!!.files.size)
    rule.runOnIdle { model.dismissMessage() }
    arrive(send("c".repeat(60_000)), app.getString(R.string.qnav_share_text_long))
    assertEquals("a".repeat(60_000), model.incomingShare!!.text!!.value)
    assertTrue(model.incomingShare!!.files.single().isFile)
    rule.runOnIdle { model.dismissMessage(); model.dismissIncomingShare() }; ready()
    nothingLeftBehind()
  }

  /** A disk which takes its time to move a photo. */
  private class SlowPhoto(path: String, val asked: CountDownLatch, val go: CountDownLatch) : File(path) {
    override fun renameTo(dest: File): Boolean { asked.countDown(); go.await(20, TimeUnit.SECONDS); return super.renameTo(dest) }
  }

  @Test fun aShareSentAwayDoesNotComeBackWithTheNextOne() {
    start(send("Primo", other.offer("sole.png", "image/png", photo()), type = "image/png"))
    val first = model.incomingShare!!
    val asked = CountDownLatch(1); val go = CountDownLatch(1)
    val set = QuadernoViewModel::class.java.getDeclaredMethod("setIncomingShare", IncomingPhotoShare::class.java).apply { isAccessible = true }
    // Two files with the same path are equal: without the null the state would keep the first ones.
    rule.runOnIdle { set.invoke(model, null); set.invoke(model, first.copy(files = first.files.map { SlowPhoto(it.path, asked, go) })) }
    try {
      rule.runOnIdle { controller.newIntent(send("Secondo")) }
      until { asked.count == 0L }
      rule.runOnUiThread { model.dismissIncomingShare() }
    } finally { go.countDown() }
    ready()
    assertEquals("Secondo", model.incomingShare!!.text!!.value)
    assertEquals(0, model.incomingShare!!.files.size)
    assertFalse(model.incomingShare!!.together)
    newNote()
    assertEquals("Secondo", page.text.value)
    nothingLeftBehind()
  }

  /** In the sheet of Android it would be a choice which always ends with a refusal. */
  @Test fun quadernoDoesNotOfferItselfForItsOwnFiles() {
    val file = File(app.cacheDir, "quaderno-share/Lezione.pn").apply { parentFile!!.mkdirs(); writeText("x") }
    try {
      val chooser = NotebookShare.buildChooserIntent(app, PreparedShare(file, "application/octet-stream", "Lezione"), "Condividi")
      val excluded = chooser.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS)!!.single()
      assertEquals(ComponentName(app, QuadernoActivity::class.java), excluded)
    } finally { file.delete() }
  }

  @Test fun formattedTextKeepsItsStyle() {
    start(send(SpannableString("La luce").apply { setSpan(StyleSpan(Typeface.BOLD), 3, 7, 0) }))
    newNote()
    assertEquals("La luce", page.text.value)
    assertTrue(page.text.spans.single { it.style.bold == true }.let { page.text.value.substring(it.start, it.end) } == "luce")
  }

  @Test fun tooMuchTextIsTurnedDownAloudAndNotCut() {
    note("aperta", "Appunti")
    start(open = "aperta")
    arrive(send("a".repeat(100_001)), app.getString(R.string.qnav_share_text_long))
    assertNull(model.incomingShare)
    assertEquals("Appunti", page.text.value)
    rule.runOnIdle { model.dismissMessage() }
    arrive(send("a".repeat(100_000)))
    openNote()
    assertEquals("Appunti".length + 1 + 100_000, page.text.value.length)
  }

  @Test fun brokenOrEmptyTextDoesNotReachANote() {
    start()
    for (empty in listOf("", " \n\t ", "\u0000\u0007", "\uFEFF")) {
      arrive(send(empty), app.getString(R.string.qnav_share_unsupported))
      assertNull(model.incomingShare)
      rule.runOnIdle { model.dismissMessage() }
    }
    arrive(send("\uD83D rotto \uDE00 e intero \uD83D\uDE00"))
    newNote()
    assertTrue(page.text.value, page.text.value.endsWith("e intero \uD83D\uDE00"))
    assertTrue(Charsets.UTF_8.newEncoder().canEncode(page.text.value))
  }

  // ---------- Protections ----------

  @Test fun protectedTrashedUnfiledAndUnknownNotesAreNeitherShownNorTouched() {
    runBlocking {
      app.libraryPreferences.updateData {
        LibraryPreferences().copy(folders = mapOf("del" to LibraryFolder("Buttata", trashedAt = 100L),
          "rec" to LibraryFolder("Orfana", reconstructed = true)))
      }
    }
    note("libera", "Qui sì")
    note("segreta", "Qui no") { copy(locked = true) }
    note("cestino", "Qui no") { copy(trashedAt = 10L) }
    // With its folder: one which had stayed alive in there would have brought it back (Lotto DC).
    note("buttata", "Qui no") { copy(folderId = "del", trashedAt = 100L) }
    note("orfana", "Qui no") { copy(folderId = "rec") }
    futureNote("lavagna")
    val closed = listOf("segreta", "cestino", "buttata", "orfana", "lavagna")
    val before = closed.associateWith { File(app.filesDir, "quaderno/$it.pn").readBytes() }
    start(send("Da fuori"))
    sheetText().assertIsDisplayed()
    assertEquals(listOf("libera"), model.incomingShare!!.targets.map { it.id })
    for (id in closed) {
      // Not on the list, and turned down if asked for anyway.
      arrive(send("Da fuori"))
      rule.runOnIdle { model.applyIncomingShareToNote(id) }
      until { !model.busy }
      assertNotNull(id, model.message)
      assertNull(id, model.session)
      rule.runOnIdle { model.dismissMessage(); model.dismissIncomingShare() }
      assertArrayEquals(id, before[id], File(app.filesDir, "quaderno/$id.pn").readBytes())
    }
  }

  @Test fun whatArrivesOverACoveredNoteGoesElsewhere() {
    note("segreta", "Password")
    start(open = "segreta")
    rule.runOnIdle { model.toggleActiveNoteLock { _, _ -> NoteAuthOutcome.SUCCESS } }
    ready()
    awayAndBack()
    assertTrue(model.relocked)
    arrive(send("Da fuori"))
    rule.onNodeWithText(app.getString(R.string.qnav_share_current_note)).assertDoesNotExist()
    rule.runOnIdle { model.applyIncomingShareToNote("segreta") }
    ready(app.getString(R.string.qlock_action_blocked))
    rule.runOnIdle { model.dismissMessage() }
    newNote()
    assertEquals("Da fuori", page.text.value)
    assertNotEquals("segreta", model.session!!.noteId)
    store.load("segreta").let { assertTrue(it.info.locked); assertEquals("Password", it.pages.single().text.value) }
    // A file which is imported does not show it either.
    rule.runOnIdle { model.close() }; ready()
    rule.runOnIdle { model.open("segreta", { _, _ -> NoteAuthOutcome.SUCCESS }) }; ready()
    awayAndBack()
    arrive(send(null, other.offer("a.sdocx", "application/sdoc", samsung()), type = "application/sdoc"))
    assertNull(model.session)
    assertEquals(IncomingKind.SAMSUNG, model.preview?.kind)
    assertEquals("Password", store.load("segreta").pages.single().text.value)
  }

  /** Two versions of the open note wait for a choice: what arrives does not enter, and does not get lost either. */
  @Test fun aNoteInConflictKeepsItsTwoVersionsAndTheTextWaits() {
    note("aperta", "Appunti")
    note("recente", "Già qui")
    start(open = "aperta")
    store.load("aperta").let { store.save(it.copy(pages = listOf(NotePage(text = PageText("Da un altro dispositivo"))))) }
    rule.runOnIdle { model.session!!.edit(page.copy(text = PageText("Appunti di qui"))) }
    until { model.session!!.state.value.save == SaveState.CONFLICT }
    rule.runOnIdle { model.dismissMessage() }
    rule.runOnIdle { controller.newIntent(send("Da fuori")) }
    until { model.incomingShare != null && !model.busy }
    assertNull(model.incomingShare!!.openNote)
    for (choice in listOf({ model.applyIncomingShareToNote("aperta") }, { model.applyIncomingShareToNote("recente") },
      { model.applyIncomingShareToNewNote() })) {
      rule.runOnIdle { choice() }
      until { !model.busy }
      assertNotNull(model.message)
      assertNotNull("the text still waits", model.incomingShare)
      rule.runOnIdle { model.dismissMessage() }
    }
    assertEquals("aperta", model.session!!.noteId)
    assertEquals("Appunti di qui", page.text.value)
    assertEquals("Da un altro dispositivo", store.load("aperta").pages.single().text.value)
    assertEquals("Già qui", store.load("recente").pages.single().text.value)
    assertEquals(2, store.catalog().notes.size)
  }

  @Test fun aRecordingGoesOnWhateverArrives() {
    note("aperta", "Lezione")
    note("recente", "Già qui")
    start(open = "aperta")
    val session = model.session!!
    val part = "dal-vivo"
    val mic = FakePcm()
    val directory = File(app.filesDir, "voice-drafts").apply { mkdirs() }
    assertTrue(session.reserveRecording(CaptureDraft(partId = part, title = "Lezione")))
    ready()
    val started = CoroutineScope(Dispatchers.IO).async {
      notebookRecorder.start(part, File(directory, "$part.wav"), app.filesDir, { true }, { it.confirm {} }) { mic }
    }
    fun recording() = assertEquals(MicPhase.RECORDING, NotebookCapture.state.value.phase)
    try {
      until { NotebookCapture.state.value.phase == MicPhase.RECORDING }
      mic.send(ShortArray(320))
      until { started.isCompleted && NotebookCapture.elapsedMs() >= 20L }
      val busy = app.getString(R.string.qn_record_block)
      for (file in listOf(other.offer("a.sdocx", "application/sdoc", samsung()), other.offer("a.pn", null, portable()))) {
        arrive(view(file, "application/octet-stream"), busy)
        assertSame(session, model.session); assertNull(model.preview); recording()
        rule.runOnIdle { model.dismissMessage() }
      }
      arrive(send("Da fuori"))
      rule.onNodeWithText("recente").performClick()
      ready(busy)
      assertSame(session, model.session); recording()
      assertNotNull("the text still waits for a place", model.incomingShare)
      rule.runOnIdle { model.dismissMessage() }
      openNote()
      assertEquals("Lezione\nDa fuori", page.text.value)
      assertSame(session, model.session); recording()
    } finally {
      NotebookCapture.finish(part)
    }
    until { NotebookCapture.state.value.phase == MicPhase.IDLE }
  }

  @Test fun aFileWaitsForTheStrokeUnderThePen() {
    note("aperta", "Appunti")
    start(open = "aperta")
    val sheet = canvas()
    fun pen(action: Int, x: Float, y: Float) = rule.runOnUiThread {
      val props = MotionEvent.PointerProperties().apply { id = 4; toolType = MotionEvent.TOOL_TYPE_STYLUS }
      val at = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = .6f }
      val event = MotionEvent.obtain(100, 110, action, 1, arrayOf(props), arrayOf(at), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
      try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
    }
    pen(MotionEvent.ACTION_DOWN, 300f, 300f)
    pen(MotionEvent.ACTION_MOVE, 340f, 330f)
    assertTrue(sheet.marking)
    rule.runOnIdle { controller.newIntent(view(other.offer("a.sdocx", "application/sdoc", samsung()), "application/sdoc")) }
    repeat(200) { tick(); Thread.sleep(2) }
    assertEquals("aperta", model.session?.noteId)
    assertNull(model.preview)
    pen(MotionEvent.ACTION_MOVE, 380f, 360f)
    pen(MotionEvent.ACTION_UP, 380f, 360f)
    until { model.preview != null }
    ready()
    assertNull(model.session)
    assertEquals(3, store.load("aperta").pages.single().strokes.single().points.size)
  }

  // ---------- 2, 3 · Files ----------

  /** What the picker shows: a preview, or the note itself where there is nothing to ask. */
  private fun shown(): List<Any?> {
    val preview = model.preview
    val notes = preview?.documents ?: listOf(checkNotNull(model.session).state.value.document)
    return listOf(preview?.kind, preview?.legacyWarnings, notes.map { it.info.title }, notes.map { note -> note.pages.map { it.text.value } },
      notes.map { it.recordings.size })
  }

  @Test fun aFileFromAnotherAppGoesWhereThePickerTakesIt() {
    note("aperta", "Appunti")
    start()
    val files = listOf(
      Triple("Ottica.sdocx", "application/sdoc", samsung()) to IncomingKind.SAMSUNG,
      Triple("Portata.pn", "application/octet-stream", portable()) to null,
      Triple("Lezione.wav", "audio/x-wav", voice()) to IncomingKind.VOICE,
      Triple("Schema.md", "application/octet-stream", "# Titolo\n\nTesto".encodeToByteArray()) to null,
    )
    for ((file, kind) in files) {
      val uri = other.offer(file.first, file.second, file.third)
      fun leave() { rule.runOnIdle { model.cancelImport(); if (model.session != null) model.close() }; ready() }
      rule.runOnIdle { model.chooseMany(listOf(uri)) }
      ready()
      val picked = shown()
      assertEquals(file.first, kind, picked.first())
      leave()
      for (intent in listOf(send(null, uri, type = file.second), view(uri, file.second), view(uri, "application/octet-stream"))) {
        rule.runOnIdle { model.open("aperta") }; ready()
        val before = store.catalog().notes.size
        arrive(intent)
        assertEquals("${file.first} ${intent.action}", picked, shown())
        assertNotEquals("aperta", model.session?.noteId)
        assertNull(model.incomingShare)
        assertEquals("a preview saves nothing", if (kind == null) 1 else 0, store.catalog().notes.size - before)
        leave()
      }
    }
    assertEquals("Appunti", store.load("aperta").pages.single().text.value)
    nothingLeftBehind()
  }

  @Test fun theConfirmedFileBecomesANote() {
    note("aperta", "Appunti")
    start(open = "aperta")
    rule.runOnIdle { model.session!!.edit(page.copy(text = PageText("Appunti nuovi"))) }
    arrive(view(other.offer("Ottica.sdocx", "application/octet-stream", samsung("Onde e luce")), "application/octet-stream"))
    assertEquals("Appunti nuovi", store.load("aperta").pages.single().text.value)
    rule.onNodeWithText(app.getString(R.string.qn_copy)).performClick()
    ready()
    assertEquals("Onde e luce", page.text.value.trim())
    assertEquals(2, store.catalog().notes.size)
  }

  @Test fun severalFilesAreReviewedTogetherAndTheOnesWhichFailAreNamed() {
    start(send(null, other.offer("Ottica.sdocx", "application/sdoc", samsung()), other.offer("Portata.pn", null, portable()),
      other.offer("sole.png", "image/png", photo()), other.offer("tesi.doc", "application/msword", ByteArray(300) { 1 }), type = "*/*"))
    val group = requireNotNull(model.batch)
    assertEquals(setOf("Ottica", "Portata", "sole"), group.notes.mapTo(hashSetOf()) { it.title })
    assertEquals(listOf("tesi"), group.failures.map { it.name })
    assertTrue("nothing is saved before the answer", store.catalog().notes.isEmpty())
    assertNull(model.incomingShare)
    nothingLeftBehind()
  }

  @Test fun aFailedFileDoesNotCloseTheOpenNote() {
    note("aperta", "Appunti")
    start(open = "aperta")
    val broken = samsung().copyOf(200)
    rule.runOnIdle { controller.newIntent(view(other.offer("rotto.sdocx", "application/sdoc", broken), "application/sdoc")) }
    until { !model.busy }
    assertNotNull(model.message)
    assertEquals("aperta", model.session?.noteId)
    assertNull(model.preview)
  }

  /** The app of before did not know its own backup when it was opened from the files of the device. */
  @Test fun theBackupOfTheAppOfBeforeSaysWhatIsInsideAndComesOnlyWhenAsked() {
    val backup = oldBackup()
    start()
    fun offered(type: String) = other.offer("Pampa Notes 2026-12-27.zip", type, backup)
    for (intent in listOf(view(offered("application/zip"), "application/zip"), view(offered("application/octet-stream"), "application/octet-stream"),
      send(null, offered("application/zip"), type = "application/zip"))) {
      arrive(intent)
      assertEquals(1, model.oldLibrary!!.second.counts(true).fresh)
      assertTrue("nothing comes by looking", store.catalog().notes.isEmpty())
      rule.onNodeWithText(app.getString(R.string.qlottocu_title)).assertIsDisplayed()
      rule.runOnIdle { model.closeOldLibrary() }
      ready()
    }
    arrive(view(offered("application/zip"), "application/zip"))
    rule.runOnIdle { model.bringOldLibrary(audio = true) }
    ready()
    assertEquals("Lezione 7", store.catalog().notes.single().title)
    rule.runOnIdle { model.closeOldLibraryResult() }
    nothingLeftBehind()
  }

  @Test fun openWithAlsoTakesPhotosAndTextAndDoesNotBelieveTheDeclaredType() {
    note("aperta", "Appunti")
    start(open = "aperta")
    arrive(view(other.offer("sole.png", "application/octet-stream", photo()), "application/octet-stream"))
    openNote(addedPhoto)
    assertEquals(1, page.images.size)
    arrive(view(other.offer("promemoria.txt", "application/octet-stream", "Perché sì\r\nfine".toByteArray(Charsets.ISO_8859_1)), "text/plain"))
    openNote()
    assertEquals("Appunti\nPerché sì\nfine", page.text.value.replace("\n+".toRegex(), "\n"))
    // The bytes of an archive count more than its type.
    arrive(view(other.offer("foto.jpg", "image/jpeg", samsung()), "image/jpeg"))
    assertEquals(IncomingKind.SAMSUNG, model.preview?.kind)
    rule.runOnIdle { model.cancelImport(); model.open("aperta") }; ready()
    val before = page
    for ((name, type) in listOf("finto.pdf" to "application/pdf", "finta.png" to "image/png", "programma.bin" to "text/plain")) {
      arrive(view(other.offer(name, type, ByteArray(400) { (it % 7).toByte() }), type), app.getString(R.string.qnav_share_unsupported))
      assertEquals(before, page); assertNull(model.incomingShare)
      rule.runOnIdle { model.dismissMessage() }
    }
    nothingLeftBehind()
  }

  @Test fun aTextFileNamesTheNewNote() {
    start(view(other.offer("Promemoria.txt", "text/plain", "Latte".encodeToByteArray()), "text/plain"))
    newNote()
    assertEquals("Promemoria", model.session!!.state.value.document.info.title)
    assertEquals("Latte", page.text.value)
  }

  // ---------- 4 · Text dragged from another window ----------

  /** From the edge of the window to [at], in points of the page which is there. */
  private fun drop(clip: ClipData, at: SheetPoint, index: Int = 0, inside: Any? = null): Boolean = rule.runOnIdle<Boolean> {
    val sheet = canvas()
    val corner = IntArray(2).also(sheet::getLocationInWindow)
    val point = sheet.pageToScreen(at, sheet.strip.slots[index])
    fun event(action: Int) = DragEventBuilder.newBuilder().setAction(action).setX(corner[0] + point.x.toFloat())
      .setY(corner[1] + point.y.toFloat()).setClipDescription(clip.description).setLocalState(inside)
      .apply { if (action == DragEvent.ACTION_DROP) setClipData(clip) }.build()
    val window = controller.get().window.decorView
    window.dispatchDragEvent(event(DragEvent.ACTION_DRAG_STARTED))
    window.dispatchDragEvent(event(DragEvent.ACTION_DRAG_LOCATION))
    window.dispatchDragEvent(event(DragEvent.ACTION_DROP)).also { window.dispatchDragEvent(event(DragEvent.ACTION_DRAG_ENDED)) }
  }.also { rule.waitForIdle() }

  private fun words(text: String) = ClipData.newPlainText("", text)

  @Test fun draggedTextEntersWhereItFallsInOneUndo() {
    val ink = PenStroke(points = InkPoints.Builder().apply { add(200f, 300f, 0); add(400f, 340f, 20) }.build())
    note("aperta", pages = listOf(NotePage(text = PageText("Primo\nSecondo"), strokes = listOf(ink))))
    start(open = "aperta")
    fun line(offset: Int) = canvas().editor.run { totalPaddingTop + layout.getLineTop(layout.getLineForOffset(offset)) }
    // Past the end of the first line: after its last word.
    assertTrue(drop(words(" e mezzo"), SheetPoint(700.0, line(0) + 12.0)))
    assertEquals("Primo e mezzo\nSecondo", page.text.value)
    // On the empty paper: it stays at that height.
    assertTrue(drop(words(link), SheetPoint(300.0, 560.0)))
    assertTrue(page.text.value.startsWith("Primo e mezzo\nSecondo\n"))
    assertTrue(page.text.value.endsWith(link))
    assertEquals(link, TextLinks.find(page.text.value).single().url)
    assertEquals(560f, line(page.text.value.length).toFloat(), 6f)
    assertEquals(listOf(ink), page.strokes)
    assertEquals(page.text.value, canvas().editor.text.toString())
    rule.runOnIdle { model.session!!.undo() }; ready()
    assertEquals("Primo e mezzo\nSecondo", page.text.value)
    rule.runOnIdle { model.session!!.undo() }; ready()
    assertEquals("Primo\nSecondo", page.text.value)
    rule.runOnIdle { model.close() }; ready()
  }

  @Test fun draggedTextGoesToThePageItFallsOn() {
    store.save(NotebookDocument(info = NoteInfo(id = "pagine", title = "pagine"), paginated = true,
      pages = listOf(NotePage(height = 300f, text = PageText("Uno")), NotePage(height = 300f, text = PageText("Due")))))
    start(open = "pagine")
    assertEquals(0, model.session!!.state.value.index)
    assertTrue(drop(words("Da fuori"), SheetPoint(300.0, 160.0), index = 1))
    ready()
    val pages = model.session!!.state.value.document.pages.map { it.text.value }
    assertEquals("Uno", pages[0])
    assertTrue(pages[1], pages[1].startsWith("Due\n") && pages[1].endsWith("Da fuori"))
    rule.runOnIdle { model.session!!.undo() }; ready()
    assertEquals(listOf("Uno", "Due"), model.session!!.state.value.document.pages.map { it.text.value })
  }

  @Test fun draggedTextStaysOutWhereItHasNoPlace() {
    note("aperta", "Appunti")
    start(open = "aperta")
    val at = SheetPoint(300.0, 500.0)
    assertFalse("too long", drop(words("a".repeat(100_001)), at))
    assertEquals(app.getString(R.string.qnav_share_text_long), model.message)
    rule.runOnIdle { model.dismissMessage() }
    assertFalse("blank", drop(words(" \u0000 "), at))
    drop(ClipData.newRawUri("", Uri.parse("content://$link/1")), at)
    ready(app.getString(R.string.qnav_share_unsupported))
    assertEquals("an address of this device is not a text", "Appunti", page.text.value)
    rule.runOnIdle { model.dismissMessage() }
    // Aria has a field of its own.
    rule.runOnIdle { model.ariaFromPage(AriaFocus(page.id, null, null, null)) }
    until { model.aria.state.value != null }; rule.waitForIdle()
    drop(words("Da fuori"), at)
    assertEquals("Appunti", page.text.value)
    rule.runOnIdle { model.aria.dismiss() }; until { model.aria.state.value == null }; rule.waitForIdle()
    canvas().readingOnly = true
    assertFalse("reading", drop(words("Da fuori"), at))
    canvas().readingOnly = false
    assertEquals("Appunti", page.text.value)
    assertTrue(drop(words("Da fuori"), at))
    assertTrue(page.text.value.endsWith("Da fuori"))
  }

  // ---------- 4b · Files dragged from another window ----------

  private fun clip(type: String, vararg files: Uri) =
    ClipData(ClipDescription("", arrayOf(type)), ClipData.Item(files.first())).apply { files.drop(1).forEach { addItem(ClipData.Item(it)) } }

  /** On the window, away from any sheet: null for a drag which nobody there wants. */
  private fun dropOnWindow(clip: ClipData, inside: Any? = null, above: () -> Unit = {}): Boolean {
    val window = controller.get().window.decorView
    fun send(action: Int) = rule.runOnIdle<Boolean> {
      window.dispatchDragEvent(DragEventBuilder.newBuilder().setAction(action).setX(window.width / 2f).setY(window.height / 2f)
        .setClipDescription(clip.description).setLocalState(inside).apply { if (action == DragEvent.ACTION_DROP) setClipData(clip) }.build())
    }
    send(DragEvent.ACTION_DRAG_STARTED); send(DragEvent.ACTION_DRAG_ENTERED); send(DragEvent.ACTION_DRAG_LOCATION)
    rule.waitForIdle(); above()
    return send(DragEvent.ACTION_DROP).also { send(DragEvent.ACTION_DRAG_ENDED); rule.waitForIdle() }
  }

  @Test fun aFileDraggedOnANoteAsksWhatASharedOneAsks() {
    note("aperta", "Appunti")
    start()
    val files = listOf(Triple("Ottica.sdocx", "application/sdoc", samsung()), Triple("Portata.pn", "application/octet-stream", portable()),
      Triple("Lezione.wav", "audio/x-wav", voice()))
    for ((name, type, bytes) in files) for (reading in listOf(false, true)) {
      rule.runOnIdle { model.open("aperta") }; ready()
      canvas().readingOnly = reading
      assertTrue("$name reading=$reading", drop(clip(type, other.offer(name, type, bytes)), SheetPoint(300.0, 300.0)))
      ready()
      assertNotEquals("aperta", model.session?.noteId)
      assertTrue(name, model.preview != null || model.session != null)
      rule.runOnIdle { model.cancelImport(); if (model.session != null) model.close() }; ready()
    }
    assertEquals("Appunti", store.load("aperta").pages.single().text.value)
    nothingLeftBehind()
  }

  @Test fun severalPhotosDroppedOnANoteAskWhereAndCanEnterIt() {
    note("aperta", "Appunti")
    start(open = "aperta")
    val photos = Array(2) { other.offer("sole$it.png", "image/png", photo()) }
    assertTrue(drop(clip("image/png", *photos), SheetPoint(300.0, 500.0)))
    ready()
    sheetText().assertExists()
    openNote(app.resources.getQuantityString(R.plurals.qnav_share_added, 2, 2))
    assertEquals(2, page.images.size)
    nothingLeftBehind()
  }

  @Test fun theLibraryTakesWordsPhotosAndFiles() {
    start()
    assertTrue(dropOnWindow(words("Una frase")) { rule.onNodeWithTag("qdrop:above").assertExists() })
    rule.onNodeWithTag("qdrop:above").assertDoesNotExist()
    ready(); sheetText().assertExists()
    newNote()
    assertEquals("Una frase", page.text.value)
    rule.runOnIdle { model.close() }; ready()

    assertTrue(dropOnWindow(clip("image/png", other.offer("sole.png", "image/png", photo())))); ready()
    sheetText().assertExists()
    rule.runOnIdle { model.dismissIncomingShare() }; ready()

    assertTrue(dropOnWindow(clip("application/sdoc", other.offer("Ottica.sdocx", "application/sdoc", samsung())))); ready()
    assertNotNull(model.preview)
    rule.runOnIdle { model.cancelImport() }; ready()
    nothingLeftBehind()
  }

  @Test fun whatMovesInsideQuadernoOrIsNoFileIsLeftAlone() {
    note("aperta", "Appunti")
    start()
    val file = clip("application/sdoc", other.offer("Ottica.sdocx", "application/sdoc", samsung()))
    assertFalse("from this window", dropOnWindow(file, inside = Any()) { rule.onNodeWithTag("qdrop:above").assertDoesNotExist() })
    ready(); assertNull(model.preview)
    // Over an open note a sentence belongs to its sheet, and to nobody else.
    rule.runOnIdle { model.open("aperta") }; ready()
    canvas().readingOnly = true
    assertFalse(drop(words("Da fuori"), SheetPoint(300.0, 500.0)))
    ready(); assertNull(model.incomingShare)
    assertEquals("Appunti", page.text.value)
  }

  @Test fun thePermissionIsGivenBackOnceWhateverHappens() {
    start()
    var given = 0
    fun receive(vararg files: Uri, message: String? = null) {
      given = 0
      rule.runOnIdle { model.receiveShare(SharedContent(files.toList(), release = { given++ })) }
      ready(message)
      assertEquals(1, given)
      rule.runOnIdle { model.dismissMessage(); model.cancelImport(); model.dismissIncomingShare() }; ready()
    }
    receive(other.offer("sole.png", "image/png", photo()))
    receive(other.offer("Ottica.sdocx", "application/sdoc", samsung()))
    receive(other.offer("rotto.sdocx", "application/sdoc", samsung().copyOf(200)), message = app.getString(R.string.qn_import_failed))
    receive(Uri.parse("file:///data/local/tmp/a.pdf"), message = app.getString(R.string.qnav_share_unsupported))
  }

  // ---------- 5 · Several things together ----------

  @Test fun whatCannotBeReceivedIsCountedAndTheRestEnters() {
    start(send("Guarda $link", other.offer("sole.png", "image/png", photo()), other.offer("tesi.docx", "application/msword", ByteArray(300) { 1 }),
      other.offer("nota.txt", "text/plain", "Terzo".encodeToByteArray()), Uri.parse("file:///data/data/segreto"), type = "*/*"))
    rule.onNodeWithText(app.resources.getQuantityString(R.plurals.qnav_share_skipped, 2, 2)).assertIsDisplayed()
    choose(app.getString(R.string.qnav_share_new_note_detail), addedPhoto)
    assertTrue(page.text.value, page.text.value.startsWith("Guarda $link\nTerzo"))
    val image = page.images.single()
    assertTrue("the photo comes after the words", page.text.figures.single { it.imageId == image.id }.offset >= "Guarda $link\nTerzo".length)
    nothingLeftBehind()
  }

  @Test fun theTextWhichComesWithAnImportedFileIsNotLostInSilence() {
    start()
    arrive(send("Ecco la lezione", other.offer("Ottica.sdocx", "application/sdoc", samsung()), type = "application/sdoc"),
      app.getString(R.string.qnav_share_text_left))
    assertEquals(IncomingKind.SAMSUNG, model.preview?.kind)
  }

  @Test fun aPdfBecomesANoteAndWhatComesWithItStillAsks() {
    note("aperta", "Appunti")
    start(open = "aperta")
    // The pages of a PDF are not drawn in these tests.
    QuadernoViewModel::class.java.getDeclaredField("media").apply { isAccessible = true }
      .set(model, NotebookMedia(app, model.store, { _, _ -> TwoPages() }))
    val pdf = other.offer("Dispensa.pdf", "application/octet-stream", "%PDF-1.4\n1 0 obj\n<<>>\nendobj\n%%EOF\n".encodeToByteArray())
    arrive(send("Da leggere", pdf, other.offer("sole.png", "image/png", photo()), type = "*/*"))
    assertEquals("the open note stays", "aperta", model.session!!.noteId)
    assertEquals(setOf("aperta", "Dispensa"), store.catalog().notes.mapTo(hashSetOf()) { it.title })
    assertEquals(store.catalog().notes.single { it.title == "Dispensa" }.id, model.addedPdf)
    openNote(addedPhoto)
    assertTrue(page.text.value, page.text.value.startsWith("Appunti\nDa leggere"))
    assertEquals(1, page.images.size)
    arrive(view(pdf, "application/pdf"))
    assertEquals("Dispensa", model.session!!.state.value.document.info.title)
    assertEquals(2, model.session!!.state.value.document.pages.size)
    assertTrue(store.load("aperta").pages.single().text.value.startsWith("Appunti\nDa leggere"))
  }

  /** Lotto BQ · Together with a photo a PDF with a password stays out, and it is said why. */
  @Test fun aPdfWithAPasswordAmongOtherFilesSaysSo() {
    note("aperta", "Appunti")
    start(open = "aperta")
    QuadernoViewModel::class.java.getDeclaredField("media").apply { isAccessible = true }
      .set(model, NotebookMedia(app, model.store, { _, _ -> object : NotebookPdf by TwoPages() { override val locked = true } }))
    val pdf = other.offer("Protetta.pdf", "application/pdf", "%PDF-1.4\n1 0 obj\n<<>>\nendobj\n%%EOF\n".encodeToByteArray())
    arrive(send(null, pdf, other.offer("sole.png", "image/png", photo()), type = "*/*"))
    assertTrue(model.incomingShare!!.password)
    rule.onNodeWithText(app.getString(R.string.qlottobq_pdf_password), substring = true).assertExists()
    openNote(addedPhoto)
    assertEquals(1, page.images.size)
  }

  @Test fun aPdfWithAPasswordIsExplainedAlsoWhenTheTextsAreTooLongTogether() {
    note("aperta", "Appunti")
    start(open = "aperta")
    QuadernoViewModel::class.java.getDeclaredField("media").apply { isAccessible = true }
      .set(model, NotebookMedia(app, model.store, { _, _ -> object : NotebookPdf by TwoPages() { override val locked = true } }))
    arrive(send("a".repeat(60_000)))
    val first = model.incomingShare!!
    val pdf = other.offer("Protetta.pdf", "application/pdf", "%PDF-1.4\n1 0 obj\n<<>>\nendobj\n%%EOF\n".encodeToByteArray())
    rule.runOnUiThread { controller.newIntent(send("b".repeat(50_000), pdf, type = "*/*")) }
    until { !model.busy && model.message != null }
    assertTrue(model.message!!, app.getString(R.string.qnav_share_text_long) in model.message!!)
    assertTrue(model.message!!, app.getString(R.string.qlottobq_pdf_password) in model.message!!)
    assertEquals("the first text is still there", first, model.incomingShare)
  }

  private class TwoPages : NotebookPdf {
    override val count = 2
    override val locked = false
    override suspend fun size(index: Int) = IntSize(595, 842)
    override suspend fun render(index: Int, target: IntSize) = createBitmap(4, 4).asImageBitmap()
    override fun close() = Unit
  }

  // ---------- Review ----------

  private fun pen(sheet: NotebookSheet, action: Int, x: Float, y: Float) = rule.runOnUiThread {
    val props = MotionEvent.PointerProperties().apply { id = 4; toolType = MotionEvent.TOOL_TYPE_STYLUS }
    val at = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = .6f }
    val event = MotionEvent.obtain(100, 110, action, 1, arrayOf(props), arrayOf(at), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
    try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
  }
  private fun line(offset: Int) = canvas().editor.run { totalPaddingTop + layout.getLineTop(layout.getLineForOffset(offset)) }

  /** Less than two kilobytes, for which `Html.fromHtml` needs more than a minute, without a way to stop it. */
  @Test fun htmlWrittenToNeverEndDoesNotHoldTheApp() {
    start()
    arrive(send("La luce") { putExtra(Intent.EXTRA_HTML_TEXT, "<b>".repeat(250) + "<p>a".repeat(250)) })
    assertEquals("La luce", model.incomingShare!!.text!!.value)
  }

  @Test fun theWordsAreTheOnesOfThePlainText() {
    start(send("Nome\tVoto\nAda\t9") {
      putExtra(Intent.EXTRA_HTML_TEXT, "<style>td { color: red }</style><table><tr><td>Nome</td><td>Voto</td></tr><tr><td>Ada</td><td>9</td></tr></table>")
    })
    assertEquals("Nome\tVoto\nAda\t9", model.incomingShare!!.text!!.value)
  }

  /** The browser lends a small picture of the page for the sheet of Android. It is not a photo to keep. */
  @Test fun thePreviewOfALinkIsNotAPhoto() {
    start(send(link) { clipData = ClipData.newRawUri("", other.offer("anteprima.png", "image/png", photo())) })
    assertEquals(link, model.incomingShare!!.text!!.value)
    assertEquals(0, model.incomingShare!!.files.size)
    assertEquals(0, model.incomingShare!!.skipped)
  }

  @Test fun aFullDiskDoesNotLoseWhatHadArrived() {
    note("aperta", "Appunti")
    start(open = "aperta")
    arrive(send("Da fuori"))
    val library = File(app.filesDir, "quaderno")
    rule.runOnIdle { assertTrue(library.setWritable(false)) }
    try {
      rule.onNodeWithText(app.getString(R.string.qnav_share_new_note_detail)).performClick()
      ready(app.getString(R.string.qn_failed))
      assertEquals("Da fuori", model.incomingShare?.text?.value)
    } finally { library.setWritable(true) }
    rule.runOnIdle { model.dismissMessage() }
    newNote()
    assertEquals("Da fuori", page.text.value)
    nothingLeftBehind()
  }

  @Test fun aPdfAlsoWaitsForTheStrokeUnderThePen() {
    note("aperta", "Appunti")
    start(open = "aperta")
    QuadernoViewModel::class.java.getDeclaredField("media").apply { isAccessible = true }
      .set(model, NotebookMedia(app, model.store, { _, _ -> TwoPages() }))
    val pdf = other.offer("Dispensa.pdf", "application/pdf", "%PDF-1.4\n1 0 obj\n<<>>\nendobj\n%%EOF\n".encodeToByteArray())
    val sheet = canvas()
    pen(sheet, MotionEvent.ACTION_DOWN, 300f, 300f)
    pen(sheet, MotionEvent.ACTION_MOVE, 340f, 330f)
    assertTrue(sheet.marking)
    rule.runOnIdle { controller.newIntent(view(pdf, "application/pdf")) }
    repeat(200) { tick(); Thread.sleep(2) }
    assertEquals("the pen is still down", "aperta", model.session?.noteId)
    pen(sheet, MotionEvent.ACTION_MOVE, 380f, 360f)
    pen(sheet, MotionEvent.ACTION_UP, 380f, 360f)
    until { model.session != null && model.session?.noteId != "aperta" }
    ready()
    assertEquals("Dispensa", model.session!!.state.value.document.info.title)
    assertEquals(3, store.load("aperta").pages.single().strokes.single().points.size)
  }

  /** It would stay in the library under a message which asks to try again, and a second try would double it. */
  @Test fun aFileDoesNotBecomeANoteWhileTheOpenOneCannotLeave() {
    note("aperta", "Appunti")
    start(open = "aperta")
    store.load("aperta").let { store.save(it.copy(pages = listOf(NotePage(text = PageText("Da un altro dispositivo"))))) }
    rule.runOnIdle { model.session!!.edit(page.copy(text = PageText("Appunti di qui"))) }
    until { model.session!!.state.value.save == SaveState.CONFLICT }
    rule.runOnIdle { model.dismissMessage() }
    arrive(view(other.offer("Portata.pn", null, portable()), "application/octet-stream"), app.getString(R.string.qn_failed))
    assertEquals("aperta", model.session!!.noteId)
    assertEquals(listOf("aperta"), store.catalog().notes.map { it.title })
    nothingLeftBehind()
  }

  @Test fun textDroppedOnASheetDoesNotEnterTheNoteBelow() {
    note("aperta", "Appunti")
    start(open = "aperta")
    arrive(send("Prima"))
    sheetText().assertIsDisplayed()
    drop(words("Da fuori"), SheetPoint(300.0, 500.0))
    assertEquals("Appunti", page.text.value)
    rule.runOnIdle { model.dismissIncomingShare() }; rule.waitForIdle()
    assertTrue(drop(words("Da fuori"), SheetPoint(300.0, 500.0)))
    assertTrue(page.text.value.endsWith("Da fuori"))
  }

  /** The text field which was being written is a view of Android, and takes text by itself. */
  @Test fun withAriaOpenTheFieldDoesNotTakeTheTextByItself() {
    note("aperta", "Appunti")
    start(open = "aperta")
    rule.onNodeWithContentDescription(app.getString(R.string.qtools_keyboard)).performScrollTo().performClick()
    rule.runOnIdle { assertTrue(canvas().editor.requestFocus()) }
    val y = line(0) + 12.0
    rule.runOnIdle { model.ariaFromPage(AriaFocus(page.id, null, null, null)) }
    until { model.aria.state.value != null }; rule.waitForIdle()
    drop(words("Da fuori"), SheetPoint(150.0, y))
    assertEquals("Appunti", page.text.value)
    assertEquals("Appunti", canvas().editor.text.toString())
  }

  /** The white space above something dropped lower down belongs to nobody: no word is cut, and what is below stays there. */
  @Test fun draggedTextInTheWhiteSpaceDoesNotCutAWord() {
    note("aperta", "Primo\nSecondo")
    start(open = "aperta")
    assertTrue(drop(words("In basso"), SheetPoint(90.0, 560.0)))
    val low = line(page.text.value.length)
    val before = page.text
    assertTrue(drop(words("Nel mezzo"), SheetPoint(100.0, 350.0)))
    assertEquals("Primo\nSecondo\nNel mezzo\nIn basso", page.text.value)
    assertEquals(page.text.value, canvas().editor.text.toString())
    assertEquals(350f, line(page.text.value.indexOf("Nel mezzo")).toFloat(), 6f)
    assertEquals(low.toFloat(), line(page.text.value.length).toFloat(), 6f)
    rule.runOnIdle { model.session!!.undo() }; ready()
    assertEquals(before, page.text)
    // Just above what is there: it makes room.
    assertTrue(drop(words("Appena sopra"), SheetPoint(100.0, low - 4.0)))
    assertEquals("Primo\nSecondo\nAppena sopra\nIn basso", page.text.value)
    assertTrue(line(page.text.value.length) > low)
  }

  @Test fun draggedTextOnAPhotoAmongTheWordsGoesAfterIt() {
    note("aperta", "Primo\nSecondo")
    start(open = "aperta")
    arrive(send(null, other.offer("sole.png", "image/png", photo()), type = "image/png"))
    openNote(addedPhoto)
    val free = page.images.single()
    val placed = free.copy(left = 64f, top = line(6).toFloat() + 4f, width = 240f, height = 160f)
    rule.runOnIdle {
      model.session!!.edit(page.copy(images = listOf(placed), text = page.text.copy(value = "Primo\nSecondo",
        figures = listOf(TextFigure(5, 180, placed.id)))))
    }
    ready()
    assertTrue(drop(words("Da fuori"), SheetPoint(100.0, line(0) + 120.0)))
    assertEquals("Primo\nDa fuori\nSecondo", page.text.value)
    assertEquals(listOf(TextFigure(5, 180, placed.id)), page.text.figures)
  }

  // ---------- Another app which misbehaves ----------

  @Test fun localFilesAndOurOwnAreNeverOpened() {
    note("segreta", "Password") { copy(locked = true) }
    val own = File(app.filesDir, "quaderno/segreta.pn")
    start()
    val refused = app.getString(R.string.qnav_share_unsupported)
    for (uri in listOf(Uri.fromFile(own), Uri.parse("content://${app.packageName}.fileprovider/quaderno/segreta.pn"),
      Uri.parse("content://0@${app.packageName}.fileprovider/quaderno/segreta.pn"), Uri.parse("http://example.org/a.pdf"))) {
      for (intent in listOf(send(null, uri), view(uri, "application/octet-stream"))) {
        arrive(intent, refused)
        assertNull(model.preview); assertNull(model.incomingShare)
        rule.runOnIdle { model.dismissMessage() }
      }
    }
  }

  @Test fun malformedExtrasDoNotTakeTheGoodOnesAway() {
    start()
    arrive(send("Da fuori") {
      putExtra(Intent.EXTRA_STREAM, Bundle()); putExtra(Intent.EXTRA_SUBJECT, 7); putExtra(Intent.EXTRA_HTML_TEXT, Bundle())
    })
    newNote()
    assertEquals("Da fuori", page.text.value)
    arrive(send { putExtra(Intent.EXTRA_TEXT, arrayListOf<CharSequence>("Uno", "Due")) })
    newNote()
    assertEquals("Uno\nDue", page.text.value)
    arrive(send { clipData = ClipData.newPlainText("", "Solo negli appunti") })
    newNote()
    assertEquals("Solo negli appunti", page.text.value)
  }

  @Test fun aPermissionTakenAwayIsSaidAndTheNoteStaysOpen() {
    note("aperta", "Appunti")
    start(open = "aperta")
    for (type in listOf("image/png", "application/sdoc", "text/plain")) {
      arrive(view(other.offer("tolto", type, photo()) { throw SecurityException("revoked") }, type), app.getString(R.string.qn_import_failed))
      assertEquals("aperta", model.session?.noteId); assertNull(model.incomingShare)
      rule.runOnIdle { model.dismissMessage() }
    }
    // Without a name, the file itself is still good.
    arrive(view(other.offer("", "application/sdoc", samsung()), "application/sdoc"))
    assertEquals(IncomingKind.SAMSUNG, model.preview?.kind)
    rule.runOnIdle { model.cancelImport(); model.open("aperta") }; ready()
    // Taken away between the first bytes and the copy.
    var openings = 0
    arrive(view(other.offer("tolto.sdocx", "application/sdoc", samsung()) { if (++openings > 1) throw SecurityException("revoked") },
      "application/sdoc"), app.getString(R.string.qn_import_failed))
    assertEquals("Appunti", page.text.value)
    nothingLeftBehind()
  }

  @Test fun anAppWhichNeverAnswersCanBeLeftBehind() {
    note("aperta", "Appunti")
    start(open = "aperta")
    rule.runOnIdle {
      controller.newIntent(send(null, other.offer("lento.png", "image/png", photo()) { other.gate.await() }, type = "image/png"))
    }
    val progress = app.getString(R.string.qn_cancel)
    until { model.importProgress != null }
    rule.onNodeWithText(progress).performClick()
    until { !model.busy }
    assertNull(model.importProgress); assertNull(model.message); assertNull(model.incomingShare)
    assertEquals("aperta", model.session?.noteId)
    rule.runOnIdle { model.session!!.edit(page.copy(text = PageText("Appunti di oggi"))) }
    ready()
    other.gate.countDown()
    repeat(100) { tick(); Thread.sleep(2) }
    assertNull("too late", model.incomingShare)
    assertEquals("Appunti di oggi", page.text.value)
    nothingLeftBehind()
  }

  // ---------- Only once ----------

  @Test fun recentsRotationAndTheEndOfTheProcessDoNotRepeatIt() {
    note("aperta", "Appunti")
    start(open = "aperta")
    arrive(send("Da fuori"))
    controller.recreate()
    ready()
    assertNotNull("the choice outlives a rotation", model.incomingShare)
    openNote()
    assertEquals("Appunti\nDa fuori", page.text.value)
    controller.recreate()
    ready()
    assertNull(model.incomingShare)
    arrive(send("Da fuori").addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))
    assertNull(model.incomingShare)
    assertEquals("Appunti\nDa fuori", page.text.value)
    val saved = Bundle()
    controller.saveInstanceState(saved).pause().stop().destroy()
    // Android hands the first Intent over again, with the saved state.
    controller = Robolectric.buildActivity(QuadernoActivity::class.java, send("Da fuori")).setup(saved)
    rule.runOnUiThread { model = ViewModelProvider(controller.get())[QuadernoViewModel::class.java] }
    ready()
    assertNull(model.incomingShare)
    assertEquals("Appunti\nDa fuori", store.load("aperta").pages.single().text.value)
  }
}

/** Files as another app offers them: with its names, its types and its manners. */
internal class OtherApp : ContentProvider() {
  private class Item(val name: String, val type: String?, val bytes: ByteArray, val opening: () -> Unit)
  private val items = mutableMapOf<String, Item>()
  val gate = CountDownLatch(1)

  fun offer(name: String, type: String?, bytes: ByteArray, opening: () -> Unit = {}): Uri {
    val id = "${items.size}"
    items[id] = Item(name, type, bytes, opening)
    return Uri.parse("content://$AUTHORITY/$id")
  }

  override fun onCreate() = true
  override fun getType(uri: Uri) = items[uri.lastPathSegment]?.type
  override fun query(uri: Uri, columns: Array<String>?, where: String?, values: Array<String>?, order: String?) =
    items[uri.lastPathSegment]?.let { item ->
      if (item.name.isEmpty()) throw SecurityException("no names")
      MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf<Any>(item.name, item.bytes.size)) }
    }

  override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
    val item = items[uri.lastPathSegment] ?: throw IOException("gone")
    item.opening()
    val file = File.createTempFile("offered", null).apply { writeBytes(item.bytes) }
    return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).also { file.delete() }
  }

  override fun insert(uri: Uri, values: ContentValues?) = null
  override fun delete(uri: Uri, where: String?, values: Array<String>?) = 0
  override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<String>?) = 0

  companion object { const val AUTHORITY = "com.altra.app" }
}
