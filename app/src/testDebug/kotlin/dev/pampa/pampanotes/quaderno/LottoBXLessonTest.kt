package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.antigravity.fluidengine.scan.FluidScanCamera
import dev.antigravity.fluidengine.scan.FluidScanCameraProblem
import dev.antigravity.fluidengine.scan.FluidScanFrame
import dev.antigravity.fluidengine.scan.FluidScanResult
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.media.QuadernoScanFormat
import dev.pampa.pampanotes.quaderno.media.ScanFormat
import dev.pampa.pampanotes.quaderno.media.scanFormat
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.awaitCancellation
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

/** Lotto BX · In the middle of a lesson: the blackboard enters the note while the voice is recorded, and a finger moves it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [32], application = Application::class, qualifiers = "it-w1280dp-h800dp-land-mdpi")
class LottoBXLessonTest {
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
    app.getSharedPreferences("quaderno.device", Application.MODE_PRIVATE).edit().clear().commit()
  }

  private class Blackboard : FluidScanCamera {
    override var aspect by mutableStateOf(4f / 3f)
    override var ready by mutableStateOf(true)
    override var problem by mutableStateOf<FluidScanCameraProblem?>(null)
    override val hasTorch = true
    override var torch by mutableStateOf(false)
    var broken: Throwable? = null
    var looked = 0
    var asked = 0
    override fun permissionChanged() { asked++ }
    @Composable override fun Preview(modifier: Modifier) { Box(modifier.background(androidx.compose.ui.graphics.Color.DarkGray)) }
    override suspend fun analyze(analyzer: (FluidScanFrame) -> Unit) { looked++; awaitCancellation() }
    override suspend fun capture(): Bitmap {
      broken?.let { throw it }
      return Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
    }
  }

  private fun text(id: Int) = app.getString(id)
  private fun button(label: Int) = rule.onNodeWithContentDescription(text(label))
  private fun ready() {
    rule.waitUntil(20_000L) { ShadowLooper.idleMainLooper(); !model.busy }
    rule.mainClock.advanceTimeBy(800)
    rule.waitForIdle()
  }
  private fun open(note: NotebookDocument, camera: FluidScanCamera? = null, files: Map<String, File> = emptyMap()) {
    store.save(note, files)
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    rule.setContent { QuadernoApp(model, scanCamera = camera) }
    ready()
    rule.runOnIdle { model.open(note.info.id) }
    ready()
    assertNull(model.message)
  }
  private val page get() = model.session!!.state.value.page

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

  @Test fun theBlackboardEntersTheNoteWhileTheVoiceIsRecorded() {
    val camera = Blackboard()
    open(NotebookDocument(info = NoteInfo(id = "a", title = "Lezione")), camera)
    assertTrue(model.session!!.reserveRecording(CaptureDraft(partId = "voce", title = "Lezione")))
    button(R.string.qn_insert).performClick()
    rule.onNodeWithText(text(R.string.qlottobx_take_photo)).performScrollTo().performClick()
    rule.waitForIdle()
    button(R.string.qlottobx_shutter).assertIsDisplayed()
    shot("scatta")
    button(R.string.qlottobx_light).performClick()
    assertTrue(camera.torch)
    assertEquals("the shape of the scene comes with its first frame", 1, camera.looked)
    // Once it does not go, for lack of memory too: it says so, and the camera stays there.
    camera.broken = OutOfMemoryError()
    button(R.string.qlottobx_shutter).performClick()
    rule.waitUntil(5_000) { rule.onAllNodesWithText(text(R.string.qn_photo_failed)).fetchSemanticsNodes().isNotEmpty() }
    assertTrue(page.images.isEmpty())
    camera.broken = null
    button(R.string.qlottobx_shutter).performClick()
    rule.waitUntil(20_000) { ShadowLooper.idleMainLooper(); page.images.isNotEmpty() && !model.busy }
    rule.waitForIdle()
    button(R.string.qlottobx_shutter).assertDoesNotExist()
    assertNull(model.message)
    val photo = page.images.single()
    assertEquals("the whole picture", 800f / 600f, photo.width / photo.height, .02f)
    assertEquals("the recording goes on", "voce", model.session!!.state.value.document.draft?.partId)
    val saved = store.load("a")
    assertEquals(photo.asset, saved.pages.single().images.single().asset)
    assertTrue(File(app.cacheDir, "quaderno-scan-staging").listFiles().orEmpty().isEmpty())
  }

  private fun blackboard() = Bitmap.createBitmap(80, 60, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }

  /** The voice ends, or something else is saved, in the instant of the picture. */
  @Test fun aPictureWaitsForWhatIsBeingSaved() {
    store.save(NotebookDocument(info = NoteInfo(id = "b", title = "Altra")))
    open(NotebookDocument(info = NoteInfo(id = "a", title = "Lezione")), Blackboard())
    val shot = blackboard()
    rule.runOnUiThread {
      model.takePhoto(SheetPoint(540.0, 300.0))
      model.renameNote("b", "Un altro nome")
      assertTrue(model.busy)
      model.photoTaken(shot)
    }
    ready()
    rule.waitUntil(20_000) { ShadowLooper.idleMainLooper(); !model.busy && page.images.isNotEmpty() }
    assertNull(model.message)
    assertTrue(shot.isRecycled)
    assertNull(model.scanTarget)
    assertEquals("Un altro nome", store.inspect("b").info.title)
  }

  /** The voice asked for room on the disk in the same moment: its words are not covered by those of the picture. */
  @Test fun whatTheVoiceSaysStaysAboveThePicture() {
    open(NotebookDocument(info = NoteInfo(id = "a", title = "Lezione")), Blackboard())
    val spoilt = blackboard().apply { recycle() }
    rule.runOnUiThread { model.takePhoto(SheetPoint(540.0, 300.0)); model.message = "La voce aspetta spazio."; model.photoTaken(spoilt) }
    ready()
    assertEquals("La voce aspetta spazio.\n" + text(R.string.qn_photo_failed), model.message)
    rule.runOnUiThread { model.dismissMessage(); model.takePhoto(SheetPoint(540.0, 300.0)); model.photoTaken(spoilt) }
    ready()
    assertEquals(text(R.string.qn_photo_failed), model.message)
    assertTrue(page.images.isEmpty())
  }

  @Test fun aPictureForANoteWhichIsClosedLeavesNothing() {
    open(NotebookDocument(info = NoteInfo(id = "a", title = "Lezione")), Blackboard())
    val shot = blackboard()
    rule.runOnUiThread { model.takePhoto(SheetPoint(540.0, 300.0)); model.close(); model.photoTaken(shot) }
    ready()
    assertTrue(shot.isRecycled)
    assertTrue(store.load("a").pages.single().images.isEmpty())
    assertTrue(File(app.cacheDir, "quaderno-scan-staging").listFiles().orEmpty().isEmpty())
  }

  /** Chosen as a PDF or as pictures, during a lesson they can only be pictures: see [QuadernoViewModel.scansOnlyPhotos]. */
  @Test fun pagesScannedDuringALessonEnterAsPhotos() {
    open(NotebookDocument(info = NoteInfo(id = "a", title = "Lezione")), Blackboard())
    assertFalse(model.scansOnlyPhotos())
    assertTrue(model.session!!.reserveRecording(CaptureDraft(partId = "voce", title = "Lezione")))
    rule.runOnIdle { model.startScanInEditor(SheetPoint(540.0, 300.0)) }
    assertTrue(model.scansOnlyPhotos())
    val sheets = List(2) { index ->
      File(app.cacheDir, "foglio-$index.jpg").apply {
        outputStream().use { Bitmap.createBitmap(60, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }.compress(Bitmap.CompressFormat.JPEG, 90, it) }
      }
    }
    rule.runOnIdle { model.applyScanResult(FluidScanResult(null, emptyList(), 2, "Fogli", imageFiles = sheets), QuadernoScanFormat.PHOTOS) }
    ready()
    assertNull(model.message)
    assertEquals(2, page.images.size)
    assertNotNull(model.session!!.state.value.document.draft)
  }

  @Test fun withoutTheCameraItSaysWhatToDo() {
    val camera = Blackboard().apply { problem = FluidScanCameraProblem.Permission; ready = false }
    open(NotebookDocument(info = NoteInfo(id = "a", title = "Lezione")), camera)
    rule.runOnIdle { model.takePhoto(SheetPoint(540.0, 300.0)) }
    rule.waitForIdle()
    rule.onNodeWithText(text(R.string.qlottobx_allow)).assertIsDisplayed().assertHasClickAction()
    button(R.string.qlottobx_shutter).assertDoesNotExist()
    assertTrue(camera.asked > 0)
    rule.runOnIdle { camera.problem = FluidScanCameraProblem.Unavailable }
    rule.onNodeWithText(text(R.string.qlottobx_none)).assertIsDisplayed()
    rule.onNodeWithText(text(R.string.qlottobx_allow)).assertDoesNotExist()
    button(R.string.qn_close).performClick()
    rule.waitForIdle()
    assertNull(model.scanTarget)
  }

  private fun sheet(): NotebookSheet {
    fun find(view: View): NotebookSheet? {
      if (view is NotebookSheet) return view
      if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
      return null
    }
    return checkNotNull(find(ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single().window.decorView))
  }
  private var now = 10_000L
  /** One contact from a point of the page to another. With no [steps] only its end says where it went. */
  private fun touch(from: Pair<Float, Float>, to: Pair<Float, Float> = from, tool: Int = MotionEvent.TOOL_TYPE_FINGER, steps: Int = 6) {
    rule.runOnUiThread {
      val sheet = sheet()
      val view = checkNotNull(sheet.transform)
      val start = now
      fun send(action: Int, x: Float, y: Float) {
        val at = view.toScreen(SheetPoint(x.toDouble(), y.toDouble()))
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = tool })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = at.x.toFloat(); this.y = at.y.toFloat(); pressure = 1f; size = .05f })
        val source = if (tool == MotionEvent.TOOL_TYPE_STYLUS) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN
        val event = MotionEvent.obtain(start, now, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, source, 0)
        try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
        now += 16
      }
      send(MotionEvent.ACTION_DOWN, from.first, from.second)
      if (to != from) for (step in 1..steps) send(MotionEvent.ACTION_MOVE, from.first + (to.first - from.first) * step / steps, from.second + (to.second - from.second) * step / steps)
      send(MotionEvent.ACTION_UP, to.first, to.second)
    }
    rule.waitForIdle()
  }
  private fun settle() {
    ShadowLooper.idleMainLooper(ViewConfiguration.getDoubleTapTimeout() + 50L, TimeUnit.MILLISECONDS)
    now += 1_000
    rule.waitForIdle()
  }
  private val chosen get() = rule.runOnUiThread { sheet().selection.ids.toSet() }

  private fun withPhoto(pages: Int = 1): NotebookDocument {
    val file = File(app.cacheDir, "lavagna.png").apply {
      outputStream().use { Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    val asset = Asset(NotebookArchive.sha256(file), file.length(), "image/png")
    val image = PageImage(id = "foto", asset = asset, left = 200f, top = 100f, width = 300f, height = 200f)
    return NotebookDocument(info = NoteInfo(id = "a", title = "Lezione"), paginated = pages > 1,
      pages = List(pages) { NotePage(id = "p$it", height = 700f, images = if (it == 0) listOf(image) else emptyList()) }).also {
      open(it, files = mapOf(asset.sha256 to file))
    }
  }

  @Test fun aPhotoTouchedWithAFingerIsChosenAndMoves() {
    withPhoto()
    touch(350f to 200f)
    assertTrue("a second touch could be on its way", chosen.isEmpty())
    settle()
    assertEquals(setOf("foto"), chosen)
    shot("foto-scelta")
    val zoom = rule.runOnUiThread { sheet().transform!!.zoom }
    touch(350f to 200f, 450f to 260f)
    val moved = page.images.single()
    assertEquals(300f, moved.left, 4f)
    assertEquals(160f, moved.top, 4f)
    assertEquals(zoom, rule.runOnUiThread { sheet().transform!!.zoom }, .001)
    settle()
    assertEquals(setOf("foto"), chosen)
    touch(450f to 260f, 430f to 300f, steps = 0)
    val again = page.images.single()
    assertEquals("a short pull too", 200f, again.top, 4f)
    settle()
    touch(900f to 400f)
    settle()
    assertTrue("a touch elsewhere lets it go", chosen.isEmpty())
    assertEquals(again, page.images.single())
  }

  @Test fun twoTouchesOnAPhotoStillZoom() {
    withPhoto()
    val zoom = rule.runOnUiThread { sheet().transform!!.zoom }
    touch(350f to 200f)
    now += 60
    touch(350f to 200f)
    settle()
    assertNotEquals(zoom, rule.runOnUiThread { sheet().transform!!.zoom }, .1)
    assertTrue(chosen.isEmpty())
  }

  @Test fun twoTouchesOnAPhotoWhichIsAlreadyChosenZoomToo() {
    withPhoto()
    touch(350f to 200f)
    settle()
    assertEquals(setOf("foto"), chosen)
    val zoom = rule.runOnUiThread { sheet().transform!!.zoom }
    touch(350f to 200f)
    now += 60
    touch(350f to 200f)
    settle()
    assertNotEquals(zoom, rule.runOnUiThread { sheet().transform!!.zoom }, .1)
    assertEquals(200f, page.images.single().left)
  }

  @Test fun aToolTakenInTheMeantimeKeepsTheSheetForItself() {
    withPhoto()
    touch(350f to 200f)
    button(R.string.qtools_eraser).performScrollTo().performClick()
    assertEquals(EditorTool.ERASER, rule.runOnIdle { sheet().tools.selected })
    settle()
    assertTrue(chosen.isEmpty())
    button(R.string.qtools_pen).performScrollTo().performClick()
    rule.waitForIdle()
    touch(350f to 200f)
    // The sheet has moved under the touch: there could be another photo there now.
    rule.runOnUiThread { sheet().let { it.display(it.transform!!.zoomBy(1.5, it.transform!!.toScreen(SheetPoint(300.0, 200.0)))) } }
    settle()
    assertTrue(chosen.isEmpty())
  }

  @Test fun aTouchBesideTheSheetLetsThePhotoGo() {
    withPhoto()
    touch(350f to 200f)
    settle()
    assertEquals(setOf("foto"), chosen)
    touch(-25f to 200f)
    settle()
    assertTrue(chosen.isEmpty())
  }

  @Test fun aTouchBetweenTwoSheetsLetsThePhotoGo() {
    withPhoto(pages = 3)
    touch(350f to 200f)
    settle()
    assertEquals(setOf("foto"), chosen)
    assertNull("there is paper only over and under it", rule.runOnUiThread { sheet().slotAtScreen(sheet().transform!!.toScreen(SheetPoint(350.0, 706.0))) })
    touch(350f to 706f)
    settle()
    assertTrue(chosen.isEmpty())
  }

  /** One page at a time, all alike: the photo of the first does not call back who has gone to the second. */
  @Test fun thePageDoesNotTurnBackForAPhoto() {
    DevicePreferences(app.getSharedPreferences("quaderno.device", Application.MODE_PRIVATE)).choosePageScrollMode(PageScrollMode.HORIZONTAL)
    withPhoto(pages = 2)
    touch(350f to 200f)
    button(R.string.qn_next).performClick()
    rule.waitForIdle()
    assertEquals("p1", page.id)
    settle()
    assertEquals("p1", page.id)
    assertTrue(chosen.isEmpty())
  }

  @Test fun aLessonWhichIsRecordedTakesOnlyPictures() {
    val photos = ScanFormat.Enter(QuadernoScanFormat.PHOTOS)
    assertEquals(ScanFormat.Ask, scanFormat(images = 3, pdf = true, photosOnly = false))
    assertEquals(photos, scanFormat(images = 3, pdf = true, photosOnly = true))
    for (recording in listOf(true, false)) {
      assertEquals(photos, scanFormat(images = 1, pdf = true, photosOnly = recording))
      assertEquals(ScanFormat.Nothing, scanFormat(images = 0, pdf = false, photosOnly = recording))
    }
    assertEquals(ScanFormat.Enter(QuadernoScanFormat.PDF), scanFormat(images = 0, pdf = true, photosOnly = false))
  }

  @Test fun aPenOnAPhotoWritesAndAFingerWhichScrollsChoosesNothing() {
    withPhoto()
    touch(350f to 200f, 400f to 210f, tool = MotionEvent.TOOL_TYPE_STYLUS)
    settle()
    assertEquals(1, page.strokes.size)
    assertTrue(chosen.isEmpty())
    touch(350f to 200f, 350f to 120f)
    settle()
    assertTrue(chosen.isEmpty())
    assertEquals(200f, page.images.single().left)
  }
}
