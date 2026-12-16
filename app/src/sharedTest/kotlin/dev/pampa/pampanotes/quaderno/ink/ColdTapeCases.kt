package dev.pampa.pampanotes.quaderno.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import dev.pampa.pampanotes.core.quaderno.ink.InkEdits
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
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

  fun vertical(stroke: PenStroke): PenStroke {
    val p = stroke.points
    val points = InkPoints.Builder(p.size)
    repeat(p.size) { i -> points.add(p.x(0), p.y(0) + (p.x(i) - p.x(0)), p.timeMs(i)) }
    return stroke.copy(points = points.buildOwned())
  }

  /** Pezzo successivo al taglio trasversale, a distanza cut dal primo punto di S07. */
  fun erasedTail(tape: PenStroke, vertical: Boolean, cut: Double): PenStroke {
    val stroke = if (vertical) vertical(tape) else tape
    val x = stroke.points.x(0).toDouble()
    val y = stroke.points.y(0).toDouble()
    val radius = 4f
    val offset = cut - stroke.width / 2 - radius
    val path = if (vertical) {
      listOf(SheetPoint(x - 30, y + offset), SheetPoint(x + 30, y + offset))
    } else {
      listOf(SheetPoint(x + offset, y - 30), SheetPoint(x + offset, y + 30))
    }
    val page = NotePage(id = "s07-page", strokes = listOf(stroke))
    return InkEdits.erase(page, path, radius, highlighterOnly = false, wholeStroke = false, tapeOnly = true)
      .strokes.last()
  }

  fun nearMinimum(width: Float = 11f): PenStroke {
    val length = maxOf(75f, 4f * width) + .0625f
    return tape("near-minimum", 33) { i -> 50.5f + length * i / 32 to 50.375f }.copy(width = width)
  }

  /** Due nastri stretti in cui G, al 75%, dipende da solo dalla partenza per più dell'1%.
   * Il primo è il pezzo centrale lasciato da due tagli reali della gomma. */
  fun startSensitive(): List<PenStroke> {
    val tape = tape("143635161", 33) { 48.375f + 2.5f * it to 37_500.34375f }.copy(width = 11.015625f)
    var page = NotePage(id = "page", strokes = listOf(tape))
    for (x in listOf(41.3046875, 136.6328125)) {
      page = InkEdits.erase(page, listOf(SheetPoint(x, 37_470.0), SheetPoint(x, 37_530.0)), 4f,
        highlighterOnly = false, wholeStroke = false, tapeOnly = true)
    }
    val erased = page.strokes.single()
    assertEquals(33, erased.points.size)
    val even = tape("-217007006", 33) { 51.13672f + 76.34375f * it / 32 to 120.28516f }.copy(width = 13.1953125f)
    return listOf(erased, even)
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
    var curves = 0
      private set
    val bytes = ByteArrayOutputStream()
    private val data = DataOutputStream(bytes)

    fun identicalTo(other: Outline) =
      fillType == other.fillType && bytes.toByteArray().contentEquals(other.bytes.toByteArray())

    override fun moveTo(x: Float, y: Float) {
      data.writeByte(0)
      data.writeFloat(x)
      data.writeFloat(y)
      super.moveTo(x, y)
    }

    override fun quadTo(x1: Float, y1: Float, x2: Float, y2: Float) {
      curves++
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

  fun pixels(width: Int, height: Int, draw: (Canvas) -> Unit): IntArray {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    try {
      draw(Canvas(bitmap))
      return IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) }
    } finally {
      bitmap.recycle()
    }
  }

  data class Coverage(
    val oldArea: Long, val newArea: Long, val far: Int, val sweepPixels: Int,
    val missedLegacy: Int, val missedSweep: Int, val lostOpaque: Int,
    /** Pixel dello sweep che G copre e H no, e alpha massimo dello sweep fra quelli scoperti in H. */
    val uncovered: Int, val missedAlpha: Int,
  ) {
    /** [areaLimit] è falso solo contro una partenza ipotetica di G da cui si discosta già G stesso. */
    fun assertRectangle(label: String, identicalToLegacy: Boolean, areaLimit: Boolean = true) {
      assertTrue("$label vuoto", oldArea > 0 && sweepPixels > 0)
      assertEquals("$label diversi lontano dal bordo", 0, far)
      assertEquals("$label scoperti rispetto a G", 0, uncovered)
      // Su Android 8 G stesso lascia scoperti due pixel all'800%. Si accettano solo a parità di comandi.
      if (!identicalToLegacy) assertEquals("$label scoperti nello sweep di tocco e gomma", 0, missedSweep)
      // L'opacità esatta verifica l'identità di rendering solo a parità di comandi.
      if (identicalToLegacy) assertEquals("$label pixel opachi persi nello sweep", 0, lostOpaque)
      if (areaLimit) assertTrue("$label area $oldArea → $newArea", abs(newArea - oldArea) * 100L <= oldArea)
    }
  }

  /** Tre maschere indipendenti su trasparenza. L'alpha di G individua il bordo, lo sweep gli angoli. */
  fun coverage(stroke: PenStroke, legacy: Path, current: Path, zoom: Float): Coverage {
    val wave = (stroke.width * TapeShape.ROUGHNESS).coerceIn(TapeShape.MIN_ROUGHNESS, TapeShape.MAX_ROUGHNESS)
    val side = wave * zoom + 1f
    val corner = stroke.width * TapeShape.CORNER * zoom
    val sweep = Path()
    addSquareSweep(stroke.points, listOf(0 until stroke.points.size), stroke.width / 2f, sweep)
    val area = RectF().also { legacy.computeBounds(it, true) }
    area.union(RectF().also { current.computeBounds(it, true) })
    val rectangle = RectF().also { sweep.computeBounds(it, true) }
    area.union(rectangle)
    // Angoli del rettangolo prima di CornerPathEffect, indipendenti dalle onde.
    val extra = stroke.width * TapeShape.EXPAND
    rectangle.inset(-extra, -extra)
    val left = floor(area.left * zoom).toInt() - 2
    val top = floor(area.top * zoom).toInt() - 2
    val right = ceil(area.right * zoom).toInt() + 2
    val bottom = ceil(area.bottom * zoom).toInt() + 2
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    var oldArea = 0L
    var newArea = 0L
    var far = 0
    var sweepPixels = 0
    var missedLegacy = 0
    var missedSweep = 0
    var lostOpaque = 0
    var uncovered = 0
    var missedAlpha = 0
    // A w=1024 e zoom 8 una singola maschera ARGB supera il GiB. Su ogni tassello
    // disegniamo anche il contorno circostante di G ma contiamo solo il centro, una volta.
    val tile = 3072
    for (y0 in top until bottom step tile) for (x0 in left until right step tile) {
      val width = minOf(right - x0, tile)
      val height = minOf(bottom - y0, tile)
      val nearEndX = x0 <= rectangle.left * zoom + corner || x0 + width >= rectangle.right * zoom - corner
      val nearEndY = y0 <= rectangle.top * zoom + corner || y0 + height >= rectangle.bottom * zoom - corner
      val pad = ceil(if (nearEndX && nearEndY) side + corner else side).toInt() + 2
      val stride = width + 2 * pad
      fun render(path: Path) = pixels(stride, height + 2 * pad) { canvas ->
        canvas.translate((pad - x0).toFloat(), (pad - y0).toFloat())
        canvas.scale(zoom, zoom)
        canvas.drawPath(path, paint)
      }
      val before = render(legacy)
      val after = render(current)
      val hit = render(sweep)
      fun border(i: Int, alpha: Int, x: Float, y: Float): Boolean {
        if (alpha in 1..254) return true
        val cx = minOf(abs(x - rectangle.left * zoom), abs(x - rectangle.right * zoom))
        val cy = minOf(abs(y - rectangle.top * zoom), abs(y - rectangle.bottom * zoom))
        val radius = if (cx * cx + cy * cy <= corner * corner) side + corner else side
        val limit = radius.toInt()
        // Sui tratti lunghi quasi sempre basta il diametro orizzontale o verticale.
        if (before[i - limit] ushr 24 != alpha || before[i + limit] ushr 24 != alpha ||
          before[i - limit * stride] ushr 24 != alpha || before[i + limit * stride] ushr 24 != alpha) return true
        for (dy in 0..limit) {
          for (dx in -limit..limit) {
            if (dx * dx + dy * dy > radius * radius) continue
            if (before[i + dy * stride + dx] ushr 24 != alpha ||
              before[i - dy * stride + dx] ushr 24 != alpha) return true
          }
        }
        return false
      }
      for (y in 0 until height) for (x in 0 until width) {
        val i = (y + pad) * stride + x + pad
        val old = before[i] ushr 24
        val new = after[i] ushr 24
        oldArea += old
        newArea += new
        if (hit[i] ushr 24 != 0) {
          sweepPixels++
          if (old == 0) missedLegacy++
          if (new == 0) {
            missedSweep++
            missedAlpha = maxOf(missedAlpha, hit[i] ushr 24)
            if (old != 0) uncovered++
          }
          if (old == 255 && new != 255) lostOpaque++
        }
        if (old != new && !border(i, old, x0 + x + .5f, y0 + y + .5f)) far++
      }
    }
    return Coverage(oldArea, newArea, far, sweepPixels, missedLegacy, missedSweep, lostOpaque, uncovered, missedAlpha)
  }
}
