package dev.pampa.pampanotes.quaderno.editor

import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.quaderno.ReadingPositions

/**
 * Both Duplicate and the two page transfers append the new group to the
 * destination. Use the accepted page so changing pages retires the old
 * selection before we pick up the arrivals. A transform keeps its IDs and
 * the ordinary bind refreshes the frame. Deleting the group clears it.
 */
internal fun NotebookSheet?.showSelectionResult(
  session: NotebookSession, reading: ReadingPositions, before: NotePage,
) {
  val state = session.state.value
  val after = state.page
  if (this == null || noteId != session.noteId || after.id != before.id || readingOnly) return
  displayState(state, reading)
  if (page !== after) return
  if (after.strokes.size <= before.strokes.size && after.images.size <= before.images.size) return
  val arrivals = buildSet {
    for (i in before.strokes.size until after.strokes.size) add(after.strokes[i].id)
    for (i in before.images.size until after.images.size) add(after.images[i].id)
  }
  selection.select(arrivals)
  // Keep the reading position whenever some of the group is already
  // visible. A transfer can land far below a page's saved reading point.
  val outline = selectionOutline() ?: return
  val fits = outline.width() <= width && outline.height() <= height
  if (outline.top < height && outline.bottom > 0f && outline.left < width && outline.right > 0f &&
    (fits || hasArrivalInView(before, after))) return
  val area = selection.area
  val target = when {
    fits ->
      SheetPoint(area.centerX().toDouble(), area.centerY().toDouble())
    // At high zoom the middle of a large group can be entirely blank.
    // Bring a real point or image into view without changing the zoom.
    after.strokes.size > before.strokes.size -> {
      val points = after.strokes[before.strokes.size].points
      SheetPoint(points.x(0).toDouble(), points.y(0).toDouble())
    }
    else -> {
      val image = after.images[before.images.size]
      SheetPoint(image.left + image.width * .5, image.top + image.height * .5)
    }
  }
  restore(target, transform?.zoom ?: return)
}

/** A frame may straddle the screen with a different object on each side.
 * Only inspect a group that extends beyond the viewport. */
private fun NotebookSheet.hasArrivalInView(before: NotePage, after: NotePage): Boolean {
  val start = screenToPage(ScreenPoint(0.0, 0.0))
  val end = screenToPage(ScreenPoint(width.toDouble(), height.toDouble()))
  for (i in before.strokes.size until after.strokes.size) {
    val ink = after.strokes[i]
    val p = ink.points
    val margin = ink.width * 1.2
    val left = start.x - margin
    val top = start.y - margin
    val right = end.x + margin
    val bottom = end.y + margin
    var x = p.x(0)
    var y = p.y(0)
    for (j in 0 until p.size) {
      val nextX = p.x(j)
      val nextY = p.y(j)
      if (maxOf(x, nextX) >= left && minOf(x, nextX) <= right &&
        maxOf(y, nextY) >= top && minOf(y, nextY) <= bottom) return true
      x = nextX
      y = nextY
    }
  }
  for (i in before.images.size until after.images.size) {
    val image = after.images[i]
    val cx = image.left + image.width * .5
    val cy = image.top + image.height * .5
    val angle = Math.toRadians(image.rotation.toDouble())
    val c = kotlin.math.abs(kotlin.math.cos(angle))
    val s = kotlin.math.abs(kotlin.math.sin(angle))
    val rx = (image.width * c + image.height * s) * .5
    val ry = (image.height * c + image.width * s) * .5
    if (cx + rx >= start.x && cx - rx <= end.x && cy + ry >= start.y && cy - ry <= end.y) return true
  }
  return false
}
