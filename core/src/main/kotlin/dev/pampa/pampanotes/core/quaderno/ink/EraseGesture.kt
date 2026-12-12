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
  private val pieces = IdentityHashMap<PenStroke, List<PenStroke>>()
  private val parents = HashMap<String, String>()
  private val used by lazy {
    base.strokes.mapTo(hashSetOf(base.id)) { it.id }.also { ids -> base.images.mapTo(ids) { it.id } }
  }
  private var strokeCount = base.strokes.size
  private var pointCount = -1L
  private var last: SheetPoint? = null
  private val valid = radius.isFinite() && radius >= 0f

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
    val eraser = Eraser(path, radius, wholeStroke)
    var changed = false
    val scratch = ArrayList<PenStroke>()
    for (root in near(left - radius, top - radius, right + radius, bottom + radius)) {
      if (!root.brush.matchesEraser(highlighterOnly, tapeOnly)) continue
      val current = pieces[root] ?: listOf(root)
      if (current.isEmpty()) continue
      scratch.clear()
      var touched = false
      for (piece in current) {
        val first = scratch.size
        val cut = eraser.pieces(piece, scratch) { stroke, fingerprint, start -> fragmentId(stroke, fingerprint, start) }
        if (!cut || (scratch.size == first + 1 && scratch[first] == piece)) {
          while (scratch.size > first) scratch.removeAt(scratch.lastIndex)
          scratch.add(piece)
        } else touched = true
      }
      if (!touched || !admit(current, scratch)) continue
      pieces[root] = scratch.toList()
      changed = true
    }
    return changed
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
    if (pointCount < 0) pointCount = base.strokes.sumOf { it.points.size.toLong() }
    val strokes = strokeCount - before.size + after.size
    val points = pointCount - before.sumOf { it.points.size.toLong() } + after.sumOf { it.points.size.toLong() }
    if (strokes > NotebookDocument.MAX_STROKES || points > NotebookDocument.MAX_POINTS) return false
    strokeCount = strokes
    pointCount = points
    return true
  }

  /** Lo stesso nome deterministico di [InkEdits.erase], ricondotto al tratto di [base]. */
  private fun fragmentId(stroke: PenStroke, fingerprint: Int, start: Double): String {
    var index = 0
    while (true) {
      val key = "${base.id}/${stroke.id}/$fingerprint/$start/${index++}"
      val id = UUID.nameUUIDFromBytes(key.toByteArray()).toString()
      if (used.add(id)) {
        parents[id] = parents[stroke.id] ?: stroke.id
        return id
      }
    }
  }
}
