package dev.pampa.pampanotes.quaderno.output

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.NotebookFormat
import dev.pampa.pampanotes.quaderno.QuadernoViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class PrintCorrectionTest {
  @Test fun anEditBeyondTheCombinedLimitLeavesThePreviousCutsEditable() = runBlocking {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val saved = SavedStateHandle()
    val model = QuadernoViewModel(app, saved)
    suspend fun settled() = withTimeout(15_000L) {
      do {
        delay(10)
        ShadowLooper.idleMainLooper()
      } while (model.busy || model.exportPreflightLoading)
    }
    settled()
    val stroke = PenStroke(brush = Brush.MONOLINE, points = InkPoints.Builder().apply {
      add(40f, 20f, 0)
      add(40f, 4990f, 1000)
    }.build())
    val page = NotePage(height = 5000f, strokes = listOf(stroke))
    val lesson = model.store.save(NotebookDocument(pages = listOf(page), paginated = false))
    val extra = model.store.save(NotebookDocument(pages = listOf(NotePage(text = PageText("Fine")))))
    val key = breakKey(lesson.info.id, page.id)
    model.startExport(listOf(lesson.info.id, extra.info.id))
    settled()
    model.selectExportSeparate(false)
    settled()
    val manual = List(510) { (it + 1) * 5000f / 511f }
    model.updateExportBreaks(key, manual)
    settled()
    val full = requireNotNull(model.exportPreflight)
    assertEquals(512, full.estimatedOutputPages)
    assertNull(model.exportPreflightError)
    model.updateExportBreaks(key, listOf(manual.first() / 2f) + manual)
    settled()
    assertEquals("The rejected edit must not erase the preview", full, model.exportPreflight)
    assertEquals(manual, model.exportPageBreaks[key])
    assertNull(model.exportPreflightError)
    assertNotNull(model.message)
    model.dismissMessage()
    model.updateExportBreaks(key, manual.dropLast(1))
    settled()
    assertEquals(511, requireNotNull(model.exportPreflight).estimatedOutputPages)
    model.prepareExport(NotebookFormat.PDF, false)
    assertEquals(manual.dropLast(1), PendingPrint(saved).take()?.breaks?.get(key))
  }
}
