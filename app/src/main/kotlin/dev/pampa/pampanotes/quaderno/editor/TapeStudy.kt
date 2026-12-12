package dev.pampa.pampanotes.quaderno.editor

import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.compose.runtime.*
import dev.antigravity.fluidengine.ui.fluid.FluidMotion
import dev.pampa.pampanotes.core.quaderno.ink.StudyTape
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.core.quaderno.model.StrokeAppend
import dev.pampa.pampanotes.quaderno.ink.InkIndex
import kotlin.math.hypot

/** The masks are ink. Uncovering them is a local reading gesture, never a document edit. */
internal class TapeStudy(private val sheet: NotebookSheet) {
  private val slop = ViewConfiguration.get(sheet.context).scaledTouchSlop
  private var strips by mutableStateOf<List<PenStroke>>(emptyList(), referentialEqualityPolicy())
  var frame: InkIndex? = null
  private var tap: ScreenPoint? = null
  private var target: String? = null
  val pending get() = target != null
  val count get() = strips.size
  var revealed by mutableStateOf<Set<String>>(emptySet())
    private set
  private val curve = FluidCurve(FluidMotion.snappy())
  private val motions = HashMap<String, Motion>()

  private class Motion(val start: Long, val from: Float)

  fun isRevealed(id: String) = id in revealed

  /** How far the strip is uncovered, from 0 to 1, while it crosses between the two states. */
  fun reveal(id: String): Float {
    val target = if (id in revealed) 1f else 0f
    val motion = motions[id] ?: return target
    val progress = curve.at(SystemClock.uptimeMillis() - motion.start)
    if (progress >= 1f) {
      motions.remove(id)
      return target
    }
    return motion.from + (target - motion.from) * progress
  }

  /**
   * True while a strip is still changing state: the sheet must draw another frame. Finished
   * motions go by time, because a strip out of view never reaches [reveal].
   */
  val animating: Boolean
    get() {
      if (motions.isEmpty()) return false
      val now = SystemClock.uptimeMillis()
      motions.values.removeAll { !curve.running(now - it.start) }
      return motions.isNotEmpty()
    }

  private fun show(next: Set<String>) {
    val now = SystemClock.uptimeMillis()
    for (id in (revealed - next) + (next - revealed)) motions[id] = Motion(now, reveal(id))
    revealed = next
    sheet.invalidate()
  }

  fun bind(before: NotePage, after: NotePage) {
    val strokes = after.strokes
    if (before.id == after.id && before.strokes === strokes) return
    cancel()
    frame = null
    if (before.id == after.id && strokes is StrokeAppend && strokes.follows(before.strokes)) {
      if (strokes.appended.brush == Brush.TAPE) strips = StrokeAppend(strips, strokes.appended)
      return
    }
    val next = strokes.filter { it.brush == Brush.TAPE }
    if (before.id != after.id) {
      revealed = emptySet()
      motions.clear()
    } else if (revealed.isNotEmpty()) {
      // Moving, replacing or erasing a strip covers the affected answer again.
      val prior = strips.filter { it.id in revealed }.associateBy { it.id }
      revealed = next.mapNotNullTo(mutableSetOf()) { if (prior[it.id] === it) it.id else null }
      motions.keys.retainAll(revealed)
    }
    strips = next
  }

  fun revealAll() = show(strips.mapTo(mutableSetOf()) { it.id })

  fun coverAll() = show(emptySet())

  fun next() {
    val next = strips.asSequence().filterNot { isRevealed(it.id) }
      .minWithOrNull(compareBy({ it.points.y(0) }, { it.points.x(0) })) ?: return
    show(revealed + next.id)
    val p = next.points
    val i = p.size / 2
    val j = (i - 1).coerceAtLeast(0)
    val view = sheet.transform
    if (view != null) {
      // Interpolate on an actual segment, never across a curved answer.
      val center = SheetPoint((p.x(j).toDouble() + p.x(i)) / 2, (p.y(j).toDouble() + p.y(i)) / 2)
      sheet.restore(center, view.zoom)
    }
    sheet.invalidate()
  }

  fun cancel() {
    target = null
    tap = null
  }

  /** SheetTouch owns the pointer and decides whether the side button invoked the eraser. */
  fun start(screen: ScreenPoint, at: SheetPoint, pen: Boolean) {
    if (strips.isEmpty()) return
    val view = sheet.transform ?: return
    if (at.x !in 0.0..view.sheetWidth || at.y !in 0.0..sheet.page.height.toDouble()) return
    val tolerance = (if (pen) 2.0 else 6.0) * sheet.resources.displayMetrics.density / view.scale
    // At overlaps peel the topmost still-covered answer first. The fallback is only
    // for a gesture arriving before the new snapshot has reached the renderer.
    val visible = frame
    target = if (visible != null) visible.tapeAt(at, tolerance, revealed)
      else StudyTape.hit(strips, at, skip = revealed) ?: StudyTape.hit(strips, at, tolerance)
    if (pending) tap = screen
  }

  fun update(event: MotionEvent, index: Int) {
    val first = tap ?: return
    fun moved(x: Float, y: Float) = hypot(x - first.x, y - first.y) > slop
    if (moved(event.getX(index), event.getY(index)) ||
      (0 until event.historySize).any { moved(event.getHistoricalX(index, it), event.getHistoricalY(index, it)) }) {
      cancel()
      if (sheet.listening.index != null) sheet.listening.onPan()
    }
  }

  fun finish(event: MotionEvent, index: Int): Boolean {
    update(event, index)
    val id = target ?: return false
    cancel()
    show(if (isRevealed(id)) revealed - id else revealed + id)
    return true
  }
}
