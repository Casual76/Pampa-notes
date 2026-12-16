package dev.pampa.pampanotes.quaderno.ink

import android.graphics.CornerPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import androidx.annotation.VisibleForTesting
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import kotlin.math.PI
import kotlin.math.abs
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
internal class TapeShape(private val optimize: Boolean = true) {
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

  /** Shapes built so far, for the tests that keep the pen's frames cheap. */
  internal var builds = 0
    private set

  /** Curve segments of the last outline: what a vector PDF has to keep for it. */
  internal var segments = 0
    private set

  internal var contours = 0
    private set

  /** Solo per provare altre partenze della UNION di Skia, prima di arrotondamento e onde. */
  @VisibleForTesting
  internal var rectangleForTest: (Path.(left: Float, top: Float, right: Float, bottom: Float) -> Unit)? = null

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
    // STRIPES si appoggia al bordo inferiore. Per tutti i motivi i limiti della sagoma
    // determinano anche la scala oltre MAX_CELLS e la traslazione della Picture.
    val rectangleSegments = if (!live && optimize && w >= MIN_WIDTH && p.size > MIN_SEGMENTS &&
      stroke.tape?.isDefault != false) {
      addRectangle(p, w, r)
    } else 0
    val movingSegments = if (rectangleSegments > 0) 1 else {
      addSquareSweep(p, listOf(0 until p.size), r, body, minStep = MIN_MOVE)
    }
    if (live) {
      // M6 · Su nastri a mano libera multi-segmento saltiamo Path.Op.UNION O(K²) sul main thread a 120–240 Hz;
      // WINDING fonde il riempimento senza cuciture interne e l'unione/roughen gira una sola volta al rilascio.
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
    stats?.let {
      it.inputSegments += if (rectangleSegments > 0) rectangleSegments else movingSegments
      it.emittedSegments += movingSegments
    }
    // A single square or 2-point straight strip is already one simple convex polygon; multi-segment
    // freehand scribbles still union into a single outer contour so internal edges never cross the fill.
    val source = if (movingSegments > 1) {
      simple.rewind()
      val start = stats.startNs
      val united = simple.op(body, empty, Path.Op.UNION) && !simple.isEmpty
      stats?.let {
        it.unionNs += System.nanoTime() - start
        it.unions++
      }
      if (united) simple else body
    } else {
      body
    }
    rounder.pathEffect = CornerPathEffect(w * CORNER)
    rounded.rewind()
    val cornered = if (rounder.getFillPath(source, rounded) && !rounded.isEmpty) rounded else source
    val start = stats.startNs
    roughen(cornered, out, w, stroke.id.hashCode())
    stats?.let { it.roughenNs += System.nanoTime() - start }
    if (out.isEmpty) out.set(cornered)
    out.fillType = source.fillType
    stats?.geometry(stroke, building)
  }

  /** Restituisce il numero di segmenti sostituiti, oppure zero senza modificare body.
   * Ogni coppia di sweep consecutivi condivide il quadrato al punto di giunzione. */
  private fun addRectangle(p: InkPoints, w: Float, r: Float): Int {
    if (!r.isFinite()) return 0
    var second = 0
    var penultimate = 0
    var last = 0
    var previousTooClose = false
    var horizontal = false
    var forward = false
    var acrossMargin = 0f
    val count = squareSteps(p, 0 until p.size, MIN_MOVE) { a, b ->
      if (a == 0) {
        second = b
        horizontal = p.y(b) == p.y(0)
        forward = if (horizontal) p.x(b) > p.x(0) else p.y(b) > p.y(0)
        acrossMargin = 4f * Math.ulp(abs(if (horizontal) p.y(0) else p.x(0)) + r)
      }
      // Uguaglianza esatta in coordinate del foglio, anche per scarti inferiori a MIN_MOVE.
      val aligned = if (horizontal) p.y(b) == p.y(0) else p.x(b) == p.x(0)
      if (!aligned) return 0
      val from = if (horizontal) p.x(a) else p.y(a)
      val to = if (horizontal) p.x(b) else p.y(b)
      if ((to > from) != forward) return 0
      // Il primo e l'ultimo passo possono essere ritagli della gomma appena
      // sopra MIN_MOVE. Un passo è interno solo quando ne arriva un altro.
      if (previousTooClose) return 0
      // Con passi interni sotto 16 ulp locali G può ripiegare su WINDING.
      // Lasciamo una ulp per estremo per le traslazioni di ±r nello sweep.
      // Lontano sull'asse fisso G ripiega anche con passi fitti rispetto alla sua ulp.
      previousTooClose = a != 0 && abs(to - from) <
        maxOf(18f * Math.ulp(maxOf(abs(from), abs(to)) + r), acrossMargin)
      penultimate = a
      last = b
    }
    if (count < MIN_SEGMENTS) return 0
    val span = if (horizontal) abs(p.x(last) - p.x(0)) else abs(p.y(last) - p.y(0))
    // Su nastri stretti e corti basta cambiare la partenza di Skia per spostare
    // l'area oltre l'1% al 75%. Per quelli larghi bastano quattro larghezze.
    if (span < maxOf(MIN_SPAN, MIN_SPAN_WIDTHS * w)) return 0
    // Il perimetro prima di arrotondare è un limite superiore. Lasciamo un ottavo
    // del budget libero per evitare che roughen diradi i campioni agli angoli.
    if (2f * span + 8f * r > RECTANGLE_SAMPLES * sampleStep(w)) return 0
    // Filtro prudenziale sulla risoluzione dei Float, non necessario per l'identità
    // degli sweep. Per monotonia il valore assoluto massimo si trova a un estremo.
    val extent = maxOf(maxOf(abs(p.x(0)), abs(p.y(0))), maxOf(abs(p.x(last)), abs(p.y(last))))
    if (64f * Math.ulp(extent + r) > r) return 0
    // UNION di G su Skia gira in senso antiorario dal lato alto. In orizzontale
    // parte dalla giunzione più a sinistra, anche disegnando a ritroso.
    // Il punto collineare e il ritorno esplicito fissano la fase delle onde.
    val left = minOf(p.x(0), p.x(last)) - r
    val right = maxOf(p.x(0), p.x(last)) + r
    val top = minOf(p.y(0), p.y(last)) - r
    val bottom = maxOf(p.y(0), p.y(last)) + r
    body.fillType = Path.FillType.EVEN_ODD
    rectangleForTest?.let { draw ->
      body.draw(left, top, right, bottom)
      return count
    }
    val start = if (horizontal) p.x(if (forward) second else penultimate) - r else right
    body.moveTo(start, top)
    body.lineTo(left, top)
    body.lineTo(left, bottom)
    body.lineTo(right, bottom)
    body.lineTo(right, top)
    if (horizontal) body.lineTo(start, top)
    body.close()
    return count
  }

  /**
   * Resample every contour and push it gently outwards, never inwards: first the samples and the
   * orientation of each contour, then the push away from the fill, so holes widen as well.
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
    private const val MIN_SEGMENTS = 32
    private const val MIN_SPAN = 75f
    private const val MIN_SPAN_WIDTHS = 4f
    internal const val MIN_WIDTH = 10f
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
    private const val RECTANGLE_SAMPLES = MAX_SAMPLES * 7 / 8
    private const val MAX_TOTAL = 16_384
    private const val TWO_PI = (2 * PI).toFloat()
    // Cycles per width of the three ripples, and their weights (they add up to one).
    private val WAVES = floatArrayOf(.35f, .85f, 1.9f)
    private val WEIGHTS = floatArrayOf(.6f, .3f, .1f)
  }
}
