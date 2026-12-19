package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.view.View.MeasureSpec
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.ink.tipRadius
import dev.pampa.pampanotes.core.quaderno.ink.SelectionEdits
import dev.pampa.pampanotes.core.quaderno.ink.InkClip
import dev.pampa.pampanotes.quaderno.ReadingPositions
import kotlinx.coroutines.runBlocking
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1080dp-h780dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SelectionBoundaryTest {
  private val lassoTools = NotebookTools(selected = EditorTool.LASSO, rectangle = true)
  private fun line(id: String, x: Float, y: Float) = PenStroke(id = id, brush = Brush.MONOLINE, width = 4f,
    points = InkPoints.Builder().apply {
      add(x, y, 0)
      add(x + 100f, y + 100f, 50)
    }.build())

  private fun sheet(vararg pages: NotePage) = NotebookSheet(
    ApplicationProvider.getApplicationContext<Application>()).apply {
    wet.surfaceFactory = { _, _ -> null }
    noteId = "lesson"
    bind(pages.toList(), 0, lassoTools, false, pages.size > 1)
    measure(MeasureSpec.makeMeasureSpec(720, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    layout(0, 0, 720, 780)
  }

  @Test fun aHandleOnTheFirstSheetCannotTakeALassoOnTheSecondSheet() {
    val a = NotePage(id = "a", strokes = listOf(line("copy", 218f, 1426f)))
    val b = NotePage(id = "b", strokes = listOf(line("other", 160f, 25f)))
    val view = sheet(a, b)
    view.restore(SheetPoint(530.0, 1420.0), .75)
    view.selectWhenShown(setOf("copy"))
    val at = view.pageToScreen(SheetPoint(320.0, 8.0), view.strip.slot(1))
    assertEquals("b", view.slotAtScreen(at)?.id)
    assertNull(view.gripAt(at))
    assertEquals(Grip.BOTTOM_RIGHT, view.gripAt(view.pageToScreen(SheetPoint(320.0, 1527.0))))
  }

  @Test fun aPasteFinishingDuringADragNeverSubstitutesTheObjectBeingMoved() {
    val a = NotePage(id = "a", strokes = listOf(line("first", 100f, 200f)))
    val added = line("added", 700f, 250f)
    val next = a.copy(strokes = a.strokes + added)
    for (waiting in listOf(true, false)) {
      val view = sheet(a)
      view.selectWhenShown(setOf("first"))
      if (waiting) view.selectWhenShown(setOf("added"))
      view.selection.begin(Grip.MOVE, SheetPoint(150.0, 250.0))
      view.selection.drag(SheetPoint(250.0, 250.0))
      view.bind(next, lassoTools, false, false)
      if (!waiting) view.selectWhenShown(setOf("added"))
      assertEquals(setOf("first"), view.selection.ids)
      view.selection.finish()
      assertEquals(200f, view.page.strokes.first().points.x(0), .001f)
      assertEquals(added, view.page.strokes.last())
    }
  }

  @Test fun aWideGroupLandingOffScreenRevealsAnActualStrokeWithoutChangingTheZoom() = runBlocking {
    checkArrival(1300f, 230.0)
    checkArrival(710f, 760.0)
  }

  private suspend fun checkArrival(y: Float, focus: Double) {
    val strokes = listOf(line("left", 60f, y), line("right", 910f, y))
    val source = NotePage(id = "a", strokes = strokes)
    val target = NotePage(id = "b")
    val note = NotebookDocument(info = NoteInfo(id = "lesson"), paginated = true, pages = listOf(source, target))
    val session = NotebookSession(note) { next, _ -> next }
    val view = sheet(source, target)
    view.bind(note.pages, 0, lassoTools, false, true, true)
    val reading = ReadingPositions(view.context.getSharedPreferences("history", 0))
    reading.view("lesson", "b").apply { this[0] = 3.0; this[1] = 540.0; this[2] = focus }
    val ids = setOf("left", "right")
    assertTrue(session.transferSelectionAsync(source, ids, target.id, copy = false))
    view.showSelectionResult(session, reading, target)
    assertEquals(ids, view.selection.ids)
    assertEquals(3.0, checkNotNull(view.transform).zoom, .001)
    assertTrue(strokes.any { stroke ->
      val p = stroke.points
      val at = view.pageToScreen(SheetPoint(p.x(0).toDouble(), p.y(0).toDouble()))
      at.x in 0.0..view.width.toDouble() && at.y in 0.0..view.height.toDouble()
    })
    assertTrue(session.flush())
    assertTrue(session.finishIfSaved(session.state.value.document.revision))
  }

  @Test fun twoQuarterTurnsOfAFullWidthPencilEachLeaveARealUndoStep() = runBlocking {
    for (tilt in listOf(1f, 1.3f)) checkQuarterTurns(tilt)
  }

  private suspend fun checkQuarterTurns(tilt: Float) {
    val tip = PenStroke(id = "wide", brush = Brush.PENCIL, width = 10f,
      points = InkPoints.Builder().apply { add(50f, 740.2f, 0, 1f, tilt) }.build())
    val r = tip.tipRadius(0)
    val full = tip.copy(points = InkPoints.Builder().apply {
      add(r, 740.2f, 0, 1f, tilt)
      add(1080f - r, 740.2f, 5, 1f, tilt)
    }.build())
    val page = NotePage(id = "a", strokes = listOf(full))
    val target = NotePage(id = "b")
    val session = NotebookSession(NotebookDocument(info = NoteInfo(id = "lesson"), paginated = true,
      pages = listOf(page, target))) { next, _ -> next }
    val view = sheet(page, target)
    view.commitPage = { before, after -> session.editFrom(before, after) }
    view.restore(SheetPoint(540.0, 740.2), .75)
    view.selectWhenShown(setOf("wide"))
    val states = mutableListOf(page)
    repeat(2) {
      val area = view.selection.area
      val cx = area.centerX().toDouble()
      val cy = area.centerY().toDouble()
      view.selection.begin(Grip.ROTATE, SheetPoint(cx, cy - 200))
      view.selection.drag(SheetPoint(cx + 200, cy))
      val preview = checkNotNull(view.selectionOutline())
      view.selection.finish()
      val shown = checkNotNull(view.selectionOutline())
      assertEquals(preview.width(), shown.width(), .001f)
      assertEquals(preview.height(), shown.height(), .001f)
      states += view.page
    }
    val points = states.last().strokes.single().points
    assertTrue(points.x(0) > points.x(1))
    assertEquals(points.y(0), points.y(1), .001f)
    val ids = setOf("wide")
    val final = view.page
    val clip = checkNotNull(InkClip.capture(final, ids))
    assertNotNull(InkClip.place(clip, target, SheetPoint(540.0, 764.0)))
    assertNotNull(SelectionEdits.duplicateIn(session.state.value.document, final, ids))
    assertTrue(session.transferSelectionAsync(final, ids, target.id, copy = false))
    assertTrue(view.stepHistory(session, redo = false))
    assertEquals(final, view.page)
    for (i in listOf(1, 0)) {
      assertTrue(view.stepHistory(session, redo = false))
      assertEquals(states[i], view.page)
    }
    assertFalse(session.state.value.canUndo)
    assertTrue(session.flush())
    assertTrue(session.finishIfSaved(session.state.value.document.revision))
  }

  @Test fun stretchingAPencilAtTheTopKeepsTheSameSampleCentresAndTheEntireTip() {
    val ink = PenStroke(id = "ink", brush = Brush.PENCIL, width = 20f, points = InkPoints.Builder().apply {
      add(200f, 24f, 0, 1f, 1.3f)
      add(400f, 300f, 50, 1f, 1.3f)
    }.build())
    val view = sheet(NotePage(strokes = listOf(ink)))
    view.selectWhenShown(setOf("ink"))
    val area = view.selection.area
    val y = area.centerY().toDouble()
    view.selection.begin(Grip.RIGHT, SheetPoint(area.right.toDouble(), y))
    view.selection.drag(SheetPoint(area.right.toDouble() + area.width(), y))
    val preview = floatArrayOf(200f, 24f, 400f, 300f)
    checkNotNull(view.selection.live()?.matrix).mapPoints(preview)
    view.selection.finish()
    val result = view.page.strokes.single()
    assertEquals(20f * kotlin.math.sqrt(2f), result.width, .001f)
    for (i in 0..1) {
      assertEquals(preview[i * 2], result.points.x(i), .001f)
      assertEquals(preview[i * 2 + 1], result.points.y(i), .001f)
      assertTrue(result.points.y(i) >= result.tipRadius(i) - .001f)
    }
  }
}
