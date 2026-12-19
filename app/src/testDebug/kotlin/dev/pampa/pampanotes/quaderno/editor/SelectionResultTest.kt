package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.antigravity.fluidengine.ui.fluid.FluidMotion
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.InkClipboard
import dev.pampa.pampanotes.quaderno.QuadernoApp
import dev.pampa.pampanotes.quaderno.QuadernoViewModel
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1220dp-h780dp-land-mdpi")
class SelectionResultTest {
  @get:Rule val rule = createComposeRule()
  private val app get() = ApplicationProvider.getApplicationContext<Application>()
  private val models = ViewModelStore()
  private lateinit var model: QuadernoViewModel
  private val store get() = NotebookStore(File(app.filesDir, "quaderno"))
  private val session get() = checkNotNull(model.session)
  private val page get() = session.state.value.page
  private lateinit var sheet: NotebookSheet

  private fun line(id: String, y: Float, audio: AudioAnchor? = null) =
    PenStroke(id = id, brush = Brush.MONOLINE, width = 4f, audio = audio,
      points = InkPoints.Builder().apply {
        add(140f, y, 0)
        add(480f, y, 120)
      }.build())

  private val selected = setOf("first", "second")
  private val strokes = listOf(line("first", 180f, AudioAnchor("part", 100, 220)),
    line("second", 350f), line("other", 500f))

  @After fun close() {
    rule.runOnUiThread { models.clear() }
    runBlocking { app.libraryPreferences.updateData { LibraryPreferences() } }
  }

  private fun settled(until: () -> Boolean) {
    rule.waitUntil(20_000L) {
      ShadowLooper.idleMainLooper()
      !model.busy && until()
    }
    rule.waitForIdle()
    assertNull(model.message)
  }

  private fun action(id: Int) = rule.onNodeWithContentDescription(app.getString(id))
  private fun button(id: Int, vararg args: Any) = rule.onNodeWithText(app.getString(id, *args))

