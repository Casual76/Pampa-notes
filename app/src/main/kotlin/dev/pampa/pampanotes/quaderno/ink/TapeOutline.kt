package dev.pampa.pampanotes.quaderno.ink

import android.graphics.Path
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Il contorno di un nastro posato: l'unione dei quadrati trascinati lungo il tratto, calcolata qui
 * invece che da `Path.Op.UNION`. Su centinaia di esagoni quasi coincidenti Skia ne perdeva dei pezzi,
 * e su un nastro vero importato da Samsung Notes non finiva in cinque minuti.
 *
 * Prima il tratto si riduce ai punti che contano ([Line]): un nastro diritto resta un passo solo. Poi il
 * piano si taglia in **fasce** perpendicolari alla direzione dominante (`u`), ai bordi di ogni pezzo.
 * Dentro una fascia ogni pezzo è un trapezio, quindi l'unione è un elenco di intervalli coi bordi
 * diritti; dove due bordi si incrociano la fascia si taglia ancora. Sulla linea fra due fasce gli
 * estremi dell'una e dell'altra, messi in ordine, si collegano a coppie: ogni estremo ha così un solo
 * vicino dentro la fascia e uno solo sulla linea, e i contorni sono **chiusi per costruzione**,
 * qualunque cosa faccia l'arrotondamento dei numeri. Non c'è un caso in cui serve un ripiego.
 */
internal class TapeOutline {
  private val path = Line()
  private val out = Line()
  /** Contorni e vertici dell'ultimo nastro. */
  var contours = 0
    private set
  val corners get() = out.size
  private var starts = IntArray(16)
  private var areas = DoubleArray(16)

  // Un pezzo per passo: i due estremi in ordine di u, l'asse dominante.
  private var pieces = 0
  private var u0 = DoubleArray(256)
  private var v0 = DoubleArray(256)
  private var u1 = DoubleArray(256)
  private var v1 = DoubleArray(256)
  private var r = 0.0
  private var tolerance = 0.0

  /** Pezzi che attraversano la fascia, in ordine di tratto: quelli di fila si fondono senza ordinare. */
  private var active = IntArray(64)
  private var activeSize = 0
  /** La linea da cui parte la fascia e quella su cui si disegna, se fra le due c'è meno della tolleranza. */
  private var skipped = 0.0
  private var kept = 0.0
  private var cuts = DoubleArray(1024)
  private var pool = Array(8) { Spans() }
  private var previous = Spans()

  // Gli estremi degli intervalli e il successivo di ognuno lungo il contorno.
  private var nodes = 0
  private var nodeU = DoubleArray(1024)
  private var nodeV = DoubleArray(1024)
  private var next = IntArray(1024)

  /** Intervalli disgiunti e in ordine su una linea, col pezzo che dà ogni estremo e il suo nodo. */
  private class Spans {
    var size = 0
    /** Quante volte il tratto passa sulla linea, prima di fondere i passaggi che si toccano. */
    var runs = 0
    var from = DoubleArray(8)
    var to = DoubleArray(8)
    var low = IntArray(8)
    var high = IntArray(8)
    var fromNode = IntArray(8)
    var toNode = IntArray(8)

    fun reserve(n: Int) {
      if (n <= from.size) return
      val next = max(n, from.size * 2)
      from = from.copyOf(next)
      to = to.copyOf(next)
      low = low.copyOf(next)
      high = high.copyOf(next)
      fromNode = fromNode.copyOf(next)
      toNode = toNode.copyOf(next)
    }

    /** Aggiunge in coda, fondendo con l'ultimo se si toccano: il passo dopo ne condivide il giunto. */
    fun extend(a: Double, b: Double, piece: Int) {
      val last = size - 1
      if (last >= 0 && a <= to[last] && b >= from[last]) {
        if (a < from[last]) {
          from[last] = a
          low[last] = piece
        }
        if (b > to[last]) {
          to[last] = b
          high[last] = piece
        }
        return
      }
      reserve(size + 1)
      from[size] = a
      to[size] = b
      low[size] = piece
      high[size] = piece
      size++
    }

