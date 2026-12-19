package dev.pampa.pampanotes.core.quaderno.search

import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.TextTable

/** Detail needed only by the derived index. A hit never retains the other cells. */
sealed interface IndexedPart {
  data class Table(val id: String, val cells: List<Cell>) : IndexedPart
  data class Cell(val row: Int, val column: Int, val start: Int, val end: Int)
  data object RecordingTitle : IndexedPart
  data class Transcript(val versionId: String) : IndexedPart
  data class Bookmark(val id: String, val partId: String) : IndexedPart
}

/** Preserve the table's existing search text, including blank rows and the gaps between populated cells. */
internal fun TextTable.indexedText(): Pair<String, IndexedPart.Table> {
  val cells = mutableListOf<IndexedPart.Cell>()
  val text = buildString {
    rows.forEachIndexed { row, values ->
      if (row > 0) append('\n')
      var populated = false
      values.forEachIndexed { column, value ->
        if (value.isNotBlank()) {
          if (populated) append(" · ")
          val start = length
          append(value)
          cells += IndexedPart.Cell(row, column, start, length)
          populated = true
        }
      }
    }
  }
  return text to IndexedPart.Table(id, cells)
}

internal fun IndexedSegment.prefix(count: Int): IndexedSegment {
  val table = part as? IndexedPart.Table
  val details = if (table == null) part else table.copy(cells = table.cells
    .takeWhile { it.start < count }.map { if (it.end <= count) it else it.copy(end = count) })
  return copy(text = text.substring(0, count), part = details)
}

/** The address of the highlighted term, independent of list order or a reused playback time. */
sealed interface SearchSource {
  data class Body(val pageId: String) : SearchSource
  data class Cell(val pageId: String, val tableId: String, val row: Int, val column: Int) : SearchSource
  data class Voice(
    val recordingId: String,
    val versionId: String? = null,
    val bookmarkId: String? = null,
    val partId: String? = null,
  ) : SearchSource
}

/** [start] and [end] delimit the match in the source itself (UTF-16, exclusive end).
 * No text from other cells or unrelated search results travels with the destination. */
@ConsistentCopyVisibility
data class SearchPosition internal constructor(
  val noteId: String,
  val revision: Long,
  val source: SearchSource,
  val start: Int,
  val end: Int,
  private val term: String,
  private val conditions: List<SearchCondition>,
) {
  /** Revalidate after loading. Never fall back to another page, voice version or similarly named cell. */
  fun appliesTo(note: NotebookDocument): Boolean {
    if (note.info.id != noteId || note.info.locked || note.info.trashedAt != null || note.revision < revision) return false
    val text = when (source) {
      is SearchSource.Body -> note.pages.firstOrNull { it.id == source.pageId }?.text?.value
      is SearchSource.Cell -> note.pages.firstOrNull { it.id == source.pageId }?.text?.tables
        ?.firstOrNull { it.id == source.tableId }?.rows?.getOrNull(source.row)?.getOrNull(source.column)
      is SearchSource.Voice -> {
        val recording = note.recordings.firstOrNull { it.id == source.recordingId } ?: return false
        when {
          source.versionId != null -> {
            if (source.versionId != recording.currentVersion) return false
            recording.versions.firstOrNull { it.id == source.versionId }?.text
          }
          source.bookmarkId != null -> recording.bookmarks.firstOrNull {
            it.id == source.bookmarkId && it.audio.partId == source.partId
          }?.label
          else -> recording.title
        }
      }
    } ?: return false
    if (!text.stillMatches(start, end, term)) return false
    if (conditions.isEmpty()) return true
    val tables = hashMapOf<String, String>()
    return conditions.all { it.satisfiedBy(note, revision, tables) }
  }
}

private fun String.stillMatches(start: Int, end: Int, term: String): Boolean {
  if (start !in 0 until end || end > length) return false
  val boundaries = SearchText.Graphemes(this)
  if (!boundaries.isBoundary(start) || !boundaries.isBoundary(end)) return false
  // Fold only the chosen range. A ligature may contain the whole term.
  return SearchText.findRange(SearchText.compile(substring(start, end)), term) == (0 until end - start)
}

/** A phrase crossing a cell or a query won by several terms must still satisfy all its parts.
 * Store only an address and a term from the query. No background playback or PDF read on opening. */
internal data class SearchCondition(
  val kind: SearchFieldKind,
  val pageId: String?,
  val recordingId: String?,
  val detail: String?,
  val range: IntRange,
  val term: String,
) {
  fun satisfiedBy(note: NotebookDocument, revision: Long, tables: MutableMap<String, String>): Boolean {
    val page = pageId?.let { id -> note.pages.firstOrNull { it.id == id } }
    val voice = recordingId?.let { id -> note.recordings.firstOrNull { it.id == id } }
    val candidate = when (kind) {
      SearchFieldKind.TITLE -> note.info.title
      SearchFieldKind.TAG -> return note.info.tags.any { it.stillMatches(range.first, range.last + 1, term) }
      SearchFieldKind.PDF -> return note.revision == revision && page?.pdf != null
      SearchFieldKind.TEXT -> if (detail == null) page?.text?.value else {
        val table = page?.text?.tables?.firstOrNull { it.id == detail } ?: return false
        tables.getOrPut(detail) { table.indexedText().first }
      }
      SearchFieldKind.TRANSCRIPT -> if (detail == null) voice?.title
        else voice?.takeIf { it.currentVersion == detail }?.versions?.firstOrNull { it.id == detail }?.text
      SearchFieldKind.BOOKMARK -> voice?.bookmarks?.firstOrNull { it.id == detail }?.label
    }
    return candidate?.stillMatches(range.first, range.last + 1, term) == true
  }
}

internal fun IndexedSegment.condition(range: IntRange, term: String): SearchCondition {
  val id = when (val detail = part) {
    is IndexedPart.Table -> detail.id
    is IndexedPart.Transcript -> detail.versionId
    is IndexedPart.Bookmark -> detail.id
    else -> null
  }
  return SearchCondition(kind, pageId, recordingId, id, range, term)
}

internal fun IndexedSegment.position(
  document: IndexedDocument, range: IntRange, term: String, conditions: List<SearchCondition>,
): SearchPosition? {
  val start = range.first
  val end = range.last + 1
  val source = when (val detail = part) {
    null -> if (kind == SearchFieldKind.TEXT && pageId != null) SearchSource.Body(pageId) else return null
    is IndexedPart.Table -> {
      // If a phrase spans cells, reveal its first real word, never a separator or the page's LF.
      val cell = detail.cells.firstOrNull { it.start < end && it.end > start } ?: return null
      val first = maxOf(start, cell.start)
      val last = minOf(end, cell.end)
      val whole = start == first && end == last
      val matched = if (whole) term else SearchText.compile(text.substring(first, last)).value
      return SearchPosition(document.noteId, document.revision,
        SearchSource.Cell(pageId ?: return null, detail.id, cell.row, cell.column),
        first - cell.start, last - cell.start, matched,
        if (whole) conditions else conditions + condition(range, term))
    }
    is IndexedPart.Transcript -> SearchSource.Voice(recordingId ?: return null, versionId = detail.versionId)
    is IndexedPart.Bookmark -> SearchSource.Voice(recordingId ?: return null, bookmarkId = detail.id, partId = detail.partId)
    IndexedPart.RecordingTitle -> SearchSource.Voice(recordingId ?: return null)
  }
  return SearchPosition(document.noteId, document.revision, source, start, end, term, conditions)
}
