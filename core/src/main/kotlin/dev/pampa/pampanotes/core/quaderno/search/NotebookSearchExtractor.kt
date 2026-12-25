package dev.pampa.pampanotes.core.quaderno.search

import dev.pampa.pampanotes.core.quaderno.model.DocumentKind
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.text.wordsOfPage

/**
 * N5 / NUCLEO §5.3 · Estrattore di ricerca per documenti `NotebookDocument` (`documentKind = "note"`).
 * - D53: non estrae mai tratti di penna/grafia.
 * - D54: restituisce `null` per note bloccate o nel cestino.
 * - Include titolo, tag, testo digitato per pagina, testo PDF per pagina (da [pdfPages]), e trascrizione corrente /
 *   segnalibri come tipi vocali separati.
 */
object NotebookSearchExtractor : DocumentSearchExtractor<NotebookDocument> {
  internal const val MAX_SEGMENT_CHARS = 65_536
  internal const val MAX_DOC_CHARS = 512_000
  internal const val MAX_SEGMENTS_PER_DOC = 4_096
  internal const val MAX_ASSETS_PER_DOC = 1_024
  internal const val MAX_PDF_PAGES_PER_DOC = 4_096

  override val documentKind: String = IndexedDocument.KIND_NOTE

  override fun extract(document: NotebookDocument, pdfPages: Map<String, String>) =
    extract(document, pdfPages, keepPdfSeparate = false)

  /** The library can read the original page directly, including repeated uses of a PDF. */
  internal fun extract(
    document: NotebookDocument, pdfPages: Map<String, String>, keepPdfSeparate: Boolean,
  ): IndexedDocument? {
    val info = document.info
    if (info.kind != DocumentKind.NOTE || info.trashedAt != null || info.locked) return null
    val segments = ArrayList<IndexedSegment>()
    val partial = mutableSetOf<SearchFieldKind>()

    // Bound the live PDF strings while reading the extractor's lazy map. Other fields
    // are already present in the source PN. Do not retain hundreds of decoded pages.
    var firstPass = MAX_DOC_CHARS
    fun addSegment(
      kind: SearchFieldKind,
      raw: String,
      pageIndex: Int? = null,
      pageId: String? = null,
      recordingId: String? = null,
      timeMs: Long? = null,
      part: IndexedPart? = null,
    ) {
      if (raw.isBlank()) return
      if (segments.size == MAX_SEGMENTS_PER_DOC) {
        partial += kind
        return
      }
      val keep = raw.usefulPrefix(minOf(firstPass, MAX_SEGMENT_CHARS))
      firstPass -= keep
      if (kind == SearchFieldKind.PDF && keep < raw.length) {
        partial += kind
        if (keep == 0) return
      }
      val text = if (kind == SearchFieldKind.PDF && keep < raw.length) raw.substring(0, keep) else raw
      segments += IndexedSegment(kind, text, pageIndex, pageId, recordingId, timeMs, part)
    }

    addSegment(SearchFieldKind.TITLE, info.title)
    for (tag in info.tags) {
      addSegment(SearchFieldKind.TAG, tag)
    }
    val pdfAssets = linkedSetOf<String>()
    val pdfPageKeys = linkedSetOf<String>()
    val pendingPdfIds = mutableSetOf<String>()
    val sources = mutableListOf<IndexedPdfPage>()
    document.pages.forEachIndexed { index, page ->
      val words = document.wordsOfPage(index)
      addSegment(SearchFieldKind.TEXT, words, pageIndex = index, pageId = page.id,
        part = if (words.length > page.text.value.length) IndexedPart.Words(page.text.value.length) else null)
      // N6 · Indicizza anche il testo delle tabelle semplici nel corpo della pagina.
      for (table in page.text.tables) {
        val (flat, source) = table.indexedText()
        addSegment(SearchFieldKind.TEXT, flat, pageIndex = index, pageId = page.id, part = source)
      }
      val pdf = page.pdf
      if (pdf != null && pdf.asset.sha256 in document.missingMedia) partial += SearchFieldKind.PDF
      if (pdf != null && pdf.asset.sha256 !in document.missingMedia) {
        if (pdfAssets.size < MAX_ASSETS_PER_DOC) pdfAssets += pdf.asset.sha256
        val key = pdfCacheKey(pdf.asset.sha256, pdf.index)
        if (pdfPageKeys.size < MAX_PDF_PAGES_PER_DOC) pdfPageKeys += key
        else if (key !in pdfPageKeys) partial += SearchFieldKind.PDF
        if (sources.size == MAX_PDF_PAGES_PER_DOC) {
          partial += SearchFieldKind.PDF
          return@forEachIndexed
        }
        sources += IndexedPdfPage(page.id, index, key)
        if (keepPdfSeparate) {
          if (key !in pdfPages) pendingPdfIds += page.id
          return@forEachIndexed
        }
        val pdfText = pdfPages[key]
        if (pdfText == null) {
          if (pendingPdfIds.size < MAX_PDF_PAGES_PER_DOC) pendingPdfIds += page.id
          else partial += SearchFieldKind.PDF
        } else if (pdfText.isNotBlank()) {
          addSegment(SearchFieldKind.PDF, pdfText, pageIndex = index, pageId = page.id)
        }
      }
    }
    for (recording in document.recordings) {
      if (recording.title.isNotBlank()) {
        addSegment(SearchFieldKind.TRANSCRIPT, recording.title, recordingId = recording.id,
          part = IndexedPart.RecordingTitle)
      }
      for (bookmark in recording.bookmarks) {
        addSegment(
          SearchFieldKind.BOOKMARK,
          bookmark.label,
          recordingId = recording.id,
          timeMs = bookmark.audio.startMs,
          part = IndexedPart.Bookmark(bookmark.id, bookmark.audio.partId),
        )
      }
      val currentId = recording.currentVersion
      if (currentId != null) {
        val current = recording.versions.firstOrNull { it.id == currentId }
        if (current != null && current.text.isNotBlank()) {
          addSegment(SearchFieldKind.TRANSCRIPT, current.text, recordingId = recording.id,
            part = IndexedPart.Transcript(current.id))
        }
      }
    }
    return IndexedDocument(
      noteId = info.id,
      revision = document.revision,
      folderId = info.folderId,
      updatedAt = info.updatedAt,
      documentKind = documentKind,
      segments = segments,
      pdfAssets = pdfAssets,
      pdfPageKeys = pdfPageKeys,
      partialFields = partial,
      pendingPdfIds = pendingPdfIds,
      pdfSources = sources,
    ).boundedForSearch()
  }
}