    /** In ordine e disgiunti. I passaggi del nastro sopra la stessa linea sono pochi. */
    fun normalize() {
      runs = size
      for (i in 1 until size) {
        val a = from[i]
        if (a >= from[i - 1]) continue
        val b = to[i]
        val pieceA = low[i]
        val pieceB = high[i]
        var j = i - 1
        while (j >= 0 && from[j] > a) {
          from[j + 1] = from[j]
          to[j + 1] = to[j]
          low[j + 1] = low[j]
          high[j + 1] = high[j]
          j--
        }
        from[j + 1] = a
        to[j + 1] = b
        low[j + 1] = pieceA
        high[j + 1] = pieceB
      }
      if (size == 0) return
      var kept = 0
      for (i in 1 until size) {
        if (from[i] <= to[kept]) {
          if (to[i] > to[kept]) {
            to[kept] = to[i]
            high[kept] = high[i]
          }
        } else {
          kept++
          from[kept] = from[i]
          to[kept] = to[i]
          low[kept] = low[i]
          high[kept] = high[i]
        }
      }
      size = kept + 1
    }

    fun set(other: Spans) {
      size = 0
      reserve(other.size)
      size = other.size
      runs = other.runs
      other.from.copyInto(from, 0, 0, size)
      other.to.copyInto(to, 0, 0, size)
      other.low.copyInto(low, 0, 0, size)
      other.high.copyInto(high, 0, 0, size)
    }
  }

  /**
   * Aggiunge a [to] i contorni del quadrato di raggio [radius] lungo [points]: prima quello esterno, poi i
   * buchi dal più grande, che girano al contrario. Il contorno può passare a pochi [tolerance] da quello
   * esatto, un buco più piccolo di [speck] resta coperto. Restituisce i pezzi rimasti del tratto.
   */
  fun build(points: InkPoints, radius: Float, tolerance: Float, speck: Float, to: Path): Int {
    r = radius.toDouble()
    this.tolerance = tolerance.toDouble()
    path.clear()
    path.add(points.x(0).toDouble(), points.y(0).toDouble(), this.tolerance)
    squareSteps(points, 0 until points.size, tolerance) { _, b ->
      path.add(points.x(b).toDouble(), points.y(b).toDouble(), this.tolerance)
    }
    // Un giunto scartato sta entro la tolleranza da uno tenuto, ma la punta del nastro resta dov'è.
    val last = points.size - 1
    path.add(points.x(last).toDouble(), points.y(last).toDouble(), this.tolerance)
    pieces = max(1, path.size - 1)
    if (u0.size < pieces) {
      u0 = DoubleArray(pieces * 2)
      v0 = DoubleArray(pieces * 2)
      u1 = DoubleArray(pieces * 2)
      v1 = DoubleArray(pieces * 2)
    }
    // Le fasce corrono lungo il lato lungo: lì il nastro passa poche volte sulla stessa linea.
    val upright = path.spread(path.y) > path.spread(path.x)
    val u = if (upright) path.y else path.x
    val v = if (upright) path.x else path.y
    for (i in 0 until pieces) {
      val next = min(i + 1, path.size - 1)
      val ahead = u[i] <= u[next]
      val from = if (ahead) i else next
      val end = if (ahead) next else i
      u0[i] = u[from].toDouble()
      v0[i] = v[from].toDouble()
      u1[i] = u[end].toDouble()
      v1[i] = v[end].toDouble()
    }
    nodes = 0
    sweep()
    trace(upright, speck.toDouble())
    for (c in (0 until contours).sortedByDescending { areas[it] }) {
      to.moveTo(out.x[starts[c]], out.y[starts[c]])
      for (i in starts[c] + 1 until starts[c + 1]) to.lineTo(out.x[i], out.y[i])
      to.close()
    }
    return pieces
  }

