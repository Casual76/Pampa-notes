package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import kotlin.math.abs

/** A printed document which is in a note: the first and the last page where it is, and the identifier of the one which is the [nearest]. */
data class Handout(val first: Int, val last: Int, val nearest: String)

/** The ones of this note, in the order in which they are met. [from]: the page which is open. */
fun NotebookDocument.handouts(from: Int): List<Handout> =
  pages.indices.filter { pages[it].pdf != null }.groupBy { pages[it].pdf!!.asset.sha256 }.values.map { found ->
    Handout(found.first(), found.last(), pages[found.minBy { abs(it - from) }].id)
  }
