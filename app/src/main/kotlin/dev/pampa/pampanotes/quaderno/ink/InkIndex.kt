package dev.pampa.pampanotes.quaderno.ink

import android.graphics.Rect
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import java.util.IdentityHashMap

internal class InkWindow(val runs: List<IntRange>) {
  val pointCount = runs.sumOf { it.last - it.first + 1 }
}

internal class InkIndex(private val onIndexed: (() -> Unit)? = null) {
  private val entries = IdentityHashMap<PenStroke, Entry>()
  private val markers = ArrayList<Entry>()
  private val pens = ArrayList<Entry>()
  private val tapes = ArrayList<Entry>()
  private var frame = 0L

  fun visit(strokes: List<PenStroke>, clip: Rect, draw: (PenStroke, InkWindow) -> Unit) {
    resetLayers()
    frame++
    var distinct = 0
    for (stroke in strokes) {
      val entry = entries[stroke] ?: Entry(stroke).also {
        entries[stroke] = it
        onIndexed?.invoke()
      }
      if (entry.lastFrame != frame) distinct++
      entry.lastFrame = frame
      if (!entry.select(clip)) continue
      when (stroke.brush) {
        Brush.HIGHLIGHTER -> markers.add(entry)
        Brush.TAPE -> tapes.add(entry)
        else -> pens.add(entry)
      }
    }
    if (entries.size > distinct) entries.values.removeAll { it.lastFrame != frame }
    markers.forEach { draw(it.stroke, it.window) }
    pens.forEach { draw(it.stroke, it.window) }
    tapes.forEach { draw(it.stroke, it.window) }
  }

  fun clear() {
    entries.clear()
    resetLayers()
  }

  private fun resetLayers() {
    markers.clear()
    pens.clear()
    tapes.clear()
  }

  private class Entry(val stroke: PenStroke) {
    var lastFrame = 0L
    lateinit var window: InkWindow
      private set
    private val last = stroke.points.size - 1
    private val blocks = maxOf(1, (last + STEP - 1) / STEP)
    private val bounds = FloatArray(4 * blocks)
    private val visible = if (blocks > 1) BooleanArray(blocks) else null

    init {
      val p = stroke.points
      val margin = stroke.width * 2f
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
      }
    }

    private fun intersects(block: Int, clip: Rect): Boolean {
      val i = block * 4
      return bounds[i] <= clip.right && bounds[i + 1] <= clip.bottom &&
        bounds[i + 2] >= clip.left && bounds[i + 3] >= clip.top
    }

    fun select(clip: Rect): Boolean {
      if (visible == null) {
        if (!intersects(0, clip)) return false
        if (!::window.isInitialized) window = InkWindow(listOf(0..last))
        return true
      }
      var changed = false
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
    const val STEP = 512
  }
}
