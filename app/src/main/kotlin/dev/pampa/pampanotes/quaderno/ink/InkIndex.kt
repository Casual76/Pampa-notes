package dev.pampa.pampanotes.quaderno.ink

import android.graphics.Rect
import dev.pampa.pampanotes.core.quaderno.ink.StudyTape
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.core.quaderno.model.StrokeAppend
import java.util.IdentityHashMap
import kotlin.math.ceil
import kotlin.math.floor

internal open class InkWindow(val runs: List<IntRange>, val tape: Boolean = false) {
  val pointCount = runs.sumOf { it.last - it.first + 1 }
}

// La finestra intera identifica l'Entry senza trattenere il tratto né i campioni.
// La LRU può ancora avere la geometria anche dopo l'uscita dalle tre finestre recenti.
private class PartialWindow(private val full: InkWindow, runs: List<IntRange>) : InkWindow(runs) {
  private val hash = 31 * System.identityHashCode(full) + runs.hashCode()

  override fun hashCode() = hash
  override fun equals(other: Any?) = this === other ||
    (other is PartialWindow && full === other.full && runs == other.runs)
}

internal class InkIndex(private val onIndexed: (() -> Unit)? = null) {
  var stats: ColdDrawStats? = null
  private val entries = IdentityHashMap<PenStroke, Entry>()
  private val markers = ArrayList<Entry>()
  private val pens = ArrayList<Entry>()
  private val tapes = ArrayList<Entry>()
  private var frame = 0L
  private var spatial: InkSpatialIndex? = null
  private var snapshot: List<PenStroke>? = null
  internal var rebuilds = 0
    private set

  /** [under] sees the visible tapes before any other stroke, for the wash of an uncovered answer. */
  fun visit(
    strokes: List<PenStroke>, clip: Rect, under: ((PenStroke, InkWindow) -> Unit)? = null,
    draw: (PenStroke, InkWindow) -> Unit,
  ) {
    prepare(strokes, clip)
    drawLayers(draw, under)
  }

  /** The caller must replace the list on every edit. Returns the number of exact window checks. */
  fun visitSnapshot(
    strokes: List<PenStroke>, clip: Rect, under: ((PenStroke, InkWindow) -> Unit)? = null,
    draw: (PenStroke, InkWindow) -> Unit,
  ): Int {
    val checks = prepareSnapshot(strokes, clip)
    drawLayers(draw, under)
    return checks
  }

  internal fun prepare(strokes: List<PenStroke>, clip: Rect, observer: ColdDrawStats? = stats) {
    // A List may be edited in place, even when its size and stroke IDs stay the same.
    snapshot = null
    spatial = null
    resetLayers()
    val start = observer.startNs
    val indexedBefore = observer?.indexNs ?: 0L
    scan(strokes, observer) { select(it, clip, observer) }
    observer?.let { it.queryNs += System.nanoTime() - start - (it.indexNs - indexedBefore) }
  }

  internal fun prepareSnapshot(strokes: List<PenStroke>, clip: Rect, observer: ColdDrawStats? = stats): Int {
    if (strokes.size < MIN_INDEX_SIZE) {
      prepare(strokes, clip, observer)
      return strokes.size
    }
    resetLayers()
    val indexing = if (snapshot !== strokes) observer.startNs else 0L
    val tree = spatial ?: InkSpatialIndex().also { spatial = it }
    if (strokes is StrokeAppend && strokes.follows(snapshot)) {
      val stroke = strokes.appended
      val entry = entryFor(stroke, observer)
      tree.append(entry)
      snapshot = strokes
    } else if (snapshot !== strokes) {
      snapshot = null
      tree.reset()
      scan(strokes, observer) { tree.add(it) }
      tree.build()
      rebuilds++
      snapshot = strokes
    }
    val start = observer.startNs
    if (indexing != 0L) observer?.let { it.indexNs += start - indexing }
    val checks = tree.visit(clip) { select(it, clip, observer) }
    observer?.let { it.queryNs += System.nanoTime() - start }
    return checks
  }

  private inline fun scan(strokes: List<PenStroke>, observer: ColdDrawStats?, accept: (Entry) -> Unit) {
    var distinct = 0
    for (stroke in strokes) {
      val entry = entryFor(stroke, observer)
      if (entry.lastFrame != frame) distinct++
      entry.lastFrame = frame
      accept(entry)
    }
    if (entries.size > distinct) entries.values.removeAll { it.lastFrame != frame }
  }