  private fun sweep() {
    if (cuts.size < pieces * 4) cuts = DoubleArray(pieces * 4)
    var n = 0
    for (i in 0 until pieces) {
      cuts[n++] = u0[i] - r
      cuts[n++] = u0[i] + r
      cuts[n++] = u1[i] - r
      cuts[n++] = u1[i] + r
    }
    cuts.sort(0, n)
    // I pezzi in ordine di ingresso: ognuno entra una volta ed esce una volta.
    val entering = (0 until pieces).sortedBy { u0[it] }
    var entered = 0
    activeSize = 0
    previous.size = 0
    var s = cuts[0]
    skipped = s
    for (k in 1 until n) {
      val e = cuts[k]
      // Due linee più vicine della tolleranza sono la stessa, ma la punta del nastro resta dov'è. La fascia parte
      // dall'ultima saltata, disegnata su quella tenuta: un bordo può fare molta strada anche in così poco.
      if (e - s < tolerance && k < n - 1 || e <= s) {
        skipped = e
        continue
      }
      kept = s
      while (entered < pieces && u0[entering[entered]] - r < e) {
        val piece = entering[entered++]
        if (u1[piece] + r >= e) enter(piece)
      }
      var lasting = 0
      for (j in 0 until activeSize) if (u1[active[j]] + r >= e) active[lasting++] = active[j]
      activeSize = lasting
      val from = skipped
      val steps = ceil((e - from) / (r * MAX_SLAB)).toInt().coerceIn(1, MAX_STEPS)
      var a = from
      spansAt(a, spans(0))
      for (step in 1..steps) {
        val b = if (step == steps) e else from + (e - from) * step / steps
        spansAt(b, spans(1))
        slab(a, b, 0, 1)
        spans(0).set(spans(1))
        a = b
      }
      s = e
      skipped = e
    }
    join(null)
  }

  private fun enter(piece: Int) {
    if (activeSize == active.size) active = active.copyOf(activeSize * 2)
    var j = activeSize++ - 1
    while (j >= 0 && active[j] > piece) {
      active[j + 1] = active[j]
      j--
    }
    active[j + 1] = piece
  }

  private fun spans(i: Int): Spans {
    if (i >= pool.size) pool = Array(pool.size * 2) { pool.getOrNull(it) ?: Spans() }
    return pool[i]
  }

  /** Il pezzo [i] sulla linea u: i punti del passo a distanza non più di r, allargati di r. */
  private inline fun <T> interval(i: Int, u: Double, use: (Double, Double) -> T): T {
    val length = u1[i] - u0[i]
    if (length <= 0) return use(min(v0[i], v1[i]) - r, max(v0[i], v1[i]) + r)
    val slope = (v1[i] - v0[i]) / length
    val a = if (u - r <= u0[i]) v0[i] else if (u - r >= u1[i]) v1[i] else v0[i] + (u - r - u0[i]) * slope
    val b = if (u + r >= u1[i]) v1[i] else if (u + r <= u0[i]) v0[i] else v0[i] + (u + r - u0[i]) * slope
    return use(min(a, b) - r, max(a, b) + r)
  }

  private fun spansAt(u: Double, out: Spans) {
    out.size = 0
    for (k in 0 until activeSize) {
      val i = active[k]
      interval(i, u) { a, b -> out.extend(a, b, i) }
    }
    out.normalize()
  }

