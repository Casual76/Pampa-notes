package dev.pampa.pampanotes.core.quaderno.aria

import dev.pampa.pampanotes.core.quaderno.ink.clipBox
import dev.pampa.pampanotes.core.quaderno.ink.TapeCap
import dev.pampa.pampanotes.core.quaderno.ink.forEachSegment
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import java.util.BitSet
import kotlin.math.*

data class SheetArea(val left: Double, val top: Double, val right: Double, val bottom: Double) {
  init {
    require(left >= 0 && top >= 0 && right.isFinite() && bottom.isFinite() && left < right && top < bottom)
  }
}

data class LightRegion(
  val note: NoteRevision,
  val pageId: String,
  val area: SheetArea,
  val objects: Set<String> = emptySet(),
) {
  val widthPx = ceil(area.right - area.left).toInt()
  val heightPx = ceil(area.bottom - area.top).toInt()
}

internal class RegionCollector(private val budget: ContextBudget) {
  private val included = linkedSetOf<LightRegion>()
  private val seen = hashSetOf<LightRegion>()
  var unavailable = 0
    private set
  val regions get() = included.toList()
  var pixels = 0L
    private set
  var omitted = 0
    private set

  fun add(note: NoteRevision, page: NotePage, paginated: Boolean, selection: SheetArea?, missing: Set<String>,
    objects: Set<String> = emptySet()) {
    require(page.width in 1f..100_000f && page.height in 1f..10_000_000f)
    val area = selection ?: SheetArea(0.0, 0.0, page.width.toDouble(), page.height.toDouble())
    require(area.right <= page.width && area.bottom <= page.height)
    val step = if (paginated) area.bottom - area.top else ceil(page.width * 297.0 / 210.0)
    val margin = step * 0.04
    val visible = page.graphics(area, step)
    val missingBackground = page.pdf?.asset?.sha256 in missing
    val absent = if (missing.isEmpty()) emptyList() else page.images.filter { it.asset.sha256 in missing }
    var i = visible.nextSetBit(0)
    while (i >= 0) {
      val top = maxOf(area.top, area.top + i * step - margin)
      val bottom = minOf(area.bottom, area.top + (i + 1) * step + margin)
      val region = LightRegion(note, page.id, area.copy(top = top, bottom = bottom), objects)
      i = visible.nextSetBit(i + 1)
      if (!seen.add(region)) continue
      require(seen.size <= 65_536) { "Too many requested regions" }
      val cost = region.widthPx.toLong() * region.heightPx
      if (missingBackground || absent.any { it.intersects(region.area) }) {
        unavailable++
        omitted++
      } else if (included.size < budget.maxImages && cost <= budget.maxPixels - pixels) {
        included.add(region)
        pixels += cost
      } else omitted++
    }
  }
}

private fun NotePage.graphics(area: SheetArea, step: Double): BitSet {
  val visible = BitSet()
  val count = ceil((area.bottom - area.top) / step).toInt()
  fun mark(top: Double, bottom: Double) {
    if (bottom <= area.top || top >= area.bottom) return
    val first = ((top - area.top) / step).toInt().coerceIn(0, count - 1)
    val end = ceil((bottom - area.top) / step).toInt().coerceIn(first + 1, count)
    visible.set(first, end)
  }
  if (pdf != null) {
    visible.set(0, count)
    return visible
  }
  for (image in images) image.visibleHeight(area, ::mark)
  for (stroke in strokes) {
    if (stroke.brush != Brush.TAPE && stroke.color ushr 24 == 0) continue
    if (stroke.brush == Brush.TAPE) {
      val ends = listOf(TapeCap(stroke, true), TapeCap(stroke, false))
      for (cap in ends) if (cap.right > area.left && cap.left < area.right) mark(cap.top, cap.bottom)
    }
    val radius = stroke.width * 0.5
    stroke.points.forEachSegment { _, x, y, nextX, nextY ->
      val dy = nextY - y
      clipBox(x, y, nextX - x, dy, area.left - radius, area.right + radius,
        area.top - radius, area.bottom + radius) { from, to ->
        val a = y + dy * from
        val b = y + dy * to
        mark(minOf(a, b) - radius, maxOf(a, b) + radius)
        true
      }
    }
  }
  return visible
}

fun PageImage.intersects(area: SheetArea): Boolean {
  var visible = false
  visibleHeight(area) { top, bottom -> visible = bottom > area.top && top < area.bottom }
  return visible
}

/** Vertical projection of the rotated picture after clipping its four edges to the
 * left and right sides of [area]. Callers intersect that range with the page or strip. */
fun PageImage.visibleHeight(area: SheetArea, mark: (Double, Double) -> Unit) {
  val angle = Math.toRadians(rotation.toDouble() % 360.0)
  val ux = cos(angle) * width * 0.5
  val uy = sin(angle) * width * 0.5
  val vx = -sin(angle) * height * 0.5
  val vy = cos(angle) * height * 0.5
  val cx = left + width * 0.5
  val cy = top + height * 0.5
  val radius = abs(ux) + abs(vx)
  if (cx + radius <= area.left || cx - radius >= area.right) return
  var low = Double.POSITIVE_INFINITY
  var high = Double.NEGATIVE_INFINITY
  fun edge(x: Double, y: Double, dx: Double, dy: Double) {
    clipBox(x, y, dx, dy, area.left, area.right, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY) { a, b ->
      low = minOf(low, y + a * dy, y + b * dy)
      high = maxOf(high, y + a * dy, y + b * dy)
      true
    }
  }
  edge(cx - ux - vx, cy - uy - vy, 2 * ux, 2 * uy)
  edge(cx - ux + vx, cy - uy + vy, 2 * ux, 2 * uy)
  edge(cx - vx - ux, cy - vy - uy, 2 * vx, 2 * vy)
  edge(cx - vx + ux, cy - vy + uy, 2 * vx, 2 * vy)
  if (low < high) mark(low, high)
}
