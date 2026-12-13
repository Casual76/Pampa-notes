package dev.pampa.pampanotes.quaderno.editor

import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.QuadernoActivity
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import dev.pampa.pampanotes.quaderno.tools.PenPreset
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/**
 * N2b (D49) su dispositivo/emulatore: una nota PDF da 60 pagine scorre in verticale continuo con caricamento limitato
 * alle pagine visibili, riceve un tratto su pagina 12, la sposta in posizione 3 e conserva l'annotazione legata alla
 * pagina dopo riapertura.
 */
@RunWith(AndroidJUnit4::class)
class ContinuousPagesDeviceTest {
  private val runner = InstrumentationRegistry.getInstrumentation()
  private val context = runner.targetContext
  @get:Rule val folder = TemporaryFolder(context.cacheDir)

  private fun createSixtyPagePdf(target: File) {
    val doc = PdfDocument()
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 24f }
    try {
      for (i in 0 until 60) {
        val page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, i + 1).create())
        page.canvas.drawColor(Color.WHITE)
        page.canvas.drawText("Pagina ${i + 1}", 48f, 96f, paint)
        doc.finishPage(page)
      }
      target.outputStream().use { doc.writeTo(it) }
    } finally {
      doc.close()
    }
  }

  @Test fun sixtyPagePdfScrollsContinuouslyAndKeepsAnnotationBoundToMovedPage() = runBlocking {
    assumeTrue(context.packageName == "dev.pampa.pampanotes.quaderno")
    val pdfFile = folder.newFile("book60.pdf")
    createSixtyPagePdf(pdfFile)
    val asset = Asset(NotebookArchive.sha256(pdfFile), pdfFile.length(), "application/pdf")
    val store = NotebookStore(folder.newFolder())
    val pages = List(60) { i -> NotePage(id = "pg-$i", width = 595f, height = 842f, pdf = PdfBackground(asset, i)) }
    val saved = store.save(NotebookDocument(paginated = true, pages = pages), mapOf(asset.sha256 to pdfFile))
    val session = NotebookSession(saved, store::save)

    val requestedVisible = mutableSetOf<Int>()
    ActivityScenario.launch(QuadernoActivity::class.java).use { scenario ->
      lateinit var sheet: NotebookSheet
      scenario.onActivity { activity ->
        sheet = NotebookSheet(activity)
        sheet.commitPage = { before, edited -> session.editFrom(before, edited) }
        sheet.onActivePage = { idx -> session.showPage(idx) }
        sheet.onVisiblePages = { visible, _ -> visible.forEach { p -> p.pdf?.let { requestedVisible += it.index } } }
        sheet.bind(session.state.value.document.pages, 0,
          NotebookTools(pen = PenPreset(Brush.MONOLINE, Color.BLUE, 4f), writingGuide = false),
          dark = false, paginated = true)
        val host = FrameLayout(activity)
        host.setBackgroundColor(Color.WHITE)
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        host.addView(sheet, FrameLayout.LayoutParams(match, match))
        activity.addContentView(host, ViewGroup.LayoutParams(match, match))
      }
      val deadline = SystemClock.uptimeMillis() + 30_000
      var ready = false
      while (!ready && SystemClock.uptimeMillis() < deadline) {
        runner.runOnMainSync { ready = sheet.transform != null && sheet.width > 0 && sheet.height > 0 }
        if (!ready) Thread.sleep(50)
      }
      assertTrue("Il foglio non si è disposto in tempo", ready)

      // 1. At page 1 only the visible top pages are requested, never all 60.
      runner.runOnMainSync {
        assertEquals(0, sheet.activeIndex)
        assertTrue("Non deve caricare tutto il PDF da 60 pagine: $requestedVisible", requestedVisible.size <= 4)
        // 2. Scroll continuously via scrollbar drag to the bottom (page 60), then jump to page 12 (index 11).
        sheet.scroll.shown()
        val thumb = requireNotNull(sheet.scroll.thumb())
        val now = SystemClock.uptimeMillis()
        fun finger(action: Int, x: Float, y: Float, t: Long) {
          val props = MotionEvent.PointerProperties().apply { id = 1; toolType = MotionEvent.TOOL_TYPE_FINGER }
          val coords = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 1f }
          val e = MotionEvent.obtain(now, t, action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0,
            InputDevice.SOURCE_TOUCHSCREEN, 0)
          try { sheet.dispatchTouchEvent(e) } finally { e.recycle() }
        }
        finger(MotionEvent.ACTION_DOWN, thumb.centerX(), thumb.centerY(), now)
        finger(MotionEvent.ACTION_MOVE, thumb.centerX(), sheet.height - 2f, now + 40)
        finger(MotionEvent.ACTION_UP, thumb.centerX(), sheet.height - 2f, now + 80)
        assertEquals(59, sheet.activeIndex)

        // 3. Jump to page 12 (index 11) and write a stylus stroke directly on it.
        sheet.scrollToPage(11)
        assertEquals(11, sheet.activeIndex)
        val a = sheet.pageToScreen(SheetPoint(120.0, 200.0), sheet.strip.slot(11))
        val b = sheet.pageToScreen(SheetPoint(360.0, 260.0), sheet.strip.slot(11))
        val down = SystemClock.uptimeMillis()
        fun stylus(action: Int, x: Float, y: Float, t: Long) {
          val props = MotionEvent.PointerProperties().apply { id = 2; toolType = MotionEvent.TOOL_TYPE_STYLUS }
          val coords = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = .6f }
          val e = MotionEvent.obtain(down, t, action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0,
            InputDevice.SOURCE_STYLUS, 0)
          try { sheet.dispatchTouchEvent(e) } finally { e.recycle() }
        }
        stylus(MotionEvent.ACTION_DOWN, a.x.toFloat(), a.y.toFloat(), down)
        stylus(MotionEvent.ACTION_MOVE, b.x.toFloat(), b.y.toFloat(), down + 20)
        stylus(MotionEvent.ACTION_UP, b.x.toFloat(), b.y.toFloat(), down + 40)

        // 4. Jump back to page 1.
        sheet.scrollToPage(0)
        assertEquals(0, sheet.activeIndex)
      }
    }

    // Move page 12 ("pg-11") to position 3 (index 2), flush and reopen from disk.
    assertTrue(session.movePages(setOf("pg-11"), 2))
    assertTrue(withTimeout(30_000) { session.flush() })
    val reopened = store.load(saved.info.id)
    assertEquals("pg-11", reopened.pages[2].id)
    assertEquals(1, reopened.pages[2].strokes.size)
    assertEquals(11, reopened.pages[2].pdf?.index)
    assertTrue(reopened.pages.filterIndexed { i, _ -> i != 2 }.all { it.strokes.isEmpty() })
    assertTrue(session.finishIfSaved(reopened.revision))
  }
}
