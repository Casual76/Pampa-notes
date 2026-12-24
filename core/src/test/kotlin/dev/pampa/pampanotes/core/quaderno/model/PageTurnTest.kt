package dev.pampa.pampanotes.core.quaderno.model

import dev.pampa.pampanotes.core.quaderno.conversion.SamsungArea
import dev.pampa.pampanotes.core.quaderno.conversion.samsungChanges
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.ink.PrintedHighlight
import dev.pampa.pampanotes.core.quaderno.ink.PrintedLine
import dev.pampa.pampanotes.core.quaderno.ink.tipRadius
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
    assertEquals(.5f, after(stroke("a", Brush.BRUSH, .5f)))
    // As wide as it was all along the line: with a sensor, with a finger which has none, on every diagonal, and in a dot.
    for (side in listOf(null, .5f, -.5f, 3f)) for ((dx, dy) in listOf(40f to 0f, 0f to 40f, 40f to -40f, 40f to 40f, -30f to 10f, 0f to 0f)) {
      val line = PenStroke(id = "a", brush = Brush.FOUNTAIN, points = InkPoints.Builder().apply {
        for (i in 0..3) add(300f + dx * i, 300f + dy * i, i * 10, .4f, .2f, side)
      }.build())
      var turned = page.copy(strokes = listOf(line), images = emptyList())
      repeat(4) {
        turned = turned.turnedClockwise()!!
        for (i in 0..3) assertEquals("$side $dx $dy", line.tipRadius(i), turned.strokes.single().tipRadius(i), 1e-3f)
      }
    }
  }

  /** What other apps put far outside of the sheet has to fit in a note also after the turn. */
  @Test fun whatWouldGoTooFarStopsTheTurn() {
    fun dot(y: Float) = page.copy(images = emptyList(), strokes = listOf(PenStroke(points = InkPoints.Builder().apply { add(5f, y, 0) }.build())))
    assertNull(dot(-10_000_000f).turnedClockwise())
    NotebookDocument(paginated = true, pages = listOf(dot(-9_000_000f).turnedClockwise()!!)).validate()
    fun photo(left: Float, top: Float) = page.copy(images = listOf(page.images.single().copy(left = left, top = top, width = 100f, height = 100f)))
    assertNull(photo(0f, 200_000f).turnedClockwise())
    NotebookDocument(paginated = true, pages = listOf(photo(0f, 90_000f).turnedClockwise()!!)).validate()
  }

  /** Lotto CA · It is recognized by how it is made, and is still over its words. */
  @Test fun aHighlightedWordIsStillOne() {
    val word = PrintedLine(100f, 200f, 260f, 224f)
    val marked = PrintedHighlight.mark(page, listOf(word), 0x60FFEE00).turnedClockwise()!!
    val there = PrintedLine(600f - 224f, 100f, 600f - 200f, 260f)
    assertTrue(PrintedHighlight.covers(marked, listOf(there)))
    assertEquals(1, PrintedHighlight.clear(marked, listOf(there)).strokes.size)
    // Its words go down now. One of the two is taken away, or gets another colour, and the other stays as it was.
    val first = there.copy(bottom = 180f, vertical = true)
    val left = PrintedHighlight.clear(marked, listOf(first))
    assertTrue(PrintedHighlight.covers(left, listOf(there.copy(top = 180f, vertical = true))))
    assertFalse(PrintedHighlight.covers(left, listOf(first)))
    val green = PrintedHighlight.mark(marked, listOf(first), 0x6000FF00)
    assertEquals(listOf(0x60FFEE00, 0x6000FF00), green.strokes.drop(1).map { it.color })
    assertTrue(PrintedHighlight.covers(green, listOf(there.copy(vertical = true))))
    // A line across and one along the margin, chosen together: each is taken along its own way.
    val across = PrintedLine(300f, 700f, 500f, 720f)
    val both = PrintedHighlight.mark(marked, listOf(across), 0x60FFEE00)
    val half = across.copy(right = 380f)
    val rest = PrintedHighlight.clear(both, listOf(half, first))
    assertTrue(PrintedHighlight.covers(rest, listOf(across.copy(left = 380f), there.copy(top = 180f, vertical = true))))
    assertFalse(PrintedHighlight.covers(rest, listOf(half)) || PrintedHighlight.covers(rest, listOf(first)))
    // One over the other: the one which was covered whole goes whole.
    val crossed = listOf(PrintedLine(100f, 100f, 120f, 124f, vertical = true), PrintedLine(100f, 100f, 108f, 124f))
    assertTrue(PrintedHighlight.clear(PrintedHighlight.mark(NotePage(), crossed.take(1), 1), crossed).strokes.isEmpty())
  }

  @Test fun whatCannotTurnWholeDoesNotTurn() {
    assertNull(page.copy(pdf = null).turnedClockwise())
    assertNull(page.copy(text = PageText("Scritto")).turnedClockwise())
    assertNull("a box to tick without words", page.copy(text = PageText(" ", paragraphs = listOf(ParagraphSpan(0, ParagraphStyle(list = ParagraphList.CHECKLIST))))).turnedClockwise())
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

  /** The sheet still shows the page of before when the pen lifts. */
  @Test fun aLineWrittenOnTheSheetBeforeItKnowsIsTurnedWhenItArrives() = runBlocking {
    // A photo at the end of what a note can hold: it is where it is, and does not have to turn with the line.
    val far = page.images.single().copy(left = -100_000f, top = 0f, width = 100f, height = 100f, rotation = 0f)
    val session = NotebookSession(NotebookDocument(paginated = true, pages = listOf(page.copy(images = listOf(far))))) { note, _ -> note }
    val before = session.state.value.page
    assertTrue(session.turnPdfPages(setOf("p")))
    val turned = session.state.value.page
    val line = stroke("nuovo", Brush.FOUNTAIN)
    val expected = turned.copy(strokes = turned.strokes + line.turnedClockwise(before.height)!!)
    val written = session.editFrom(before, before.copy(strokes = StrokeAppend(before.strokes, line)))!!
    assertEquals(expected, written)
    assertTrue("the ink which is kept against a crash goes on", written.strokes.let { it is StrokeAppend && it.follows(turned.strokes) })
    // The same line again changes nothing, and neither does what is not a new line.
    assertNull(session.editFrom(before, before.copy(strokes = before.strokes + line)))
    assertNull(session.editFrom(before, before.copy(strokes = emptyList())))
    assertNull(session.editFrom(before, before.copy(strokes = before.strokes + stroke("b") + stroke("c"))))
    assertNull(session.editFrom(before, before.copy(text = PageText("Scritto"))))
    assertEquals(expected, session.state.value.page)
    // Back again, from a sheet which still shows it turned: three quarters more.
    repeat(2) { session.undo() }
    val late = session.editFrom(turned, turned.copy(strokes = turned.strokes + stroke("tardi")))!!
    assertEquals(before, late.copy(strokes = late.strokes.dropLast(1)))
    val points = stroke("tardi").points
    assertEquals(points.y(0) to 600f - points.x(0), late.strokes.last().points.let { it.x(0) to it.y(0) })
  }

  /** Both have turned it: then one has moved a line, coloured another, put a mark. The other has done nothing more. */
  @Test fun afterTheSameTurnTheRestIsPutTogetherAsAlways() {
    val dot = PenStroke("punto", points = InkPoints.Builder().apply { add(100f, 200f, 0) }.build())
    val base = NotebookDocument(info = NoteInfo("n", createdAt = 5), paginated = true, pages = listOf(page.copy(strokes = listOf(stroke("s"), dot))))
    val turned = base.pages.single().turnedClockwise()!!
    assertEquals(400f to 100f, turned.strokes[1].points.let { it.x(0) to it.y(0) })
    fun merge(a: NotePage, b: NotePage): NotePage {
      val both = listOf(a to b, b to a).map { (x, y) -> NotebookMerge.reconcile(base, base.copy(pages = listOf(x)), base.copy(pages = listOf(y))) }
      assertEquals(both[0], both[1])
      return (both[0] as? MergeResult.Merged ?: error(both[0].toString())).note.pages.single()
    }
    // Moved to where it was before the turn: it looks as if nobody had touched it.
    val moved = turned.copy(strokes = listOf(turned.strokes[0], dot))
    val other = turned.copy(strokes = turned.strokes + stroke("nuovo"))
    assertEquals(listOf(turned.strokes[0], dot, stroke("nuovo")), merge(moved, other).strokes)
    assertEquals(moved, merge(moved, turned))
    val coloured = turned.copy(strokes = listOf(turned.strokes[0].copy(color = 7), turned.strokes[1])).withPageBookmark(true)
    assertEquals(coloured.copy(strokes = coloured.strokes + stroke("nuovo")), merge(coloured, other))
    assertTrue(NotebookMerge.reconcile(base, base.copy(pages = listOf(turned)), base.copy(pages = listOf(other.turnedClockwise()!!))) is MergeResult.Conflict)
    // A whole turn here, a new colour there: nobody has moved anything.
    val nib = base.copy(pages = listOf(page.copy(strokes = listOf(stroke("s", Brush.FOUNTAIN)))))
    val whole = nib.copy(pages = nib.pages.map { p -> generateSequence(p) { it.turnedClockwise() }.elementAt(4) })
    assertNotEquals(nib, whole)
    val red = nib.copy(pages = nib.pages.map { p -> p.copy(strokes = p.strokes.map { it.copy(color = 7) }) })
    for ((a, b) in listOf(whole to red, red to whole)) {
      assertEquals(red.pages.single().strokes, (NotebookMerge.reconcile(nib, a, b) as MergeResult.Merged).note.pages.single().strokes)
    }
  }

  /** Turned until it is upright again, only the last digit of a point can be another. */
  @Test fun fourTurnsAreNotAChangeForANewCopyFromSamsungNotes() {
    val fine = PenStroke("fine", brush = Brush.FOUNTAIN, points = InkPoints.Builder().apply { add(10.1f, 20.3f, 0, .5f, .3f, -.5f); add(77.7f, 60.9f, 12, .6f, .3f, -.5f) }.build())
    val base = NotebookDocument(info = NoteInfo("n", createdAt = 5, conversion = ConversionNotice()), paginated = true,
      pages = listOf(page.copy(strokes = listOf(fine))), originals = listOf(Asset("a".repeat(64), 100, "application/sdocx")))
    // The old file is read again, and all that is in it gets a name of its own.
    val round = generateSequence(base.pages.single()) { it.turnedClockwise() }.elementAt(4).let { it.copy(strokes = it.strokes.map { ink -> ink.copy(id = "qui") }, images = it.images.map { image -> image.copy(id = "foto-qui") }) }
    assertNotEquals(fine.points, round.strokes.single().points)
    val new = base.copy(pages = listOf(base.pages.single().let { it.copy(id = "n1", strokes = it.strokes + stroke("nuovo")) }), originals = listOf(Asset("b".repeat(64), 100, "application/sdocx")))
    val same = samsungChanges(base, base.copy(pages = listOf(round)), new)
    assertTrue(same.conflicts.toString(), same.conflicts.isEmpty())
    assertEquals(2, same.merged!!.pages.single().strokes.size)
    // The same addition on the two sides is not one which somebody has taken away, whatever happens on another page.
    val two = base.copy(pages = base.pages + page.copy(id = "q", strokes = emptyList(), images = emptyList()))
    val extra = stroke("in-piu")
    val here = two.copy(pages = listOf(round.copy(strokes = round.strokes + extra), two.pages[1]))
    val there = two.copy(pages = listOf(two.pages[0].copy(id = "n1", strokes = two.pages[0].strokes + extra.copy(id = "altro")), two.pages[1].copy(id = "n2", strokes = listOf(stroke("nuovo")))),
      originals = new.originals)
    assertTrue(samsungChanges(two, here, there).conflicts.toString(), samsungChanges(two, here, there).conflicts.isEmpty())
    val moved = round.copy(strokes = listOf(round.strokes.single().let { it.copy(points = it.points.translated(1.0, 0.0)) }))
    assertTrue(SamsungArea.INK in samsungChanges(base, base.copy(pages = listOf(moved)), new).conflicts)
  }

  /** So near that after a whole turn they are at the same place: each is still itself. */
  @Test fun twoThingsWhichMeetOnTheWayAreGivenBackEachToItself() {
    fun dot(id: String, x: Float) = PenStroke(id, points = InkPoints.Builder().apply { add(x, 100f, 0) }.build())
    val base = page.copy(strokes = listOf(dot("a", 10f), dot("b", 10.00001f)), images = emptyList())
    val round = generateSequence(base) { it.turnedClockwise() }.elementAt(4)
    assertEquals(round.strokes[0].points, round.strokes[1].points)
    assertEquals(base, round.unturned(base))
    val renamed = round.copy(strokes = round.strokes.map { it.copy(id = "nuovo-${it.id}") })
    assertEquals(base.strokes.map { it.points }, renamed.unturned(base).strokes.map { it.points })
    assertEquals(listOf("nuovo-a", "nuovo-b"), renamed.unturned(base).strokes.map { it.id })
  }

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
