package dev.pampa.pampanotes.quaderno

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.media.NotebookPdf
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import java.io.File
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

/** Lotto CC · The four choices of 24/12: a favourite pen at one touch, a handout inside the open note, a mouse which scrolls. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [32], application = Application::class, qualifiers = "it-w1280dp-h800dp-land-mdpi")
class LottoCCEditorTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val directory = File(app.filesDir, "quaderno")
  private val store by lazy { NotebookStore(directory) }
  private lateinit var model: QuadernoViewModel

  @Before fun receivers() {
    org.robolectric.Shadows.shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
  }
  @After fun clean() {
    directory.deleteRecursively()
    for (name in listOf("quaderno.device", "quaderno.ink")) app.getSharedPreferences(name, Application.MODE_PRIVATE).edit().clear().commit()
  }

  private class Handout(override val count: Int) : NotebookPdf {
    override val locked = false
    override suspend fun size(index: Int) = IntSize(620, 876)
    override suspend fun render(index: Int, target: IntSize): ImageBitmap =
      Bitmap.createBitmap(target.width, target.height, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.WHITE) }.asImageBitmap()
    override fun close() = Unit
  }
  private fun text(id: Int, vararg args: Any) = app.getString(id, *args)
  private fun button(label: Int) = rule.onNodeWithContentDescription(text(label))
  private fun ready() {
    rule.waitUntil(60_000L) { ShadowLooper.idleMainLooper(); !model.busy }
    rule.mainClock.advanceTimeBy(800)
    rule.waitForIdle()
  }
  private val state get() = model.session!!.state.value
  private val authenticator = NoteAuthenticator { _, _ -> NoteAuthOutcome.SUCCESS }
  private fun open(paginated: Boolean = true, pages: Int = 3, handout: Int = 2, locked: Boolean = false) {
    store.save(NotebookDocument(info = NoteInfo(id = "a", title = "Ottica", locked = locked), paginated = paginated, pages = List(pages) { NotePage(id = "p$it") }))
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle(), openPdf = { _, _ -> Handout(handout) }) }
    rule.setContent { QuadernoApp(model) }
    ready()
    rule.runOnIdle { model.open("a", authenticator) }
    ready()
    assertNull(model.message)
  }
  private val activity get() = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single()
  /** What the button really opens, and what the system's picker gives back. */
  private fun picked(): Boolean {
    ready()
    val picker = rule.runOnUiThread { org.robolectric.Shadows.shadowOf(activity).nextStartedActivityForResult } ?: return false
    assertEquals(Intent.ACTION_OPEN_DOCUMENT, picker.intent.action)
    rule.runOnUiThread { org.robolectric.Shadows.shadowOf(activity).receiveResult(picker.intent, Activity.RESULT_OK, Intent().setData(Uri.fromFile(pdf()))) }
    ready()
    return true
  }
  private fun insert(label: Int) {
    button(R.string.qn_insert).performClick()
    rule.onNodeWithText(text(label)).performScrollTo().performClick()
    rule.waitForIdle()
  }
  private fun shot(name: String) {
    val folder = System.getenv("QUADERNO_SHOTS") ?: return
    File(folder).mkdirs()
    rule.runOnUiThread {
      val view = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single().window.decorView
      val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
      view.draw(Canvas(image))
      File(folder, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
  }
  private fun sheet(): NotebookSheet {
    fun find(view: View): NotebookSheet? {
      if (view is NotebookSheet) return view
      if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
      return null
    }
    return checkNotNull(find(ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single().window.decorView))
  }
  private val tools get() = rule.runOnUiThread { sheet().tools }
  private val favorites get() = rule.onAllNodes(hasContentDescription(text(R.string.qlottocc_favorite, "").trim(), substring = true))
  private fun pdf() = File(app.cacheDir, "dispensa.pdf").apply { writeText("%PDF-1.6\n%%EOF") }
  private fun choosePdf(here: Boolean) {
    rule.runOnIdle { assertTrue(runBlocking { model.expectPdf(here) }) }
    rule.runOnIdle { model.addPdf(Uri.fromFile(pdf())) }
    ready()
  }
  private fun leftovers() = app.cacheDir.listFiles().orEmpty().filter { it.name.startsWith("qn-pdf-import-") }

  private val used get() = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, text(R.string.qlottocc_favorite_used))

  @Test fun aFavouritePenIsOneTouchAway() {
    open()
    favorites.assertCountEquals(3)
    shot("preferiti")
    favorites[0].assert(used)
    // The tool is the chosen one of its group, and only that.
    rule.onAllNodes(isSelected() and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)).assertCountEquals(1)
    val first = tools.pen
    favorites[2].performClick()
    rule.waitForIdle()
    favorites[2].assert(used)
    favorites[0].assert(!used)
    assertNotEquals(first.color, tools.pen.color)
    assertEquals(first.width, tools.pen.width)
    // From another tool it goes back to writing, with that pen.
    button(R.string.qtools_eraser).performClick()
    rule.waitForIdle()
    favorites[2].assert(!used)
    favorites[0].performClick()
    rule.waitForIdle()
    assertEquals(EditorTool.PEN, tools.selected)
    assertEquals(first, tools.pen)
    // Nothing went away to make room for them.
    for (label in listOf(R.string.qtools_undo, R.string.qtools_wheel, R.string.qtools_settings, R.string.qtools_laser)) button(label).assertIsDisplayed()
  }

  @Test @Config(qualifiers = "it-w800dp-h1280dp-port-mdpi") fun whereThereIsNoRoomTheBarStaysAsItWas() {
    open()
    favorites.assertCountEquals(0)
    for (label in listOf(R.string.qtools_undo, R.string.qtools_wheel, R.string.qtools_settings)) button(label).assertIsDisplayed()
  }

  @Test fun aHandoutGoesWhereOneIsReading() {
    open()
    insert(R.string.qlottocc_add_pdf)
    rule.onNodeWithText(text(R.string.qlottocc_pdf_where_detail, 1)).assertIsDisplayed()
    shot("dove-il-pdf")
    rule.onNodeWithText(text(R.string.qn_cancel)).performClick()
    assertFalse("nothing is opened", picked())
    insert(R.string.qlottocc_add_pdf)
    rule.onNodeWithText(text(R.string.qlottocc_pdf_here)).performClick()
    assertTrue(picked())
    assertEquals("a", model.session?.noteId)
    assertNull(model.message)
    val pages = state.document.pages
    assertEquals(listOf("p0", null, null, "p1", "p2"), pages.map { page -> page.id.takeIf { page.pdf == null } })
    assertEquals(listOf(0, 1), pages.mapNotNull { it.pdf?.index })
    assertEquals("the first of its pages is shown", pages[1].id, state.page.id)
    assertEquals(pages[1].id, rule.runOnUiThread { sheet().page.id })
    assertEquals("its words can be read at once", SaveState.SAVED, state.save)
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(); leftovers().isEmpty() }
    assertEquals(pages.map { it.id }, store.load("a").pages.map { it.id })
    button(R.string.qtools_undo).performClick()
    ready()
    assertEquals(listOf("p0", "p1", "p2"), state.document.pages.map { it.id })
  }

  @Test fun orBecomesANoteOfItsOwn() {
    open()
    insert(R.string.qlottocc_add_pdf)
    rule.onNodeWithText(text(R.string.qlottocc_pdf_new)).performClick()
    assertTrue(picked())
    assertNotEquals("a", model.session?.noteId)
    assertEquals(2, state.document.pages.size)
    assertEquals(3, store.load("a").pages.size)
    // On a sheet which goes on it is the only way, and nothing is asked.
    rule.runOnIdle { model.close() }
    ready()
    assertEquals("Back returns to where the PDF was asked for", "a", model.session?.noteId)
    rule.runOnIdle { model.close() }
    ready()
    assertNull(model.session)
    store.save(NotebookDocument(info = NoteInfo(id = "b", title = "Rotolo"), pages = listOf(NotePage(id = "r"))))
    rule.runOnIdle { model.open("b") }
    ready()
    insert(R.string.qn_add_pdf_note)
    rule.onNodeWithText(text(R.string.qlottocc_pdf_where)).assertDoesNotExist()
    assertTrue(picked())
    assertEquals(1, store.load("b").pages.size)
    assertNotEquals("b", model.session?.noteId)
  }

  /** The professor gives the handout out in the middle of the lesson. */
  @Test fun alsoWhileALessonIsRecorded() {
    open()
    assertTrue(model.session!!.reserveRecording(CaptureDraft(partId = "voce", title = "Lezione")))
    choosePdf(here = true)
    assertEquals(5, state.document.pages.size)
    assertNotNull(state.document.draft)
    rule.runOnIdle { model.session!!.undo() }
    ready()
    assertEquals("one step, as without a lesson", listOf("p0", "p1", "p2"), state.document.pages.map { it.id })
    assertNotNull("and the lesson goes on", state.document.draft)
  }

  /** The picker belongs to the system: opening it covers a protected note, and what was chosen comes back while it is covered. */
  @Test fun whatWasChosenForAProtectedNoteWaitsUntilItIsOpenedAgain() {
    open(locked = true)
    rule.runOnIdle { assertTrue(runBlocking { model.expectPdf(true) }) }
    rule.runOnUiThread { model.onAppBackground(); model.addPdf(Uri.fromFile(pdf())); model.onAppResume() }
    ready()
    assertTrue(model.relocked)
    assertEquals(3, state.document.pages.size)
    assertTrue("not even a copy while it is covered", leftovers().isEmpty())
    assertNull(model.message)
    rule.runOnUiThread { model.unlockActiveNote(authenticator) }
    ready()
    assertFalse(model.relocked)
    assertEquals(5, state.document.pages.size)
    // A photo is chosen in the same way.
    val photo = File(app.cacheDir, "foto.png").apply { outputStream().use { Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) } }
    rule.runOnUiThread {
      model.expectImage(SheetPoint(300.0, 300.0))
      model.onAppBackground(); model.insertImage(Uri.fromFile(photo)); model.onAppResume()
    }
    ready()
    assertTrue(state.document.pages.all { it.images.isEmpty() })
    rule.runOnUiThread { model.unlockActiveNote(authenticator) }
    ready()
    assertEquals(1, state.page.images.size)
    assertNull(model.message)
    // Who leaves the note instead has changed their mind.
    rule.runOnIdle { assertTrue(runBlocking { model.expectPdf(true) }) }
    rule.runOnUiThread { model.onAppBackground(); model.addPdf(Uri.fromFile(pdf())); model.onAppResume(); model.close() }
    ready()
    rule.runOnIdle { model.open("a", authenticator) }
    ready()
    assertEquals(5, state.document.pages.size)
  }

  @Test fun moreThanTheNoteCanHoldChangesNothingAndSaysSo() {
    open(handout = NotebookDocument.MAX_PAGES - 2)
    choosePdf(here = true)
    assertEquals(3, state.document.pages.size)
    assertEquals(app.resources.getQuantityString(R.plurals.qlottocc_pdf_too_many, NotebookDocument.MAX_PAGES - 2, NotebookDocument.MAX_PAGES - 2), model.message)
    assertTrue(leftovers().isEmpty())
  }

  private fun drag(tool: Int, source: Int) {
    var now = 50_000L
    val start = now
    rule.runOnUiThread {
      fun send(action: Int, y: Float) {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = tool })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { x = 600f; this.y = y; pressure = 1f; size = .05f })
        val buttons = if (tool == MotionEvent.TOOL_TYPE_MOUSE && action != MotionEvent.ACTION_UP) MotionEvent.BUTTON_PRIMARY else 0
        val event = MotionEvent.obtain(start, now, action, 1, props, coords, 0, buttons, 1f, 1f, 0, 0, source, 0)
        try { sheet().dispatchTouchEvent(event) } finally { event.recycle() }
        now += 40
      }
      send(MotionEvent.ACTION_DOWN, 500f)
      for (i in 1..6) send(MotionEvent.ACTION_MOVE, 500f - i * 40)
      send(MotionEvent.ACTION_UP, 260f)
    }
    rule.waitForIdle()
  }

  /** As the finger: it scrolls, and writes only where the finger writes too. */
  @Test fun aMouseFollowsTheRuleOfTheFinger() {
    open()
    val top = rule.runOnUiThread { sheet().transform!!.origin.y }
    drag(MotionEvent.TOOL_TYPE_MOUSE, InputDevice.SOURCE_MOUSE)
    assertTrue(rule.runOnUiThread { sheet().transform!!.origin.y } < top - 100)
    assertTrue(state.document.pages.all { it.strokes.isEmpty() })
    rule.runOnUiThread { model.device.chooseDrawWithFinger(true); model.close() }
    ready()
    rule.runOnIdle { model.open("a") }
    ready()
    drag(MotionEvent.TOOL_TYPE_MOUSE, InputDevice.SOURCE_MOUSE)
    assertEquals(1, state.document.pages.sumOf { it.strokes.size })
    // The wheel scrolls also where the button writes.
    val before = rule.runOnUiThread { sheet().transform!!.origin.y }
    rule.runOnUiThread {
      val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE })
      val coords = arrayOf(MotionEvent.PointerCoords().apply { x = 600f; y = 400f; setAxisValue(MotionEvent.AXIS_VSCROLL, -3f) })
      val wheel = MotionEvent.obtain(90_000L, 90_000L, MotionEvent.ACTION_SCROLL, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
      try { assertTrue(sheet().dispatchGenericMotionEvent(wheel)) } finally { wheel.recycle() }
    }
    rule.mainClock.advanceTimeBy(800)
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(); rule.runOnUiThread { sheet().transform!!.origin.y } < before - 20 }
    assertEquals(1, state.document.pages.sumOf { it.strokes.size })
  }
}