  /**
   * La fascia fra [s] ed [e], con gli intervalli già calcolati ai due lati. Se i bordi sono diritti
   * diventa un trapezio per intervallo, altrimenti si taglia dove due bordi si incrociano.
   */
  private fun slab(s: Double, e: Double, left: Int, right: Int) {
    val a = spans(left)
    val b = spans(right)
    val free = max(left, right) + 1
    var cut = Double.NaN
    if (a.size == b.size) {
      var straight = true
      for (j in 0 until a.size) {
        cut = crossing(a.low[j], b.low[j], s, e, lower = true)
        if (cut.isNaN()) cut = crossing(a.high[j], b.high[j], s, e, lower = false)
        if (!cut.isNaN()) {
          straight = false
          break
        }
      }
      // Dove il tratto ripassa, un varco può aprirsi o chiudersi solo nel mezzo.
      if (straight && max(a.runs, b.runs) > 1) {
        spansAt((s + e) / 2, spans(free))
        straight = spans(free).size == a.size
      }
      if (straight) {
        emit(s, e, a, b)
        return
      }
    }
    if (e - s <= tolerance) {
      // Su una fascia così stretta si copre tutto quello che tocca uno dei due lati.
      val all = spans(free)
      all.set(a)
      all.reserve(a.size + b.size)
      for (j in 0 until b.size) {
        all.from[all.size] = b.from[j]
        all.to[all.size] = b.to[j]
        all.low[all.size] = b.low[j]
        all.high[all.size++] = b.high[j]
      }
      all.normalize()
      emit(s, e, all, all)
      return
    }
    // Mai troppo vicino a un lato, o un incrocio lì accanto farebbe tagliare la fascia a fettine.
    val margin = (e - s) / 8
    val m = if (cut.isNaN()) (s + e) / 2 else cut.coerceIn(s + margin, e - margin)
    spansAt(m, spans(free))
    slab(s, m, left, free)
    slab(m, e, free, right)
  }

  /** Dove i bordi dei pezzi [p] e [q], primi uno a sinistra e uno a destra, si incrociano. NaN se è la stessa retta. */
  private fun crossing(p: Int, q: Int, s: Double, e: Double, lower: Boolean): Double {
    if (p == q) return Double.NaN
    val ps = edge(p, s, lower)
    val pe = edge(p, e, lower)
    val qs = edge(q, s, lower)
    val qe = edge(q, e, lower)
    val before = abs(qs - ps)
    val after = abs(qe - pe)
    if (before <= STRAIGHT || after <= STRAIGHT) return Double.NaN
    return s + (e - s) * before / (before + after)
  }

  private fun edge(i: Int, u: Double, lower: Boolean) = interval(i, u) { a, b -> if (lower) a else b }

  private fun emit(s: Double, e: Double, a: Spans, b: Spans) {
    val opening = emitted
    opening.set(a)
    val line = if (s == skipped) kept else s
    for (j in 0 until a.size) {
      opening.fromNode[j] = node(line, a.from[j])
      opening.toNode[j] = node(line, a.to[j])
    }
    join(opening)
    previous.set(b)
    for (j in 0 until b.size) {
      val from = node(e, b.from[j])
      val to = node(e, b.to[j])
      // Il bordo basso va avanti e quello alto torna: il pieno sta sempre dalla stessa parte.
      next[opening.fromNode[j]] = from
      next[to] = opening.toNode[j]
      previous.fromNode[j] = from
      previous.toNode[j] = to
    }
  }

  private val emitted = Spans()

  private fun node(u: Double, v: Double): Int {
    if (nodes == nodeU.size) {
      nodeU = nodeU.copyOf(nodes * 2)
      nodeV = nodeV.copyOf(nodes * 2)
      next = next.copyOf(nodes * 2)
    }
    nodeU[nodes] = u
    nodeV[nodes] = v
    next[nodes] = -1
    return nodes++
  }

  /**
   * Cuce la fascia che finisce con quella che comincia. Gli estremi di tutte e due in ordine si
   * collegano a coppie: fra i due di una coppia c'è il pieno di una sola delle due fasce.
   */
  private fun join(opening: Spans?) {
    val total = 2 * (previous.size + (opening?.size ?: 0))
    if (total == 0) return
    if (ends.size < total) {
      ends = IntArray(total * 2)
      arriving = BooleanArray(total * 2)
    }
    var n = 0
    fun put(node: Int, arrives: Boolean) {
      var j = n++ - 1
      while (j >= 0 && nodeV[ends[j]] > nodeV[node]) {
        ends[j + 1] = ends[j]
        arriving[j + 1] = arriving[j]
        j--
      }
      ends[j + 1] = node
      arriving[j + 1] = arrives
    }
    for (j in 0 until previous.size) {
      put(previous.fromNode[j], true)
      put(previous.toNode[j], false)
    }
    if (opening != null) for (j in 0 until opening.size) {
      put(opening.fromNode[j], false)
      put(opening.toNode[j], true)
    }
    for (j in 0 until n step 2) {
      if (arriving[j]) next[ends[j]] = ends[j + 1] else next[ends[j + 1]] = ends[j]
    }
    previous.size = 0
  }

