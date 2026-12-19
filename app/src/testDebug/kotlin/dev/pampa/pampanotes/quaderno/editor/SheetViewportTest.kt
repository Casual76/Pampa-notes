package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.view.View.MeasureSpec
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.quaderno.ink.ColdDrawStats
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A recording canvas may report a conservative clip, much larger than the visible portion. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SheetViewportTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val width = 400
  private val height = 600
  private val sheet = NotebookSheet(app)
  private val page = NotePage(width = 1600f, height = 38_454f, strokes = List(256) { i ->
    val x = 70f + 150f * (i % 10)
    val y = if (i < 10) 150f else 3_000f + 125f * i
    PenStroke(id = "s-$i", brush = if (i % 13 == 0) Brush.TAPE else Brush.FOUNTAIN,
      width = if (i % 13 == 0) 24f else 3f, points = InkPoints.Builder().apply {
        add(x, y, 0)
        add(x + 24f, y + 20f, 4)
      }.build())
  })

  private fun open(current: NotePage = page) {
    sheet.bind(current, NotebookTools(), dark = false, paginated = false)
    sheet.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
      MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, width, height)
  }

  private fun compare(): Int {
    val actual = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val expected = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    try {
      val stats = ColdDrawStats()
      sheet.drawStats = stats
      sheet.draw(object : Canvas(actual) {
        override fun getClipBounds(bounds: Rect): Boolean {
          bounds.set(-100_000, -100_000, 100_000, 100_000)
          return true
        }
      })
      sheet.drawStats = null
      sheet.draw(Canvas(expected))
      assertTrue("The same visible ink, including the tape", actual.sameAs(expected))
      return stats.visible
    } finally { actual.recycle(); expected.recycle() }
  }

  @Test fun aLooseClipCannotForceOffscreenInkIntoTheGeometryCache() {
    open()
    assertEquals(10, compare())
    val built = sheet.inkGeometryBuilds
    assertEquals(10, compare())
    assertEquals(built, sheet.inkGeometryBuilds)
    sheet.restore(SheetPoint(265.0, 210.0), 4.0)
    assertTrue(compare() in 2..4)
    for (zoom in listOf(.75, 1.0, 2.75, 6.0)) {
      sheet.restore(SheetPoint(800.0, 12_065.0), zoom)
      assertTrue(compare() <= 30)
    }
  }

  @Test fun movingIntoTheMiddleOfThePageAndBackKeepsBothViewsCached() {
    val ink = page.strokes.map { it.copy(brush = Brush.FOUNTAIN, width = 3f) }
    open(page.copy(strokes = ink))
    assertEquals(10, compare())
    sheet.restore(SheetPoint(800.0, 20_000.0), 1.0)
    assertEquals(19, compare())
    val built = sheet.inkGeometryBuilds
    sheet.restore(SheetPoint(800.0, 20_000.0), 4.0)
    assertEquals(3, compare())
    sheet.restore(SheetPoint(800.0, 0.0), 1.0)
    assertEquals(10, compare())
    assertEquals(built, sheet.inkGeometryBuilds)
  }

  @Test fun aSmallerDamageClipIsStillRespected() {
    open()
    val stats = ColdDrawStats()
    sheet.drawStats = stats
    val b = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    try {
      val canvas = Canvas(b)
      canvas.clipRect(0, 0, 34, height)
      sheet.draw(canvas)
      assertEquals(1, stats.visible)
    } finally { b.recycle() }
  }

  @Test @Config(qualifiers = "xxxhdpi")
  fun anUncoveredTapeCanCastItsHaloIntoTheLastRow() {
    val tape = PenStroke(id = "tape", brush = Brush.TAPE, width = 15f, points = InkPoints.Builder().apply {
      add(200f, 3237f, 0)
      add(1400f, 3237f, 4)
    }.build())
    for (count in listOf(0, 127)) {
      val other = page.strokes.drop(10).take(count).map { it.copy(brush = Brush.FOUNTAIN) }
      open(page.copy(strokes = listOf(tape) + other))
      sheet.reducedMotion = true
      sheet.restore(SheetPoint(800.0, 0.0), .75)
      sheet.study.revealAll()
      for (tall in listOf(true, false)) {
        val b = Bitmap.createBitmap(width, if (tall) 640 else height, Bitmap.Config.ARGB_8888)
        try {
          sheet.draw(Canvas(b))
          assertTrue("Halo above the lower edge", (0 until width).count {
            b.getPixel(it, height - 1) != android.graphics.Color.WHITE
          } > 100)
        } finally { b.recycle() }
      }
      sheet.study.coverAll()
    }
  }

  @Test fun anEmptyIntersectionDoesNotSelectStrokesAtTheOrigin() {
    val points = InkPoints.Builder().apply { add(2f, 2f, 0); add(27f, 22f, 4) }.build()
    open(page.copy(strokes = List(128) { PenStroke(id = "s-$it", width = 3f, points = points) }))
    val stats = ColdDrawStats()
    sheet.drawStats = stats
    val b = Bitmap.createBitmap(width, 640, Bitmap.Config.ARGB_8888)
    try {
      val canvas = Canvas(b)
      canvas.clipRect(0, 620, width, 640)
      sheet.draw(canvas)
      assertEquals(0, stats.visible)
      assertEquals(0, stats.candidates)
      assertEquals(0, sheet.inkGeometryBuilds)
    } finally { b.recycle() }
  }
}
