package dev.pampa.pampanotes.core.quaderno.search

import dev.pampa.pampanotes.core.quaderno.model.DocumentKind
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument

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

  override fun extract(document: NotebookDocument, pdfPages: Map<String, String>): IndexedDocument? {
    val info = document.info
    if (info.kind != DocumentKind.NOTE || info.trashedAt != null || info.locked) return null
    val segments = ArrayList<IndexedSegment>()
    var budget = MAX_DOC_CHARS

    fun addSegment(
      kind: SearchFieldKind,
      raw: String,
      pageIndex: Int? = null,
      pageId: String? = null,
      recordingId: String? = null,
      timeMs: Long? = null,
    ) {
      if (budget <= 0 || segments.size >= MAX_SEGMENTS_PER_DOC || raw.isBlank()) return
      val cap = minOf(MAX_SEGMENT_CHARS, budget)
      val clipped = if (raw.length <= cap) raw else raw.substring(0, cap).trimEnd { it.isHighSurrogate() }
      if (clipped.isBlank()) return
      segments += IndexedSegment(kind, clipped, pageIndex, pageId, recordingId, timeMs)
      budget -= clipped.length
    }

    addSegment(SearchFieldKind.TITLE, info.title)
    for (tag in info.tags) {
      addSegment(SearchFieldKind.TAG, tag)
    }
    val pdfAssets = linkedSetOf<String>()
    val pdfPageKeys = linkedSetOf<String>()
    document.pages.forEachIndexed { index, page ->
      addSegment(SearchFieldKind.TEXT, page.text.value, pageIndex = index, pageId = page.id)
      // N6 · Indicizza anche il testo delle tabelle semplici nel corpo della pagina.
      for (table in page.text.tables) {
        val flat = table.rows.joinToString("\n") { row -> row.filter { it.isNotBlank() }.joinToString(" · ") }
        if (flat.isNotBlank()) addSegment(SearchFieldKind.TEXT, flat, pageIndex = index, pageId = page.id)
      }
      val pdf = page.pdf
      if (pdf != null && pdf.asset.sha256 !in document.missingMedia) {
        if (pdfAssets.size < MAX_ASSETS_PER_DOC) pdfAssets += pdf.asset.sha256
        val key = pdfCacheKey(pdf.asset.sha256, pdf.index)
        if (pdfPageKeys.size < MAX_PDF_PAGES_PER_DOC) pdfPageKeys += key
        val pdfText = pdfPages[key]
        if (!pdfText.isNullOrBlank()) {
          addSegment(SearchFieldKind.PDF, pdfText, pageIndex = index, pageId = page.id)
        }
      }
    }
    for (recording in document.recordings) {
      if (recording.title.isNotBlank()) {
        addSegment(SearchFieldKind.TRANSCRIPT, recording.title, recordingId = recording.id)
      }
      for (bookmark in recording.bookmarks) {
        addSegment(
          SearchFieldKind.BOOKMARK,
          bookmark.label,
          recordingId = recording.id,
          timeMs = bookmark.audio.startMs,
        )
      }
      val currentId = recording.currentVersion
      if (currentId != null) {
        val current = recording.versions.firstOrNull { it.id == currentId }
        if (current != null && current.text.isNotBlank()) {
          addSegment(SearchFieldKind.TRANSCRIPT, current.text, recordingId = recording.id)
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
    )
  }
}
