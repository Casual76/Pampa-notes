package dev.pampa.pampanotes.core.quaderno.search

import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.DocumentKind

/**
 * N5 / NUCLEO §5.3 · Tipo di campo in cui è stata trovata una corrispondenza.
 * La grafia è esclusa per scelta (D53). Trascrizioni e segnalibri restano un tipo separato (NUCLEO §2.4).
 */
enum class SearchFieldKind {
  TITLE,
  TAG,
  TEXT,
  PDF,
  BOOKMARK,
  TRANSCRIPT,
  ;

  val isVoice: Boolean get() = this == TRANSCRIPT || this == BOOKMARK
}

/** Physical source of an indexed PDF page, including empty pages and repeated attachments. */
data class IndexedPdfPage(val pageId: String, val index: Int, val key: String)

/** Un segmento indicizzabile estratto da un documento (pagina, PDF, titolo, tag, trascrizione corrente o segnalibro). */
data class IndexedSegment(
  val kind: SearchFieldKind,
  val text: String,
  val pageIndex: Int? = null,
  val pageId: String? = null,
  val recordingId: String? = null,
  val timeMs: Long? = null,
  val part: IndexedPart? = null,
)

/**
 * N5 / NUCLEO §5.3 · Rappresentazione indicizzata indipendente dal tipo di documento (`note`, in futuro `slides`, `sheet`).
 * Non contiene mai inchiostro (D53) né note bloccate o nel cestino (D54).
 */
data class IndexedDocument(
  val noteId: String,
  val revision: Long,
  val folderId: String,
  val updatedAt: Long,
  val documentKind: String = KIND_NOTE,
  val segments: List<IndexedSegment>,
  val pdfAssets: Set<String> = emptySet(),
  /** M6 · Chiavi esatte `"$sha256:$pdfPageIndex"` presenti nel documento per rilevare pagine PDF mancanti in O(1). */
  val pdfPageKeys: Set<String> = emptySet(),
  /** Fields with omitted text. This includes a field that could not get a single segment. */
  val partialFields: Set<SearchFieldKind> = emptySet(),
  /** Two notes or pages can share the same source, while only one has received the text. */
  val pendingPdfIds: Set<String> = emptySet(),
  val pdfSources: List<IndexedPdfPage> = emptyList(),
) {
  internal fun hasSource(id: String, index: Int, key: String) = pdfSources.isEmpty() ||
    pdfSources.any { it.pageId == id && it.index == index && it.key == key }

  companion object {
    const val KIND_NOTE = DocumentKind.NOTE
  }
}

/**
 * NUCLEO §5.3 · Contratto per tipo di documento per estrarre i testi da indicizzare.
 * Un foglio di calcolo indicizzerà le celle, una presentazione i riquadri di testo.
 */
interface DocumentSearchExtractor<T> {
  val documentKind: String
  fun extract(document: T, pdfPages: Map<String, String> = emptyMap()): IndexedDocument?
}

/** Estratto pronto per la UI con intervallo UTF-16 esatto `[highlightStart, highlightEnd)` da evidenziare. */
data class SearchSnippet(
  val text: String,
  val highlightStart: Int,
  val highlightEnd: Int,
) {
  init {
    require(highlightStart in 0..text.length && highlightEnd in highlightStart..text.length)
  }
}

/** Un risultato di ricerca pronto per la lista e per il salto diretto alla pagina e al punto trovati. */
data class SearchHit(
  val noteId: String,
  val folderId: String,
  val field: SearchFieldKind,
  val snippet: SearchSnippet,
  val pageIndex: Int? = null,
  val pageId: String? = null,
  val matchStart: Int? = null,
  val matchEnd: Int? = null,
  val recordingId: String? = null,
  val timeMs: Long? = null,
  val score: Int = 0,
  val updatedAt: Long = 0L,
  val position: SearchPosition? = null,
)

/** Risposta separata tra corrispondenze scritte (titolo/tag/testo/PDF) e corrispondenze vocali (trascrizioni/segnalibri). */
data class SearchResponse(
  val noteHits: List<SearchHit> = emptyList(),
  val transcriptHits: List<SearchHit> = emptyList(),
  val incomplete: Boolean = false,
) {
  val isEmpty: Boolean get() = noteHits.isEmpty() && transcriptHits.isEmpty()

  fun allNoteIds(): Set<String> = buildSet {
    for (hit in noteHits) add(hit.noteId)
    for (hit in transcriptHits) add(hit.noteId)
  }
}

/** Pagina PDF di una nota attiva e non bloccata ancora priva di testo estratto in cache. */
data class PendingPdfPage(
  val noteId: String,
  val revision: Long,
  val pageIndex: Int,
  val pageId: String,
  val asset: Asset,
  val pdfPageIndex: Int,
) {
  val cacheKey: String get() = pdfCacheKey(asset.sha256, pdfPageIndex)
}

/** Chiave immutabile per la cache del testo PDF: legata all'impronta SHA-256 dell'allegato e all'indice di pagina PDF. */
fun pdfCacheKey(sha256: String, pdfPageIndex: Int): String = "$sha256:$pdfPageIndex"
