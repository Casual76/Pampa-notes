package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.ink.PageEraser
import dev.pampa.pampanotes.core.quaderno.input.*
import dev.pampa.pampanotes.core.quaderno.model.*
import org.junit.Assert.*
import org.junit.Test

class PageEraserTest {
  private fun row(id: String, y: Float, brush: Brush = Brush.MONOLINE) =
    PenStroke(id = id, brush = brush, width = 4f, points = InkPoints.Builder().apply {
      add(20f, y, 0)
      add(220f, y, 200)
    }.build(), audio = AudioAnchor("part", 800, 1000))

  private fun note(count: Int = 3) = NotebookDocument(
    paginated = true, pages = List(count) { i ->
      NotePage(id = "p$i", width = 240f, height = 240f, strokes = listOf(row("ink$i", 120f)))
    },
    recordings = listOf(Recording("recording", parts = listOf(RecordingPart("part",
      Asset("c".repeat(64), 100, "audio/mp4"), 2000)))),
  )

  private fun session(book: NotebookDocument) = NotebookSession(book) { saved, _ -> saved.also { it.validate() } }
  private fun pass(
    book: NotebookDocument, source: Int = 0, whole: Boolean = false, horizontal: Boolean = false,
    tape: Boolean = false, height: Double = 900.0,
  ): PageEraser {
    val strip = PageStrip(book.pages, true, continuousScroll = !horizontal, activeIndex = source)
    val view = SheetTransform(strip.width, strip.height, Viewport(240.0, height))
    return PageEraser(strip, source, view, 8f, highlighterOnly = false, whole, tape)
  }

  private fun PageEraser.drag(book: NotebookDocument, vararg points: SheetPoint) =
    extend(book.pages, points.asList()) { page, _, _, _, _ -> page.strokes }

  @Test fun oneSegmentCutsThreePagesAndPreservesAudioAtEachEnd() {
    val document = note()
    val session = session(document)
    val pass = pass(document)
    pass.drag(document, SheetPoint(120.0, 40.0), SheetPoint(120.0, 710.0))
    val updated = checkNotNull(session.erasePages(pass))
    for (i in updated.indices) {
      val (left, right) = updated[i].strokes
      assertEquals("ink$i", left.id)
      assertEquals(110f, left.points.x(1), .00001f)
      assertEquals(130f, right.points.x(0), .00001f)
      assertEquals(AudioAnchor("part", 800, 890), left.audio)
      assertEquals(AudioAnchor("part", 910, 1000), right.audio)
    }
    session.state.value.document.validate()
    repeat(2) {
      session.undo()
      assertFalse(session.state.value.canUndo)
      assertEquals(document.pages, session.state.value.document.pages)
      session.redo()
      assertFalse(session.state.value.canRedo)
      assertEquals(updated, session.state.value.document.pages)
    }
  }

  @Test fun goingThroughTheGutterDoesNotDrawAnInvisibleChordAcrossThePaper() {
    val book = note(2)
    val second = book.pages[1].copy(strokes = listOf(row("edge", 3f).copy(
      points = InkPoints.Builder().apply { add(120f, 3f, 0) }.build())))
    val doc = book.copy(pages = listOf(book.pages.first(), second))
    val pass = pass(doc, whole = true)
    val y = pass.strip.slot(1).top
    // Visit both edges of p1, travelling along the gap in between.
    val route = listOf(SheetPoint(40.0, y + 20), SheetPoint(40.0, y - 2),
      SheetPoint(200.0, y - 2), SheetPoint(200.0, y + 20))
    for (packets in listOf(listOf(route), route.map { listOf(it) })) {
      val gesture = pass(doc, whole = true)
      for (packet in packets) gesture.drag(doc, *packet.toTypedArray())
      val session = session(doc)
      assertSame(doc.pages, session.erasePages(gesture))
      assertFalse(session.state.value.canUndo)
    }
  }

  @Test fun tapeOnlyAndASecondVisitToTheFirstPageUseTheSameFilter() {
    val book = note()
    val doc = book.copy(pages = book.pages.mapIndexed { i, page ->
      page.copy(strokes = page.strokes + row("cover$i", 120f, Brush.TAPE))
    })
    val pass = pass(doc, tape = true)
    pass.drag(doc, SheetPoint(60.0, 10.0))
    pass.drag(doc, SheetPoint(60.0, 450.0), SheetPoint(180.0, 450.0))
    pass.drag(doc, SheetPoint(180.0, 10.0))
    val updated = checkNotNull(session(doc).erasePages(pass))
    for (i in 0..1) {
      assertSame(doc.pages[i].strokes[0], updated[i].strokes[0])
      assertEquals(3, updated[i].strokes.count { it.brush == Brush.TAPE })
    }
    assertSame(doc.pages[2], updated[2])
  }

