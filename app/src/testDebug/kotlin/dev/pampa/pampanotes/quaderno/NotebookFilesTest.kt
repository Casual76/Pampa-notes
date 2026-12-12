package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class NotebookFilesTest {
  @get:Rule val folder = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val store by lazy { NotebookStore(folder.newFolder()) }
  private val files by lazy { NotebookFiles(app, store, NotebookMedia(app, store)) }

  @Test fun namesAreSafeAndBelongToTheirExportFormat() {
    val title = NoteInfo(title = "Analisi/limiti:*?")
    assertEquals("Analisi_limiti___.docx", files.fileName(title, NotebookFormat.WORD))
    assertTrue(files.fileName(null, NotebookFormat.PDF).endsWith(".pdf"))
    assertTrue(files.fileName(title.copy(title = "…".repeat(90)), NotebookFormat.PN).length <= 67)
    assertEquals(2, ExportRequest(listOf("a", "b"), true, NotebookFormat.WORD).groups.size)
    assertEquals(1, ExportRequest(listOf("a", "b"), false, NotebookFormat.PDF).groups.size)
    assertThrows(IllegalArgumentException::class.java) {
      ExportRequest(listOf("a", "a"), true, NotebookFormat.PN)
    }
  }

  @Test fun wordAndPnUseTheActualStoredRevisionAndNoSourceDocument() = runBlocking {
    val private = folder.newFile().also { it.writeText("deleted") }
    val original = Asset(NotebookArchive.sha256(private), private.length(), "application/sdocx")
    val page = NotePage(text = PageText("Esperimento", listOf(TextSpan(0, 3, TextStyle(bold = true)))),
      strokes = listOf(PenStroke(points = InkPoints.Builder().apply { add(100f, 160f, 0) }.build())))
    val note = store.save(NotebookDocument(pages = listOf(page), originals = listOf(original)),
      mapOf(original.sha256 to private))
    suspend fun render(format: NotebookFormat): File = withContext(Dispatchers.IO) {
      val file = folder.newFile("test." + format.extension)
      val request = ExportRequest(listOf(note.info.id), false, format)
      assertEquals(Delivery(1, emptyMap()), files.export(request, Uri.fromFile(file)))
      file
    }
    ZipFile(render(NotebookFormat.WORD)).use { zip ->
      val xml = zip.getInputStream(zip.getEntry("word/document.xml")).bufferedReader().use { it.readText() }
      assertTrue(xml.contains("Esp") && xml.contains("erimento") && xml.contains("w:b"))
      assertNotNull(zip.getEntry("word/media/image1.png"))
      assertNull(zip.getEntry("blobs/" + original.sha256))
    }
    val copy = NotebookArchive.readCurrent(render(NotebookFormat.PN)).single()
    assertEquals(page, copy.pages.single())
    assertTrue(copy.originals.isEmpty())
    assertEquals(note, store.load(note.info.id))
  }

  @Test fun missingNoteNeverTruncatesTheDestination() = runBlocking {
    val file = folder.newFile().apply { writeText("old") }
    val request = ExportRequest(listOf("absent"), false, NotebookFormat.PN)
    assertTrue(runCatching { files.export(request, Uri.fromFile(file)) }.isFailure)
    assertEquals("old", file.readText())
  }
}
