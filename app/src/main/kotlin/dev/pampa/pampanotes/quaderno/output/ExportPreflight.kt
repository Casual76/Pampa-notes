package dev.pampa.pampanotes.quaderno.output

import android.content.Context
import dev.pampa.pampanotes.quaderno.text.withFlowingText
import dev.pampa.pampanotes.core.quaderno.output.onlyWhatIsSeen
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.word.NotebookWord
import dev.pampa.pampanotes.quaderno.LockedNoteActionBlocked
import dev.pampa.pampanotes.quaderno.NotebookFormat
import dev.pampa.pampanotes.quaderno.media.NotebookMedia

internal fun breakKey(noteId: String, pageId: String): String = "$noteId:$pageId"

internal data class ContinuousSheetInfo(
  val noteId: String,
  val noteTitle: String,
  val pageId: String,
  val pageWidth: Float,
  val pageHeight: Float,
  val a4Capacity: Float,
  val autoBreaks: List<Float>,
  val slices: List<PrintSlice> = emptyList(),
  val requested: List<Float>? = null,
  /** Its place in a note with other pages, or null where it is the only sheet. */
  val number: Int? = null,
) {
  val key: String get() = breakKey(noteId, pageId)
}

/**
 * Q8 (`LEZIONE.md` §3, T14/T18/T24) · Riepilogo pre-esportazione calcolato in sola lettura prima di aprire SAF.
 * Verifica D54, materiali, rasterizzazione PDF/inchiostro denso, media mancanti (bloccanti su `.pn`/visivi, informativi
 * per audio su PDF/Word/Markdown), figure fuori bordo per Word ed elementi più alti di un foglio A4.
 */
internal data class ExportPreflight(
  val ids: List<String>,
  val format: NotebookFormat,
  val noteCount: Int,
  val pageCount: Int,
  val estimatedOutputPages: Int,
  val imageCount: Int,
  val pdfPageCount: Int,
  val recordingCount: Int,
  val willRasterizePdf: Boolean,
  val willRasterizeDenseInk: Boolean,
  val missingRequiredMediaCount: Int,
  val missingOptionalAudioCount: Int,
  val figureOutsidePageNotes: List<String>,
  val hasUnverifiedConversion: Boolean,
  val continuousSheets: List<ContinuousSheetInfo>,
  val oversizedElements: List<OversizedElement>,
  /** How much an assistant has to read, only for it. */
  val tokens: Long = 0L,
) {
  val hasContinuousSheets: Boolean get() = continuousSheets.isNotEmpty()

  val canExport: Boolean
    get() = missingRequiredMediaCount == 0 &&
      (format != NotebookFormat.WORD || figureOutsidePageNotes.isEmpty())
}

internal object ExportPreflightAnalyzer {
  suspend fun analyze(
    context: Context,
    store: NotebookStore,
    media: NotebookMedia,
    ids: List<String>,
    format: NotebookFormat,
    pageBreaks: Map<String, List<Float>> = emptyMap(),
    oversizedPolicy: OversizedPolicy = OversizedPolicy.SPLIT,
    separate: Boolean = false,
  ): ExportPreflight {
    val docs = ids.map { id ->
      val doc = store.load(id)
      if (doc.info.locked) throw LockedNoteActionBlocked()
      require(doc.info.trashedAt == null) { "Nota nel cestino non esportabile" }
      doc
    }
    return analyzeDocuments(context, media, docs, format, pageBreaks, oversizedPolicy, separate)
  }