  @Test fun aReorderOrAnActivePageJumpBeforeTheViewRefreshRejectsTheEntireGesture() {
    for (action in 0..2) {
      val book = note()
      val session = session(book)
      val pass = pass(book)
      pass.drag(book, SheetPoint(120.0, 10.0), SheetPoint(120.0, 700.0))
      when (action) {
        0 -> session.showPage(1)
        1 -> assertTrue(session.movePages(setOf("p2"), 1))
        else -> session.edit(book.pages.first().copy(height = 420f))
      }
      val state = session.state.value
      assertNull(session.erasePages(pass))
      assertEquals(state.document.pages, session.state.value.document.pages)
      assertEquals(state.index, session.state.value.index)
      assertEquals(state.canUndo, session.state.value.canUndo)
      assertEquals(state.canRedo, session.state.value.canRedo)
    }
  }

  /** A sheet on its own grows below its last line, also while a finger which has erased waits to lift. */
  @Test fun aSheetWhichOnlyGetsLongerKeepsTheWholeGesture() {
    for (paginated in listOf(false, true)) for (change in 0..2) {
      val book = note().let { if (paginated) it else it.copy(paginated = false, pages = it.pages.take(1)) }
      val session = session(book)
      val strip = PageStrip(book.pages, paginated, continuousScroll = !paginated)
      val pass = PageEraser(strip, 0, SheetTransform(strip.width, strip.height, Viewport(240.0, 900.0)), 8f, false, true, false)
      pass.drag(book, SheetPoint(120.0, 10.0), SheetPoint(120.0, 230.0))
      val sheet = book.pages.first()
      val added = row("new", 400f)
      session.editFrom(sheet, when (change) {
        0 -> sheet.copy(height = 640f, strokes = sheet.strokes + added)
        1 -> sheet.copy(height = 200f)
        else -> sheet.copy(width = 300f)
      })
      val before = session.state.value.document
      val result = session.erasePages(pass)
      if (change > 0) {
        assertNull("another paper", result)
        assertEquals(before.pages, session.state.value.document.pages)
        continue
      }
      assertEquals(640f, checkNotNull(result)[0].height)
      assertEquals(listOf(added), result[0].strokes)
      session.undo()
      assertEquals("one step", before.pages, session.state.value.document.pages)
    }
  }

  @Test fun anUnrelatedNewStrokeIsPreservedAndAChangedOneIsNeverReplacedByOldFragments() {
    for (rebound in listOf(false, true)) {
      val book = note()
      val session = session(book)
      val pass = pass(book)
      pass.drag(book, SheetPoint(120.0, 80.0), SheetPoint(120.0, 450.0))
      val first = book.pages.first()
      val second = book.pages[1]
      val added = row("new", 120f)
      val moved = row("ink1", 130f)
      assertNotNull(session.editFrom(first, first.copy(strokes = first.strokes + added)))
      assertNotNull(session.editFrom(second, second.copy(strokes = listOf(moved))))
      val before = session.state.value.document
      if (rebound) pass.drag(before)
      val result = checkNotNull(session.erasePages(pass))
      assertEquals(3, result[0].strokes.size)
      assertSame(added, result[0].strokes.last())
      assertEquals(listOf(moved), result[1].strokes)
      session.undo()
      assertEquals(before.pages, session.state.value.document.pages)
    }
  }

  @Test fun twoValidCutsThatTogetherExceedTheWritingBudgetAreRejectedWithoutHistory() {
    val book = note(2)
    for ((strokes, points) in listOf(3 to 8, 4 to 7, 4 to 8)) {
      val session = session(book)
      val pass = pass(book)
      pass.drag(book, SheetPoint(120.0, 40.0), SheetPoint(120.0, 430.0))
      val result = session.erasePages(pass, strokes, points)
      if (strokes == 4 && points == 8) {
        assertFalse(pass.limitReached)
        assertTrue(checkNotNull(result).all { it.strokes.size == 2 })
        session.undo()
      } else {
        assertNull(result)
        assertTrue(pass.limitReached)
        assertFalse(session.state.value.canRedo)
      }
      assertFalse(session.state.value.canUndo)
      assertEquals(book.pages, session.state.value.document.pages)
    }
  }

  @Test fun aFragmentIdAlreadyTakenOnAnotherPageDoesNotChangeTheExistingStroke() {
    val book = note()
    val pass = pass(book)
    pass.drag(book, SheetPoint(120.0, 40.0), SheetPoint(120.0, 430.0))
    val futureId = checkNotNull(pass.preview(book.pages[1])).result().strokes.last().id
    val session = session(book)
    val existing = row(futureId, 120f)
    val other = book.pages[2]
    assertNotNull(session.editFrom(other, other.copy(strokes = listOf(existing))))
    val result = checkNotNull(session.erasePages(pass))
    assertSame(existing, result[2].strokes.single())
    assertNotEquals(futureId, result[1].strokes.last().id)
    assertTrue(result.take(2).all { it.strokes.size == 2 })
    session.state.value.document.validate()
  }

  @Test fun horizontalPagingTouchesOnlyTheActivePageEvenThoughAllSlotsShareTheSameOrigin() {
    val book = note()
    val session = session(book)
    session.showPage(1)
    val pass = pass(book, source = 1, horizontal = true, whole = true)
    pass.drag(book, SheetPoint(120.0, 0.0), SheetPoint(120.0, 720.0))
    val updated = checkNotNull(session.erasePages(pass))
    assertSame(book.pages[0], updated[0])
    assertTrue(updated[1].strokes.isEmpty())
    assertSame(book.pages[2], updated[2])
  }

