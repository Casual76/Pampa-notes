package dev.pampa.pampanotes.quaderno.ink

import android.graphics.CornerPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sin

/** Riferimento del Lotto G (56a535d), per i confronti di comandi e copertura.
 * Congelati sweep completo, arrotondamento e onde. Nessuna normalizzazione. */
internal class LegacyTapeShape {
  private val rounder = Paint().apply { style = Paint.Style.FILL }
  private val body = Path()
  private val simple = Path()
  private val empty = Path()
  private val rounded = Path()
  private val measure = PathMeasure()
  private val pos = FloatArray(2)
  private val tan = FloatArray(2)
  private var xs = FloatArray(512)
  private var ys = FloatArray(512)
  private var nx = FloatArray(512)
  private var ny = FloatArray(512)
  private var waves = FloatArray(512)

  /** Prima delle onde, per distinguere una UNION riuscita dal ripiego WINDING. */
  var unionResult: Path? = null
    private set

  fun build(stroke: PenStroke, out: Path, live: Boolean = false) {
    unionResult = null
    out.rewind()
    val w = stroke.width
    if (!w.isFinite() || w <= 0f) return
    val p = stroke.points
    body.rewind()
    // Covered means covered: the base is wide enough that its rounded corners still contain the
    // upright square geometry that hit-testing, the eraser and «Adatta spessore al testo» use.
    val wide = w * (1 + 2 * EXPAND)
    val r = wide / 2
    // Conservare anche il filtro del lotto G, indipendente dalla scelta di strategia attuale.
    var x = p.x(0)
    var y = p.y(0)
    var movingSegments = 0
    for (i in 1 until p.size) {
      val nextX = p.x(i)
      val nextY = p.y(i)
      if (abs(nextX - x) <= 1e-3f && abs(nextY - y) <= 1e-3f) continue
      addSquareSegment(x, y, nextX, nextY, r, body)
      x = nextX
      y = nextY
      movingSegments++
    }
    if (movingSegments == 0) body.addRect(x - r, y - r, x + r, y + r, Path.Direction.CW)
    if (live) {
      body.fillType = Path.FillType.WINDING
      if (movingSegments <= 1) {
        rounder.pathEffect = CornerPathEffect(w * CORNER)
        rounded.rewind()
        val cornered = if (rounder.getFillPath(body, rounded) && !rounded.isEmpty) rounded else body
        out.set(cornered)
      } else {
        out.set(body)
      }
      out.fillType = Path.FillType.WINDING
      return
    }
    // A single square or 2-point straight strip is already one simple convex polygon; multi-segment
    // freehand scribbles still union into a single outer contour so internal edges never cross the fill.
    val source = if (movingSegments > 1) {
      simple.rewind()
      if (simple.op(body, empty, Path.Op.UNION) && !simple.isEmpty) simple.also { unionResult = it } else body
    } else {
      body
    }
    rounder.pathEffect = CornerPathEffect(w * CORNER)
    rounded.rewind()
    val cornered = if (rounder.getFillPath(source, rounded) && !rounded.isEmpty) rounded else source
    roughen(cornered, out, w, stroke.id.hashCode())
    if (out.isEmpty) out.set(cornered)
    out.fillType = source.fillType
  }

  // Copia privata di InkPaths.kt (56a535d), indipendente dallo sweep attuale.
  private fun addSquareSegment(x0: Float, y0: Float, x1: Float, y1: Float, r: Float, out: Path) {
    val ax: Float
    val ay: Float
    val bx: Float
    val by: Float
    if (x0 <= x1) {
      ax = x0; ay = y0; bx = x1; by = y1
    } else {
      ax = x1; ay = y1; bx = x0; by = y0
    }
    when {
      ax == bx -> out.addRect(ax - r, minOf(ay, by) - r, ax + r, maxOf(ay, by) + r, Path.Direction.CW)
      ay == by -> out.addRect(ax - r, ay - r, bx + r, ay + r, Path.Direction.CW)
      ay < by -> {
        out.moveTo(ax - r, ay - r)
        out.lineTo(ax + r, ay - r)
        out.lineTo(bx + r, by - r)
        out.lineTo(bx + r, by + r)
        out.lineTo(bx - r, by + r)
        out.lineTo(ax - r, ay + r)
        out.close()
      }
      else -> {
        out.moveTo(ax - r, ay - r)
        out.lineTo(bx - r, by - r)
        out.lineTo(bx + r, by - r)
        out.lineTo(bx + r, by + r)
        out.lineTo(ax + r, ay + r)
        out.lineTo(ax - r, ay + r)
        out.close()
      }
    }
  }

