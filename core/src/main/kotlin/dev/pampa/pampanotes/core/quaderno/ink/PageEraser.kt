package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.input.PageStrip
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.input.SheetTransform
import dev.pampa.pampanotes.core.quaderno.model.pdfTurns
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PenStroke

/** One contact in a fixed viewport. Samples arrive in the coordinates of the page under the initial down. */
class PageEraser(
  internal val strip: PageStrip,
  internal val origin: Int,
  view: SheetTransform,
  private val radius: Float,
  private val highlighterOnly: Boolean,
  private val whole: Boolean,
  private val tapeOnly: Boolean,
) {
  private val source = strip.slot(origin)
  private val left = maxOf(0.0, (view.viewport.leftPx - view.origin.x) / view.scale)
  private val right = minOf(strip.width, (view.viewport.leftPx + view.viewport.widthPx - view.origin.x) / view.scale)
  private val top = (view.viewport.topPx - view.origin.y) / view.scale
  private val bottom = top + view.viewport.heightPx / view.scale
  private var last: SheetPoint? = null
  var limitReached: Boolean = false
    internal set
  internal val gestures = mutableMapOf<Int, EraseGesture>()

  /**
   * True while every point of the pass still falls on the same ink. A sheet on its own can get longer and its
   * coordinates stay where they are. In a column, another height moves all the pages below.
   */
  fun holds(pages: List<NotePage>, paginated: Boolean, continuousScroll: Boolean, activeIndex: Int): Boolean =
    strip.matchesGeometry(pages, paginated, continuousScroll, activeIndex) ||
      !strip.continuous && strip.paginated == paginated && strip.continuousScroll == continuousScroll &&
      activeIndex == origin && pages.size == strip.size && pages.indices.all {
        val slot = strip.slot(it)
        pages[it].id == slot.id && pages[it].width == slot.pageWidth && pages[it].height >= slot.pageHeight && pages[it].pdfTurns == slot.turns
      }

  fun preview(page: NotePage): EraseGesture? =
    strip.slotById(page.id)?.let { gestures[it.index] }?.takeIf { it.base === page }

  fun rebase(pages: List<NotePage>) {
    for ((index, gesture) in gestures) {
      if (gesture.base !== pages[index]) gestures[index] = gesture.rebase(pages[index])
    }
  }

  fun extend(
    pages: List<NotePage>, path: List<SheetPoint>,
    near: (NotePage, Double, Double, Double, Double) -> Iterable<PenStroke>,
  ): Boolean {
    rebase(pages)
    if (path.isEmpty()) return false
    if (!strip.continuous) {
      val page = pages[origin]
      return gesture(source, page).extend(path) { l, t, r, b -> near(page, l, t, r, b) }
    }
    // Include the segment up to the first sample, even if Android supplied only DOWN and UP.
    val previous = last ?: path.first()
    last = path.last()
    var low = previous.y
    var high = previous.y
    for (point in path) {
      low = minOf(low, point.y)
      high = maxOf(high, point.y)
    }
    val start = maxOf(top, source.top + low * source.scale)
    val end = minOf(bottom, source.top + high * source.scale)
    var changed = false
    for (index in strip.visibleRange(start, end)) {
      val slot = strip.slot(index)
      val upper = maxOf(slot.top, top)
      val lower = minOf(slot.bottom, bottom)
      if (lower <= upper || right <= left) continue
      val page = pages[index]
      if (page.strokes.isEmpty()) continue
      val run = ArrayList<SheetPoint>(path.size + 1)
      fun applyRun() {
        if (run.isEmpty()) return
        val gesture = gesture(slot, page)
        gesture.startRun(run.first())
        if (gesture.extend(run) { l, t, r, b -> near(page, l, t, r, b) }) changed = true
        run.clear()
      }
      var local = previous
      for (point in path) {
        val from = source.toStrip(local)
        val to = source.toStrip(point)
        val dx = to.x - from.x
        val dy = to.y - from.y
        // End a run whenever the centre leaves the page. A return across the gutter must not draw a chord.
        val continues = clipBox(from.x, from.y, dx, dy, left, right, upper, lower) { enter, exit ->
          if (run.isEmpty()) run.add(if (enter == 0.0 && slot === source) local
            else slot.toPage(SheetPoint(from.x + enter * dx, from.y + enter * dy)))
          if (exit > enter && point != local) run.add(if (exit == 1.0 && slot === source) point
            else slot.toPage(SheetPoint(from.x + exit * dx, from.y + exit * dy)))
          exit == 1.0
        }
        if (!continues) applyRun()
        local = point
      }
      applyRun()
    }
    return changed
  }

  private fun gesture(slot: PageStrip.Slot, page: NotePage) = gestures.getOrPut(slot.index) {
    EraseGesture(page, (radius * source.scale / slot.scale).toFloat(), highlighterOnly, whole, tapeOnly).also {
      if (strip.continuous) it.window = EraserWindow(left / slot.scale, right / slot.scale,
        maxOf(0.0, (top - slot.top) / slot.scale), minOf(slot.pageHeight.toDouble(), (bottom - slot.top) / slot.scale))
    }
  }
}
