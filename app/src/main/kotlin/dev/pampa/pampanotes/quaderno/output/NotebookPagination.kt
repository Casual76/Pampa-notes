package dev.pampa.pampanotes.quaderno.output

import dev.pampa.pampanotes.core.quaderno.aria.SheetArea
import dev.pampa.pampanotes.core.quaderno.aria.visibleHeight
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.Paper
import dev.pampa.pampanotes.core.quaderno.model.PaperTemplate
import dev.pampa.pampanotes.core.quaderno.model.paperTemplate
import java.util.TreeMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

internal const val MAX_PRINT_PAGES = 512
internal class PrintPageLimit : IllegalArgumentException("Troppe pagine da stampare")
internal const val A4_WIDTH = 595
internal const val A4_HEIGHT = 842

enum class OversizedKind { IMAGE, STROKE, TABLE }

enum class OversizedPolicy { SPLIT, FIT_PAGE }

data class OversizedElement(
  val noteId: String,
  val pageId: String,
  val kind: OversizedKind,
  val top: Float,
  val bottom: Float,
  /** A long line along the margin follows the writing onto the next page, even in Fit. */
  val marginLine: Boolean = false,
)

internal data class PrintSlice(
  val top: Float,
  val bottom: Float,
  val width: Int,
  val height: Int,
  val fitToPage: Boolean = false,
)

internal enum class BandRole { TEXT, TABLE, FIGURE, SPACE }

internal data class PrintBand(
  val top: Float,
  val bottom: Float,
  val role: BandRole = BandRole.TEXT,
  val rows: List<Float> = emptyList(),
  val blockTop: Float = top,
  val hasText: Boolean = true,
)

internal fun a4Capacity(pageWidth: Float): Float = (pageWidth.toDouble() * A4_HEIGHT / A4_WIDTH).toFloat()

internal fun manualStep(capacity: Float) = (capacity * .05f).coerceAtLeast(24f)

internal fun findOversizedElements(
  noteId: String,
  page: NotePage,
  paginated: Boolean,
  lines: List<PrintBand> = emptyList(),
): List<OversizedElement> {
  if (paginated || page.height <= a4Capacity(page.width)) return emptyList()
  return PrintContent(noteId, page, lines).oversized
}

internal fun printSlices(
  page: NotePage,
  paginated: Boolean,
  lines: List<PrintBand> = emptyList(),
  manualBreaks: List<Float> = emptyList(),
  oversizedPolicy: OversizedPolicy = OversizedPolicy.SPLIT,
): List<PrintSlice> = paginate("", page, paginated, lines, manualBreaks, oversizedPolicy).slices

/** The longest side of a page in a PDF. */
private const val LONGEST_PAGE = 14_400f

/** A roll which has received pages is one of them, but a PDF has no page as long: it is printed as the roll it was. */
internal fun NotebookDocument.printsWhole(page: NotePage) = paginated && page.height <= LONGEST_PAGE

internal data class Pagination(val slices: List<PrintSlice>, val oversized: List<OversizedElement>)

/** One layout for the estimate, the preview and the actual PDF. */
internal fun paginate(
  noteId: String, page: NotePage, paginated: Boolean, lines: List<PrintBand>,
  manualBreaks: List<Float>, oversizedPolicy: OversizedPolicy,
): Pagination {
  if (paginated) {
    require(page.width in 1f..LONGEST_PAGE && page.height in 1f..LONGEST_PAGE) { "Formato della pagina PDF non supportato" }
    return Pagination(listOf(PrintSlice(0f, page.height, page.width.roundToInt(), page.height.roundToInt())), emptyList())
  }
  val capacity = a4Capacity(page.width)
  val manual = manualBreaks.asSequence()
    .filter { it.isFinite() && it > 1f && it < page.height - 1f }
    .sorted().distinct().toList()
  if (page.height <= capacity && manual.isEmpty()) {
    return Pagination(listOf(PrintSlice(0f, page.height, A4_WIDTH, A4_HEIGHT)), emptyList())
  }
  val content = PrintContent(noteId, page, lines)
  return Pagination(content.slices(manual, oversizedPolicy), content.oversized)
}

private class PrintContent(noteId: String, private val page: NotePage, lines: List<PrintBand>) {
  private val capacity = a4Capacity(page.width)
  private val breaks = Breaks()
  val oversized: List<OversizedElement>
  private var first = Float.POSITIVE_INFINITY
  private var last = Float.NEGATIVE_INFINITY