  @Test fun theSurvivingTipAndAudioTimeAtTheBottomDoNotDependOnExtraSamples() {
    val book = note(2)
    for (extra in 0..2) {
      val points = InkPoints.Builder().apply {
        add(120f, 100f, 0)
        if (extra > 0) add(120f, 144f, 44)
        if (extra > 1) add(120f, 145f, 45)
        add(120f, 190f, 90)
      }.build()
      val vertical = row("vertical", 100f).copy(points = points)
      val last = book.pages.last().copy(strokes = listOf(vertical))
      val doc = book.copy(pages = listOf(book.pages.first(), last))
      val top = PageStrip(doc.pages, true).slot(1).top
      val pass = pass(doc, height = top + 140.0)
      pass.drag(doc, SheetPoint(120.0, 60.0), SheetPoint(120.0, top + 170.0))
      val rest = checkNotNull(session(doc).erasePages(pass))[1].strokes.single()
      assertEquals(142f, rest.points.y(0), .00001f)
      assertEquals(AudioAnchor("part", 842, 890), rest.audio)
    }
  }

  @Test fun theEraserLeavesOffPaperAndTangentInvisibleLinesUntouched() {
    val book = note(2)
    for (whole in listOf(false, true)) {
      val hidden = listOf(row("above", -5f), row("tangent", 142f, Brush.HIGHLIGHTER))
      val last = book.pages.last().copy(strokes = hidden + row("barely-visible", 141f, Brush.HIGHLIGHTER))
      val doc = book.copy(pages = listOf(book.pages.first(), last))
      val top = PageStrip(doc.pages, true).slot(1).top
      val pass = pass(doc, whole = whole, height = top + 140.0)
      pass.drag(doc, SheetPoint(120.0, 60.0), SheetPoint(120.0, top + 170.0))
      val rest = checkNotNull(session(doc).erasePages(pass))[1].strokes
      assertEquals(hidden, rest.take(2))
      assertEquals(if (whole) 2 else 4, rest.size)
    }
  }

  @Test fun aNewStrokeTakingALiveChildIdCanItselfBeCutWithoutDuplicatingAnything() {
    val book = note(2)
    val session = session(book)
    val gesture = pass(book)
    gesture.drag(book, SheetPoint(120.0, 60.0), SheetPoint(120.0, 410.0))
    val original = book.pages.last()
    val child = checkNotNull(gesture.preview(original)).result().strokes.last().id
    val incoming = row(child, 195f)
    val added = checkNotNull(session.editFrom(original, original.copy(strokes = original.strokes + incoming)))
    gesture.drag(session.state.value.document, SheetPoint(120.0, 475.0))
    val other = row("other", 230f)
    val latest = checkNotNull(session.editFrom(added, added.copy(strokes = added.strokes + other)))
    val after = checkNotNull(session.erasePages(gesture))
    val pieces = after[1].strokes.filter { it.points.y(0) == 195f }
    assertEquals(2, pieces.size)
    assertEquals(child, pieces.first().id)
    assertEquals(110f, pieces.first().points.x(1), .00001f)
    assertEquals(130f, pieces.last().points.x(0), .00001f)
    assertSame(other, after[1].strokes.last())
    session.state.value.document.validate()
    session.undo()
    assertEquals(latest, session.state.value.document.pages[1])
  }

  @Test fun onlyTheVisiblePartOfTheSecondPageCanBeReachedByAnOvershoot() {
    val book = note()
    val pass = pass(book, whole = true, height = 310.0)
    pass.drag(book, SheetPoint(60.0, 40.0), SheetPoint(60.0, 760.0))
    val updated = checkNotNull(session(book).erasePages(pass))
    assertTrue(updated[0].strokes.isEmpty())
    assertSame(book.pages[1], updated[1])
    assertSame(book.pages[2], updated[2])
  }

  /** The sheet got longer under the eraser, and Undo made it short again before the lift. */
  @Test fun aSheetWhichIsShortAgainStaysShort() {
    val book = note(1).copy(paginated = false)
    val session = session(book)
    val strip = PageStrip(book.pages, false, continuousScroll = true, activeIndex = 0)
    val pass = PageEraser(strip, 0, SheetTransform(strip.width, strip.height, Viewport(240.0, 900.0)), 8f, false, whole = true, tapeOnly = false)
    val page = book.pages.single()
    checkNotNull(session.editFrom(page, page.copy(strokes = page.strokes + row("lower", 500f), height = 600f)))
    pass.drag(session.state.value.document, SheetPoint(120.0, 60.0), SheetPoint(120.0, 180.0))
    session.undo()
    assertEquals(240f, session.state.value.page.height)
    val after = checkNotNull(session.erasePages(pass)).single()
    assertTrue(after.strokes.isEmpty())
    assertEquals(240f, after.height)
  }
}
