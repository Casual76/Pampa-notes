package dev.pampa.pampanotes.core.quaderno.input

import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.pdfTurns

/**
 * N2b (D49) · Disposizione verticale continua di una nota a pagine o di un PDF.
 *
 * Ogni pagina viene adattata alla stessa larghezza logica di riferimento ([width]), così a zoom 100% una pagina A4
 * verticale, una A4 orizzontale o una pagina PDF da 595 pt riempiono tutte la larghezza della vista senza restringere
 * le altre, e fra una pagina e la successiva resta uno spazio [gap] proporzionale. Con una sola pagina o su una nota
 * continua (`!paginated`), lo [Slot] coincide al bit con le coordinate della pagina stessa (`top = 0`, `scale = 1`).
 */
class PageStrip(
  pages: List<NotePage>,
  val paginated: Boolean,
  val gapRatio: Double = DEFAULT_GAP_RATIO,
  val continuousScroll: Boolean = true,
  val activeIndex: Int = 0,
) {
  init {
    require(pages.isNotEmpty()) { "La nota deve avere almeno una pagina" }
    require(gapRatio.isFinite() && gapRatio >= 0.0) { "Spazio fra pagine non valido: $gapRatio" }
  }

  /** Posizione di una pagina dentro la striscia verticale. */
  data class Slot(
    val index: Int,
    val id: String,
    val pageWidth: Float,
    val pageHeight: Float,
    val top: Double,
    val bottom: Double,
    val scale: Double,
    val turns: Int = 0,
  ) {
    val height: Double get() = bottom - top

    /** Da coordinate striscia a coordinate locali della pagina. */
    fun toPage(point: SheetPoint): SheetPoint = SheetPoint(point.x / scale, (point.y - top) / scale)

    /** Da coordinate locali della pagina a coordinate striscia. */
    fun toStrip(point: SheetPoint): SheetPoint = SheetPoint(point.x * scale, top + point.y * scale)

    fun containsY(stripY: Double): Boolean = stripY >= top && stripY <= bottom

    fun overlap(topY: Double, bottomY: Double): Double =
      (minOf(bottom, bottomY) - maxOf(top, topY)).coerceAtLeast(0.0)
  }

  private val safeActive: Int = activeIndex.coerceIn(pages.indices)

  /** `true` quando le pagine scorrono in verticale continuo (nota a pagine con almeno due pagine e sfoglio continuo). */
  val continuous: Boolean = paginated && continuousScroll && pages.size > 1
  val width: Double = if (continuous) pages.first().width.toDouble() else pages[safeActive].width.toDouble()
  val gap: Double = if (continuous) width * gapRatio else 0.0
  val slots: List<Slot>
  val height: Double
  private val indexById: Map<String, Int>

  init {
    val built = ArrayList<Slot>(pages.size)
    val byId = HashMap<String, Int>(pages.size * 2)
    var y = 0.0
    for (i in pages.indices) {
      val page = pages[i]
      if (continuous) {
        val scale = width / page.width.toDouble()
        val top = if (i == 0) 0.0 else y + gap
        val bottom = top + page.height.toDouble() * scale
        built += Slot(i, page.id, page.width, page.height, top, bottom, scale, page.pdfTurns)
        y = bottom
      } else {
        built += Slot(i, page.id, page.width, page.height, 0.0, page.height.toDouble(), 1.0, page.pdfTurns)
      }
      byId[page.id] = i
    }
    slots = built
    height = if (continuous) y else pages[safeActive].height.toDouble()
    indexById = byId
  }

  val size: Int get() = slots.size

  fun slot(index: Int): Slot = slots[index]

  fun slotById(id: String): Slot? = indexById[id]?.let { slots[it] }

  /** Indici delle pagine che intersecano la fascia verticale `[topY, bottomY]` della striscia, in `O(log N)`. */
  fun visibleRange(topY: Double, bottomY: Double): IntRange {
    if (bottomY < topY || bottomY < 0.0 || topY > height) return IntRange.EMPTY
    if (!continuous) return safeActive..safeActive
    val first = firstWithBottomAtLeast(topY)
    val last = lastWithTopAtMost(bottomY)
    return if (first in slots.indices && last in slots.indices && first <= last) first..last else IntRange.EMPTY
  }

  /** Pagina che contiene [stripY], oppure `null` se [stripY] cade nello spazio fra pagine o fuori dalla striscia. */
  fun pageAt(stripY: Double): Slot? {
    if (stripY < 0.0 || stripY > height) return null
    if (!continuous) return slots[safeActive]
    val candidate = lastWithTopAtMost(stripY)
    return if (candidate in slots.indices && stripY <= slots[candidate].bottom) slots[candidate] else null
  }

  /** Pagina più vicina a [stripY] (negli spazi fra pagine vince la più vicina, a parità quella sopra). */
  fun nearestPage(stripY: Double): Slot {
    if (!continuous) return slots[safeActive]
    if (stripY <= slots.first().top) return slots.first()
    if (stripY >= slots.last().bottom) return slots.last()
    val above = lastWithTopAtMost(stripY).coerceIn(0, slots.lastIndex)
    val slot = slots[above]
    if (stripY <= slot.bottom || above == slots.lastIndex) return slot
    val below = slots[above + 1]
    return if (stripY - slot.bottom <= below.top - stripY) slot else below
  }

  /**
   * Pagina attiva durante lo scorrimento sulla fascia `[topY, bottomY]`.
   * Normalmente vince la pagina che passa per il centro della vista (o la più visibile se il centro cade nello spazio
   * fra due pagine, con preferenza per [preferred] a parità). Ai due estremi di scorrimento di una striscia scorrevole
   * si raggiungono sempre prima e ultima pagina, anche se più corte di mezza schermata.
   */
  fun activeIndex(topY: Double, bottomY: Double, preferred: Int): Int {
    if (!continuous) return safeActive
    if (slots.size == 1) return 0
    val safePreferred = preferred.coerceIn(slots.indices)
    val visibleHeight = (bottomY - topY).coerceAtLeast(0.0)
    val travel = height - visibleHeight
    if (travel <= 0.5) return safePreferred
    if (topY <= 0.5) return 0
    if (bottomY >= height - 0.5) return slots.lastIndex
    val centerY = (topY + bottomY) / 2.0
    pageAt(centerY)?.let { return it.index }
    val above = lastWithTopAtMost(centerY).coerceIn(0, slots.lastIndex)
    if (above == slots.lastIndex) return above
    val below = above + 1
    val overlapAbove = slots[above].overlap(topY, bottomY)
    val overlapBelow = slots[below].overlap(topY, bottomY)
    return when {
      overlapAbove > overlapBelow + 1e-3 -> above
      overlapBelow > overlapAbove + 1e-3 -> below
      safePreferred == below -> below
      else -> above
    }
  }

  /** Punto di lettura della striscia per portare la cima della pagina [index] in cima alla vista. */
  fun readingPointForTop(index: Int, viewportHeightStrip: Double, horizontalX: Double = width / 2.0): SheetPoint {
    val slot = slots[index.coerceIn(slots.indices)]
    val targetY = (slot.top + viewportHeightStrip / 2.0).coerceIn(0.0, height)
    return SheetPoint(horizontalX.coerceIn(0.0, width), targetY)
  }

  /**
   * Ricalcola la vista dopo un riordino, aggiunta o rimozione di pagine, mantenendo fermo al centro lo stesso punto
   * locale della pagina [activeId] e lo stesso livello di zoom.
   */
  fun anchorFrom(oldStrip: PageStrip, oldView: SheetTransform, activeId: String): SheetTransform? {
    val oldSlot = oldStrip.slotById(activeId) ?: return null
    val newSlot = slotById(activeId) ?: return null
    val oldLocal = oldSlot.toPage(oldView.toSheet(oldView.viewport.center))
    val newPoint = newSlot.toStrip(oldLocal)
    val clamped = SheetPoint(newPoint.x.coerceIn(0.0, width), newPoint.y.coerceIn(0.0, height))
    return SheetTransform(width, height, oldView.viewport, oldView.maxZoom, oldView.zoom, clamped)
  }

  /** `true` se tutte le pagine hanno gli stessi id, dimensioni e modalità di scorrimento (la geometria non cambia). */
  fun matchesGeometry(
    pages: List<NotePage>,
    paginated: Boolean,
    continuousScroll: Boolean = true,
    activeIndex: Int = 0,
  ): Boolean {
    if (this.paginated != paginated || this.continuousScroll != continuousScroll || pages.size != slots.size) return false
    if (!continuous && this.safeActive != activeIndex.coerceIn(pages.indices)) return false
    for (i in pages.indices) {
      val page = pages[i]
      val slot = slots[i]
      if (page.id != slot.id || page.width != slot.pageWidth || page.height != slot.pageHeight || page.pdfTurns != slot.turns) return false
    }
    return true
  }

  private fun firstWithBottomAtLeast(target: Double): Int {
    var low = 0
    var high = slots.size
    while (low < high) {
      val mid = (low + high) ushr 1
      if (slots[mid].bottom < target) low = mid + 1 else high = mid
    }
    return low
  }

  private fun lastWithTopAtMost(target: Double): Int {
    var low = 0
    var high = slots.size
    while (low < high) {
      val mid = (low + high) ushr 1
      if (slots[mid].top <= target) low = mid + 1 else high = mid
    }
    return low - 1
  }

  companion object {
    /** Spazio fra due pagine come frazione della larghezza di riferimento (~27 u su A4 da 1080). */
    const val DEFAULT_GAP_RATIO = 0.025
  }
}
