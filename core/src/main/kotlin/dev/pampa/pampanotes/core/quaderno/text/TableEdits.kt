package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.model.TextTable

/** Lotto BS · Rows and columns of a table while it is being edited: a new list each time, and always a rectangle. */
object TableEdits {
  /** An empty row which will be number [at]: 0 is above all the others. The same table when there is no room for it. */
  fun insertRow(rows: List<List<String>>, at: Int): List<List<String>> {
    if (rows.size >= TextTable.MAX_ROWS || at !in 0..rows.size) return rows
    return rows.toMutableList().apply { add(at, List(rows.first().size) { "" }) }
  }

  fun insertColumn(rows: List<List<String>>, at: Int): List<List<String>> {
    val columns = rows.first().size
    if (columns >= TextTable.MAX_COLS || at !in 0..columns) return rows
    return rows.map { row -> row.toMutableList().apply { add(at, "") } }
  }

  /** The last one which is left stays: a table without rows is not a table. */
  fun removeRow(rows: List<List<String>>, at: Int): List<List<String>> =
    if (rows.size <= 1 || at !in rows.indices) rows else rows.filterIndexed { index, _ -> index != at }

  fun removeColumn(rows: List<List<String>>, at: Int): List<List<String>> {
    val columns = rows.first().indices
    return if (columns.last < 1 || at !in columns) rows else rows.map { row -> row.filterIndexed { index, _ -> index != at } }
  }

  fun moveRow(rows: List<List<String>>, from: Int, to: Int): List<List<String>> =
    if (from == to || from !in rows.indices || to !in rows.indices) rows else rows.moved(from, to)

  fun moveColumn(rows: List<List<String>>, from: Int, to: Int): List<List<String>> {
    val columns = rows.first().indices
    return if (from == to || from !in columns || to !in columns) rows else rows.map { it.moved(from, to) }
  }

  private fun <T> List<T>.moved(from: Int, to: Int): List<T> = toMutableList().apply { add(to, removeAt(from)) }
}