/**
 * Reserve the former allowance of every field before extending any long text. Thus a single
 * long first page cannot displace subsequent pages, PDF matches, bookmarks or the current voice.
 * Each segment keeps its original coordinate system, including the former 65,536-unit boundary.
 */
internal fun IndexedDocument.boundedForSearch(): IndexedDocument {
  var available = NotebookSearchExtractor.MAX_DOC_CHARS
  val partial = partialFields.toMutableSet()
  val reserved = IntArray(segments.size)
  for ((index, segment) in segments.withIndex()) {
    if (index >= NotebookSearchExtractor.MAX_SEGMENTS_PER_DOC) {
      partial += segment.kind
      continue
    }
    val cap = minOf(available, NotebookSearchExtractor.MAX_SEGMENT_CHARS)
    reserved[index] = segment.text.usefulPrefix(cap)
    available -= reserved[index]
  }
  // Prefer existing searchable prefixes before spending the surplus on leading blanks.
  // This keeps their tails available when the budget is recalculated as PDF text arrives.
  for (hasPrefix in listOf(true, false)) {
    for ((i, segment) in segments.withIndex()) {
      if (available == 0 || i >= NotebookSearchExtractor.MAX_SEGMENTS_PER_DOC) break
      if ((reserved[i] > 0) != hasPrefix || segment.text.length <= reserved[i]) continue
      if (segment.kind != SearchFieldKind.TEXT && segment.kind != SearchFieldKind.TRANSCRIPT) continue
      val extended = segment.text.usefulPrefix(reserved[i] + available)
      available -= extended - reserved[i]
      reserved[i] = extended
    }
  }
  val bounded = ArrayList<IndexedSegment>(segments.size)
  for ((i, segment) in segments.withIndex()) {
    val raw = segment.text
    val count = reserved[i]
    if (count < raw.length) partial += segment.kind
    if (count == 0) continue
    if (count == raw.length) bounded += segment
    else bounded += segment.prefix(count)
  }
  return copy(segments = bounded, partialFields = partial.toSet())
}

// Reserve only prefixes that can produce a search term.
private fun String.usefulPrefix(limit: Int): Int {
  val end = indexEnd(limit)
  var i = 0
  while (i < end) {
    val point = codePointAt(i)
    if (!SearchText.isSearchSpace(point) && Character.getType(point) != Character.NON_SPACING_MARK.toInt()) return end
    i += Character.charCount(point)
  }
  return 0
}

internal fun String.indexEnd(limit: Int): Int {
  val end = minOf(length, limit)
  if (end == length || end == 0) return end
  val boundaries = SearchText.Graphemes(this)
  return if (boundaries.isBoundary(end)) end else boundaries.left
}
