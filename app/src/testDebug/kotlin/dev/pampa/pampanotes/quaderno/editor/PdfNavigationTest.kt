package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View.MeasureSpec
import androidx.compose.ui.geometry.Rect
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.media.PdfNotePage
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class PdfNavigationTest {
  private val source = PdfBackground(Asset("1".repeat(64), 100L, "application/pdf"), 9)
  private val page = NotePage(width = 800f, height = 1900f, pdf = source)
  private val ref = PdfNotePage("local", page.id, 0, source)
  private val reader = NotebookSheet(ApplicationProvider.getApplicationContext<Application>()).apply {
    bind(this@PdfNavigationTest.page, NotebookTools(), dark = false, paginated = true)
    onChange = { fail("A search must never edit the page") }
  }
  private val location = PdfJump(ref, listOf(Rect(.70f, .8f, .8f, .82f)))
  private fun layout() {
    reader.measure(MeasureSpec.makeMeasureSpec(800, MeasureSpec.EXACTLY),
      MeasureSpec.makeMeasureSpec(520, MeasureSpec.EXACTLY))
    reader.layout(0, 0, 800, 520)
  }

  @Test fun resultIsOnTheRightPageInTheVisibleAreaWithoutChangingTheLensOrOriginal() {
    layout()
    reader.restore(SheetPoint(130.0, 170.0), 3.0)
    reader.pdfNavigation.visit(location, Color.BLUE)
    val view = requireNotNull(reader.transform)
    assertEquals(3.0, view.zoom, 0.0)
    val center = view.toScreen(SheetPoint(600.0, 1539.0))
    assertTrue(center.x in 0.0..800.0 && center.y in 0.0..520.0)
    fun pixel(): Int {
      val bitmap = Bitmap.createBitmap(800, 520, Bitmap.Config.ARGB_8888)
      reader.draw(Canvas(bitmap))
      return bitmap.getPixel(center.x.toInt(), center.y.toInt()).also { bitmap.recycle() }
    }
    val tint = pixel()
    assertTrue(Color.blue(tint) > Color.red(tint))
    reader.pdfNavigation.clear()
    val plain = pixel()
    assertEquals(Color.red(plain), Color.blue(plain))
    assertEquals(page, reader.page)
  }

  @Test fun changingThePdfOrThePageRetiresTheHitEvenAtTheSameOrdinal() {
    layout()
    val initial = requireNotNull(reader.transform)
    assertFalse(reader.pdfNavigation.visit(location.copy(page = ref.copy(id = "another")), Color.RED))
    assertSame(initial, reader.transform)
    assertTrue(reader.pdfNavigation.visit(location, Color.BLUE))
    assertTrue(reader.pdfNavigation.hasMark)
    reader.bind(page.copy(pdf = source.copy(index = 1)), NotebookTools(), false, true)
    assertFalse(reader.pdfNavigation.hasMark)
    assertFalse(reader.pdfNavigation.visit(location, Color.BLUE))
    reader.bind(page, NotebookTools(), false, true)
    assertFalse(reader.pdfNavigation.hasMark)
    assertTrue(reader.pdfNavigation.visit(location, Color.BLUE))
    reader.bind(page.copy(id = "new"), NotebookTools(), false, true)
    assertFalse(reader.pdfNavigation.hasMark)
  }

  @Test fun jumpToAnOutlineOrLinkWaitsForLayoutAndDoesNotPaintAnInventedPosition() {
    assertTrue(reader.pdfNavigation.visit(PdfJump(ref, top = .8f), Color.BLUE))
    layout()
    val spot = reader.transform!!.toScreen(SheetPoint(50.0, 1520.0))
    assertTrue(spot.y in 0.0..520.0)
    assertFalse(reader.pdfNavigation.hasMark)
    assertTrue(reader.pdfNavigation.visit(PdfJump(ref), Color.BLUE))
    assertEquals(0.0, reader.transform!!.origin.y, .01)
  }

  /** Lotto CD · The place is a height on the page of the file: on the turned page it is somewhere else, and two links are still two places. */
  @Test fun aLinkOnATurnedPageGoesToItsOwnPlace() {
    fun turned(quarters: Int) = page.copy(attributes = mapOf(PdfTurn.ATTRIBUTE to "$quarters"))
    reader.bind(turned(2), NotebookTools(), false, true)
    layout()
    assertTrue(reader.pdfNavigation.visit(PdfJump(ref, top = .2f), Color.BLUE))
    assertTrue(reader.transform!!.toScreen(SheetPoint(50.0, 1520.0)).y in 0.0..520.0)
    assertTrue(reader.pdfNavigation.visit(PdfJump(ref, top = .9f), Color.BLUE))
    assertTrue(reader.transform!!.toScreen(SheetPoint(50.0, 190.0)).y in 0.0..520.0)
    // Without a height it is the beginning.
    assertTrue(reader.pdfNavigation.visit(PdfJump(ref), Color.BLUE))
    assertEquals(0.0, reader.transform!!.origin.y, .01)
  }
}
