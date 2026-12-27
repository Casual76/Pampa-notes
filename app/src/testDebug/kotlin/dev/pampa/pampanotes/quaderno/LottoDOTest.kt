package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageLink
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageLinks
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.media.NotebookPdf
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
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

/** Lotto DO · The index of a handout, its references and its addresses, touched where they are printed. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [32], application = Application::class, qualifiers = "it-w1280dp-h800dp-land-mdpi")
class LottoDOTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val directory = File(app.filesDir, "quaderno")
  private val store by lazy { NotebookStore(directory) }
  private lateinit var model: QuadernoViewModel
  private val handout = Handout()
  private val opened = mutableListOf<String>()

  @Before fun receivers() {
    org.robolectric.Shadows.shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
  }
  @After fun clean() {
    directory.deleteRecursively()
    app.getSharedPreferences("quaderno.device", Application.MODE_PRIVATE).edit().clear().commit()
    app.getSharedPreferences("quaderno.ink", Application.MODE_PRIVATE).edit().clear().commit()
  }

  private class Handout : NotebookPdf, FluidPageLinks {
    var gate: CompletableDeferred<Unit>? = null
    var asked = 0
    override val count = 12
    override val locked = false
    override suspend fun size(index: Int) = IntSize(620, 876)
    override suspend fun render(index: Int, target: IntSize): ImageBitmap =
      Bitmap.createBitmap(target.width, target.height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }.asImageBitmap()
    override suspend fun links(index: Int): List<FluidPageLink> {
      asked++
      gate?.await()
      if (index == 1) return listOf(FluidPageLink(NEXT, page = 0))
      if (index != 0) return emptyList()
      return listOf(
        FluidPageLink(NEXT, page = 1), FluidPageLink(FAR, page = 8, top = .5f), FluidPageLink(GONE, page = 11),
        FluidPageLink(SITE, uri = "https://www.unipi.it/ottica"), FluidPageLink(UNSAFE, uri = "intent://boh"),
        // The whole box of the index has a link of its own, as some programs write it.
        FluidPageLink(Rect(.05f, .08f, .95f, .32f), page = 3),
      )
    }
    override fun close() = Unit
  }

  private fun ready() {
    rule.waitUntil(60_000L) { ShadowLooper.idleMainLooper(); !model.busy }
    rule.mainClock.advanceTimeBy(800)
    rule.waitForIdle()
  }
  private val page get() = model.session!!.state.value.page
  private val index get() = model.session!!.state.value.index
  private fun open(first: NotePage.() -> NotePage = { this }) {
    val file = File(app.cacheDir, "dispensa.pdf").apply { writeText("%PDF-1.6\n%%EOF") }
    val asset = Asset(NotebookArchive.sha256(file), file.length(), "application/pdf")
    store.save(NotebookDocument(info = NoteInfo(id = "a", title = "Dispensa"), paginated = true,
      pages = List(11) { NotePage(id = "p$it", width = 1080f, height = 1526f, pdf = PdfBackground(asset, it)).let { page -> if (it == 0) page.first() else page } }),
      mapOf(asset.sha256 to file))
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle(), openPdf = { _, _ -> handout }) }
    rule.setContent { QuadernoApp(model, onOpenLink = { opened += it }) }
    ready()
    rule.runOnIdle { model.open("a") }
    ready()
    assertNull(model.message)
  }
  private fun sheet(): NotebookSheet {
    fun find(view: View): NotebookSheet? = view as? NotebookSheet
      ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { find(group.getChildAt(it)) } }
    return checkNotNull(find(ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single().window.decorView))
  }

  private var now = 10_000L
  private var start = 0L
  private fun send(action: Int, at: SheetPoint, tool: Int, dy: Float = 0f) {
    rule.runOnUiThread {
      val sheet = sheet()
      val screen = checkNotNull(sheet.transform).toScreen(at)
      if (action == MotionEvent.ACTION_DOWN) start = now
      val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = tool })
      val coords = arrayOf(MotionEvent.PointerCoords().apply { x = screen.x.toFloat(); y = screen.y.toFloat() + dy; pressure = 1f; size = .05f })
      val source = if (tool == MotionEvent.TOOL_TYPE_STYLUS) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN
      val event = MotionEvent.obtain(start, now, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, source, 0)
      try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
      now += 16
    }
    rule.waitForIdle()
  }
  private fun middle(area: Rect) = SheetPoint(area.center.x * 1080.0, area.center.y * 1526.0)
  private fun rest() {
    repeat(20) { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); Thread.sleep(15); rule.waitForIdle() }
    now += 2_000
    ready()
  }
  private fun touch(area: Rect, tool: Int = MotionEvent.TOOL_TYPE_FINGER, dy: Float = 0f) = touch(middle(area), tool, dy)
  private fun touch(at: SheetPoint, tool: Int = MotionEvent.TOOL_TYPE_FINGER, dy: Float = 0f) {
    send(MotionEvent.ACTION_DOWN, at, tool)
    if (dy != 0f) send(MotionEvent.ACTION_MOVE, at, tool, dy)
    send(MotionEvent.ACTION_UP, at, tool, dy)
    rest()
  }
  private fun reading(on: Boolean) {
    rule.onNodeWithContentDescription(app.getString(if (on) R.string.qn_reading else R.string.qn_reading_leave)).performClick()
    ready()
  }
  private fun back(page: Int) = rule.onNodeWithText(app.getString(R.string.qlottoda_back, page))
  private fun atTheIndex() { rule.runOnUiThread { model.session!!.showPage(0) }; ready() }

  @Test fun aLineOfTheIndexOpensItsPageAndOneComesBack() {
    open()
    touch(NEXT)
    assertEquals(1, index)
    // Nobody knew how far it was: the way back is there for a page too.
    back(1).performClick()
    ready()
    assertEquals(0, index)
    touch(FAR)
    assertEquals(8, index)
    val seen = rule.runOnUiThread { sheet().visibleArea()!! }
    assertTrue("the place on that page, and not its beginning: $seen", seen.top > 1526 * .3)
    back(1).performClick()
    ready()
    assertEquals(0, index)
    assertEquals("the page is read once", 1, handout.asked)
    assertTrue(model.session!!.state.value.document.pages.all { it.strokes.isEmpty() })
    assertFalse("nothing to undo", model.session!!.state.value.canUndo)
  }

  @Test fun anAddressOpensOutsideAndWhatIsNotOneDoesNothing() {
    open()
    touch(SITE)
    assertEquals(listOf("https://www.unipi.it/ottica"), opened)
    touch(UNSAFE)
    touch(Rect(.4f, .9f, .6f, .92f))
    assertEquals(1, opened.size)
    assertEquals(0, index)
  }

  @Test fun aPageWhichHasLeftTheNoteIsNowhere() {
    open()
    touch(GONE)
    // Around it there is the box of the whole index.
    assertEquals(3, index)
  }

  @Test fun onlyAShortTouchOfAFingerFollowsIt() {
    open()
    touch(NEXT, MotionEvent.TOOL_TYPE_STYLUS)
    assertEquals("the pen writes", 1, page.strokes.size)
    assertEquals(0, index)
    rule.runOnUiThread { model.session!!.undo() }; ready()
    // Scrolling from there.
    touch(NEXT, dy = 60f)
    assertEquals(0, index)
    atTheIndex()
    // With the pen just over the sheet, that is the hand which writes.
    rule.runOnUiThread {
      val props = arrayOf(MotionEvent.PointerProperties().apply { id = 3; toolType = MotionEvent.TOOL_TYPE_STYLUS })
      val coords = arrayOf(MotionEvent.PointerCoords().apply { x = 400f; y = 400f })
      val near = MotionEvent.obtain(now, now, MotionEvent.ACTION_HOVER_ENTER, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
      try { sheet().dispatchGenericMotionEvent(near) } finally { near.recycle() }
      now += 16
    }
    touch(NEXT)
    assertEquals(0, index)
    touch(NEXT)
    assertEquals(1, index)
  }

  @Test fun whileReadingAlsoThePenFollowsIt() {
    open()
    reading(true)
    touch(NEXT, MotionEvent.TOOL_TYPE_STYLUS)
    assertEquals(1, index)
    assertTrue(model.session!!.state.value.document.pages.all { it.strokes.isEmpty() })
  }

  /** Some handouts have a bar of links on every page: two touches there are to enlarge, as everywhere else. */
  @Test fun twoTouchesOverALinkEnlarge() {
    open()
    // The first answer is already known: it comes at once.
    touch(SITE)
    opened.clear()
    val zoom = rule.runOnUiThread<Double> { sheet().transform!!.zoom }
    repeat(2) {
      send(MotionEvent.ACTION_DOWN, middle(SITE), MotionEvent.TOOL_TYPE_FINGER)
      send(MotionEvent.ACTION_UP, middle(SITE), MotionEvent.TOOL_TYPE_FINGER)
      // The answer has all the time to arrive, and for the finger only a moment has passed.
      repeat(30) { Thread.sleep(5); ShadowLooper.idleMainLooper() }
      now += 60
    }
    rest()
    assertTrue(rule.runOnUiThread<Double> { sheet().transform!!.zoom } > zoom * 1.5)
    assertEquals(emptyList<String>(), opened)
    assertEquals(0, index)
  }

  /** The second page is seen under the first one, which is still the open one. */
  @Test fun oneComesBackToThePageWhichWasTouched() {
    open()
    val slot = rule.runOnUiThread<dev.pampa.pampanotes.core.quaderno.input.PageStrip.Slot> { sheet().strip.slot(1) }
    rule.runOnUiThread { sheet().run { display(transform!!.panBy(0.0, height * .5 - transform!!.toScreen(SheetPoint(0.0, slot.top)).y)) } }
    rule.waitForIdle()
    assertEquals(0, index)
    touch(SheetPoint(NEXT.center.x * 1080 * slot.scale, slot.top + NEXT.center.y * 1526 * slot.scale))
    assertEquals("it leads to the first one", 0, index)
    back(2).performClick(); ready()
    assertEquals(1, index)
  }

  @Test fun whoHasGoneElsewhereWhileThePdfWasSlowStaysThere() {
    open()
    fun late(meanwhile: () -> Unit) {
      val gate = CompletableDeferred<Unit>().also { handout.gate = it }
      touch(SITE)
      meanwhile()
      rule.waitForIdle()
      gate.complete(Unit)
      rest()
      handout.gate = null
      assertEquals(emptyList<String>(), opened)
    }
    late { rule.onNodeWithContentDescription(app.getString(R.string.qn_options)).performClick() }
  }

  @Test fun whatCoversItComesFirst() {
    val at = middle(FAR)
    val points = InkPoints.Builder().apply { add(at.x.toFloat() - 200, at.y.toFloat(), 0, .5f); add(at.x.toFloat() + 200, at.y.toFloat(), 8, .5f) }.build()
    open { copy(strokes = listOf(PenStroke(brush = Brush.TAPE, width = 60f, color = 0xffffe066.toInt(), points = points))) }
    touch(FAR)
    assertEquals("the tape is lifted", 0, index)
    rule.runOnUiThread { assertTrue(sheet().study.revealed.isNotEmpty()) }
  }

  @Test fun whoHasGoneOnIsNotCalledBack() {
    open()
    val gate = CompletableDeferred<Unit>().also { handout.gate = it }
    touch(NEXT)
    assertEquals(0, index)
    // The next contact, wherever it is, and before it is known what it wants.
    send(MotionEvent.ACTION_DOWN, middle(Rect(.4f, .9f, .6f, .92f)), MotionEvent.TOOL_TYPE_FINGER)
    gate.complete(Unit)
    rest()
    send(MotionEvent.ACTION_UP, middle(Rect(.4f, .9f, .6f, .92f)), MotionEvent.TOOL_TYPE_FINGER)
    assertEquals(0, index)
  }

  /** A sheet scanned on its side, and turned: the links go with what is printed. */
  @Test fun onATurnedPageTheyAreWhereTheyAreSeen() {
    open()
    rule.runOnUiThread { assertTrue(model.session!!.turnPdfPages(setOf("p0"))) }
    ready()
    assertEquals(1526f, page.width)
    // A quarter to the right: what was at the top is on the right side.
    touch(SheetPoint((1 - NEXT.center.y) * page.width.toDouble(), NEXT.center.x * page.height.toDouble()))
    assertEquals(1, index)
  }

  @Test fun theMarkerGoesStraightOnlyIfAsked() {
    open()
    fun mark(): PenStroke {
      val tool = MotionEvent.TOOL_TYPE_STYLUS
      val path = listOf(200.0 to 700.0, 300.0 to 716.0, 400.0 to 690.0, 500.0 to 712.0, 700.0 to 708.0)
      path.forEachIndexed { i, (x, y) -> send(if (i == 0) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_MOVE, SheetPoint(x, y), tool) }
      send(MotionEvent.ACTION_UP, SheetPoint(700.0, 708.0), tool)
      rest()
      return page.strokes.last()
    }
    rule.onNodeWithContentDescription(app.getString(R.string.qtools_highlighter)).performClick(); ready()
    assertTrue("as it was drawn", mark().points.size > 2)
    rule.onNodeWithContentDescription(app.getString(R.string.qtools_highlighter)).performClick(); ready()
    rule.onNodeWithText(app.getString(R.string.qtools_tape_straight)).performScrollTo().performClick(); ready()
    rule.onNodeWithContentDescription(app.getString(R.string.qtools_highlighter)).performClick(); ready()
    val straight = mark()
    assertEquals(2, straight.points.size)
    assertEquals("level", straight.points.y(0), straight.points.y(1), 0f)
    assertEquals(700f, straight.points.x(1), 2f)
    assertEquals(EditorTool.HIGHLIGHTER, rule.runOnUiThread<EditorTool> { sheet().tools.selected })
  }

  private companion object {
    val NEXT = Rect(.1f, .1f, .5f, .12f)
    val FAR = Rect(.1f, .14f, .5f, .16f)
    val GONE = Rect(.1f, .18f, .5f, .2f)
    val SITE = Rect(.1f, .4f, .5f, .42f)
    val UNSAFE = Rect(.1f, .6f, .5f, .62f)
  }
}
