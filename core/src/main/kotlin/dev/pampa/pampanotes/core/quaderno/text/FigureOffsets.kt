package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.TextFigure
import dev.pampa.pampanotes.core.quaderno.model.TextTable

internal fun PageText.remapFigures(start: Int, end: Int, count: Int): List<TextFigure> {
  if (figures.isEmpty() || figures.last().offset < start) return figures
  val offsets = FigureOffsets(figures)
  offsets.replace(start, end, count)
  return offsets.finish()
}

internal fun PageText.remapTables(start: Int, end: Int, count: Int): List<TextTable> {
  if (tables.isEmpty() || tables.last().offset < start) return tables
  val offsets = TableOffsets(tables)
  offsets.replace(start, end, count)
  return offsets.finish()
}

/** Walk the original LFs once, applying non-overlapping edits in document order. */
internal class FigureOffsets(private val source: List<TextFigure>) {
  private val result = ArrayList<TextFigure>(source.size)
  private var next = 0
  var delta = 0
    private set

  fun replace(start: Int, end: Int, count: Int) {
    // The LF at start belongs to the suffix on insertion, so it moves with that suffix.
    keepBefore(start)
    while (next < source.size && source[next].offset < end) next++
    delta += count - (end - start)
  }

  private fun keepBefore(end: Int) {
    while (next < source.size && source[next].offset < end) {
      val figure = source[next++]
      result.add(if (delta == 0) figure else figure.copy(offset = figure.offset + delta))
    }
  }

  fun finish(): List<TextFigure> {
    keepBefore(Int.MAX_VALUE)
    return result
  }
}

/** N6 · Analogo di [FigureOffsets] per mantenere sincronizzati gli offset delle [TextTable]. */
internal class TableOffsets(private val source: List<TextTable>) {
  private val result = ArrayList<TextTable>(source.size)
  private var next = 0
  var delta = 0
    private set

  fun replace(start: Int, end: Int, count: Int) {
    keepBefore(start)
    while (next < source.size && source[next].offset < end) next++
    delta += count - (end - start)
  }

  private fun keepBefore(end: Int) {
    while (next < source.size && source[next].offset < end) {
      val table = source[next++]
      result.add(if (delta == 0) table else table.copy(offset = table.offset + delta))
    }
  }

  fun finish(): List<TextTable> {
    keepBefore(Int.MAX_VALUE)
    return result
  }
}
