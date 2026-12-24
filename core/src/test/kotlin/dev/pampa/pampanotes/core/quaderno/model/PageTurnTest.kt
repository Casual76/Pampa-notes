package dev.pampa.pampanotes.core.quaderno.model

import dev.pampa.pampanotes.core.quaderno.conversion.SamsungArea
import dev.pampa.pampanotes.core.quaderno.conversion.samsungChanges
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.ink.PrintedHighlight
import dev.pampa.pampanotes.core.quaderno.ink.PrintedLine
import dev.pampa.pampanotes.core.quaderno.merge.MergeResult
import dev.pampa.pampanotes.core.quaderno.merge.NotebookMerge
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Lotto CD · A quarter clockwise, with all that is on the page. */
class PageTurnTest {
  @get:Rule val folder = TemporaryFolder()
  private val pdf = PdfBackground(Asset("d".repeat(64), 50, "application/pdf"), 0)
  private fun stroke(id: String, brush: Brush = Brush.MONOLINE, orientation: Float? = null) = PenStroke(id = id, brush = brush, points = InkPoints.Builder().apply {
    add(10f, 20f, 0, .5f, .3f, orientation)
    add(100f, 60f, 12, .6f, .3f, orientation)
  }.build())
  private val page = NotePage(id = "p", width = 800f, height = 600f, pdf = pdf, strokes = listOf(stroke("s")),
    images = listOf(PageImage("i", Asset("c".repeat(64), 30, "image/png"), 100f, 50f, 200f, 80f, rotation = 300f)))

  @Test fun allThatIsOnThePageGoesWithIt() {
    val turned = page.turnedClockwise()!!
    assertEquals(600f to 800f, turned.width to turned.height)
    assertEquals(1, turned.pdfTurns)
    val points = turned.strokes.single().points
    assertEquals(listOf(580f, 10f, 540f, 100f), listOf(points.x(0), points.y(0), points.x(1), points.y(1)))
    assertEquals(listOf(0, 12), listOf(points.timeMs(0), points.timeMs(1)))
    assertEquals(.6f, points.pressure(1))
    // Its centre was at 200, 90: it is as large as before, and leans a quarter more.
    val image = turned.images.single()
    assertEquals(PageImage("i", image.asset, 410f, 160f, 200f, 80f, rotation = 30f), image)
    // After a whole turn it is the page which it was.
    val back = generateSequence(page) { it.turnedClockwise() }.elementAt(4)
    assertEquals(page, back)
    assertTrue(PdfTurn.ATTRIBUTE !in back.attributes)
    NotebookDocument(paginated = true, pages = listOf(turned)).validate()
  }

  @Test fun theFountainPenTurnsItsNibAndTheOthersKeepWhatTheyHave() {
    fun after(stroke: PenStroke) = page.copy(strokes = listOf(stroke)).turnedClockwise()!!.strokes.single().points.orientation(0)
    val quarter = (Math.PI / 2).toFloat()
    assertEquals(.5f + quarter, after(stroke("a", Brush.FOUNTAIN, .5f))!!, 1e-5f)
    assertEquals("never more than a whole turn", .2f, after(stroke("a", Brush.FOUNTAIN, 3 * quarter + .2f))!!, 1e-5f)
    assertNull(after(stroke("a", Brush.FOUNTAIN)))
    assertEquals(.5f, after(stroke("a", Brush.BRUSH, .5f)))
  }

  /** Lotto CA · It is recognized by how it is made, and is still over its words. */
  @Test fun aHighlightedWordIsStillOne() {
    val word = PrintedLine(100f, 200f, 260f, 224f)
    val marked = PrintedHighlight.mark(page, listOf(word), 0x60FFEE00).turnedClockwise()!!
    val there = PrintedLine(600f - 224f, 100f, 600f - 200f, 260f)
    assertTrue(PrintedHighlight.covers(marked, listOf(there)))
    assertEquals(1, PrintedHighlight.clear(marked, listOf(there)).strokes.size)
  }

  @Test fun whatCannotTurnWholeDoesNotTurn() {
    assertNull(page.copy(pdf = null).turnedClockwise())
    assertNull(page.copy(text = PageText("Scritto")).turnedClockwise())
    assertNull(page.copy(text = PageText("\n", tables = listOf(TextTable(offset = 0, rows = listOf(listOf("a")))))).turnedClockwise())
    assertNull(page.copy(attributes = (1..NotebookDocument.MAX_PAGE_ATTRIBUTES).associate { "k$it" to "v" }).turnedClockwise())
    assertEquals("a page of paper is never turned, whatever it says", 0, page.copy(pdf = null, attributes = mapOf(PdfTurn.ATTRIBUTE to "2")).pdfTurns)
    for (odd in listOf("4", "-1", "a", "")) assertEquals(0, page.copy(attributes = mapOf(PdfTurn.ATTRIBUTE to odd)).pdfTurns)
  }

