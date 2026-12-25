package dev.pampa.pampanotes.core.quaderno.search

import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PdfBackground
import dev.pampa.pampanotes.core.quaderno.model.TextTable
import dev.pampa.pampanotes.core.quaderno.text.wordsOfPage

/** Detail needed only by the derived index. A hit never retains the other cells. */
sealed interface IndexedPart {
  data class Table(val id: String, val cells: List<Cell>) : IndexedPart
  data class Cell(val row: Int, val column: Int, val start: Int, val end: Int)
  data object RecordingTitle : IndexedPart
  /** The words of a page, whose last one ends on the next page: from [own] on the letters are there, and are found there. */
  data class Words(val own: Int) : IndexedPart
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
  val details = when (val part = part) {
    is IndexedPart.Table -> part.copy(cells = part.cells.takeWhile { it.start < count }.map { if (it.end <= count) it else it.copy(end = count) })
    // Of the letters on the next page nothing is left.
    is IndexedPart.Words -> part.takeIf { it.own < count }
    else -> part
  }
  return copy(text = text.substring(0, count), part = details)
}

/** The address of the highlighted term, independent of list order or a reused playback time. */
sealed interface SearchSource {
  data class Body(val pageId: String) : SearchSource
  data class Pdf(val pageId: String, val key: String) : SearchSource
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
  private fun current(note: NotebookDocument) = note.info.id == noteId && !note.info.locked &&
    note.info.trashedAt == null && note.revision >= revision

  /** Check the address before opening a page. An edited note may reuse an old page id. */
  fun addressesPdf(note: NotebookDocument, pageId: String): Boolean {
    val target = source as? SearchSource.Pdf ?: return false
    if (!current(note) || target.pageId != pageId) return false
    val page = note.pages.firstOrNull { it.id == pageId }?.pdf ?: return false
    return page.asset.sha256 !in note.missingMedia && pdfCacheKey(page.asset.sha256, page.index) == target.key
  }

  fun appliesTo(note: NotebookDocument): Boolean = appliesTo(note, null)

  /** Validate against the same text that supplies the reader's character rectangles. */
  fun appliesTo(note: NotebookDocument, pdfText: String?): Boolean {
    if (!current(note)) return false
    val text = when (source) {
      is SearchSource.Pdf -> pdfText?.takeIf { addressesPdf(note, source.pageId) }
      is SearchSource.Body -> note.wordsOn(source.pageId)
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
    val key = (source as? SearchSource.Pdf)?.key
    return conditions.all { it.satisfiedBy(note, key, pdfText, tables) }
  }

  private fun otherPage(condition: SearchCondition): Boolean =
    condition.kind == SearchFieldKind.PDF && condition.detail != (source as? SearchSource.Pdf)?.key

  val hasOtherPdfTerms: Boolean get() = conditions.any(::otherPage)

  /** After [appliesTo], check only the other layouts that contributed a word to this result.
   * Duplicate notebook pages share one PDF layout. Never keep the text of the whole book. */
  suspend fun verifyOtherPdfTerms(note: NotebookDocument, readText: suspend (PdfBackground) -> String): Boolean {
    if (!current(note)) return false
    for ((key, terms) in conditions.filter(::otherPage).groupBy { it.detail }) {
      val source = note.pages.firstOrNull { it.id == terms.first().pageId }?.pdf ?: return false
      if (source.asset.sha256 in note.missingMedia || key != pdfCacheKey(source.asset.sha256, source.index)) return false
      val text = readText(source)
      if (!terms.all { text.stillMatches(it.range.first, it.range.last + 1, it.term) }) return false
    }
    return true
  }
}

private fun NotebookDocument.wordsOn(pageId: String) = pages.indexOfFirst { it.id == pageId }.takeIf { it >= 0 }?.let(::wordsOfPage)

private fun String.stillMatches(start: Int, end: Int, term: String): Boolean {
  if (start !in 0 until end || end > length) return false
  val boundaries = SearchText.Graphemes(this)
  if (!boundaries.isBoundary(start) || !boundaries.isBoundary(end)) return false
  // Fold only the chosen range. A ligature may contain the whole term.
  return SearchText.findRange(SearchText.compile(substring(start, end)), term) == (0 until end - start)
}

/** A phrase crossing a cell or a query won by several terms must still satisfy all its parts.
 * Only an address and a term from the query are retained. */
internal data class SearchCondition(
  val kind: SearchFieldKind,
  val pageId: String?,
  val recordingId: String?,
  val detail: String?,
  val range: IntRange,
  val term: String,
) {
  fun satisfiedBy(
    note: NotebookDocument, currentPdfKey: String?, layout: String?, tables: MutableMap<String, String>,
  ): Boolean {
    val page = pageId?.let { id -> note.pages.firstOrNull { it.id == id } }
    val voice = recordingId?.let { id -> note.recordings.firstOrNull { it.id == id } }
    val candidate = when (kind) {
      SearchFieldKind.TITLE -> note.info.title
      SearchFieldKind.TAG -> return note.info.tags.any { it.stillMatches(range.first, range.last + 1, term) }
      SearchFieldKind.PDF -> {
        val pdf = page?.pdf ?: return false
        if (pdf.asset.sha256 in note.missingMedia || detail != pdfCacheKey(pdf.asset.sha256, pdf.index)) return false
        if (detail != currentPdfKey) return true
        layout
      }
      SearchFieldKind.TEXT -> if (detail == null) pageId?.let(note::wordsOn) else {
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

internal fun IndexedSegment.condition(range: IntRange, term: String, document: IndexedDocument): SearchCondition {
  val id = if (kind == SearchFieldKind.PDF) {
    document.pdfSources.firstOrNull { it.pageId == pageId && it.index == pageIndex }?.key
  } else when (val detail = part) {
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
    null, is IndexedPart.Words -> when {
      kind == SearchFieldKind.TEXT && pageId != null -> SearchSource.Body(pageId)
      kind == SearchFieldKind.PDF && pageId != null -> {
        val page = document.pdfSources.firstOrNull { it.pageId == pageId && it.index == pageIndex } ?: return null
        SearchSource.Pdf(pageId, page.key)
      }
      else -> return null
    }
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
        if (whole) conditions else conditions + condition(range, term, document))
    }
    is IndexedPart.Transcript -> SearchSource.Voice(recordingId ?: return null, versionId = detail.versionId)
    is IndexedPart.Bookmark -> SearchSource.Voice(recordingId ?: return null, bookmarkId = detail.id, partId = detail.partId)
    IndexedPart.RecordingTitle -> SearchSource.Voice(recordingId ?: return null)
  }
  return SearchPosition(document.noteId, document.revision, source, start, end, term, conditions)
}
