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

internal class InkWindow(val runs: List<IntRange>) {
  val pointCount = runs.sumOf { it.last - it.first + 1 }
}

internal class InkIndex(private val onIndexed: (() -> Unit)? = null) {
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

  internal fun prepare(strokes: List<PenStroke>, clip: Rect) {
    // A List may be edited in place, even when its size and stroke IDs stay the same.
    snapshot = null
    spatial = null
    resetLayers()
    scan(strokes) { select(it, clip) }
  }

  internal fun prepareSnapshot(strokes: List<PenStroke>, clip: Rect): Int {
    if (strokes.size < MIN_INDEX_SIZE) {
      prepare(strokes, clip)
      return strokes.size
    }
    resetLayers()
    val tree = spatial ?: InkSpatialIndex().also { spatial = it }
    if (strokes is StrokeAppend && strokes.follows(snapshot)) {
      val stroke = strokes.appended
      val entry = entries[stroke] ?: Entry(stroke).also {
        entries[stroke] = it
        onIndexed?.invoke()
      }
      tree.append(entry)
      snapshot = strokes
    } else if (snapshot !== strokes) {
      snapshot = null
      tree.reset()
      scan(strokes) { tree.add(it) }
      tree.build()
      rebuilds++
      snapshot = strokes
    }
    return tree.visit(clip) { select(it, clip) }
  }

  private inline fun scan(strokes: List<PenStroke>, accept: (Entry) -> Unit) {
    var distinct = 0
    for (stroke in strokes) {
      val entry = entries[stroke] ?: Entry(stroke).also {
        entries[stroke] = it
        onIndexed?.invoke()
      }
      if (entry.lastFrame != frame) distinct++
      entry.lastFrame = frame
      accept(entry)
    }
    if (entries.size > distinct) entries.values.removeAll { it.lastFrame != frame }
  }

  private fun select(entry: Entry, clip: Rect) {
    if (!entry.select(clip, frame)) return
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
    for (stroke in strokes) {
      val entry = entries[stroke] ?: Entry(stroke).also {
        entries[stroke] = it
        onIndexed?.invoke()
      }
      if (entry.touches(left, top, right, bottom)) visit(stroke)
    }
  }

  /**
   * N1 · The whole of [stroke], for a selection that moves: a short stroke gets the window of its frames (and its cached
   * geometry), a long one a window of its own, kept with its entry.
   */
  fun fullWindow(stroke: PenStroke): InkWindow {
    val entry = entries[stroke] ?: Entry(stroke).also {
      entries[stroke] = it
      onIndexed?.invoke()
    }
    return entry.full
  }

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

  private fun resetLayers() {
    frame++
    markers.clear()
    pens.clear()
    tapes.clear()
  }

  class Entry(val stroke: PenStroke) {
    var lastFrame = 0L
    lateinit var window: InkWindow
      private set
    private val last = stroke.points.size - 1
    private val blocks = maxOf(1, (last + STEP - 1) / STEP)
    private val bounds = FloatArray(4 * blocks)
    private val visibility = if (blocks > 1) Visibility(blocks) else null
    val top: Float
    val bottom: Float
    /** Every point of the stroke: the same window as the frames for a stroke of one block. */
    val full: InkWindow by lazy(LazyThreadSafetyMode.NONE) {
      if (visibility == null) window else InkWindow(listOf(0..last))
    }

    init {
      if (visibility == null) window = InkWindow(listOf(0..last))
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
      var lastCheck = 0L
    }

    fun select(clip: Rect, frame: Long): Boolean {
      if (visibility == null) return intersects(0, clip)
      // Skipping a whole stroke is equivalent to clearing all of its visible blocks.
      val visible = visibility.flags
      var changed = frame - visibility.lastCheck > 1
      visibility.lastCheck = frame
      var any = false
      for (i in visible.indices) {
        val hit = intersects(i, clip)
        if (hit != visible[i]) changed = true
        visible[i] = hit
        if (hit) any = true
      }
      if (!any) return false
      if (changed) {
        val runs = ArrayList<IntRange>()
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
          runs.add(start..minOf(i * STEP, last))
        }
        window = InkWindow(runs)
      }
      return true
    }
  }

  private companion object {
    const val MIN_INDEX_SIZE = 64
    const val STEP = 512
  }
}
