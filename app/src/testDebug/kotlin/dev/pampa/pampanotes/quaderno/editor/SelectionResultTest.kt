package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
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
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.QuadernoApp
import dev.pampa.pampanotes.quaderno.QuadernoViewModel
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import java.io.File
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

  private fun open() {
    val (part, wav) = lessonAudio(File(app.cacheDir, "copy-lesson"))
    val doc = NotebookDocument(info = NoteInfo(id = "lesson", title = "Lezione"), paginated = true,
      pages = listOf(NotePage(id = "a", strokes = strokes),
        NotePage(id = "b", width = 720f, height = 900f, strokes = listOf(line("existing", 420f)))),
      recordings = listOf(Recording("voice", parts = listOf(part))))
    store.save(doc, mapOf(part.asset.sha256 to wav))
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

  @Test fun theCopyCanBeDraggedWithoutPickingUpTheOriginal() {
    open()
    action(R.string.qn_duplicate).performScrollTo().performClick()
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
    action(R.string.qn_delete).performScrollTo().performClick()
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