  init {
    val sheet = SheetArea(0.0, 0.0, page.width.toDouble(), page.height.toDouble())
    val found = ArrayList<OversizedElement>()
    val lineWeight = page.images.size + page.strokes.size + 1
    fun include(top: Float, bottom: Float, kind: OversizedKind, margin: Boolean = false, line: PrintBand? = null) {
      val a = maxOf(0f, top)
      val b = minOf(page.height, bottom)
      if (b <= a) return
      first = minOf(first, a)
      last = maxOf(last, b)
      val weight = if (line == null) 1 else lineWeight
      if (b - a <= capacity) {
        breaks.avoid(a, b, weight)
      } else {
        breaks.occupy(a, b)
        if (line == null || line.role == BandRole.TABLE) {
          found += OversizedElement(noteId, page.id, kind, a, b, margin)
        }
        if (line != null && line.rows.isNotEmpty()) {
          var previous = a
          for (edge in line.rows) {
            if (edge <= previous || edge >= b) continue
            if (edge - previous <= capacity) breaks.avoid(previous, edge, weight)
            previous = edge
          }
          if (b - previous <= capacity) breaks.avoid(previous, b, weight)
        }
      }
    }
    if (page.pdf != null) {
      first = 0f
      last = page.height
      breaks.occupy(0f, last)
    }
    for (image in page.images) image.visibleHeight(sheet) { top, bottom ->
      val a = maxOf(0f, top.toFloat())
      val b = minOf(page.height, bottom.toFloat())
      if (b <= a) return@visibleHeight
      // Keep subpixel coverage of a rotated corner on the same side of an automatic cut.
      // Rounding must not turn a photograph that fits into an oversized one.
      val corner = if (image.rotation % 90f != 0f && b - floor(a) <= capacity) floor(a) else a
      include(corner, b, OversizedKind.IMAGE)
    }
    for (stroke in page.strokes) {
      val ink = stroke.forPrint(page.width) ?: continue
      include(ink.top, ink.bottom, OversizedKind.STROKE, ink.marginLine)
    }
    for (line in lines) {
      // A block shares the line of its anchor. Protect the text above that reservation
      // separately. An inline photograph already contributed its actual painted area.
      when (line.role) {
        BandRole.SPACE -> continue
        BandRole.TEXT -> include(line.top, line.bottom, OversizedKind.TABLE, line = line)
        BandRole.TABLE, BandRole.FIGURE -> {
          if (line.hasText) include(line.top, line.blockTop, OversizedKind.TABLE, line = line)
          if (line.role == BandRole.TABLE) include(line.blockTop, line.bottom, OversizedKind.TABLE, line = line)
        }
      }
    }
    oversized = found.sortedBy { it.top }
  }

  fun slices(manual: List<Float>, policy: OversizedPolicy): List<PrintSlice> {
    // Blank writing space is not an output page. Count the range through the last
    // printable item or manual break before enforcing the 512-page limit.
    val extent = if (last > first) maxOf(last, manual.lastOrNull() ?: 0f) else page.height
    if (extent > capacity * MAX_PRINT_PAGES) throw PrintPageLimit()
    val plain = page.paper == Paper.PLAIN && page.paperTemplate == PaperTemplate.STANDARD
    val trim = last > first || plain
    val maxFitHeight = if (plain) Float.MAX_VALUE else page.width * 64f
    val fitted = if (policy == OversizedPolicy.FIT_PAGE) fitBands(maxFitHeight) else emptyList()
    val pages = ArrayList<PrintSlice>()
    var top = 0f
    // Keep an unrounded cursor for runs of full A4 sheets. Do not accumulate
    // the errors of hundreds of consecutive Float additions.
    var cursor = 0.0
    var fit = 0
    val step = manualStep(capacity)
    fun emit(bottom: Float, scale: Boolean = false, position: Double = bottom.toDouble()) {
      require(bottom > top) { "Taglio della pagina non valido" }
      // Exclude a blank automatic lead-in from the page count.
      // An explicit break always gets a page, even on an otherwise empty sheet.
      if (pages.isNotEmpty() || last <= first || bottom > first || bottom in manual) {
        if (pages.size >= MAX_PRINT_PAGES) throw PrintPageLimit()
        pages += PrintSlice(top, bottom, A4_WIDTH, A4_HEIGHT, scale)
      }
      top = bottom
      cursor = position
    }
    for (end in manual + page.height) {
      while (top < end) {
        if (end == page.height && trim && pages.isNotEmpty() && top >= last && top !in manual) break
        // Manually retained ends can be rounded in opposite directions. A single
        // representable step at that height must not trigger another page.
        val tolerance = Math.ulp(top).toDouble() + Math.ulp(end)
        val remaining = end - cursor
        if (remaining <= capacity + tolerance) {
          emit(end)
          continue
        }
        // The extra writing room after the last mark is never a reason to
        // spread the remaining content over two pages after a manual move.
        if (end == page.height && trim && last <= cursor + capacity + tolerance) {
          emit(maxOf(last, (cursor + capacity).toFloat()))
          break
        }
        while (fit < fitted.size && fitted[fit].bottom <= top) fit++
        val next = fitted.getOrNull(fit)
        if (next != null && next.top < end && next.top <= top + capacity) {
          val startMoved = top in manual && next.top - top <= step + Math.ulp(top)
          val endMoved = end in manual && end - next.bottom <= step + Math.ulp(end)
          val stop = if (endMoved) end else minOf(next.bottom, end)
          // A manual nudge next to an oversized object replaces its automatic boundary.
          // Otherwise preserve content before it at the normal scale.
          if (!startMoved && next.top - top > page.width / A4_WIDTH && breaks.occupied(top, next.top)) {
            emit(next.top)
            continue
          }
          if (stop - top <= maxFitHeight) {
            emit(stop, scale = stop - top > capacity)
            continue
          }
        }
        // Split a manually constrained range evenly before finding a safe line. Otherwise
        // nudging a break just past the A4 edge would create a strip only a few words high.
        val balance = end != page.height || (remaining < capacity * 1.1 && last > cursor + capacity)
        val count = ceil((remaining - tolerance) / capacity)
        val span = if (balance) remaining / count else capacity.toDouble()
        val preferred = cursor + span
        val limit = maxOf(preferred, cursor + capacity)
        val cut = breaks.best(top, preferred.toFloat(), limit.toFloat(), first, capacity)
        val exact = when (cut) {
          preferred.toFloat() -> preferred
          limit.toFloat() -> limit
          else -> cut.toDouble()
        }
        emit(cut, position = exact)
      }
    }
    return pages
  }

