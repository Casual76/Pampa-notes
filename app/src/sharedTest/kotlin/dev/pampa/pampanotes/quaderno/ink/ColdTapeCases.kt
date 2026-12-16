package dev.pampa.pampanotes.quaderno.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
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

  /** Stessa posizione, estensione orizzontale, larghezza e identità dei 57 nastri. Il primo
   * viewport ne contiene uno per densità. La sostituzione avviene solo in memoria. */
  fun handPage(page: NotePage): NotePage {
    val counts = intArrayOf(120, 240, 360, 540)
    var tapes = 0
    val strokes = page.strokes.map { stroke ->
      if (stroke.brush != Brush.TAPE) return@map stroke
      val p = stroke.points
      val count = counts[tapes++ % counts.size]
      val points = InkPoints.Builder(count)
      repeat(count) { i ->
        val t = i.toDouble() / (count - 1)
        val j = 239 * t
        val x = p.x(0) + (p.x(p.size - 1) - p.x(0)) * t
        val y = p.y(0) + 2.6 * sin(j * .037) + .4 * sin(j * .22) + .12 * sin(j * .89)
        points.add(x.toFloat(), y.toFloat(), i * 4, .6f)
      }
      stroke.copy(points = points.buildOwned())
    }
    assertEquals(57, tapes)
    return page.copy(strokes = strokes)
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

  /** I comandi emessi da roughen con tutti i bit dei punti di controllo, senza appiattire le curve. */
  class Outline : Path() {
    val bytes = ByteArrayOutputStream()
    private val data = DataOutputStream(bytes)

    override fun moveTo(x: Float, y: Float) {
      data.writeByte(0)
      data.writeFloat(x)
      data.writeFloat(y)
      super.moveTo(x, y)
    }

    override fun quadTo(x1: Float, y1: Float, x2: Float, y2: Float) {
      data.writeByte(1)
      data.writeFloat(x1)
      data.writeFloat(y1)
      data.writeFloat(x2)
      data.writeFloat(y2)
      super.quadTo(x1, y1, x2, y2)
    }

    override fun close() {
      data.writeByte(2)
      super.close()
    }
  }

  fun assertSamePath(label: String, reference: Outline, current: Outline) {
    assertTrue("$label vuoto", reference.bytes.size() > 0)
    assertEquals(label, reference.fillType, current.fillType)
    assertArrayEquals(label, reference.bytes.toByteArray(), current.bytes.toByteArray())
  }

  fun tape(id: String, count: Int, xy: (Int) -> Pair<Float, Float>): PenStroke {
    val points = InkPoints.Builder(count)
    repeat(count) { i ->
      val (x, y) = xy(i)
      points.add(x, y, i)
    }
    return PenStroke(id, Brush.TAPE, TapePalette.LEMON, 16f, points.buildOwned())
  }

  fun elbow() = tape("a", 33) { i ->
    if (i <= 16) 20f + 4 * i to 50f else 84f to 50f + 4 * (i - 16)
  }

  fun square() = tape("square", 33) { i ->
    when {
      i <= 8 -> 56f + i * 20 to 56f
      i <= 16 -> 216f to 56f + (i - 8) * 20
      i <= 24 -> 216f - (i - 16) * 20 to 216f
      else -> 56f to 216f - (i - 24) * 20
    }
  }

  fun almostWidth(): PenStroke {
    val ys = floatArrayOf(50f, 51f, 69.5599f, 70.5599f, 74.5599f)
    return tape("almost", ys.size) { 50f to ys[it] }
  }

  class Masks(val before: IntArray, val after: IntArray, val width: Int) {
    val covered get() = before.count { it ushr 24 != 0 }
    val changed get() = before.indices.count { before[it] != after[it] }

    fun assertSamePixels(label: String) {
      assertTrue("$label vuoto", covered > 0)
      assertArrayEquals(label, before, after)
    }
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

  fun compare(before: Path, after: Path, zoom: Float): Masks {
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
    return Masks(render(before), render(after), width)
  }
}
