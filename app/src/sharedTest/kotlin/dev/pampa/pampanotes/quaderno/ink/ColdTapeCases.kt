package dev.pampa.pampanotes.quaderno.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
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

  /** Due nastri stretti in cui l'area al 75% dipende dalla sola partenza delle onde.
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

  /** Un nastro lungo quattro riquadri chiusi uno sotto l'altro, fino in fondo a una nota lunga. */
  fun stackedHoles(): PenStroke {
    var y = 100f
    val nodes = mutableListOf(100f to y)
    for (height in listOf(5400f, 5700f, 5800f, 5900f)) {
      nodes.addAll(listOf(400f to y, 400f to y + height, 100f to y + height, 100f to y, 100f to y + height))
      y += height
    }
    return polyline("holes", nodes, steps = 2)
  }

  /** A mano libera G allargava il bordo di 0,5–1,65% secondo il tremolio; adesso è sempre la mezza onda. */
  const val HAND_AREA = 1.25
  /** In un anello le onde di G possono mangiare il nastro invece di allargarlo: dipende da come Skia gira il buco. */
  const val RING_AREA = 2.0

  /** Sotto il 300% la somma dei pixel di due contorni con la stessa area geometrica può già differire dell'1,1%. */
  fun areaLimit(zoom: Float, limit: Double = 1.0) = if (zoom < 3) maxOf(2.5, limit) else limit

  data class Coverage(
    val oldArea: Long, val newArea: Long,
    /** Pixel diversi da G più lontano dal bordo di quanto possano spostarlo onde e angoli. */
    val far: Int,
    val sweepPixels: Int, val missedLegacy: Int, val missedSweep: Int,
    /** Quanta opacità manca al pixel più scoperto di tocco e gomma, in G e adesso. */
    val legacyShortfall: Int, val shortfall: Int,
  ) {
    val areaDelta get() = 100.0 * (newArea - oldArea) / oldArea

    /** Il percorso è coperto sempre. Area e interno si confrontano con G solo dove G non ne perde. */
    fun assertCovers(label: String, maxAreaDelta: Double = 1.0) {
      assertTrue("$label vuoto", oldArea > 0 && sweepPixels > 0)
      assertEquals("$label scoperti nello sweep di tocco e gomma", 0, missedSweep)
      if (missedLegacy > 0) return
      assertEquals("$label diversi lontano dal bordo", 0, far)
      assertTrue("$label area $oldArea → $newArea", abs(areaDelta) <= maxAreaDelta)
    }
  }

  /** Tre maschere indipendenti su trasparenza. */
  fun coverage(stroke: PenStroke, legacy: Path, current: Path, zoom: Float): Coverage {
    val wave = (stroke.width * TapeShape.ROUGHNESS).coerceIn(TapeShape.MIN_ROUGHNESS, TapeShape.MAX_ROUGHNESS)
    // L'arrotondamento è una quadratica: sposta un angolo di al più mezzo raggio, se è acuto.
    val band = (wave + stroke.width * TapeShape.CORNER * .5f) * zoom + 1f
    val sweep = Path()
    addSquareSweep(stroke.points, listOf(0 until stroke.points.size), stroke.width / 2f, sweep)
    // Android 8 disegna un percorso fatto di soli addRect come Region, troncato alle unità intere. Trasformato, no.
    sweep.transform(Matrix())
    val area = RectF()
    for (path in listOf(legacy, current, sweep)) area.union(RectF().also { path.computeBounds(it, true) })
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
    var legacyShortfall = 0
    var shortfall = 0
    // A w=1024 e zoom 8 una singola maschera ARGB supera il GiB. Su ogni tassello
    // disegniamo anche il contorno circostante di G ma contiamo solo il centro, una volta.
    val tile = 3072
    for (y0 in top until bottom step tile) for (x0 in left until right step tile) {
      val width = minOf(right - x0, tile)
      val height = minOf(bottom - y0, tile)
      val pad = ceil(band).toInt() + 2
      val stride = width + 2 * pad
      fun render(path: Path) = pixels(stride, height + 2 * pad) { canvas ->
        canvas.translate((pad - x0).toFloat(), (pad - y0).toFloat())
        canvas.scale(zoom, zoom)
        canvas.drawPath(path, paint)
      }
      val before = render(legacy)
      val after = render(current)
      val hit = render(sweep)
      val border = Border(before, stride, band)
      for (y in 0 until height) for (x in 0 until width) {
        val i = (y + pad) * stride + x + pad
        val old = before[i] ushr 24
        val new = after[i] ushr 24
        oldArea += old
        newArea += new
        val swept = hit[i] ushr 24
        if (swept != 0) {
          sweepPixels++
          if (old == 0) missedLegacy++
          if (new == 0) missedSweep++
          legacyShortfall = maxOf(legacyShortfall, swept - old)
          shortfall = maxOf(shortfall, swept - new)
        }
        if (old != new && !border.near(i, old)) far++
      }
    }
    return Coverage(oldArea, newArea, far, sweepPixels, missedLegacy, missedSweep, legacyShortfall, shortfall)
  }

  /** Same lattice disk as the exhaustive reference. Cache one run of identical alpha per row.
   * For large uncovered regions, adjacent pixels otherwise re-read the same neighbourhood. */
  internal class Border(private val pixels: IntArray, private val stride: Int, band: Float) {
    private val limit = band.toInt()
    private val start = IntArray(pixels.size / stride)
    private val end = IntArray(start.size)
    private val radius = IntArray(limit + 1).apply {
      var dx = limit
      for (dy in indices) {
        while (dx > 0 && dx * dx + dy * dy > band * band) dx--
        this[dy] = dx
      }
    }

    private fun differs(row: Int, center: Int, radius: Int, alpha: Int): Boolean {
      val first = center - radius
      if (pixels[first] ushr 24 != alpha) return true
      if (first < start[row] || first >= end[row]) {
        val base = row * stride
        var left = first
        var right = first + 1
        while (left > base && pixels[left - 1] ushr 24 == alpha) left--
        while (right < base + stride && pixels[right] ushr 24 == alpha) right++
        start[row] = left
        end[row] = right
      }
      return center + radius >= end[row]
    }

    fun near(i: Int, alpha: Int): Boolean {
      if (alpha in 1..254) return true
      if (pixels[i - limit] ushr 24 != alpha || pixels[i + limit] ushr 24 != alpha ||
        pixels[i - limit * stride] ushr 24 != alpha || pixels[i + limit * stride] ushr 24 != alpha) return true
      val row = i / stride
      for (dy in radius.indices) {
        val dx = radius[dy]
        if (differs(row + dy, i + dy * stride, dx, alpha) ||
          dy != 0 && differs(row - dy, i - dy * stride, dx, alpha)) return true
      }
      return false
    }
  }
}
