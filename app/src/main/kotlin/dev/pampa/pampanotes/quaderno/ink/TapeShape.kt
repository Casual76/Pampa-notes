package dev.pampa.pampanotes.quaderno.ink

import android.graphics.CornerPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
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
  /** Solo per le prove, da uno e per singola costruzione. Zero disattiva il guasto, -1 rifiuta ogni unione. */
  private val failUnionAt: Int = 0,
) {
  private var unionAttempt = 0
  private val canonical = Path()
  private val bounds = RectF()
  private val local = TapeContours.Sweep()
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

  internal var contours = 0
    private set
  internal var normalized = false
    private set

  fun build(stroke: PenStroke, out: Path, live: Boolean = false, stats: ColdDrawStats? = null) {
    val building = stats.startNs
    builds++
    segments = 0
    contours = 0
    normalized = false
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
    val eligible = p.size > MIN_SEGMENTS && w >= MIN_WIDTH && prepare(p, w, r)
    val localPath = if (eligible) outline(r, stats) else null
    if (localPath != null && finish(stroke, localPath, out, stats, inLocalSpace = true)) {
      stats?.let {
        it.inputSegments += local.count
        it.emittedSegments += if (optimize && local.straight) 1 else local.count
      }
    } else {
      // Lotto G, incluse origine, ordine degli anelli e arrotondamenti Float. Se il controllo
      // finale del budget ha rifiutato il risultato locale, roughen non ha emesso comandi.
      body.rewind()
      val emitted = addSquareSweep(p, listOf(0 until p.size), r, body, minStep = MIN_MOVE)
      stats?.let {
        it.inputSegments += emitted
        it.emittedSegments += emitted
      }
      val source = if (emitted > 1 && union(simple, body, empty, stats)) simple else body
      finish(stroke, source, out, stats, inLocalSpace = false)
    }
    stats?.geometry(stroke, building)
  }

  private fun finish(
    stroke: PenStroke, source: Path, out: Path, stats: ColdDrawStats?, inLocalSpace: Boolean,
  ): Boolean {
    normalized = source === canonical
    rounder.pathEffect = CornerPathEffect(stroke.width * CORNER)
    rounded.rewind()
    val cornered = if (rounder.getFillPath(source, rounded) && !rounded.isEmpty) rounded else source
    val start = stats.startNs
    val ok = roughen(cornered, out, stroke.width, stroke.id.hashCode(), inLocalSpace)
    stats?.let { it.roughenNs += System.nanoTime() - start }
    if (!ok) return false
    if (out.isEmpty) out.set(cornered)
    out.fillType = source.fillType
    if (inLocalSpace) out.offset(originX, originY)
    return true
  }

  /** Ogni segmento condivide il quadrato iniziale con lo sweep precedente. Il perimetro
   * cresce al più di due volte la lunghezza, qui maggiorata con la distanza Manhattan.
   * In roughen ricontrolliamo i singoli anelli, inclusi arrotondamento e minimo di 8. */
  private fun prepare(p: InkPoints, w: Float, r: Float): Boolean {
    if (accepted.size < p.size) accepted = IntArray(p.size)
    accepted[0] = 0
    originX = p.x(0)
    originY = p.y(0)
    var perimeter = 8.0 * r
    var count = 0
    squareSteps(p, 0 until p.size, MIN_MOVE) { a, i ->
      accepted[++count] = i
      originX = minOf(originX, p.x(i))
      originY = minOf(originY, p.y(i))
      perimeter += 2.0 * (abs(p.x(i).toDouble() - p.x(a)) + abs(p.y(i).toDouble() - p.y(a)))
    }
    if (count < MIN_SEGMENTS || perimeter > SAMPLE_LIMIT * step(w)) return false
    local.set(p, accepted, count, originX, originY, r)
    return true
  }

  private fun outline(r: Float, stats: ColdDrawStats?): Path? {
    val count = local.count
    if (optimize && local.straight) {
      // Un solo rettangolo tra gli estremi. Skia può restituire successo ma perdere
      // parte del riempimento nell'unione di tre rettangoli quasi coincidenti.
      local.segment(0, count, body)
      return TapeContours.canonical(body, canonical)
    }
    if (optimize) {
      var levels = 0
      while ((MAX_LEAF shl levels) < count) levels++
      if (combine(0, count, levels, simple, stats) && complete(r)) {
        return TapeContours.canonical(simple, canonical, local)
      }
    }
    // Stesse coordinate locali anche per l'unione di riferimento e la riprova completa.
    body.rewind()
    for (j in 0 until count) local.segment(j, j + 1, body)
    if (!union(simple, body, empty, stats)) return body // WINDING conserva le sovrapposizioni.
    if (!complete(r)) return null
    return TapeContours.canonical(simple, canonical, if (local.straight) null else local)
  }

  private fun complete(r: Float): Boolean {
    simple.computeBounds(bounds, true)
    return bounds.left <= -r && bounds.top <= -r &&
      bounds.right >= local.maxX + r && bounds.bottom >= local.maxY + r
  }

  /** Un Path di lavoro per livello, riusato nel ramo successivo e fra nastri. */
  private fun combine(
    first: Int, last: Int, levels: Int, out: Path, stats: ColdDrawStats?,
  ): Boolean {
    if (levels == 0) {
      body.rewind()
      for (j in first until last) local.segment(j, j + 1, body)
      return union(out, body, empty, stats)
    }
    val mid = (first + last) ushr 1
    if (!combine(first, mid, levels - 1, out, stats)) return false
    if (branches.size < levels) branches.add(Path())
    val right = branches[levels - 1]
    return combine(mid, last, levels - 1, right, stats) && union(out, out, right, stats)
  }

  private fun union(out: Path, a: Path, b: Path, stats: ColdDrawStats?): Boolean {
    if (out !== a) out.rewind()
    val start = stats.startNs
    val failed = failUnionAt < 0 || (failUnionAt > 0 && ++unionAttempt == failUnionAt)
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
  private fun roughen(source: Path, out: Path, w: Float, seed: Int, inLocalSpace: Boolean): Boolean {
    val amplitude = (w * ROUGHNESS).coerceIn(MIN_ROUGHNESS, MAX_ROUGHNESS)
    val step = step(w)
    measure.setPath(source, true)
    val starts = ArrayList<Int>()
    var total = 0
    var largest = 0.0
    var outerSign = 1.0
    var contour = 0
    do {
      val length = measure.length
      if (length <= 0f) continue
      val needed = maxOf(8, ceil(length / step).toInt())
      if (inLocalSpace && (needed > SAMPLE_LIMIT || total + needed > TOTAL_LIMIT)) return false
      val n = minOf(needed, MAX_SAMPLES)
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
        waves[i] = if (normalized) minOf(1f, wave / 2f + bias) else (wave + 1f) / 2f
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
    // Se G non riusciva a unire lo sweep, arrotondava ogni segmento. Sulle strisce
    // lunghe senza fori l'onda a piena ampiezza può aggiungere oltre l'1% rispetto
    // a quel profilo. Riduciamo solo la spinta esterna, sempre non negativa.
    val pushAmplitude = if (normalized && contour == 1 && !local.straight &&
      maxOf(local.maxX, local.maxY) >= 2 * w) amplitude * .75f else amplitude
    starts.add(total)
    for (c in 0 until starts.size - 1) {
      val from = starts[c]
      val n = starts[c + 1] - from
      for (k in 0 until n) {
        val i = from + k
        val push = away * waves[i] * pushAmplitude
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
    return true
  }

  private fun step(w: Float) = (w * STEP).coerceIn(MIN_STEP, MAX_STEP)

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
    internal const val MIN_WIDTH = 10f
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
    // Lascia libero un ottavo di ciascun budget prima di cambiare l'ordine degli anelli.
    private const val SAMPLE_LIMIT = MAX_SAMPLES * 7 / 8
    private const val TOTAL_LIMIT = MAX_TOTAL * 7 / 8
    private const val TWO_PI = (2 * PI).toFloat()
    // Cycles per width of the three ripples, and their weights (they add up to one).
    private val WAVES = floatArrayOf(.35f, .85f, 1.9f)
    private val WEIGHTS = floatArrayOf(.6f, .3f, .1f)
  }
}