  private fun entryFor(stroke: PenStroke, observer: ColdDrawStats?): Entry = entries[stroke] ?: run {
    // Solo nella scansione lineare indicizzazione e query sono intercalate.
    val start = if (observer != null && spatial == null) System.nanoTime() else 0L
    val entry = Entry(stroke)
    entries[stroke] = entry
    onIndexed?.invoke()
    observer?.let {
      it.indexed++
      it.blocks += entry.blocks
      // I due blocchi adiacenti leggono entrambi il campione alla giunzione.
      it.samples += stroke.points.size + entry.blocks - 1
      if (spatial == null) it.indexNs += System.nanoTime() - start
    }
    entry
  }

  private fun select(entry: Entry, clip: Rect, observer: ColdDrawStats?) {
    observer?.let { it.candidates++ }
    if (!entry.select(clip, observer)) return
    observer?.let {
      it.visible++
      it.points += entry.window.pointCount
    }
    when (entry.stroke.brush) {
      Brush.HIGHLIGHTER -> markers.add(entry)
      Brush.TAPE -> tapes.add(entry)
      else -> pens.add(entry)
    }
  }

  private fun drawLayers(draw: (PenStroke, InkWindow) -> Unit, under: ((PenStroke, InkWindow) -> Unit)?) {
    if (under != null) visitTapes(under)
    markers.forEach { draw(it.stroke, it.window) }
    pens.forEach { draw(it.stroke, it.window) }
    visitTapes(draw)
  }

  /**
   * D59 uses the centre of a whole handwritten stroke. A gap between its
   * blocks must not discard the stroke. Only use the index of this snapshot.
   */
  internal fun inBand(strokes: List<PenStroke>, top: Float, bottom: Float): List<PenStroke>? {
    val tree = spatial ?: return null
    if (snapshot !== strokes) return null
    val candidates = ArrayList<PenStroke>()
    // The tree is vertical. The strip's horizontal extent can change as the pen moves.
    tree.visit(Rect(0, floor(top).toInt(), 1, ceil(bottom).toInt())) {
      if (it.top <= bottom && it.bottom >= top) candidates.add(it.stroke)
    }
    return candidates
  }

  /**
   * D41 · The strokes of [strokes] whose padded blocks touch a sheet rectangle, for the live eraser. Uses the spatial
   * tree of the last frame when it describes this very list, without disturbing the frame being drawn; otherwise the
   * cached block bounds, kept for the next call. The tree is never rebuilt here.
   */
  fun near(strokes: List<PenStroke>, left: Float, top: Float, right: Float, bottom: Float, visit: (PenStroke) -> Unit) {
    val tree = spatial
    if (tree != null && snapshot === strokes) {
      val area = Rect(floor(left).toInt(), floor(top).toInt(), ceil(right).toInt(), ceil(bottom).toInt())
      tree.visit(area) { if (it.touches(left, top, right, bottom)) visit(it.stroke) }
      return
    }
    val observer = stats
    for (stroke in strokes) {
      val entry = entryFor(stroke, observer)
      if (entry.touches(left, top, right, bottom)) visit(stroke)
    }
  }

  /**
   * N1 · The whole of [stroke], for a selection that moves: a short stroke gets the window of its frames (and its cached
   * geometry), a long one a window of its own, kept with its entry.
   */
  fun fullWindow(stroke: PenStroke, observer: ColdDrawStats? = stats): InkWindow = entryFor(stroke, observer).full

  /** The strips the last frame drew, for the low-latency layer that must stay below them (D40). */
  fun visibleTapes(): List<PenStroke> = tapes.map { it.stroke }

  /** N2b (M10) · Controllo O(1) senza allocazioni per sapere se questa pagina ha nastri nel fotogramma. */
  val hasVisibleTapes: Boolean get() = tapes.isNotEmpty()

  /** Replay each z-order layer of the last visit without rescanning the sheet. */
  fun visitMarkers(draw: (PenStroke, InkWindow) -> Unit) {
    markers.forEach { draw(it.stroke, it.window) }
  }

  fun visitPens(draw: (PenStroke, InkWindow) -> Unit) {
    pens.forEach { draw(it.stroke, it.window) }
  }

  fun visitTapes(draw: (PenStroke, InkWindow) -> Unit) {
    tapes.forEach { draw(it.stroke, it.window) }
  }

  /** Il disegno usa sempre la chiave di fullWindow(stroke), già qui nell'Entry. La finestra
   * parziale resta disponibile per hits() e per i conteggi della visita. */
  fun visitTapeShapes(draw: (PenStroke, InkWindow) -> Unit) {
    tapes.forEach { draw(it.stroke, it.full) }
  }

  /** Reuse the visible strips and their block bounds, without disturbing the current frame. */
  fun tapeAt(at: SheetPoint, tolerance: Double, revealed: Set<String>): String? {
    var opened: String? = null
    var nearby: String? = null
    for (i in tapes.indices.reversed()) {
      val entry = tapes[i]
      val id = entry.stroke.id
      if (entry.hits(at, 0.0)) {
        if (id !in revealed) return id
        if (opened == null) opened = id
      } else if (opened == null && nearby == null && entry.hits(at, tolerance)) nearby = id
    }
    return opened ?: nearby
  }

