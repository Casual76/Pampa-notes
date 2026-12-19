package dev.pampa.pampanotes.quaderno.ink

import android.graphics.CornerPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import dev.pampa.pampanotes.core.quaderno.ink.TapeBounds
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * La sagoma del nastro, in unità del foglio: trascina sempre lo stesso quadratino verticale
 * (senza ruotare con la direzione del tratto), con angoli leggermente arrotondati e, una volta
 * posato, un bordo appena irregolare. L'irregolarità dipende solo dall'identità e dalla geometria
 * del nastro, quindi a schermo, nelle miniature, nel PDF e in Word il nastro ha sempre lo stesso
 * bordo; durante il trascinamento (`live = true`) evita le onde di bordo così il nastro resta
 * fermo e fluido senza vibrare.
 */
internal class TapeShape {
  private val rounder = Paint().apply { style = Paint.Style.FILL }
  private val body = Path()
  private val outline = TapeOutline()
  private val rounded = Path()
  private val measure = PathMeasure()
  private val pos = FloatArray(2)
  private val tan = FloatArray(2)
  private var xs = FloatArray(512)
  private var ys = FloatArray(512)
  private var nx = FloatArray(512)
  private var ny = FloatArray(512)
  private var waves = FloatArray(512)

  /** Shapes built so far, for the tests that keep the pen's frames cheap. */
  internal var builds = 0
    private set

  /** Curve segments of the last outline: what a vector PDF has to keep for it. */
  internal var segments = 0
    private set

  internal var contours = 0
    private set

  fun build(stroke: PenStroke, out: Path, live: Boolean = false, stats: ColdDrawStats? = null) {
    val building = stats.startNs
    builds++
    segments = 0
    contours = 0
    out.rewind()
    val w = stroke.width
    if (!w.isFinite() || w <= 0f) return
    val p = stroke.points
    body.rewind()
    body.fillType = Path.FillType.WINDING
    // Covered means covered: the base is wide enough that its rounded corners still contain the
    // upright square geometry that hit-testing, the eraser and «Adatta spessore al testo» use.
    val wide = w * (1 + 2 * EXPAND)
    val r = wide / 2
    if (live) {
      val movingSegments = addSquareSweep(p, listOf(0 until p.size), r, body, minStep = MIN_MOVE)
      // M6 · Mentre la penna si muove (120–240 Hz) il contorno vero non si calcola: WINDING fonde il riempimento
      // senza cuciture interne, e contorno e bordo irregolare si fanno una volta sola al rilascio.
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
    val union = stats.startNs
    val pieces = outline.build(p, r, maxOf(w * TOLERANCE, MIN_MOVE), speck = w * CORNER * w * CORNER, to = body)
    stats?.let {
      it.unionNs += System.nanoTime() - union
      it.inputSegments += p.size - 1
      it.emittedSegments += pieces
      if (pieces > 1) it.unions++
    }
    rounder.pathEffect = CornerPathEffect(w * CORNER)
    rounded.rewind()
    val cornered = if (rounder.getFillPath(body, rounded) && !rounded.isEmpty) rounded else body
    val start = stats.startNs
    roughen(cornered, out, w, stroke.id.hashCode())
    stats?.let { it.roughenNs += System.nanoTime() - start }
    if (out.isEmpty) {
      out.set(cornered)
      segments = 2 * outline.corners
      contours = outline.contours
    }
    // WINDING: i buchi girano al contrario, e dove le onde di due bordi vicini si incrociano il nastro resta pieno.
    out.fillType = body.fillType
    stats?.geometry(stroke, building)
  }

  /**
   * Resample every contour and push it gently outwards, never inwards: first the samples and the
   * orientation of each contour, then the push away from the fill, so holes widen as well.
   * A tape that needs more than [MAX_SAMPLES] stays smooth: fewer samples would cut its corners and uncover the page.
   */
  private fun roughen(source: Path, out: Path, w: Float, seed: Int) {
    val amplitude = (w * ROUGHNESS).coerceIn(MIN_ROUGHNESS, MAX_ROUGHNESS)
    val step = sampleStep(w)
    measure.setPath(source, true)
    val starts = ArrayList<Int>()
    var total = 0
    var largest = 0.0
    var outerSign = 1.0
    var contour = 0
    do {
      val length = measure.length
      if (length <= 0f) continue
      val n = ceil(length / step).toInt().coerceAtLeast(8)
      if (total + n > MAX_SAMPLES) return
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
      segments += n
      contours++
    }
  }

  private fun sampleStep(w: Float) = (w * STEP).coerceIn(MIN_STEP, MAX_STEP)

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
    private const val MIN_MOVE = 1e-3f
    /** Corner radius of the squared ends, as a fraction of the width. */
    const val CORNER = .22f
    /**
     * How far the base reaches past the strip on each side, as a fraction of the width: enough
     * for the rounded corner (CORNER × (1 − 1/√2)) and the smoothing of the curve to stay outside.
     */
    const val EXPAND = TapeBounds.EXPAND
    /** Quanto il contorno può scostarsi da quello esatto, come frazione della larghezza. */
    private const val TOLERANCE = .001f
    /** Largest push of the edge, as a fraction of the width. */
    const val ROUGHNESS = TapeBounds.ROUGHNESS
    const val MIN_ROUGHNESS = TapeBounds.MIN_ROUGHNESS
    const val MAX_ROUGHNESS = TapeBounds.MAX_ROUGHNESS
    private const val STEP = .16f
    /** Un nastro sottile tiene lo stesso passo in proporzione, o i campioni gli tagliano gli angoli. */
    private const val MIN_STEP = .3f
    private const val MAX_STEP = 10f
    /** Un nastro da 15 unità ci arriva dopo una quarantina di righe di una pagina, senza mai alzare la penna. */
    private const val MAX_SAMPLES = 32_768
    private const val TWO_PI = (2 * PI).toFloat()
    // Cycles per width of the three ripples, and their weights (they add up to one).
    private val WAVES = floatArrayOf(.35f, .85f, 1.9f)
    private val WEIGHTS = floatArrayOf(.6f, .3f, .1f)
  }
}
