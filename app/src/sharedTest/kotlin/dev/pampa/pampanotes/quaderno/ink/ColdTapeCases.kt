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
import kotlin.math.abs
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

  fun sameCommands(reference: Outline, current: Outline) =
    reference.fillType == current.fillType && reference.bytes.toByteArray().contentEquals(current.bytes.toByteArray())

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

  fun polyline(id: String, nodes: List<Pair<Float, Float>>, steps: Int = 8): PenStroke =
    tape(id, nodes.lastIndex * steps + 1) { i ->
      val side = minOf(i / steps, nodes.lastIndex - 1)
      val t = (i - side * steps).toFloat() / steps
      val (x, y) = nodes[side]
      val (u, v) = nodes[side + 1]
      x + (u - x) * t to y + (v - y) * t
    }

  fun square(side: Float = 160f, id: String = "square") = polyline(id, listOf(
    56f to 56f, 56f + side to 56f, 56f + side to 56f + side, 56f to 56f + side, 56f to 56f,
  ))

  fun loop() = polyline("loop", listOf(20f to 40f, 100f to 40f, 100f to 120f, 40f to 120f, 40f to 20f))

  fun eight() = polyline("eight", listOf(40f to 40f, 160f to 160f, 40f to 160f, 160f to 40f, 40f to 40f))

  fun almostWidth(steps: Int = 1) = polyline("almost",
    listOf(50f, 51f, 60f, 69.5598f, 70.5598f).map { 50f to it }, steps)

  fun sine() = tape("sine", 33) { i -> 20f + 4 * i to (50 + 20 * sin(.36 * i + 4.5)).toFloat() }

  fun bottom() = polyline("bottom", listOf(
    281f to 38145f, 112f to 38038f, 45f to 38208f, 207f to 38148f, 192f to 38100f,
  ))

  class Masks(private val before: IntArray, private val after: IntArray) {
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
    return Masks(render(before), render(after))
  }

  /** Tasselli con alone per leggere l'alpha storico anche oltre la giunzione. Ogni pixel
   * entra una volta nell'area, calcolata in Long sull'intera sagoma, senza carta né motivi. */
  fun assertCoverage(stroke: PenStroke, legacy: Path, current: Path, zoom: Float, checkSweep: Boolean = true) {
    val wave = (stroke.width * TapeShape.ROUGHNESS).coerceIn(TapeShape.MIN_ROUGHNESS, TapeShape.MAX_ROUGHNESS)
    val radius = (wave + stroke.width * TapeShape.CORNER) * zoom + 1f
    val halo = ceil(radius).toInt()
    val sweep = if (checkSweep) Path().also {
      addSquareSweep(stroke.points, listOf(0 until stroke.points.size), stroke.width / 2f, it)
    } else null
    val area = RectF().also { legacy.computeBounds(it, true) }
    area.union(RectF().also { current.computeBounds(it, true) })
    if (sweep != null) area.union(RectF().also { sweep.computeBounds(it, true) })
    val left = floor(area.left * zoom).toInt() - 3
    val top = floor(area.top * zoom).toInt() - 3
    val right = ceil(area.right * zoom).toInt() + 3
    val bottom = ceil(area.bottom * zoom).toInt() + 3
    val label = "${stroke.id} w=${stroke.width} zoom=$zoom"
    var oldArea = 0L
    var newArea = 0L
    var far = 0
    var uncovered = 0
    var missedSweep = 0
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    for (y in top until bottom step 512) for (x in left until right step 1024) {
      val width = minOf(1024, right - x) + 2 * halo
      val height = minOf(512, bottom - y) + 2 * halo
      fun render(path: Path) = pixels(width, height) { canvas ->
        canvas.translate((halo - x).toFloat(), (halo - y).toFloat())
        canvas.scale(zoom, zoom)
        canvas.drawPath(path, paint)
      }
      val before = render(legacy)
      val after = render(current)
      val hit = sweep?.let { render(it) }
      fun border(i: Int, alpha: Int): Boolean {
        if (alpha in 1..254) return true
        // Di solito basta la riga centrale. L’alone permette di leggere anche oltre il tassello.
        for (dy in 0..halo) {
          if (dy > radius) break
          for (dx in -halo..halo) {
            if (dx * dx + dy * dy > radius * radius) continue
            if (before[i + dy * width + dx] ushr 24 != alpha ||
              before[i - dy * width + dx] ushr 24 != alpha) return true
          }
        }
        return false
      }
      for (row in halo until height - halo) for (column in halo until width - halo) {
        val i = row * width + column
        val old = before[i] ushr 24
        val new = after[i] ushr 24
        oldArea += old
        newArea += new
        if (hit != null && hit[i] ushr 24 != 0 && new == 0) missedSweep++
        if (before[i] != after[i] && !border(i, old)) {
          far++
          if (old > 0 && new == 0) uncovered++
        }
      }
    }
    assertTrue("$label vuoto", oldArea > 0)
    assertEquals("$label scoperti lontano dal bordo", 0, uncovered)
    assertEquals("$label diversi lontano dal bordo", 0, far)
    assertEquals("$label scoperti nello sweep di tocco e gomma", 0, missedSweep)
    assertTrue("$label area $oldArea → $newArea", abs(newArea - oldArea) * 100L <= oldArea)
  }
}
