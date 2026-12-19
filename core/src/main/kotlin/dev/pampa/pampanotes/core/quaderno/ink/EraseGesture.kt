package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import java.util.IdentityHashMap
import java.util.UUID

/**
 * D41 · La gomma che cancella mentre passa. Ogni tratto del gesto applica ai soli tratti vicini le stesse regole di
 * [InkEdits.erase] (filtri, tratto intero, nastro, audio rifilato, primo pezzo con l'id del tratto). La pagina di
 * partenza [base] non cambia durante il gesto: [piecesOf] dice come mostrarla, [result] la consegna alla fine, in un
 * solo passo di storia, con ogni frammento ricondotto al tratto di [base] da cui nasce.
 */
class EraseGesture(
  val base: NotePage,
  private val radius: Float,
  private val highlighterOnly: Boolean,
  private val wholeStroke: Boolean,
  private val tapeOnly: Boolean = false,
) {
  internal class Section(val from: Double, val to: Double, val ink: PenStroke)
  private class Remaining(val sections: List<Section>, val fingerprint: Int?) : AbstractList<PenStroke>(), RandomAccess {
    var blocks: EraserBlocks? = null
    override val size get() = sections.size
    override fun get(index: Int) = sections[index].ink
  }

  private val pieces = IdentityHashMap<PenStroke, Remaining>()
  private val parents = HashMap<String, String>()
  /** Gli id già presi: quelli della pagina e dei frammenti nati in questo gesto (anche prima di un [rebase]). */
  private var takenIds: HashSet<String>? = null
  private val inherited = HashSet<String>()
  private var strokeCount = base.strokes.size
  private var pointCount = -1L
  private var last: SheetPoint? = null
  private var straightStart: SheetPoint? = null
  private val valid = radius.isFinite() && radius >= 0f

  /** Riprende da un altro punto dopo un passaggio fuori dalla pagina. Conserva i frammenti. */
  internal fun startRun(at: SheetPoint) {
    if (at != last) {
      last = null
      straightStart = null
    }
  }

  internal var window: EraserWindow? = null
  internal val canSplit: Boolean get() = !wholeStroke

  /** Qualcosa è già stato cancellato. */
  val changed: Boolean get() = pieces.isNotEmpty()

  /**
   * Porta la gomma lungo [points], continuando dal punto precedente. [near] restituisce i tratti di [base] che possono
   * toccare il rettangolo dato (sinistra, alto, destra, basso, già allargato del raggio): nessun'altra parte della
   * pagina viene esaminata. Restituisce `true` se qualcosa di visibile è cambiato.
   */
  fun extend(
    points: List<SheetPoint>,
    near: (Double, Double, Double, Double) -> Iterable<PenStroke> = { _, _, _, _ -> base.strokes },
  ): Boolean {
    if (!valid || points.isEmpty() || base.strokes.isEmpty()) return false
    val previous = last
    val path = if (previous == null || previous == points.first()) points else listOf(previous) + points
    last = points.last()
    var left = Double.POSITIVE_INFINITY
    var top = Double.POSITIVE_INFINITY
    var right = Double.NEGATIVE_INFINITY
    var bottom = Double.NEGATIVE_INFINITY
    for (point in path) {
      left = minOf(left, point.x)
      top = minOf(top, point.y)
      right = maxOf(right, point.x)
      bottom = maxOf(bottom, point.y)
    }
    // Only the new area is queried. Keep one previous endpoint for the boundary calculation.
    // Rebase deliberately forgets it so a newly arrived stroke cannot be erased behind the tip.
    val route = if (wholeStroke) path else straightSections(path, straightStart)
    straightStart = if (!wholeStroke && route.size >= 2) route[route.lastIndex - 1] else null
    val eraser = Eraser(route, radius, wholeStroke, window, path)
    var changed = false
    for (root in near(left - radius, top - radius, right + radius, bottom + radius)) {
      if (!root.brush.matchesEraser(highlighterOnly, tapeOnly)) continue
      val current = pieces[root]
      if (current != null && current.isEmpty()) continue
      val after = trim(eraser, root, current) ?: continue
      val before = current ?: listOf(root)
      if (after == before || !admit(before, after)) continue
      pieces[root] = after
      changed = true
    }
    return changed
  }

  /**
   * Intersect surviving intervals on the original stroke. Recutting a fragment would measure the nib
   * from a new neighbour and round the time twice, so batched samples could erase different ink.
   */
  private fun trim(eraser: Eraser, root: PenStroke, current: Remaining?): Remaining? {
    val old = current?.sections
    val kept = ArrayList<Section>()
    var fingerprint = current?.fingerprint
    var index = 0
    fun keep(from: Double, to: Double, prior: Section?) {
      if (root.points.collapsedBetweenCuts(from, to)) return
      val id = when {
        kept.isEmpty() -> root.id
        prior != null && prior.ink.id != root.id &&
          (prior.from == from || root.points.cutKey(from) == root.points.cutKey(prior.from)) -> prior.ink.id
        else -> fragmentId(root, fingerprint ?: root.points.hashCode().also { fingerprint = it }, from)
      }
      kept.add(if (prior != null && prior.from == from && prior.to == to && prior.ink.id == id) prior
        else Section(from, to, root.fragment(id, from, to)))
    }
    val first = old?.first()?.from?.toInt() ?: 0
    val last = if (old == null) root.points.size - 1 else kotlin.math.ceil(old.last().to).toInt()
    val blocks = if (current != null && last - first > EraserBlocks.COUNT * 4 &&
      current.sections.any { it.to - it.from > EraserBlocks.COUNT * 4 }) {
      current.blocks ?: EraserBlocks(root.points).also { current.blocks = it }
    } else null
    val touched = eraser.cut(root, first, last, blocks, old) { left, right ->
      if (old == null) keep(left, right, null)
      else while (index < old.size) {
        val prior = old[index]
        if (prior.from >= right) break
        val from = maxOf(left, prior.from)
        val to = minOf(right, prior.to)
        if (from < to) keep(from, to, prior)
        if (prior.to > right) break
        index++
      }
    }
    return if (touched) Remaining(kept, fingerprint).also { it.blocks = blocks } else null
  }

  /**
   * La pagina è cambiata a metà gesto (una sincronizzazione): si riparte da [page] portando i pezzi dei tratti rimasti
   * uguali (lo stesso oggetto, o lo stesso id con lo stesso contenuto), senza ripassare il percorso. Un tratto cambiato
   * altrove resta intero: la gomma lo tocca solo dove passa da qui in poi.
   */
  fun rebase(page: NotePage): EraseGesture {
    val next = EraseGesture(page, radius, highlighterOnly, wholeStroke, tapeOnly)
    next.last = last
    next.window = window
    if (pieces.isEmpty()) return next
    val byId = HashMap<String, PenStroke>(pieces.size * 2)
    for (root in pieces.keys) byId[root.id] = root
    // A concurrent addition may now own the id of a live fragment. Reserve the incoming
    // stroke's id before it can itself be erased and mistaken for that fragment.
    val conflicts = if (parents.isEmpty()) emptySet() else
      page.strokes.mapNotNullTo(hashSetOf()) { it.id.takeIf(parents::containsKey) }
    next.inherited.addAll(takenIds ?: emptySet())
    next.inherited.addAll(parents.keys)
    var count = page.strokes.size
    for (stroke in page.strokes) {
      val old = if (pieces.containsKey(stroke)) stroke else byId[stroke.id]?.takeIf { it == stroke } ?: continue
      val previous = pieces.getValue(old)
      val carried = if (conflicts.isEmpty()) previous else Remaining(previous.sections.map { section ->
        val item = section.ink
        if (item.id !in conflicts || item.id == stroke.id) section
        else Section(section.from, section.to, item.copy(id = newId().also { next.used().add(it) }))
      }, previous.fingerprint)
      next.pieces[stroke] = carried
      count += carried.size - 1
      for (piece in carried) if (piece.id != stroke.id) next.parents[piece.id] = stroke.id
    }
    next.strokeCount = count
    return next
  }

  /** I pezzi che adesso stanno al posto di un tratto di [base] (riconosciuto per identità): `null` se è intatto. */
  fun piecesOf(stroke: PenStroke): List<PenStroke>? = pieces[stroke]

  /** La pagina finale: [base] se la gomma non ha toccato niente. */
  fun result(): NotePage {
    if (pieces.isEmpty()) return base
    val strokes = ArrayList<PenStroke>(strokeCount)
    for (stroke in base.strokes) strokes.addAll(pieces[stroke] ?: listOf(stroke))
    val ids = strokes.mapTo(HashSet(strokes.size * 2)) { it.id }
    val alive = parents.filterKeys { it in ids }
    return base.copy(strokes = if (alive.isEmpty()) strokes else ErasedStrokes(strokes, alive))
  }

  /** I limiti del documento valgono come per la gomma applicata in un colpo solo: oltre, il passaggio non conta. */
  private fun admit(before: List<PenStroke>, after: List<PenStroke>): Boolean {
    if (pointCount < 0) pointCount = base.strokes.sumOf { stroke ->
      (pieces[stroke] ?: listOf(stroke)).sumOf { it.points.size.toLong() }
    }
    val strokes = strokeCount - before.size + after.size
    val points = pointCount - before.sumOf { it.points.size.toLong() } + after.sumOf { it.points.size.toLong() }
    if (strokes > NotebookDocument.MAX_STROKES || points > NotebookDocument.MAX_POINTS) return false
    strokeCount = strokes
    pointCount = points
    return true
  }

  private fun used(): HashSet<String> = takenIds ?: base.strokes.mapTo(hashSetOf(base.id)) { it.id }.also { ids ->
    base.images.mapTo(ids) { it.id }
    ids.addAll(inherited)
    for (list in pieces.values) list.mapTo(ids) { it.id }
    takenIds = ids
  }

  /** Lo stesso nome deterministico di [InkEdits.erase], ricondotto al tratto di [base]. */
  private fun fragmentId(stroke: PenStroke, fingerprint: Int, start: Double): String {
    val used = used()
    val stored = stroke.points.cutKey(start)
    var index = 0
    while (true) {
      val key = "${base.id}/${stroke.id}/$fingerprint/$stored/${index++}"
      val id = UUID.nameUUIDFromBytes(key.toByteArray()).toString()
      if (used.add(id)) {
        parents[id] = parents[stroke.id] ?: stroke.id
        return id
      }
    }
  }
}