  /**
   * Resample every contour and push it gently outwards, never inwards: first the samples and the
   * orientation of each contour, then the push away from the fill, so holes widen as well.
   */
  private fun roughen(source: Path, out: Path, w: Float, seed: Int) {
    val amplitude = (w * ROUGHNESS).coerceIn(MIN_ROUGHNESS, MAX_ROUGHNESS)
    val step = (w * STEP).coerceIn(MIN_STEP, MAX_STEP)
    measure.setPath(source, true)
    val starts = ArrayList<Int>()
    var total = 0
    var largest = 0.0
    var outerSign = 1.0
    var contour = 0
    do {
      val length = measure.length
      if (length <= 0f) continue
      val n = ceil(length / step).toInt().coerceIn(8, MAX_SAMPLES)
      if (total + n > MAX_TOTAL) break
      grow(total + n)
      // Whole periods around each contour, so the edge closes without a step.
      val cycles = IntArray(WAVES.size) { maxOf(1, (length * WAVES[it] / w).roundToInt()) }
      val phases = FloatArray(WAVES.size) { (((seed ushr (it * 9)) and 0x1ff) / 512f + contour * .37f) * TWO_PI }
      var area = 0.0
      for (k in 0 until n) {
        val t = k.toFloat() / n
        measure.getPosTan(t * length, pos, tan)
        val i = total + k
        xs[i] = pos[0]
        ys[i] = pos[1]
        nx[i] = -tan[1]
        ny[i] = tan[0]
        var wave = 0f
        for (j in WAVES.indices) wave += WEIGHTS[j] * sin(TWO_PI * cycles[j] * t + phases[j])
        waves[i] = (wave + 1f) / 2f
        if (k > 0) area += xs[i - 1].toDouble() * ys[i] - xs[i].toDouble() * ys[i - 1]
      }
      area += xs[total + n - 1].toDouble() * ys[total] - xs[total].toDouble() * ys[total + n - 1]
      if (kotlin.math.abs(area) > largest) {
        largest = kotlin.math.abs(area)
        outerSign = if (area > 0) 1.0 else -1.0
      }
      starts.add(total)
      total += n
      contour++
    } while (measure.nextContour())
    // With a positive outer area the left normal (-ty, tx) points into the fill, for holes too.
    val away = if (outerSign > 0) -1f else 1f
    starts.add(total)
    for (c in 0 until starts.size - 1) {
      val from = starts[c]
      val n = starts[c + 1] - from
      for (k in 0 until n) {
        val i = from + k
        val push = away * waves[i] * amplitude
        xs[i] += nx[i] * push
        ys[i] += ny[i] * push
      }
      // A smooth closed curve through the midpoints, with the samples as control points.
      out.moveTo((xs[from + n - 1] + xs[from]) / 2, (ys[from + n - 1] + ys[from]) / 2)
      for (k in 0 until n) {
        val i = from + k
        val next = from + (k + 1) % n
        out.quadTo(xs[i], ys[i], (xs[i] + xs[next]) / 2, (ys[i] + ys[next]) / 2)
      }
      out.close()
    }
  }

  private fun grow(size: Int) {
    if (xs.size >= size) return
    val next = maxOf(size, xs.size * 2)
    xs = xs.copyOf(next)
    ys = ys.copyOf(next)
    nx = nx.copyOf(next)
    ny = ny.copyOf(next)
    waves = waves.copyOf(next)
  }

  internal companion object {
    /** Corner radius of the squared ends, as a fraction of the width. */
    const val CORNER = .22f
    /**
     * How far the base reaches past the strip on each side, as a fraction of the width: enough
     * for the rounded corner (CORNER × (1 − 1/√2)) and the smoothing of the curve to stay outside.
     */
    const val EXPAND = .08f
    /** Largest push of the edge, as a fraction of the width. */
    const val ROUGHNESS = .022f
    const val MIN_ROUGHNESS = .2f
    const val MAX_ROUGHNESS = 2.4f
    private const val STEP = .16f
    private const val MIN_STEP = 1.2f
    private const val MAX_STEP = 10f
    private const val MAX_SAMPLES = 4096
    private const val MAX_TOTAL = 16_384
    private const val TWO_PI = (2 * PI).toFloat()
    // Cycles per width of the three ripples, and their weights (they add up to one).
    private val WAVES = floatArrayOf(.35f, .85f, 1.9f)
    private val WEIGHTS = floatArrayOf(.6f, .3f, .1f)
  }
}
