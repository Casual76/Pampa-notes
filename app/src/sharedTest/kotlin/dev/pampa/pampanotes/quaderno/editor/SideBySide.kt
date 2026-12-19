package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.rules.ActivityScenarioRule
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.NoteAuthOutcome
import dev.pampa.pampanotes.quaderno.NoteAuthenticator
import dev.pampa.pampanotes.quaderno.QuadernoApp
import dev.pampa.pampanotes.quaderno.QuadernoViewModel
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.*

/** What one half shows: its note, the active page, the zoom and the paper under the centre of the view. */
internal data class Half(val note: String, val page: Int, val zoom: Double, val centerPage: Int, val x: Double, val y: Double)

/**
 * A lesson and its exercises next to each other, in a window whose size belongs to the test. Contacts are real
 * events sent from the window root, so they cross the same controls as a hand. Shared by JVM and device tests.
 * [pause] lets that many milliseconds pass: the clock of the test, or the real one. [patience] is how long a file or
 * the first load may take, in real milliseconds: a software emulator needs more than the JVM.
 */
internal class SideBySide(
  val rule: AndroidComposeTestRule<ActivityScenarioRule<ComponentActivity>, ComponentActivity>,
  val app: Application,
  private val pause: (Long) -> Unit,
  width: Int = 1280,
  height: Int = 800,
  private val patience: Long = 20_000L,
) {
  private inner class Window(width: Int, height: Int) : WindowInfo {
    var size by mutableStateOf(DpSize(width.dp, height.dp))
    override val isWindowFocused get() = true
    override val containerDpSize get() = size
    override val containerSize get() =
      IntSize((size.width.value * density).roundToInt(), (size.height.value * density).roundToInt())
  }

  val density = app.resources.displayMetrics.density
  private val window = Window(width, height)
  private var mounted by mutableStateOf(true)
  val auth = NoteAuthenticator { _, _ -> NoteAuthOutcome.SUCCESS }
  var handle = SavedStateHandle()
    private set
  lateinit var model: QuadernoViewModel
    private set
  lateinit var lesson: NotebookDocument
  lateinit var exercises: NotebookDocument

  fun start(prepare: QuadernoViewModel.() -> Unit = {}) {
    rule.runOnUiThread { model = QuadernoViewModel(app, handle).apply(prepare) }
    show()
    settle()
  }

  private fun show() = rule.runOnUiThread {
    rule.activity.setContent {
      val holder = rememberSaveableStateHolder()
      CompositionLocalProvider(LocalWindowInfo provides window) {
        Box(Modifier.fillMaxSize().wrapContentSize(Alignment.TopStart, unbounded = true)) {
          Box(Modifier.requiredSize(window.size.width, window.size.height)) {
            if (mounted) holder.SaveableStateProvider("quaderno") { QuadernoApp(model, authenticator = auth) }
          }
        }
      }
    }
  }

  /** A rotation: another Activity with the saved state, and the same model. */
  fun recreate() {
    rule.activityRule.scenario.recreate()
    show()
  }

  fun settle() {
    rule.waitUntil(patience) { pause(1); !model.busy }
    rule.waitForIdle()
    pause(1)
    rule.waitForIdle()
  }

  /** Does [steps] without waiting for the pages which are moving, then lets everything rest. */
  fun hurry(steps: () -> Unit) {
    rule.mainClock.autoAdvance = false
    try { steps() } finally { rule.mainClock.autoAdvance = true }
    settle(); pause(2_000); settle()
  }

  /** Inside [hurry]: frame by frame, only as long as the files need. */
  fun until(what: String, done: () -> Boolean) {
    val end = System.nanoTime() + patience * 1_000_000L
    while (!rule.runOnUiThread<Boolean> { done() && !model.busy }) {
      assertTrue("waiting for $what", System.nanoTime() < end)
      pause(1); rule.mainClock.advanceTimeByFrame(); Thread.sleep(1)
    }
  }

  fun opened(note: NotebookDocument) = until(note.info.title) { model.session?.noteId == note.info.id }
  fun moving(ms: Long) = rule.mainClock.advanceTimeBy(ms)

  // ---------- Two invented notes ----------

  private fun written(title: String, count: Int, ink: Int) = NotebookDocument(
    info = NoteInfo(title = title, folderId = NoteInfo.ROOT),
    pages = (1..count).map { page ->
      NotePage(
        text = PageText("$title · $page\n" + (1..12).joinToString("\n") { "Riga $it: integrali e sostituzioni." }),
        strokes = List(ink + page) { line ->
          val points = InkPoints.Builder().apply {
            for (i in 0..10) add(120f + (line % 4) * 220f + i * 18f, 500f + (line / 4) * 160f + (i % 2) * 14f, i * 8, .6f)
          }.build()
          PenStroke(points = points)
        },
      )
    },
    paginated = true,
  )

  fun openBoth(prepare: QuadernoViewModel.() -> Unit = {}) {
    start(prepare)
    // Long enough to read away from the end, where each half stops at a place of its own: the pane is the taller one.
    lesson = model.store.save(written("Analisi, lezione 12", 7, 2))
    exercises = model.store.save(written("Esercizi, foglio 5", 6, 0))
    open(lesson)
    beside(exercises)
  }

  fun open(note: NotebookDocument) { rule.runOnUiThread { model.open(note.info.id, auth) }; settle() }
  fun beside(note: NotebookDocument) { rule.runOnUiThread { model.openReference(note.info.id, auth) }; settle() }

  /**
   * Both notes away from their first page, enlarged and moved. The lesson starts from page 3 and the exercises from
   * page 2, but a tall window shows more than one page, so the same gesture can make the next one current.
   */
  fun readBoth(): Pair<Half, Half> {
    rule.runOnIdle { editor().scrollToPage(2) }; settle()
    look(editor(), 1.5f, Offset(-.05f, -.1f))
    tapPane(R.string.qn_next)
    look(pane()!!, 1.8f, Offset(0f, -.15f))
    val left = half(editor())
    val right = half(pane())
    assertTrue("the lesson has left its first page: $left", left.page >= 2)
    assertTrue("the exercises have left their first page: $right", right.page >= 1)
    assertEquals(1.5, left.zoom, .08)
    assertEquals(1.8, right.zoom, .08)
    return left to right
  }

  // ---------- The window and the process ----------

  fun resize(width: Int, height: Int = window.size.height.value.roundToInt(), settle: Boolean = true) {
    rule.runOnUiThread { window.size = DpSize(width.dp, height.dp) }
    if (settle) settle() else rule.waitForIdle()
  }

  fun home() {
    rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED); settle()
    rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED); settle()
  }

  /** Only the saved state and the files remain. [meanwhile] is what happens before the app is opened again. */
  fun dieAndReturn(meanwhile: () -> Unit = {}) {
    rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
    rule.runOnUiThread { mounted = false }
    settle()
    meanwhile()
    // As Android does when it stops the page: whoever decides only now what to leave writes it into the handle.
    rule.runOnUiThread { handle.savedStateProvider().saveState() }
    val kept = SavedStateHandle(handle.keys().associateWith { handle.get<Any?>(it) })
    rule.runOnUiThread { handle = kept; model = QuadernoViewModel(app, kept); mounted = true }
    rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    settle()
  }

  // ---------- The two halves ----------

  val root: View get() = rule.activity.window.decorView

  private fun sheets() = buildList {
    fun walk(view: View) {
      if (view is NotebookSheet && view.isAttachedToWindow && view.width > 0) add(view)
      if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
    }
    walk(root)
  }

  /** The pane is the only sheet without wet ink. */
  fun pane(): NotebookSheet? = sheets().firstOrNull { it.readingOnly && !it.wet.enabled }
  fun editor(): NotebookSheet = pane().let { pane -> sheets().first { it !== pane } }

  fun half(sheet: NotebookSheet?): Half = rule.runOnIdle {
    val view = checkNotNull(checkNotNull(sheet) { "This half is missing" }.transform)
    val center = view.toSheet(view.viewport.center)
    val slot = sheet.strip.pageAt(center.y) ?: sheet.strip.nearestPage(center.y)
    val local = slot.toPage(SheetPoint(center.x, center.y))
    Half(sheet.noteId, sheet.activeIndex, view.zoom, slot.index, local.x, local.y)
  }

  fun assertPlace(what: String, expected: Half, sheet: NotebookSheet?) {
    val actual = half(sheet)
    assertTrue("$what: expected $expected, found $actual", expected.note == actual.note && expected.page == actual.page &&
      expected.centerPage == actual.centerPage && abs(expected.zoom - actual.zoom) < .02 &&
      abs(expected.x - actual.x) < 4 && abs(expected.y - actual.y) < 4)
  }

  private fun inPane(label: Int) = rule.onNode(
    hasContentDescription(app.getString(label)) and hasAnyAncestor(hasTestTag("qsplit:pane")), useUnmergedTree = true)
  fun tapPane(label: Int) { inPane(label).performClick(); settle() }
  fun swap() = tapPane(R.string.qlotto6_split_swap)
  fun onPane(label: Int): Offset = inPane(label).fetchSemanticsNode().boundsInWindow.center

  private fun labelled(label: Int) = rule.onAllNodesWithContentDescription(app.getString(label), useUnmergedTree = true)
  fun shows(label: Int) = labelled(label).fetchSemanticsNodes().isNotEmpty()
  fun tap(label: Int) { labelled(label).onFirst().performClick(); settle() }
  /** On the bar of a wide editor, in its options when the bar has no room for it. */
  private fun command(label: Int) {
    if (shows(label)) return tap(label)
    tap(R.string.qn_options)
    rule.onNode(hasText(app.getString(label)) and hasClickAction()).performScrollTo().performClick(); settle()
  }

  // ---------- Ink ----------

  fun strokes(): List<PenStroke> = rule.runOnIdle { model.session!!.state.value.document.pages.flatMap { it.strokes } }
  fun saved(note: NotebookDocument) = model.store.load(note.info.id).pages.flatMap { it.strokes }
  fun waitForTheFile() = rule.waitUntil(patience) { pause(50); model.session!!.state.value.save == SaveState.SAVED }

  fun at(sheet: NotebookSheet, x: Float, y: Float): Offset = rule.runOnIdle {
    val origin = IntArray(2).also(sheet::getLocationInWindow)
    Offset(origin[0] + sheet.width * x, origin[1] + sheet.height * y)
  }

  fun draw(from: Offset, tool: Int = MotionEvent.TOOL_TYPE_STYLUS) = Contacts().run {
    val id = down(from, tool)
    write(id, 1..12)
    up(id)
    settle()
  }

  private fun look(sheet: NotebookSheet, zoom: Float, move: Offset) {
    val a = at(sheet, .4f, .45f)
    val b = at(sheet, .6f, .55f)
    val middle = (a + b) / 2f
    Contacts().run {
      val first = down(a); val second = down(b)
      for (i in 1..10) {
        val scale = 1f + (zoom - 1f) * i / 10
        pause(16)
        move(first to middle + (a - middle) * scale, second to middle + (b - middle) * scale)
      }
      up(second); up(first)
    }
    settle()
    val from = at(sheet, .5f, .6f)
    Contacts().run {
      val finger = down(from)
      for (i in 1..12) { pause(16); move(finger to from + Offset(sheet.width * move.x, sheet.height * move.y) * (i / 12f)) }
      // A still end: no fling.
      repeat(6) { pause(16); move(finger to from + Offset(sheet.width * move.x, sheet.height * move.y)) }
      up(finger)
    }
    settle()
  }

  /** One gesture of any number of contacts. Sizes are in dp, as the thresholds for the palm. */
  inner class Contacts {
    private inner class Contact(val id: Int, val tool: Int, val start: Offset, var size: Float, var at: Offset = start)
    private val down = SystemClock.uptimeMillis()
    private val contacts = ArrayList<Contact>()

    private fun send(action: Int, flags: Int = 0) = rule.runOnIdle {
      val props = Array(contacts.size) { i -> MotionEvent.PointerProperties().apply { id = contacts[i].id; toolType = contacts[i].tool } }
      val coords = Array(contacts.size) { i -> MotionEvent.PointerCoords().apply {
        x = contacts[i].at.x; y = contacts[i].at.y; pressure = .6f
        touchMajor = contacts[i].size * density; touchMinor = contacts[i].size * density
      } }
      val pen = contacts.any { it.tool == MotionEvent.TOOL_TYPE_STYLUS }
      val source = InputDevice.SOURCE_TOUCHSCREEN or if (pen) InputDevice.SOURCE_STYLUS else 0
      val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, contacts.size, props, coords, 0, 0,
        1f, 1f, 0, 0, source, flags)
      try { root.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    private fun pointer(action: Int, index: Int) = action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)

    fun down(at: Offset, tool: Int = MotionEvent.TOOL_TYPE_FINGER, size: Float = if (tool == MotionEvent.TOOL_TYPE_FINGER) 8f else 0f): Int {
      val id = (contacts.maxOfOrNull { it.id } ?: -1) + 1
      contacts += Contact(id, tool, at, size)
      send(if (contacts.size == 1) MotionEvent.ACTION_DOWN else pointer(MotionEvent.ACTION_POINTER_DOWN, contacts.lastIndex))
      return id
    }
    fun move(vararg places: Pair<Int, Offset>) {
      for ((id, at) in places) contacts.single { it.id == id }.at = at
      send(MotionEvent.ACTION_MOVE)
    }
    /** A contact which changes size also moves its centre a little. */
    fun grow(id: Int, size: Float) {
      val contact = contacts.single { it.id == id }
      contact.size = size
      move(id to contact.at + Offset(1f, 1f))
    }
    /** Samples 15 px apart, from where this contact landed. */
    fun write(id: Int, samples: IntRange) {
      for (i in samples) { pause(8); move(id to contacts.single { it.id == id }.start + Offset(i * 15f, 0f)) }
    }
    fun up(id: Int, withdrawn: Boolean = false) {
      val index = contacts.indexOfFirst { it.id == id }
      val flags = if (withdrawn) MotionEvent.FLAG_CANCELED else 0
      send(if (contacts.size == 1) MotionEvent.ACTION_UP else pointer(MotionEvent.ACTION_POINTER_UP, index), flags)
      contacts.removeAt(index)
    }
    fun cancel() { send(MotionEvent.ACTION_CANCEL); contacts.clear() }
    fun tap(at: Offset, size: Float = 8f, withdrawn: Boolean = false) {
      val finger = down(at, size = size)
      pause(40)
      up(finger, withdrawn)
    }
  }

  // ---------- A note which returns at once, the same on the tablet ----------

  /** Two quick ⇄, then the library and the same note again. Each time a stroke is written and read from the file. */
  fun quickReturn(): Int {
    openBoth()
    val before = saved(lesson).map { it.id }
    fun writes(count: Int) {
      assertEquals(lesson.info.id, model.session!!.noteId)
      draw(at(editor(), .25f, .5f + count * .1f))
      waitForTheFile()
      assertEquals("strokes in the document", before.size + count, strokes().size)
      assertEquals("strokes in the file", strokes().map { it.id }, saved(lesson).map { it.id })
    }
    hurry {
      rule.runOnUiThread { model.swapWithReference(auth) }; opened(exercises); moving(32)
      rule.runOnUiThread { model.swapWithReference(auth) }; opened(lesson)
    }
    writes(1)
    tapPane(R.string.qlotto6_split_close)
    hurry {
      rule.runOnUiThread { model.close() }; until("the library") { model.session == null }; moving(50)
      rule.runOnUiThread { model.open(lesson.info.id, auth) }; opened(lesson)
    }
    writes(2)
    dieAndReturn()
    assertEquals("after the process", before.size + 2, saved(lesson).size)
    assertTrue(saved(lesson).map { it.id }.containsAll(before))
    assertEquals(exercises.pages.sumOf { it.strokes.size }, saved(exercises).size)
    return 2
  }

  // ---------- A whole lesson, the same on the tablet ----------

  /** Returns the strokes written while something happened to the window, each found where it began. */
  fun wholeLesson(narrow: Int, wide: Int): Int {
    openBoth()
    val (left, right) = readBoth()
    repeat(2) {
      swap()
      assertPlace("exercises in the editor", right, editor())
      assertPlace("lesson in the pane", left, pane())
      swap()
      assertPlace("lesson in the editor", left, editor())
      assertPlace("exercises in the pane", right, pane())
    }
    home()
    resize(narrow)
    assertNull(pane())
    resize(wide)
    assertPlace("exercises after the narrow window", right, pane())

    val before = strokes().size
    Contacts().run {
      val pen = down(at(editor(), .2f, .5f), MotionEvent.TOOL_TYPE_STYLUS)
      write(pen, 1..6)
      resize(narrow, settle = false)
      write(pen, 7..12)
      up(pen)
    }
    settle()
    assertEquals("the stroke under the pen during a resize", before + 1, strokes().size)
    resize(wide)

    Contacts().run {
      val pen = down(at(editor(), .2f, .6f), MotionEvent.TOOL_TYPE_STYLUS)
      write(pen, 1..6)
      tap(onPane(R.string.qlotto6_split_swap), size = 90f)
      settle()
      assertEquals("a palm must not swap", lesson.info.id, model.session!!.noteId)
      tap(onPane(R.string.qlotto6_split_swap))
      settle()
      write(pen, 7..12)
      up(pen)
    }
    settle()
    assertEquals(exercises.info.id, model.session!!.noteId)
    assertEquals("the stroke belongs to the lesson", before + 2, saved(lesson).size)
    assertEquals(exercises.pages.sumOf { it.strokes.size }, saved(exercises).size)
    swap()

    val dark = !rule.runOnIdle { pane()!!.dark }
    tapPane(if (dark) R.string.qn_dark else R.string.qn_light)
    command(R.string.qn_fullscreen)
    swap()
    assertTrue("a swap keeps the full screen", shows(R.string.qn_fullscreen_leave))
    assertEquals("a swap keeps the pane's paper", dark, rule.runOnIdle { pane()!!.dark })
    swap()
    tap(R.string.qn_fullscreen_leave)

    val kept = half(pane())
    dieAndReturn()
    assertEquals(lesson.info.id, model.session!!.noteId)
    assertPlace("exercises after the process came back", kept, pane())
    return 2
  }
}