  /** Extend each fitted band to clear adjacent text and handwriting before combining overlaps. */
  private fun fitBands(maxHeight: Float): List<PrintBand> {
    val bands = mutableListOf<PrintBand>()
    for (item in oversized) {
      if (item.marginLine || item.bottom - item.top > maxHeight) continue
      val a = breaks.before(item.top)
      val b = breaks.after(item.bottom)
      if (b - a > maxHeight) continue
      val previous = bands.lastOrNull()
      if (previous != null && a < previous.bottom) {
        bands[bands.lastIndex] = PrintBand(previous.top, maxOf(previous.bottom, b))
      } else bands += PrintBand(a, b)
    }
    return bands.filter { it.bottom - it.top <= maxHeight }
  }
}

private class Breaks {
  private class Edge {
    var starts = 0
    var ends = 0
    var crossing = 0
    var extent = Float.NEGATIVE_INFINITY
    var before = 0f
    var after = 0f
  }
  private val edges = TreeMap<Float, Edge>()
  private var scored = false

  // An oversized object can be present without ruling out any cut inside it.
  fun occupy(top: Float, bottom: Float, weight: Int = 0) {
    val start = edges.getOrPut(top) { Edge() }
    start.extent = maxOf(start.extent, bottom)
    start.starts += weight
    if (weight != 0) edges.getOrPut(bottom) { Edge() }.ends += weight
  }

  fun avoid(top: Float, bottom: Float, weight: Int) = occupy(top, bottom, weight)

  fun occupied(start: Float, end: Float): Boolean {
    score()
    return (edges.lowerEntry(end)?.value?.extent ?: return false) > start
  }

  private fun score() {
    if (scored) return
    var active = 0
    var extent = Float.NEGATIVE_INFINITY
    var clear = 0f
    for ((y, edge) in edges) {
      edge.crossing = active - edge.ends
      active = edge.crossing + edge.starts
      extent = maxOf(extent, edge.extent)
      edge.extent = extent
      if (edge.crossing == 0) clear = y
      edge.before = clear
    }
    for ((y, edge) in edges.descendingMap()) {
      if (edge.crossing == 0) clear = y
      edge.after = clear
    }
    scored = true
  }

  private fun crossing(y: Float): Int {
    val previous = edges.floorEntry(y) ?: return 0
    return previous.value.crossing + if (previous.key == y) 0 else previous.value.starts
  }

  fun before(y: Float): Float {
    score()
    if (crossing(y) == 0) return y
    return edges.floorEntry(y)?.value?.before ?: y
  }

  fun after(y: Float): Float {
    score()
    if (crossing(y) == 0) return y
    return edges.ceilingEntry(y)?.value?.after ?: y
  }

  fun best(top: Float, preferred: Float, limit: Float, firstInk: Float, capacity: Float): Float {
    score()
    var cost = crossing(preferred)
    if (cost == 0) return preferred
    var best = preferred
    fun consider(y: Float, overlap: Int) {
      if (overlap > cost || overlap == cost && abs(y - preferred) >= abs(best - preferred)) return
      // If a cut through ink is unavoidable, favour the lower half of the sheet.
      // Two almost coincident ascenders must not create a subpixel page.
      if (overlap > 0 && y - top < (preferred - top) / 2f) return
      if (y - top < capacity / A4_HEIGHT) return
      if (top > 0f && y - top < capacity * .1f && !occupied(top, y)) return
      if (y <= firstInk && after(Math.nextUp(y)) - y > capacity) return
      best = y
      cost = overlap
    }
    // A balanced cut is only a target. Look beyond it for the end of a photo
    // or table that can be kept whole within the actual A4 capacity.
    if (preferred < limit) {
      for ((y, edge) in edges.subMap(preferred, false, limit, true)) {
        consider(y, edge.crossing)
        if (cost == 0) break
      }
      if (cost != 0) consider(limit, crossing(limit))
    }
    for ((y, edge) in edges.subMap(top, false, preferred, true).descendingMap()) {
      if (cost == 0 && preferred - y >= best - preferred) break
      consider(y, edge.crossing)
      if (cost == 0) break
    }
    return best
  }
}