  private var ends = IntArray(16)
  private var arriving = BooleanArray(16)

  private fun trace(upright: Boolean, speck: Double) {
    contours = 0
    out.clear()
    for (first in 0 until nodes) {
      if (next[first] < 0) continue
      val from = out.size
      out.begin()
      var area = 0.0
      var node = first
      while (next[node] >= 0) {
        val following = next[node]
        next[node] = -1
        area += (nodeU[node] - nodeU[first]) * (nodeV[following] - nodeV[first]) -
          (nodeU[following] - nodeU[first]) * (nodeV[node] - nodeV[first])
        if (upright) out.add(nodeV[node], nodeU[node], tolerance) else out.add(nodeU[node], nodeV[node], tolerance)
        node = following
      }
      area = abs(area) / 2
      // Un buco più piccolo dell'angolo arrotondato è un difetto del tremolio, non un disegno: resta coperto.
      if (out.size - from < 3 || area < speck) {
        out.size = from
        continue
      }
      if (contours + 2 > starts.size) {
        starts = starts.copyOf(starts.size * 2)
        areas = areas.copyOf(starts.size)
      }
      starts[contours] = from
      areas[contours++] = area
      starts[contours] = out.size
    }
  }

  /** Una spezzata che tiene solo i punti necessari a passare entro la tolleranza da tutti quelli aggiunti. */
  private class Line {
    var x = FloatArray(1024)
      private set
    var y = FloatArray(1024)
      private set
    var size = 0
    private var from = 0

    // Il lato in corso parte dal penultimo punto: direzione, lunghezza e spicchio in cui può ancora
    // girare restando entro la tolleranza da ogni punto già saltato.
    private var sideX = 0.0
    private var sideY = 0.0
    private var reach = 0.0
    private var least = 0.0
    private var most = 0.0

    fun clear() {
      size = 0
      from = 0
    }

    /** I punti che seguono sono di un altro contorno. */
    fun begin() {
      from = size
    }

    fun add(px: Double, py: Double, tolerance: Double) {
      val fx = px.toFloat()
      val fy = py.toFloat()
      if (size > from && x[size - 1] == fx && y[size - 1] == fy) return
      if (size - from >= 2) {
        val dx = px - x[size - 2]
        val dy = py - y[size - 2]
        val along = dx * sideX + dy * sideY
        val angle = atan2(dy * sideX - dx * sideY, along)
        if (along > reach && angle in least..most) {
          reach = along
          narrow(angle, hypot(dx, dy), tolerance)
          x[size - 1] = fx
          y[size - 1] = fy
          return
        }
      }
      if (size == x.size) {
        x = x.copyOf(size * 2)
        y = y.copyOf(size * 2)
      }
      x[size] = fx
      y[size++] = fy
      if (size - from < 2) return
      val dx = px - x[size - 2]
      val dy = py - y[size - 2]
      reach = hypot(dx, dy)
      sideX = dx / reach
      sideY = dy / reach
      least = -PI / 2
      most = PI / 2
      narrow(0.0, reach, tolerance)
    }

    private fun narrow(angle: Double, length: Double, tolerance: Double) {
      val half = asin(min(1.0, tolerance / length))
      least = max(least, angle - half)
      most = min(most, angle + half)
    }

    fun spread(values: FloatArray): Float {
      var low = values[0]
      var high = low
      for (i in 1 until size) {
        low = min(low, values[i])
        high = max(high, values[i])
      }
      return high - low
    }
  }

  private companion object {
    /** Larghezza massima, in raggi: un varco che si apre e si chiude dentro una fascia non deve sfuggire. */
    const val MAX_SLAB = .5
    const val MAX_STEPS = 4096
    /** Due bordi più vicini di così, in unità del foglio, sono lo stesso. */
    const val STRAIGHT = 1e-5
  }
}
