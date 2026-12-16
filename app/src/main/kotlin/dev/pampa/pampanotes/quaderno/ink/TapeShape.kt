package dev.pampa.pampanotes.quaderno.ink

import android.graphics.CornerPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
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
internal class TapeShape(
  private val optimize: Boolean = true,
  /** Solo per le prove, da uno e per singola costruzione. Zero disattiva il guasto. */
  private val failUnionAt: Int = 0,
) {
  private var unionAttempt = 0
  private val canonical = Path()
  private var originX = 0f
  private var originY = 0f
  private val branches = ArrayList<Path>()
  private var accepted = IntArray(0)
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

  fun build(stroke: PenStroke, out: Path, live: Boolean = false, stats: ColdDrawStats? = null) {
    val building = stats.startNs
    builds++
    segments = 0
    out.rewind()
    val w = stroke.width
    if (!w.isFinite() || w <= 0f) return
    val p = stroke.points
    body.rewind()
    // Covered means covered: the base is wide enough that its rounded corners still contain the
    // upright square geometry that hit-testing, the eraser and «Adatta spessore al testo» use.
    val wide = w * (1 + 2 * EXPAND)
    val r = wide / 2
    if (live) {
      val movingSegments = addSquareSweep(p, listOf(0 until p.size), r, body, minStep = MIN_MOVE)
      // M6 · Su nastri a mano libera multi-segmento saltiamo Path.Op.UNION O(K²) sul main thread a 120–240 Hz;
      // WINDING fonde il riempimento senza cuciture interne e l'unione/roughen gira una sola volta al rilascio.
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
    unionAttempt = 0
    val source = outline(p, r, stats)
    rounder.pathEffect = CornerPathEffect(w * CORNER)
    rounded.rewind()
    val cornered = if (rounder.getFillPath(source, rounded) && !rounded.isEmpty) rounded else source
    val start = stats.startNs
    roughen(cornered, out, w, stroke.id.hashCode(), normalized = source === canonical)
    stats?.let { it.roughenNs += System.nanoTime() - start }
    if (out.isEmpty) out.set(cornered)
    out.fillType = source.fillType
    stats?.geometry(stroke, building)
  }

  private enum class Sweep { ORIGINAL, STRAIGHT, BALANCED }

  private fun sweep(p: InkPoints, count: Int, r: Float): Sweep {
    if (!optimize || count <= 3) return Sweep.ORIGINAL
    val other = if (count >= MIN_BALANCED) Sweep.BALANCED else Sweep.ORIGINAL
    val end = accepted[count]
    val horizontal = p.y(end) == p.y(0)
    if (!horizontal && p.x(end) != p.x(0)) return other
    val fixed = if (horizontal) p.y(0) else p.x(0)
    val from = if (horizontal) p.x(0) else p.y(0)
    val to = if (horizontal) p.x(end) else p.y(end)
    // Dopo l'espansione il passo deve restare distinguibile anche a coordinate grandi.
    val precision = 64f * Math.ulp(maxOf(abs(from), abs(to), abs(fixed)) + r)
    if (precision > r) return other
    val direction = if (to > from) 1f else -1f
    var previous = from
    for (j in 1..count) {
      val i = accepted[j]
      if ((if (horizontal) p.y(i) else p.x(i)) != fixed) return other
      val next = if (horizontal) p.x(i) else p.y(i)
      if ((next - previous) * direction < precision) return other
      previous = next
    }
    return Sweep.STRAIGHT
  }

  private fun outline(p: InkPoints, r: Float, stats: ColdDrawStats?): Path {
    if (p.size == 0 || !r.isFinite() || r <= 0f) return body
    if (accepted.size < p.size) accepted = IntArray(p.size)
    accepted[0] = 0
    originX = p.x(0)
    originY = p.y(0)
    var count = 0
    squareSteps(p, 0 until p.size, MIN_MOVE) { _, i ->
      accepted[++count] = i
      originX = minOf(originX, p.x(i))
      originY = minOf(originY, p.y(i))
    }
    stats?.let { it.inputSegments += count }
    val mode = sweep(p, count, r)
    if (mode != Sweep.ORIGINAL) {
      val success = if (mode == Sweep.STRAIGHT) {
        segment(p, r, 0, 1)
        segment(p, r, 1, count - 1)
        segment(p, r, count - 1, count)
        union(simple, body, empty, stats)
      } else {
        var levels = 0
        while ((MAX_LEAF shl levels) < count) levels++
        combine(p, r, 0, count, levels, simple, stats)
      }
      if (success) {
        stats?.let { it.emittedSegments += if (mode == Sweep.STRAIGHT) 3 else count }
        return finishUnion()
      }
      // Nessun frammento parziale nel ripiego, nemmeno se fallisce l'unione dei tre rettangoli.
      body.rewind()
    }
    val emitted = addSquareSweep(p, listOf(0 until p.size), r, body, minStep = MIN_MOVE)
    stats?.let { it.emittedSegments += emitted }
    if (emitted <= 1) return TapeContours.canonical(body, canonical)
    // Se anche Skia rifiuta l'unione completa resta lo sweep WINDING: EVEN_ODD aprirebbe buchi.
    if (!union(simple, body, empty, stats)) {
      body.offset(originX, originY)
      return body
    }
    return finishUnion()
  }

  private fun finishUnion(): Path {
    simple.offset(originX, originY)
    return TapeContours.canonical(simple, canonical)
  }

  private fun segment(p: InkPoints, r: Float, first: Int, last: Int) {
    val a = accepted[first]
    val b = accepted[last]
    addSquareSegment(p.x(a), p.y(a), p.x(b), p.y(b), r, body)
  }

  /** Un Path di lavoro per livello, riusato nel ramo successivo e fra nastri. */
  private fun combine(
    p: InkPoints, r: Float, first: Int, last: Int, levels: Int, out: Path, stats: ColdDrawStats?,
  ): Boolean {
    if (levels == 0) {
      body.rewind()
      for (j in first until last) segment(p, r, j, j + 1)
      return union(out, body, empty, stats)
    }
    val mid = (first + last) ushr 1
    if (!combine(p, r, first, mid, levels - 1, out, stats)) return false
    if (branches.size < levels) branches.add(Path())
    val right = branches[levels - 1]
    return combine(p, r, mid, last, levels - 1, right, stats) && union(out, out, right, stats)
  }

  private fun union(out: Path, a: Path, b: Path, stats: ColdDrawStats?): Boolean {
    if (out !== a) out.rewind()
    // Stessa origine per tutte le foglie e per lo sweep completo. Lontano dallo zero Skia
    // può rifiutare l'unione di lati quasi paralleli anche se i vertici sono distinguibili.
    if (a === body) a.offset(-originX, -originY)
    val start = stats.startNs
    val failed = failUnionAt > 0 && ++unionAttempt == failUnionAt
    val ok = !failed && out.op(a, b, Path.Op.UNION) && !out.isEmpty
    stats?.let {
      it.unionNs += System.nanoTime() - start
      it.unions++
    }
    return ok
  }

  /**
   * Lo sweep continuo di quadrati forma una sola regione connessa. Dopo la normalizzazione
   * il primo anello è il bordo esterno, gli altri sono fori. Prima il verso arbitrario di Skia
   * poteva allargarli o restringerli di mezza ampiezza in media. Centriamo l'onda sui fori per
   * evitare uno scarto di un'ampiezza intera. Il bordo esterno si spinge sempre verso l'esterno.
   */
  private fun roughen(source: Path, out: Path, w: Float, seed: Int, normalized: Boolean) {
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
      // Nei nastri quasi quadrati la rimozione di un vertice vicino all'angolo fa perdere
      // fino all'1,5% di area. Compensiamo solo nell'onda, senza superare l'ampiezza prevista.
      val bias = when {
        !normalized -> .5f
        contour > 0 -> 0f
        length < 6f * w -> .5f + minOf(1f / 16f, w * ROUGHNESS / (16f * amplitude))
        else -> .5f
      }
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
        waves[i] = minOf(1f, wave / 2f + bias)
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
    // Positive area means the normal (-ty, tx) points into the polygon, including a hole.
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
    private const val MIN_MOVE = 1e-3f
    private const val MIN_BALANCED = 32
    private const val MAX_LEAF = 16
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
