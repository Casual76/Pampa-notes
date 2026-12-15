package dev.pampa.pampanotes.quaderno.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** Stessi campioni, stessa tolleranza su Skia nativa di Robolectric e sul dispositivo. */
internal object ColdTapeCases {
  val zooms = listOf(.75f, 1f, 3f, 8f)

  fun freehand(width: Float): PenStroke {
    val points = InkPoints.Builder(240)
    repeat(240) { j ->
      val y = 36 + 2.6 * sin(j * .037) + .4 * sin(j * .22) + .12 * sin(j * .89)
      points.add(28f + j, y.toFloat(), j * 4, .6f)
    }
    return PenStroke("h-hand", Brush.TAPE, TapePalette.LEMON, width, points.buildOwned())
  }

  fun reversed(stroke: PenStroke): PenStroke {
    val p = stroke.points
    val points = InkPoints.Builder(p.size)
    repeat(p.size) { i ->
      val j = p.size - 1 - i
      points.add(p.x(j), p.y(j), p.timeMs(i), p.pressure(j), p.tilt(j), p.orientation(j))
    }
    return stroke.copy(points = points.buildOwned())
  }

  class Difference(val changed: Int, val covered: Int, val far: Int) {
    fun check(label: String, exact: Boolean) {
      assertTrue("$label vuoto", covered > 0)
      assertEquals("$label lontani dal bordo", 0, far)
      if (exact) assertEquals(label, 0, changed)
      else assertTrue("$label $changed su $covered", changed * 200L < covered)
    }
  }

  /** Tutti i pixel ARGB, inclusa l'antialias. Denominatore limitato alla copertura originale.
   * Un pixel è sul bordo se il suo intorno 3×3 nel riferimento contiene una transizione. */
  fun difference(before: IntArray, after: IntArray, width: Int): Difference {
    require(before.size == after.size)
    var covered = 0
    var changed = 0
    var far = 0
    for (i in before.indices) {
      if (before[i] ushr 24 != 0) covered++
      if (before[i] == after[i]) continue
      changed++
      var edge = false
      if (i >= width && i < before.size - width && i % width in 1 until width - 1) {
        for (dy in -1..1) for (dx in -1..1) {
          if (before[i + dy * width + dx] != before[i]) edge = true
        }
      }
      if (!edge) far++
    }
    return Difference(changed, covered, far)
  }

  fun pixels(width: Int, height: Int, draw: (Canvas) -> Unit): IntArray {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    try {
      draw(Canvas(bitmap))
      return IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) }
    } finally {
      bitmap.recycle()
    }
  }

  fun compare(before: Path, after: Path, zoom: Float): Difference {
    val area = RectF().also { before.computeBounds(it, true) }
    area.union(RectF().also { after.computeBounds(it, true) })
    val left = floor(area.left * zoom) - 3f
    val top = floor(area.top * zoom) - 3f
    val width = ceil(area.right * zoom - left).toInt() + 3
    val height = ceil(area.bottom * zoom - top).toInt() + 3
    fun render(path: Path) = pixels(width, height) { canvas ->
      canvas.translate(-left, -top)
      canvas.scale(zoom, zoom)
      canvas.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG))
    }
    return difference(render(before), render(after), width)
  }
}
