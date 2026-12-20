package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.editor.SideBySide
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * Lotto AV · The paper changes under the eraser: zoom, another page, a longer sheet, a page taken away (D67). What is
 * gone from the sheet must be gone from the file, and whatever the file keeps must be on the sheet.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1280dp-h1280dp-mdpi")
class EraserAndPaperTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
  private val desk by lazy {
    SideBySide(rule, ApplicationProvider.getApplicationContext(), { ShadowLooper.idleMainLooper(it, TimeUnit.MILLISECONDS) })
  }
  private val pen = MotionEvent.TOOL_TYPE_STYLUS
  private val finger = MotionEvent.TOOL_TYPE_FINGER
  private val bottom = NotePage().height

  private fun line(y: Float, from: Float = 200f) = PenStroke(points = InkPoints.Builder().apply {
    for (i in 0..40) add(from + i * 10f, y, i * 8, .5f)
  }.build())

  private fun SideBySide.notes(tool: Int, lesson: NotebookDocument) {
    start { device.chooseDrawWithFinger(tool == finger) }
    this.lesson = model.store.save(lesson)
    exercises = model.store.save(NotebookDocument(info = NoteInfo(title = "Esercizi", folderId = NoteInfo.ROOT)))
    open(this.lesson); beside(exercises)
    tap(R.string.qtools_eraser)
  }

  /** A stroke at the end of the first page and one at the top of the second, with the gap in the middle of the view. */
  private fun SideBySide.twoPages(tool: Int) {
    notes(tool, NotebookDocument(info = NoteInfo(title = "Lezione", folderId = NoteInfo.ROOT), paginated = true, pages = listOf(
      NotePage(strokes = listOf(line(bottom - 60f), line(100f))), NotePage(strokes = listOf(line(60f), line(700f))), NotePage())))
    rule.runOnIdle { editor().restore(SheetPoint(500.0, bottom.toDouble()), 1.0) }; settle()
  }

  private fun SideBySide.window(page: Int, y: Double): Offset = rule.runOnIdle {
    val sheet = editor()
    val at = sheet.pageToScreen(SheetPoint(400.0, y), sheet.strip.slot(page))
    val origin = IntArray(2).also(sheet::getLocationInWindow)
    Offset(origin[0] + at.x.toFloat(), origin[1] + at.y.toFloat())
  }

  private fun SideBySide.Contacts.path(id: Int, from: Offset, to: Offset) {
    for (i in 1..8) { ShadowLooper.idleMainLooper(2, TimeUnit.MILLISECONDS); move(id to from + (to - from) * (i / 8f)) }
  }

  private fun SideBySide.ids() = strokes().map { it.id }

  /** The file, the document and the sheet agree, and the whole pass is a single Undo. */
  private fun SideBySide.erased(before: List<String>, gone: Set<String>) {
    settle(); waitForTheFile()
    assertEquals(before - gone, ids())
    assertEquals(ids().toSet(), saved(lesson).map { it.id }.toSet())
    assertFalse("the sheet holds nothing back", rule.runOnIdle<Boolean> { editor().marking })
    assertEquals(gone.isNotEmpty(), rule.runOnIdle<Boolean> { model.session!!.state.value.canUndo })
    if (gone.isNotEmpty()) {
      rule.runOnIdle { model.session!!.undo() }; settle()
      assertEquals(before, ids())
    }
    assertNull(model.message)
  }

  // ---------- Zoom and jumps during the pass ----------

  /** Both strokes disappear, then [event]. With [waiting] the width has changed first, and the finger only has to lift. */
  private fun during(tool: Int, waiting: Boolean, stays: Boolean, event: SideBySide.() -> Unit) = desk.run {
    twoPages(tool)
    val before = ids()
    val from = window(0, bottom - 100.0); val to = window(1, 100.0)
    Contacts().run {
      val id = down(from, tool); path(id, from, to)
      if (waiting) resize(1000, settle = false)
      event(); ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS)
      path(id, to, to + Offset(0f, 40f)); up(id)
    }
    erased(before, if (stays) setOf(before[0], before[2]) else emptySet())
  }
  private val zoom: SideBySide.() -> Unit = { rule.runOnUiThread { editor().restore(SheetPoint(500.0, bottom.toDouble()), 1.7) } }
  private val jump: SideBySide.() -> Unit = { rule.runOnUiThread { editor().scrollToPage(2) } }
  private val pan: SideBySide.() -> Unit = { rule.runOnUiThread { editor().run { display(transform!!.panBy(0.0, -90.0)) } } }

  @Test fun zoomUnderThePen() = during(pen, waiting = false, stays = false, zoom)
  @Test fun anotherPageUnderThePen() = during(pen, waiting = false, stays = false, jump)
  @Test fun scrollUnderThePen() = during(pen, waiting = false, stays = false, pan)
  @Test fun zoomUnderTheFinger() = during(finger, waiting = false, stays = false, zoom)
  @Test fun anotherPageUnderTheFinger() = during(finger, waiting = false, stays = false, jump)
  @Test fun zoomWhileTheFingerOnlyHasToLift() = during(finger, waiting = true, stays = true, zoom)
  @Test fun anotherPageWhileTheFingerOnlyHasToLift() = during(finger, waiting = true, stays = false, jump)

  // ---------- Other pages during the pass ----------

  /** Undo from a keyboard, or another device, takes away a page which the eraser has already crossed. */
  private fun aPageLess(tool: Int, waiting: Boolean) = desk.run {
    twoPages(tool)
    val before = ids()
    val from = window(0, bottom - 100.0); val to = window(1, 100.0)
    Contacts().run {
      val id = down(from, tool); path(id, from, to)
      if (waiting) resize(1000, settle = false)
      rule.runOnUiThread { model.session!!.run { assertTrue(removePages(state.value.document.pages.drop(1).mapTo(hashSetOf()) { it.id })) } }
      rule.waitForIdle()
      path(id, to, to + Offset(0f, 40f)); up(id)
    }
    settle(); waitForTheFile()
    assertEquals("the page which is left keeps its ink", before.take(2), ids())
    assertEquals(before.take(2), saved(lesson).map { it.id })
    assertFalse(rule.runOnIdle<Boolean> { editor().marking })
    assertNull(model.message)
  }
  @Test fun aPageTakenAwayUnderThePen() = aPageLess(pen, waiting = false)
  @Test fun aPageTakenAwayUnderTheFinger() = aPageLess(finger, waiting = false)
  @Test fun aPageTakenAwayWhileTheFingerOnlyHasToLift() = aPageLess(finger, waiting = true)

  /** New ink arrives on a sheet without pages, which becomes longer when [grow]. */
  private fun inkArrives(tool: Int, waiting: Boolean, grow: Boolean) = desk.run {
    notes(tool, NotebookDocument(info = NoteInfo(title = "Foglio", folderId = NoteInfo.ROOT), paginated = false,
      pages = listOf(NotePage(strokes = listOf(line(300f), line(900f))))))
    val before = ids()
    val from = window(0, 250.0); val to = window(0, 350.0)
    val added = line(600f)
    Contacts().run {
      val id = down(from, tool); path(id, from, to)
      if (waiting) resize(1000, settle = false)
      rule.runOnUiThread {
        val page = model.session!!.state.value.page
        model.session!!.editFrom(page, page.copy(strokes = page.strokes + added, height = page.height + if (grow) 800f else 0f))
      }
      rule.waitForIdle(); ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS)
      path(id, to, to + Offset(0f, 30f)); up(id)
    }
    erased(before + added.id, setOf(before[0]))
    if (grow) assertEquals(NotePage().height + 800f, rule.runOnIdle<Float> { model.session!!.state.value.page.height })
  }
  @Test fun inkArrivesWhileTheFingerOnlyHasToLift() = inkArrives(finger, waiting = true, grow = false)
  @Test fun theSheetGrowsWhileTheFingerOnlyHasToLift() = inkArrives(finger, waiting = true, grow = true)
  @Test fun theSheetGrowsUnderTheFinger() = inkArrives(finger, waiting = false, grow = true)
  @Test fun theSheetGrowsUnderThePen() = inkArrives(pen, waiting = false, grow = true)

  private fun SideBySide.box(): Offset = rule.runOnIdle {
    val sheet = editor()
    val box = buildList {
      for (y in 0..160 step 4) for (x in 0..160 step 4) SheetPoint(x.toDouble(), y.toDouble()).let { if (sheet.editor.checkboxAt(it) != null) add(it) }
    }
    val at = sheet.pageToScreen(SheetPoint(box.map { it.x }.average(), box.map { it.y }.average()))
    val origin = IntArray(2).also(sheet::getLocationInWindow)
    Offset(origin[0] + at.x.toFloat(), origin[1] + at.y.toFloat())
  }
  private val toDo = PageText("Esercizio 4", paragraphs = listOf(ParagraphSpan(0, ParagraphStyle(list = ParagraphList.CHECKLIST))))

  /** Only the height changes, as with a keyboard: the paper stays where it was and a still touch is still a touch. */
  @Test fun aBoxIsTickedWhileTheHeightChanges() = desk.run {
    notes(pen, NotebookDocument(info = NoteInfo(title = "Da fare", folderId = NoteInfo.ROOT), pages = listOf(NotePage(text = toDo))))
    val box = box()
    Contacts().run { val id = down(box, pen); resize(1280, 700, settle = false); up(id) }
    settle()
    assertTrue(rule.runOnIdle<Boolean> { model.session!!.state.value.page.text.paragraphs.single().style.checked })
  }

  /** The touch starts on a box, the window gets lower, then the eraser goes on below the edge, over ink nobody sees. */
  private fun beyondTheEdge(tool: Int, pages: Int) = desk.run {
    notes(tool, NotebookDocument(info = NoteInfo(title = "Da fare", folderId = NoteInfo.ROOT), paginated = pages > 1,
      pages = List(pages) { i -> if (i == 0) NotePage(text = toDo, strokes = List(40) { line(300f + it * 30f, from = 20f) }) else NotePage() }))
    val before = strokes()
    val from = box()
    var hidden = 0.0; var edge = 0f
    Contacts().run {
      val id = down(from, tool)
      resize(1280, 500, settle = false)
      rule.runOnIdle {
        val sheet = editor()
        edge = IntArray(2).also(sheet::getLocationInWindow)[1] + sheet.height.toFloat()
        hidden = sheet.screenToPage(ScreenPoint(0.0, sheet.height.toDouble())).y
      }
      val to = Offset(from.x, edge + 260f)
      for (i in 1..40) { ShadowLooper.idleMainLooper(4, TimeUnit.MILLISECONDS); move(id to from + (to - from) * (i / 40f)) }
      up(id)
    }
    settle(); waitForTheFile()
    val below = { ink: List<PenStroke> -> ink.filter { it.points.y(0) > hidden + 20 } }
    assertTrue("there is ink below the edge", below(before).isNotEmpty())
    assertEquals("nobody saw it go", below(before), below(strokes()))
    assertEquals(strokes().map { it.id }, saved(lesson).map { it.id })
  }
  @Test fun thePenGoesBelowTheEdgeOfAColumn() = beyondTheEdge(pen, pages = 2)
  @Test fun thePenGoesBelowTheEdgeOfASheet() = beyondTheEdge(pen, pages = 1)
  @Test fun theFingerGoesBelowTheEdgeOfAColumn() = beyondTheEdge(finger, pages = 2)
}
