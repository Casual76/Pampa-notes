package dev.pampa.pampanotes.quaderno.output

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Lotto CG · What is said before writing the PDF is what the memory of a small device can do, a few sheets at a time. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], application = Application::class)
class WholeHandoutTest {
  @get:Rule val folder = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private fun plan(vararg notes: NotebookDocument) = runBlocking {
    NotebookPrint(app, NotebookMedia(app, NotebookStore(folder.newFolder()))) { PrintBudget(32L shl 20) }.dryRunPdf(notes.toList())
  }
  private fun line(y: Float, points: Int = 2) = PenStroke(brush = Brush.MONOLINE, width = 1f, points = InkPoints.Builder(points).apply {
    for (i in 0 until points) add(100f + i % 300, y + i / 300 * .1f, i / 100)
  }.build())

  @Test fun twoHundredAnnotatedPagesAreNotTooMany() {
    val pdf = Asset("d".repeat(64), 5_000_000, "application/pdf")
    val note = NotebookDocument(paginated = true, pages = List(200) { NotePage(id = "p$it", width = 1080f, height = 1528f, pdf = PdfBackground(pdf, it), strokes = listOf(line(300f))) })
    val said = plan(note)
    assertEquals(200, said.outputPages)
    assertTrue(said.willRasterizePdf)
    assertFalse(said.willRasterizeDenseInk)
  }

  /** Three sheets of one roll, each of which can be printed. What the roll costs is counted for every group in which it is. */
  @Test fun aRollWithSheetsAsDenseAsTheyCanBeIsNotRefused() {
    val a4 = a4Capacity(595f)
    val many = List(47_999) { line(20f + it % 700, 2) }
    val photo = PageImage("foto", Asset("a".repeat(64), 100, "image/png"), 100f, a4 + 200f, 200f, 200f)
    val note = NotebookDocument(pages = listOf(NotePage(id = "p", width = 595f, height = 2526f, images = listOf(photo), strokes = many + line(2 * a4 + 200f, 86_000))))
    val said = plan(note)
    assertEquals(3, said.outputPages)
    assertTrue(said.willRasterizeDenseInk)
  }

  @Test fun aPageWithTooManyWordsIsRefusedBeforeItIsLaidOut() {
    val note = NotebookDocument(pages = listOf(NotePage(id = "p", height = 100_000f, text = PageText("parola ".repeat(40_000)))))
    assertThrows(IllegalArgumentException::class.java) { plan(note) }
  }
}
