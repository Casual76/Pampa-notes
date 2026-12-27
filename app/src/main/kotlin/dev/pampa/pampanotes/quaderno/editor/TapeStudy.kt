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
  private var targetPageIndex = -1
  val pending get() = target != null
  val count get() = strips.size
  var revealed by mutableStateOf<Set<String>>(emptySet())
    private set
  /** N2b · Nastrini scoperti sulle altre pagine della stessa nota durante lo scorrimento continuo. */
  private val otherRevealed = HashMap<String, Set<String>>()
  private var activePageId = ""
  internal var synced = false
  var onRevealed: ((Map<String, Set<String>>) -> Unit)? = null
  private val curve = FluidCurve(FluidMotion.snappy())
  private val motions = HashMap<String, Motion>()

  private class Motion(val start: Long, val from: Float)

  val hasRevealedAny: Boolean get() = revealed.isNotEmpty() || otherRevealed.values.any { it.isNotEmpty() }

  fun isRevealed(id: String) = id in revealed || otherRevealed.values.any { id in it }

  /** How far the strip is uncovered, from 0 to 1, while it crosses between the two states. */
  fun reveal(id: String): Float {
    val target = if (isRevealed(id)) 1f else 0f
    if (sheet.reducedMotion) {
      motions.remove(id)
      return target
    }
    val motion = motions[id] ?: return target
    val progress = curve.at(SystemClock.uptimeMillis() - motion.start, reducedMotion = false)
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
      if (sheet.reducedMotion) {
        motions.clear()
        return false
      }
      if (motions.isEmpty()) return false
      val now = SystemClock.uptimeMillis()
      motions.values.removeAll { !curve.running(now - it.start, reducedMotion = false) }
      return motions.isNotEmpty()
    }

  /** T16 · Annulla subito le transizioni in corso dei nastri quando si attiva il movimento ridotto. */
  fun snapAnimations() {
    motions.clear()
  }

  fun snapshot(): Map<String, Set<String>> = buildMap {
    // The page one is looking at comes first: when there are too many, it is not the one which gives something up.
    if (activePageId.isNotEmpty() && revealed.isNotEmpty()) put(activePageId, revealed.toSet())
    for ((pageId, ids) in otherRevealed) if (ids.isNotEmpty() && pageId !in this) put(pageId, ids.toSet())
  }

  private fun notifyRevealed() {
    onRevealed?.invoke(snapshot())
  }

  private fun show(next: Set<String>) {
    if (sheet.reducedMotion) {
      motions.clear()
    } else {
      val now = SystemClock.uptimeMillis()
      for (id in (revealed - next) + (next - revealed)) motions[id] = Motion(now, reveal(id))
    }
    revealed = next
    notifyRevealed()
    sheet.invalidate()
  }

  fun bind(before: NotePage, after: NotePage, sameNote: Boolean = false) {
    activePageId = after.id
    val strokes = after.strokes
    if (before.id == after.id && before.strokes === strokes) return
    cancel()
    frame = null
    if (before.id == after.id && strokes is StrokeAppend && strokes.follows(before.strokes)) {
      if (strokes.appended.brush == Brush.TAPE) strips = StrokeAppend(strips, strokes.appended)
      return
    }
    val next = strokes.filter { it.brush == Brush.TAPE }
    var changed = false
    if (before.id != after.id) {
      if (sameNote) {
        if (revealed.isNotEmpty()) otherRevealed[before.id] = revealed else otherRevealed.remove(before.id)
        val restored = otherRevealed.remove(after.id).orEmpty()
        val present = next.mapTo(hashSetOf()) { it.id }
        val filtered = restored.filterTo(mutableSetOf()) { it in present }
        if (filtered.size != restored.size || revealed.isNotEmpty() || otherRevealed.isNotEmpty()) changed = true
        revealed = filtered
      } else {
        if (revealed.isNotEmpty() || otherRevealed.isNotEmpty()) changed = true
        revealed = emptySet()
        otherRevealed.clear()
        motions.clear()
      }
    } else if (revealed.isNotEmpty()) {
      // Moving, replacing or erasing a strip covers the affected answer again.
      val prior = strips.filter { it.id in revealed }.associateBy { it.id }
      val kept = next.mapNotNullTo(mutableSetOf()) { if (prior[it.id] === it) it.id else null }
      if (kept != revealed) changed = true
      revealed = kept
      motions.keys.retainAll(revealed)
    }
    strips = next
    if (changed) notifyRevealed()
  }

  /** Restores uncovered strips immediately without animation, dropping any no longer on the note. */
  fun restore(saved: Map<String, Set<String>>, pages: List<NotePage>, activeId: String, continuous: Boolean) {
    activePageId = activeId
    motions.clear()
    otherRevealed.clear()
    if (saved.isEmpty()) {
      if (revealed.isNotEmpty()) {
        revealed = emptySet()
        sheet.invalidate()
      }
      return
    }
    val activeTapes = strips.mapTo(hashSetOf()) { it.id }
    revealed = saved[activeId].orEmpty().filterTo(mutableSetOf()) { it in activeTapes }
    if (continuous) {
      for (p in pages) {
        if (p.id == activeId) continue
        val wanted = saved[p.id] ?: continue
        if (wanted.isEmpty()) continue
        val present = p.strokes.asSequence().filter { it.brush == Brush.TAPE }.mapTo(hashSetOf()) { it.id }
        val kept = wanted.filterTo(mutableSetOf()) { it in present }
        if (kept.isNotEmpty()) otherRevealed[p.id] = kept
      }
    }
    sheet.invalidate()
  }

  /** Clears view-local state on detach without erasing the owner's memory across rotations or resizes. */
  fun detach() {
    synced = false
    cancel()
    motions.clear()
    otherRevealed.clear()
    revealed = emptySet()
  }

  fun revealAll() = show(strips.mapTo(mutableSetOf()) { it.id })

  /** The strips of this page, which the counter speaks of. An answer left open on another page stays open. */
  fun coverPage() = show(emptySet())

  fun coverAll() {
    if (sheet.reducedMotion) {
      motions.clear()
    } else {
      val now = SystemClock.uptimeMillis()
      for (ids in otherRevealed.values) for (id in ids) motions[id] = Motion(now, reveal(id))
    }
    otherRevealed.clear()
    show(emptySet())
  }

  /** N2b · Drops removed pages and erased tapes from other pages so stale ids never linger. */
  fun prunePages(pages: List<NotePage>, activeId: String) {
    if (otherRevealed.isEmpty()) return
    val byId = pages.associateBy { it.id }
    var changed = false
    val iterator = otherRevealed.entries.iterator()
    while (iterator.hasNext()) {
      val entry = iterator.next()
      val target = byId[entry.key]
      if (target == null || entry.key == activeId) {
        iterator.remove()
        changed = true
      } else {
        val present = target.strokes.asSequence().filter { it.brush == Brush.TAPE }.mapTo(hashSetOf()) { it.id }
        val kept = entry.value.filterTo(mutableSetOf()) { it in present }
        if (kept.isEmpty()) {
          iterator.remove()
          changed = true
        } else if (kept.size != entry.value.size) {
          entry.setValue(kept)
          changed = true
        }
      }
    }
    if (changed) notifyRevealed()
  }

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
    targetPageIndex = -1
    tap = null
  }

  /** Q9c · Verifica senza side-effect se il tocco cade su un nastro di studio già esistente sulla pagina attiva. */
  fun hitsTapeAt(at: SheetPoint, pen: Boolean): Boolean {
    if (strips.isEmpty()) return false
    val scale = sheet.pageScale()
    if (at.x !in 0.0..sheet.page.width.toDouble() || at.y !in 0.0..sheet.page.height.toDouble()) return false
    val tolerance = (if (pen) 2.0 else 6.0) * sheet.resources.displayMetrics.density / scale
    val visible = frame
    val hit = if (visible != null) visible.tapeAt(at, tolerance, revealed)
      else StudyTape.hit(strips, at, skip = revealed) ?: StudyTape.hit(strips, at, tolerance)
    return hit != null
  }

  /** SheetTouch owns the pointer and decides whether the side button invoked the eraser. */
  fun start(screen: ScreenPoint, at: SheetPoint, pen: Boolean) {
    if (strips.isEmpty()) return
    val scale = sheet.pageScale()
    if (at.x !in 0.0..sheet.page.width.toDouble() || at.y !in 0.0..sheet.page.height.toDouble()) return
    val tolerance = (if (pen) 2.0 else 6.0) * sheet.resources.displayMetrics.density / scale
    // At overlaps peel the topmost still-covered answer first. The fallback is only
    // for a gesture arriving before the new snapshot has reached the renderer.
    val visible = frame
    target = if (visible != null) visible.tapeAt(at, tolerance, revealed)
      else StudyTape.hit(strips, at, skip = revealed) ?: StudyTape.hit(strips, at, tolerance)
    targetPageIndex = -1
    if (pending) tap = screen
  }

  /** N2b (M8) · Prepara un tocco su un nastro di un'altra pagina visibile senza attivarla prima che sia confermato. */
  fun startOnPage(screen: ScreenPoint, pageIndex: Int, at: SheetPoint, pen: Boolean) {
    if (pageIndex == sheet.activeIndex) {
      start(screen, at, pen)
      return
    }
    val hitPage = sheet.pages.getOrNull(pageIndex) ?: return
    if (at.x !in 0.0..hitPage.width.toDouble() || at.y !in 0.0..hitPage.height.toDouble()) return
    val tapes = hitPage.strokes.filter { it.brush == Brush.TAPE }
    if (tapes.isEmpty()) return
    val scale = sheet.pageScale(sheet.strip.slot(pageIndex))
    val tolerance = (if (pen) 2.0 else 6.0) * sheet.resources.displayMetrics.density / scale
    val already = otherRevealed[hitPage.id].orEmpty()
    val found = StudyTape.hit(tapes, at, skip = already) ?: StudyTape.hit(tapes, at, tolerance)
    if (found != null) {
      target = found
      targetPageIndex = pageIndex
      tap = screen
    }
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
    val switchTo = targetPageIndex
    cancel()
    if (switchTo >= 0 && switchTo != sheet.activeIndex) {
      sheet.activatePage(switchTo, notifySession = true)
    }
    show(if (id in revealed) revealed - id else revealed + id)
    return true
  }
}
