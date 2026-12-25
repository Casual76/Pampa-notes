package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import dev.pampa.pampanotes.quaderno.output.NotebookShare
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Lotto CV · The notes for an assistant, from the panel to the file. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "it-w800dp-h1200dp-mdpi")
class LottoCVTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val directory = File(app.filesDir, "quaderno")
  private lateinit var model: QuadernoViewModel
  private val shared = mutableListOf<Intent>()
  private var printed: (NotebookDocument) -> Unit = {}

  @Before fun library() {
    clean()
    // Each test has its own folders, and the provider remembers the ones of the first.
    val cache = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
    (cache.get(null) as MutableMap<*, *>).clear()
    runBlocking { app.libraryPreferences.updateData { LibraryPreferences(folders = mapOf("f" to LibraryFolder("Fisica"))) } }
    val store = NotebookStore(directory)
    store.save(NotebookDocument(NoteInfo("a", "Ottica", "f"), pages = listOf(NotePage(text = PageText("La luce va dritta.")))), emptyMap())
    val stroke = PenStroke(points = InkPoints.Builder().apply { add(100f, 100f, 0); add(300f, 300f, 20) }.build())
    store.save(NotebookDocument(NoteInfo("b", "Disegno", "f"), pages = listOf(NotePage(text = PageText("Schema della lente"), strokes = listOf(stroke))),
      recordings = listOf(Recording("r", "Lezione", emptyList(), listOf(RecordingVersion("v", "Si parla di lenti.", "m")), "v"))), emptyMap())
  }

  @After fun clean() {
    directory.deleteRecursively()
    NotebookShare.shareDir(app).deleteRecursively()
    runBlocking { app.libraryPreferences.updateData { LibraryPreferences() } }
  }

  private fun ready() { rule.waitUntil(60_000L) { ShadowLooper.idleMainLooper(); !model.busy && !model.exportPreflightLoading }; rule.waitForIdle() }

  private fun choose(vararg ids: String) {
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle(), printWriter = { note, file -> printed(note); file.writeText("%PDF ${note.info.title}") }) }
    rule.setContent { QuadernoApp(model, onShareIntent = { shared += it }) }
    ready()
    rule.runOnUiThread { model.startExport(ids.toList()) }
    ready()
    rule.onNodeWithTag("qexport:format:ASSISTANT").performScrollTo().performClick()
    ready()
  }

  @Test fun twoNotesGoOutTogetherWithTheirIndexAndTheirPages() {
    choose("a", "b")
    rule.onNodeWithText(app.getString(R.string.qn_separate)).assertDoesNotExist()
    rule.onNodeWithTag("qexport:share").assertIsEnabled().performClick()
    ready()
    assertNull(model.message)
    val sent = requireNotNull(shared.single().getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
    assertEquals("application/zip", sent.type)
    ZipFile(NotebookShare.shareDir(app).walk().single { it.extension == "zip" }).use { zip ->
      val names = zip.entries().asSequence().map { it.name }.toList()
      val root = names.first()
      fun text(name: String) = zip.getInputStream(zip.getEntry(root + name)).use { it.readBytes() }.decodeToString()
      assertTrue("Ottica" in text("INDEX.md") && "Disegno" in text("INDEX.md"))
      assertEquals("only the note with something drawn has its pages", 1, names.count { it.endsWith(".pdf") })
      assertTrue("La luce va dritta." in text("notes/fisica--ottica.md"))
      assertTrue(names.toString(), names.any { it.startsWith(root + "notes/fisica--disegno--") })
      assertEquals("%PDF", zip.getInputStream(zip.getEntry(names.single { it.endsWith(".pdf") })).use { it.readBytes() }.copyOf(4).decodeToString())
    }
  }

  @Test fun onlyTheWordsCanBeCopied() {
    choose("b")
    rule.onNodeWithTag("qexport:copy-text").performScrollTo().performClick()
    ready()
    assertEquals(app.getString(R.string.qlottocv_copied), model.message)
    val copied = app.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()
    assertTrue(copied, "Schema della lente" in copied && "Si parla di lenti." in copied)
  }

  /** What was protected while the pages were being drawn does not go out. */
  @Test fun aNoteProtectedInTheMeantimeStaysHere() {
    val store = NotebookStore(directory)
    printed = { note -> store.save(store.load(note.info.id).let { it.copy(info = it.info.copy(locked = true)) }, emptyMap()) }
    choose("a", "b")
    rule.onNodeWithTag("qexport:share").performClick()
    ready()
    assertNotNull(model.message)
    assertTrue(shared.isEmpty())
    assertTrue(NotebookShare.shareDir(app).walk().none { it.isFile })
  }

  /** Only the pages which show something are printed, and they are the ones which are counted. */
  @Test fun onlyTheDrawnPagesArePrinted() {
    val store = NotebookStore(directory)
    val stroke = PenStroke(points = InkPoints.Builder().apply { add(100f, 100f, 0); add(300f, 300f, 20) }.build())
    store.save(NotebookDocument(NoteInfo("c", "Molte", "f"), pages = List(600) { NotePage(id = "p$it", text = PageText("Pagina $it"), strokes = if (it == 550) listOf(stroke) else emptyList()) }, paginated = true), emptyMap())
    val pages = mutableListOf<String>()
    printed = { note -> pages += note.pages.map { it.id } }
    choose("c")
    assertNull(model.exportPreflightError)
    assertEquals(1, model.exportPreflight!!.estimatedOutputPages)
    rule.onNodeWithTag("qexport:share").assertIsEnabled().performClick()
    ready()
    assertNull(model.message)
    assertEquals(listOf("p550"), pages)
    ZipFile(NotebookShare.shareDir(app).walk().single { it.extension == "zip" }).use { zip ->
      val note = zip.entries().asSequence().single { "/notes/" in it.name && it.name.endsWith(".md") }
      val words = zip.getInputStream(note).use { it.readBytes() }.decodeToString()
      // Of six hundred pages only one is in the PDF, and it is the first one there.
      assertEquals(1, words.lines().count { it == "> [${app.getString(R.string.qlottocv_sheet, 1)}]" })
      assertTrue(words.lines().indexOfFirst { "Pagina 549" in it } < words.lines().indexOfFirst { app.getString(R.string.qlottocv_sheet, 1) in it && it.startsWith("> [") })
      assertTrue("Pagina 599" in words)
    }
  }

  @Test fun theChoiceOfSeparateFilesIsStillThere() {
    choose("a", "b")
    assertTrue(model.exportSeparate)
  }
}