  internal suspend fun analyzeDocuments(
    context: Context,
    media: NotebookMedia,
    docs: List<NotebookDocument>,
    format: NotebookFormat,
    pageBreaks: Map<String, List<Float>> = emptyMap(),
    oversizedPolicy: OversizedPolicy = OversizedPolicy.SPLIT,
    separate: Boolean = false,
  ): ExportPreflight {
    val pageCount = docs.sumOf { it.pages.size }
    val imageCount = docs.sumOf { d -> d.pages.sumOf { it.images.size } }
    val pdfPageCount = docs.sumOf { d -> d.pages.count { it.pdf != null } }
    val recordingCount = docs.sumOf { it.recordings.size }
    val hasUnverified = docs.any { it.info.conversion != null }

    var missingVisual = 0
    var missingAudio = 0
    var unverifiedAudioParts = 0
    val figureOutside = mutableListOf<String>()

    for (doc in docs) {
      val missing = doc.missingMedia
      for (page in doc.pages) {
        val pdfSha = page.pdf?.asset?.sha256
        if (pdfSha != null && pdfSha in missing) missingVisual++
        for (img in page.images) {
          if (img.asset.sha256 in missing) missingVisual++
        }
      }
      for (rec in doc.recordings) {
        if (rec.parts.any { it.asset.sha256 in missing }) missingAudio++
        if (rec.parts.any { it.needsReview }) unverifiedAudioParts++
      }
      if (format == NotebookFormat.WORD && NotebookWord.hasFigureOutsidePage(doc)) {
        figureOutside += doc.info.id
      }
    }

    val missingRequired = when (format) {
      NotebookFormat.PN -> missingVisual + missingAudio + unverifiedAudioParts
      NotebookFormat.PDF, NotebookFormat.WORD, NotebookFormat.ASSISTANT -> missingVisual
      NotebookFormat.MARKDOWN -> 0
    }
    val missingOptionalAudio = when (format) {
      NotebookFormat.PN -> 0
      NotebookFormat.PDF, NotebookFormat.WORD, NotebookFormat.MARKDOWN -> missingAudio
      // An assistant reads the words, and those are here.
      NotebookFormat.ASSISTANT -> 0
    }

    val continuousSheets = mutableListOf<ContinuousSheetInfo>()
    var estimatedOutputPages = pageCount
    var willRasterizePdf = pdfPageCount > 0 && (format == NotebookFormat.PDF || format == NotebookFormat.WORD)
    var willRasterizeDenseInk = false
    var oversized: List<OversizedElement> = emptyList()

    if (format == NotebookFormat.PDF) {
      val dryRun = NotebookPrint(context, media).dryRunPdf(docs, pageBreaks, oversizedPolicy, separate)
      estimatedOutputPages = dryRun.outputPages
      willRasterizePdf = dryRun.willRasterizePdf
      willRasterizeDenseInk = dryRun.willRasterizeDenseInk
      oversized = dryRun.oversizedElements
      continuousSheets += dryRun.continuousSheets
    } else if (format == NotebookFormat.ASSISTANT) {
      // Only what is not in the words is printed: and there it has the same limits.
      val seen = docs.mapNotNull { it.withFlowingText(context).onlyWhatIsSeen() }
      estimatedOutputPages = if (seen.isEmpty()) 0 else NotebookPrint(context, media).dryRunPdf(seen, separate = true, asTheyAre = true).outputPages
    } else if (format == NotebookFormat.WORD) {
      val outsideSet = figureOutside.toHashSet()
      estimatedOutputPages = docs.sumOf { doc ->
        if (doc.info.id in outsideSet) doc.pages.size
        else NotebookWord.regions(doc, avoidSplits = true).size
      }
    }

    return ExportPreflight(
      ids = docs.map { it.info.id },
      format = format,
      noteCount = docs.size,
      pageCount = pageCount,
      estimatedOutputPages = estimatedOutputPages,
      imageCount = imageCount,
      pdfPageCount = pdfPageCount,
      recordingCount = recordingCount,
      willRasterizePdf = willRasterizePdf,
      willRasterizeDenseInk = willRasterizeDenseInk,
      missingRequiredMediaCount = missingRequired,
      missingOptionalAudioCount = missingOptionalAudio,
      figureOutsidePageNotes = figureOutside,
      hasUnverifiedConversion = hasUnverified,
      continuousSheets = continuousSheets,
      oversizedElements = oversized,
      tokens = if (format == NotebookFormat.ASSISTANT) context.assistantTokens(docs, estimatedOutputPages) else 0L,
    )
  }
}