  private fun open(withPhoto: Boolean = false) {
    val (part, wav) = lessonAudio(File(app.cacheDir, "copy-lesson"))
    val files = mutableMapOf(part.asset.sha256 to wav)
    val pictures = if (withPhoto) {
      val file = File(wav.parentFile, "paper.png")
      val bitmap = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888)
      try {
        file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
      } finally { bitmap.recycle() }
      val asset = Asset(NotebookArchive.sha256(file), file.length(), "image/png")
      files[asset.sha256] = file
      listOf(PageImage("photo", asset, 140f, 230f, 200f, 100f))
    } else emptyList()
    val doc = NotebookDocument(info = NoteInfo(id = "lesson", title = "Lezione"), paginated = true,
      pages = listOf(NotePage(id = "a", strokes = strokes, images = pictures),
        NotePage(id = "b", width = 720f, height = 900f, strokes = listOf(line("existing", 420f)))),
      recordings = listOf(Recording("voice", parts = listOf(part))))
    store.save(doc, files)
    val factory = viewModelFactory { initializer { QuadernoViewModel(app, SavedStateHandle()) } }
    rule.runOnUiThread { model = ViewModelProvider(models, factory)[QuadernoViewModel::class.java] }
    rule.setContent { QuadernoApp(model) }
    settled { true }
    rule.runOnIdle { model.open("lesson") }
    settled { model.session != null }
    action(R.string.qtools_lasso).performScrollTo().performClick()
    rule.waitForIdle()
    rule.runOnIdle {
      fun find(view: View): NotebookSheet? {
        if (view is NotebookSheet) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
        return null
      }
      sheet = checkNotNull(find(ActivityLifecycleMonitorRegistry.getInstance()
        .getActivitiesInStage(Stage.RESUMED).single().window.decorView))
      assertEquals(EditorTool.LASSO, sheet.tools.selected)
      sheet.selectWhenShown(selected)
    }
    rule.waitForIdle()
    assertEquals(selected, sheet.selectedObjects()?.first)
  }

  private fun reopened() {
    assertTrue(runBlocking { session.flush() })
    assertEquals(session.state.value.document, store.load("lesson"))
  }

  @Test fun aHistoryCommandWithdrawsBothKindsOfPendingSelectionWork() {
    open(withPhoto = true)
    try {
      val drawn = page.copy(strokes = strokes + line("new-ink", 650f))
      rule.runOnIdle { checkNotNull(session.editFrom(page, drawn)) }
      rule.waitForIdle()
      // Keep the worker suspended. A small real duplicate might finish
      // before the cut starts, which is an ordinary committed command.
      rule.runOnIdle {
        val ids = setOf("first", "photo")
        sheet.selectWhenShown(ids)
        val work = SelectionWork()
        val job = checkNotNull(work.transfer(CoroutineScope(Dispatchers.Unconfined), ids,
          change = { awaitCancellation() }, done = { fail("Unexpected transfer") }))
        assertTrue(sheet.copySelection(cut = true))
        assertTrue(work.cancelForHistory(sheet))
        assertTrue(job.isCancelled)
        assertFalse(work.cancelForHistory(sheet))
      }
      rule.waitUntil(20_000L) { ShadowLooper.idleMainLooper(); InkClipboard.idle }
      rule.waitForIdle()
      assertEquals(drawn, session.state.value.page)
      assertTrue(session.state.value.canUndo)
      assertFalse(session.state.value.canRedo)
      reopened()
    } finally { rule.runOnIdle { InkClipboard.clear(app) } }
  }

  @Test fun aTapThatAlreadyCancelledWorkOnItsFirstFingerDoesNotAlsoUndoInk() {
    open()
    val work = SelectionWork()
    val drawn = page.copy(strokes = strokes + line("new-ink", 650f))
    rule.runOnIdle { checkNotNull(session.editFrom(page, drawn)) }
    rule.waitForIdle()
    rule.runOnIdle {
      val job = checkNotNull(work.transfer(CoroutineScope(Dispatchers.Unconfined), selected,
        change = { awaitCancellation() }, done = { fail("Unexpected transfer") }))
      sheet.commands.startGesture(work)
      assertTrue(job.isCancelled)
      sheet.commands.finishHistoryGesture { session.undo() }
      assertEquals(drawn, session.state.value.page)
      // A fresh pair of fingers can undo as usual.
      sheet.commands.startGesture(work)
      sheet.commands.finishHistoryGesture { session.undo() }
      assertEquals(strokes, session.state.value.page.strokes)
    }
    reopened()
  }

  @Test fun undoDuringAPhotoCutCancelsJustThatCut() {
    open(withPhoto = true)
    try {
      val drawn = page.copy(strokes = strokes + line("new-ink", 650f))
      rule.runOnIdle { checkNotNull(session.editFrom(page, drawn)) }
      rule.waitForIdle()
      rule.runOnIdle {
        sheet.selectWhenShown(setOf("first", "photo"))
        assertTrue(sheet.copySelection(cut = true))
        // The I/O completion always posts to the main queue, after this command.
        sheet.onUndoGesture()
      }
      rule.waitUntil(20_000L) { ShadowLooper.idleMainLooper(); InkClipboard.idle }
      rule.waitForIdle()
      assertEquals(drawn, session.state.value.page)
      assertTrue(session.state.value.canUndo)
      assertFalse(session.state.value.canRedo)
      reopened()
      rule.runOnIdle { sheet.onUndoGesture() }
      rule.waitForIdle()
      assertEquals(strokes, page.strokes)
      assertEquals(drawn.images, page.images)
      reopened()
    } finally { rule.runOnIdle { InkClipboard.clear(app) } }
  }

  private fun tapAfterArrival(id: Int) {
    // runOnIdle can return while the plane is still moving. Drive the two
    // opening frames, resize and final frame before tapping the new target.
    rule.mainClock.advanceTimeBy(FluidMotion.PlaneResizeMillis + 4 * 16L)
    action(id).performScrollTo().performClick()
  }

  @Test fun accessibilityCanInvokeTheNewCommandWithoutWaitingForTheAnimation() {
    open()
    action(R.string.qn_duplicate).performScrollTo().performSemanticsAction(
      androidx.compose.ui.semantics.SemanticsActions.OnClick)
    settled { page.strokes.size == 5 }
    assertEquals(page.strokes.takeLast(2).map { it.id }.toSet(), sheet.selectedObjects()?.first)
    reopened()
  }

  @Test fun theCopyCanBeDraggedWithoutPickingUpTheOriginal() {
    open()
    tapAfterArrival(R.string.qn_duplicate)
    settled { page.strokes.size == 5 }
    val copies = page.strokes.takeLast(2)
    assertEquals(copies.map { it.id }.toSet(), sheet.selectedObjects()?.first)
    assertTrue(copies.all { it.audio == null })
    rule.runOnIdle {
      val frame = checkNotNull(sheet.selectedObjects()).second
      val pointer = SheetPoint(frame.centerX().toDouble(), frame.centerY().toDouble())
      sheet.selection.begin(Grip.MOVE, pointer)
      sheet.selection.drag(SheetPoint(pointer.x + 123.0, pointer.y + 42.0))
      sheet.selection.finish()
    }
    assertEquals(strokes, page.strokes.take(3))
    assertEquals(copies.first().points.x(0) + 123, page.strokes[3].points.x(0), .001f)
    reopened()
  }

  @Test fun applyingATransformationKeepsTheGroupAndRemeasuresItsFrame() {
    open()
    action(R.string.qn_transform_selection).performScrollTo().performClick()
    action(R.string.qn_rotate).performScrollTo().performClick()
    button(R.string.qn_apply).performClick()
    settled { page.strokes != strokes }
    val result = sheet.selectedObjects()
    assertEquals(selected, result?.first)
    assertTrue(checkNotNull(result).second.height() > result.second.width())
    assertEquals(strokes.first().audio, page.strokes.first().audio)
    reopened()
  }

  @Test fun deletingTheGroupLeavesNoSelectedObjects() {
    open()
    tapAfterArrival(R.string.qn_delete)
    settled { page.strokes.size == 1 }
    assertNull(sheet.selectedObjects())
    assertEquals(strokes.last(), page.strokes.single())
    reopened()
  }

  @Test fun moveSelectsOnlyTheArrivalsWithTheirOriginalVoiceLinks() = transfer(copy = false)
  @Test fun copySelectsOnlyTheArrivalsWithNewIdentities() = transfer(copy = true)

  private fun transfer(copy: Boolean) {
    open()
    action(if (copy) R.string.qn_transfer_copy else R.string.qn_transfer_move).performScrollTo().performClick()
    button(R.string.qn_page, 2, 2).performClick()
    button(if (copy) R.string.qn_transfer_copy_to else R.string.qn_transfer_move_to, 2).performClick()
    settled { page.id == "b" }
    val arrivals = page.strokes.drop(1)
    assertEquals("b", sheet.page.id)
    assertEquals(2, arrivals.size)
    assertEquals(arrivals.map { it.id }.toSet(), sheet.selectedObjects()?.first)
    assertEquals("existing", page.strokes.first().id)
    assertEquals(if (copy) null else strokes.first().audio, arrivals.first().audio)
    assertEquals(!copy, arrivals.first().id in selected)
    reopened()
    rule.runOnIdle { assertTrue(sheet.stepHistory(session, redo = false)) }
    rule.waitForIdle()
    assertNull(sheet.selectedObjects())
    assertEquals("a", page.id)
    assertEquals(strokes, page.strokes)
    reopened()
  }
}