  private val file by lazy { folder.newFile().apply { writeText("%PDF-1.6\n%%EOF") } }
  private fun saved(vararg pages: NotePage): Pair<NotebookStore, NotebookSession> {
    val store = NotebookStore(folder.newFolder())
    val asset = Asset(dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive.sha256(file), file.length(), "application/pdf")
    val note = store.save(NotebookDocument(paginated = true, pages = pages.map { if (it.pdf == null) it else it.copy(pdf = PdfBackground(asset, 0), images = emptyList()) }), mapOf(asset.sha256 to file))
    return store to NotebookSession(note, store::save)
  }

  @Test fun moreOfThemAreOneStep() = runBlocking {
    val (store, session) = saved(page, page.copy(id = "q", strokes = listOf(stroke("t"))), NotePage(id = "carta"), page.copy(id = "r", strokes = emptyList(), text = PageText("Scritto")))
    val before = session.state.value.document
    for (refused in listOf(emptySet(), setOf("p", "carta"), setOf("p", "r"), setOf("p", "tolta"))) assertFalse(session.turnPdfPagesAsync(refused))
    assertSame(before, session.state.value.document)
    assertTrue(session.turnPdfPagesAsync(setOf("p", "q")))
    assertEquals(listOf(1, 1, 0, 0), session.state.value.document.pages.map { it.pdfTurns })
    assertTrue(session.flush())
    assertEquals(session.state.value.document.pages, store.load(session.noteId).pages)
    session.undo()
    assertEquals(before.pages, session.state.value.document.pages)
    assertFalse(session.state.value.canUndo)
  }

  /** The pen is still on the page while the menu closes. */
  @Test fun aLineWhichEndsMeanwhileTurnsToo() = runBlocking {
    lateinit var session: NotebookSession
    var written = false
    val slow = object : AbstractList<PenStroke>() {
      override val size = 1
      override fun get(index: Int): PenStroke {
        if (!written && Thread.currentThread() !== main) {
          written = true
          session.edit(session.state.value.page.let { it.copy(strokes = listOf(stroke("s"), stroke("nuovo"))) })
        }
        return stroke("s")
      }
    }
    session = saved(page.copy(strokes = slow)).second
    assertTrue(session.turnPdfPagesAsync(setOf("p")))
    assertTrue(written)
    assertEquals(listOf("s", "nuovo"), session.state.value.page.strokes.map { it.id })
    assertEquals(listOf(580f, 580f), session.state.value.page.strokes.map { it.points.x(0) })
    session.undo()
    assertEquals(0, session.state.value.page.pdfTurns)
    assertEquals(2, session.state.value.page.strokes.size)
  }
  private val main = Thread.currentThread()

  /** Upside down it is as large as before: nothing else would say that a new line is not in its place. */
  @Test fun whatIsWrittenElsewhereOnTheOldPageIsNotPutOnTheTurnedOne() {
    val base = NotebookDocument(info = NoteInfo("n", createdAt = 5), paginated = true, pages = listOf(page))
    val over = base.copy(pages = listOf(page.turnedClockwise()!!.turnedClockwise()!!))
    assertEquals(page.width, over.pages.single().width, 0f)
    val written = base.copy(pages = listOf(page.copy(strokes = page.strokes + stroke("nuovo"))))
    for ((a, b) in listOf(over to written, written to over)) assertTrue(NotebookMerge.reconcile(base, a, b) is MergeResult.Conflict)
    val renamed = base.copy(info = base.info.copy(title = "Nuovo"))
    assertEquals(over.pages, (NotebookMerge.reconcile(base, over, renamed) as MergeResult.Merged).note.pages)

    val samsung = base.copy(info = base.info.copy(conversion = ConversionNotice()), originals = listOf(Asset("a".repeat(64), 100, "application/sdocx")))
    fun changes(new: NotePage) = samsungChanges(samsung, samsung.copy(pages = over.pages), samsung.copy(pages = listOf(new.copy(id = "n1")),
      originals = listOf(Asset("b".repeat(64), 100, "application/sdocx"))))
    val more = changes(written.pages.single())
    assertTrue(more.conflicts.toString(), SamsungArea.SIZE in more.conflicts)
    assertNull(more.merged)
    assertTrue(SamsungArea.SIZE in changes(page.copy(pdf = pdf.copy(index = 1))).conflicts)
    assertEquals(2, changes(page).merged!!.pages.single().pdfTurns)
  }
}
