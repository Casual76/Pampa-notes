package dev.pampa.pampanotes.quaderno.ink

import android.graphics.CornerPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * La sagoma del nastro, in unità del foglio: segue il tratto con giunzioni tonde, ha le
 * estremità squadrate con gli angoli arrotondati e un bordo appena irregolare. L'irregolarità
 * dipende solo dall'identità e dalla geometria del nastro, quindi a schermo, nelle miniature,
 * nel PDF e in Word il nastro ha sempre lo stesso bordo.
 */
internal class TapeShape {
  private val stroker = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeJoin = Paint.Join.ROUND
    strokeCap = Paint.Cap.SQUARE
  }
  private val rounder = Paint().apply { style = Paint.Style.FILL }
  private val center = Path()
  private val body = Path()
  private val simple = Path()
  private val empty = Path()
  private val rounded = Path()
  private val measure = PathMeasure()
  private val pos = FloatArray(2)
  private val tan = FloatArray(2)
  private var xs = FloatArray(256)
  private var ys = FloatArray(256)

  fun build(stroke: PenStroke, out: Path) {
    out.rewind()
    val w = stroke.width
    if (!w.isFinite() || w <= 0f) return
    val p = stroke.points
    center.rewind()
    body.rewind()
    center.moveTo(p.x(0), p.y(0))
    var moved = false
    for (i in 1 until p.size) {
      if (p.x(i) == p.x(i - 1) && p.y(i) == p.y(i - 1)) continue
      center.lineTo(p.x(i), p.y(i))
      moved = true
    }
    val r = w / 2
    if (moved) {
      stroker.strokeWidth = w
      stroker.getFillPath(center, body)
    } else {
      body.addRect(p.x(0) - r, p.y(0) - r, p.x(0) + r, p.y(0) + r, Path.Direction.CW)
    }
    // A scribble overlaps itself: one outline for the union, never an edge across the fill.
    val source = if (simple.op(body, empty, Path.Op.UNION)) simple else body
    rounder.pathEffect = CornerPathEffect(w * CORNER)
    rounder.getFillPath(source, rounded)
    roughen(rounded, out, w, stroke.id.hashCode())
    out.fillType = source.fillType
  }

  /** Resample every contour and push it gently in and out along its normal. */
  private fun roughen(source: Path, out: Path, w: Float, seed: Int) {
    val amplitude = (w * ROUGHNESS).coerceIn(MIN_ROUGHNESS, MAX_ROUGHNESS)
    val step = (w * STEP).coerceIn(MIN_STEP, MAX_STEP)
    measure.setPath(source, true)
    var contour = 0
    do {
      val length = measure.length
      if (length <= 0f) continue
      val n = ceil(length / step).toInt().coerceIn(8, MAX_SAMPLES)
      if (xs.size < n) {
        xs = FloatArray(n)
        ys = FloatArray(n)
      }
      // Whole periods around each contour, so the edge closes without a step.
      val cycles = IntArray(WAVES.size) { maxOf(1, (length * WAVES[it] / w).roundToInt()) }
      val phases = FloatArray(WAVES.size) { (((seed ushr (it * 9)) and 0x1ff) / 512f + contour * .37f) * TWO_PI }
      for (k in 0 until n) {
        val t = k.toFloat() / n
        measure.getPosTan(t * length, pos, tan)
        var offset = 0f
        for (i in WAVES.indices) offset += WEIGHTS[i] * sin(TWO_PI * cycles[i] * t + phases[i])
        xs[k] = pos[0] - tan[1] * offset * amplitude
        ys[k] = pos[1] + tan[0] * offset * amplitude
      }
      // A smooth closed curve through the midpoints, with the samples as control points.
      out.moveTo((xs[n - 1] + xs[0]) / 2, (ys[n - 1] + ys[0]) / 2)
      for (k in 0 until n) {
        val next = (k + 1) % n
        out.quadTo(xs[k], ys[k], (xs[k] + xs[next]) / 2, (ys[k] + ys[next]) / 2)
      }
      out.close()
      contour++
    } while (measure.nextContour())
  }

  internal companion object {
    /** Corner radius of the squared ends, as a fraction of the width. */
    const val CORNER = .24f
    /** Largest push of the edge, as a fraction of the width. */
    const val ROUGHNESS = .022f
    const val MIN_ROUGHNESS = .2f
    const val MAX_ROUGHNESS = 2.4f
    private const val STEP = .16f
    private const val MIN_STEP = 1.2f
    private const val MAX_STEP = 10f
    private const val MAX_SAMPLES = 4096
    private const val TWO_PI = (2 * PI).toFloat()
    // Cycles per width of the three ripples, and their weights (they add up to one).
    private val WAVES = floatArrayOf(.35f, .85f, 1.9f)
    private val WEIGHTS = floatArrayOf(.6f, .3f, .1f)
  }
}
