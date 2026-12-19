package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.StrokeAppend
import java.util.IdentityHashMap

/**
 * Estimate the ink retained by crossing one edge of the undo chain. A buffer shared with
 * the adjacent document costs nothing here. A buffer that disappears and reappears later
 * can be charged twice; that shortens history rather than exceeding the budget.
 */
internal fun NotebookDocument.retainedInkBytes(successor: NotebookDocument): Long {
  if (pages === successor.pages) return 0L
  var bytes = 0L
  var retired: IdentityHashMap<InkPoints, Boolean>? = null
  val byId by lazy { successor.pages.associateBy { it.id } }
  for ((index, page) in pages.withIndex()) {
    val strokes = page.strokes
    if (strokes.isEmpty()) continue
    val current = successor.pages.getOrNull(index)?.takeIf { it.id == page.id } ?: byId[page.id]
    val replacement = current?.strokes
    if (replacement === strokes) continue
    // A normal pen lift reuses both the points and all complete chunks.
    if (replacement is StrokeAppend && replacement.follows(strokes)) {
      bytes += if (strokes is StrokeAppend) strokes.changedListBytes else strokes.size * 8L
      continue
    }
    if (strokes is StrokeAppend && strokes.follows(replacement)) {
      bytes += strokes.changedListBytes + 64L + strokes.appended.points.size * 24L
      continue
    }
    bytes += strokes.size * 72L
    // A cut, paste or erasure usually changes just one range. Points that
    // are still present at either aligned end need no identity-table entry.
    var first = 0
    var end = strokes.size
    if (replacement != null) {
      val common = minOf(end, replacement.size)
      while (first < common && strokes[first].points === replacement[first].points) first++
      val shift = replacement.size - end
      while (end > first && end + shift > 0 && strokes[end - 1].points === replacement[end + shift - 1].points) end--
    }
    if (first < end) {
      val distinct = retired ?: IdentityHashMap<InkPoints, Boolean>().also { retired = it }
      for (i in first until end) distinct[strokes[i].points] = true
    }
  }
  val distinct = retired ?: return bytes
  for (page in successor.pages) {
    for (stroke in page.strokes) {
      distinct.remove(stroke.points)
      if (distinct.isEmpty()) return bytes
    }
  }
  for (points in distinct.keys) bytes += 24L * points.size
  return bytes
}