  fun clear() {
    snapshot = null
    spatial = null
    entries.clear()
    resetLayers()
  }

  internal fun resetLayers() {
    frame++
    markers.clear()
    pens.clear()
    tapes.clear()
  }

  class Entry(val stroke: PenStroke) {
    var lastFrame = 0L
    private val last = stroke.points.size - 1
    val blocks = maxOf(1, (last + STEP - 1) / STEP)
    private val bounds = FloatArray(4 * blocks)
    private val visibility = if (blocks > 1) Visibility(blocks) else null
    val top: Float
    val bottom: Float
    val full = InkWindow(listOf(0..last), tape = stroke.brush == Brush.TAPE)
    var window = full
      private set

    init {
      val p = stroke.points
      val margin = stroke.width * 2f
      var minY = Float.POSITIVE_INFINITY
      var maxY = Float.NEGATIVE_INFINITY
      for (block in 0 until blocks) {
        val first = block * STEP
        var left = p.x(first)
        var right = left
        var top = p.y(first)
        var bottom = top
        for (i in first + 1..minOf(first + STEP, last)) {
          left = minOf(left, p.x(i))
          right = maxOf(right, p.x(i))
          top = minOf(top, p.y(i))
          bottom = maxOf(bottom, p.y(i))
        }
        val offset = 4 * block
        bounds[offset] = left - margin
        bounds[offset + 1] = top - margin
        bounds[offset + 2] = right + margin
        bounds[offset + 3] = bottom + margin
        minY = minOf(minY, bounds[offset + 1])
        maxY = maxOf(maxY, bounds[offset + 3])
      }
      top = minY
      bottom = maxY
    }

    fun hits(at: SheetPoint, tolerance: Double): Boolean {
      for (run in window.runs) for (block in run.first / STEP..maxOf(0, run.last - 1) / STEP) {
        val i = block * 4
        if (at.x + tolerance < bounds[i] || at.y + tolerance < bounds[i + 1] ||
          at.x - tolerance > bounds[i + 2] || at.y - tolerance > bounds[i + 3]) continue
        if (StudyTape.intersects(stroke, at, tolerance, block * STEP, minOf(last, (block + 1) * STEP))) return true
      }
      return false
    }

    fun touches(left: Float, top: Float, right: Float, bottom: Float): Boolean {
      for (block in 0 until blocks) {
        val i = block * 4
        if (bounds[i] <= right && bounds[i + 1] <= bottom && bounds[i + 2] >= left && bounds[i + 3] >= top) return true
      }
      return false
    }

    private fun intersects(block: Int, clip: Rect): Boolean {
      val i = block * 4
      return bounds[i] <= clip.right && bounds[i + 1] <= clip.bottom &&
        bounds[i + 2] >= clip.left && bounds[i + 3] >= clip.top
    }

    private class Visibility(blocks: Int) {
      val flags = BooleanArray(blocks)
      // Solo chiavi, mai Path o geometrie. Non condividere fra Entry con gli stessi intervalli.
      private val recent = ArrayList<InkWindow>(3)

      fun remember(full: InkWindow, runs: List<IntRange>, observer: ColdDrawStats?): InkWindow {
        val i = recent.indexOfFirst { it.runs == runs }
        val window = if (i >= 0) recent.removeAt(i) else {
          if (recent.size == 3) recent.removeAt(0)
          observer?.let { it.newWindows++ }
          if (full.tape) InkWindow(runs) else PartialWindow(full, runs)
        }
        recent.add(window)
        return window
      }
    }

    fun select(clip: Rect, observer: ColdDrawStats?): Boolean {
      if (visibility == null) return intersects(0, clip)
      // Anche dopo un salto dell'albero si confrontano tutti i blocchi con l'ultima visita.
      val visible = visibility.flags
      var changed = false
      var count = 0
      for (i in visible.indices) {
        val hit = intersects(i, clip)
        if (hit != visible[i]) changed = true
        visible[i] = hit
        if (hit) count++
      }
      if (count == 0) return false
      if (count == blocks) window = full
      else if (changed) {
        val runs = buildList {
          var i = 0
          while (i < blocks) {
            if (!visible[i]) {
              i++
              continue
            }
            val start = i * STEP
            do {
              i++
            } while (i < blocks && visible[i])
            add(start..minOf(i * STEP, last))
          }
        }
        window = visibility.remember(full, runs, observer)
      }
      return true
    }
  }

  internal companion object {
    const val MIN_INDEX_SIZE = 64
    const val STEP = 512
  }
}
