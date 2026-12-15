package dev.pampa.pampanotes.core.quaderno.aria

import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.ParagraphList
import dev.pampa.pampanotes.core.quaderno.text.DocumentOutline
import dev.pampa.pampanotes.core.quaderno.text.paragraphsForLayout

/** Lotto F (Q10) · Titolo estratto per il riepilogo strutturato locale di Aria. */
data class SummaryHeading(
  val noteId: String,
  val noteTitle: String,
  val pageIndex: Int,
  val level: Int,
  val title: String,
)

/** Lotto F (Q10) · Riepilogo strutturato 100% locale e deterministico (zero prosa inventata, D54 fail-closed). */
data class AriaStructuredSummary(
  val noteCount: Int,
  val pageCount: Int,
  val wordCount: Int,
  val strokeCount: Int,
  val tapeCount: Int,
  val checklistDone: Int,
  val checklistTotal: Int,
  val recordingCount: Int,
  val voiceDurationMs: Long,
  val headings: List<SummaryHeading>,
  val truncatedNotes: Int = 0,
) {
  val hasAnyContent: Boolean
    get() = wordCount > 0 || strokeCount > 0 || tapeCount > 0 || recordingCount > 0 || headings.isNotEmpty()
}

/**
 * Lotto F (Q10) · Costruisce un riepilogo strutturato locale da uno o più documenti non bloccati e non cestinati:
 * conteggi reali (pagine, parole, tratti, nastri di studio, checklist completate/totali, voce) e indice H1–H3.
 */
object LocalNoteSummary {
  fun build(
    documents: List<NotebookDocument>,
    maxHeadings: Int = 24,
    truncatedNotes: Int = 0,
  ): AriaStructuredSummary {
    require(documents.all { !it.info.locked && it.info.trashedAt == null }) {
      "D54: LocalNoteSummary refuses locked or trashed documents"
    }
    var pages = 0
    var words = 0
    var strokes = 0
    var tapes = 0
    var checkDone = 0
    var checkTotal = 0
    var recordings = 0
    var voiceMs = 0L
    val headings = mutableListOf<SummaryHeading>()

    for (doc in documents) {
      pages += doc.pages.size
      recordings += doc.recordings.size
      for (rec in doc.recordings) {
        voiceMs += rec.parts.sumOf { it.effectiveDurationMs }
      }
      for (page in doc.pages) {
        words += countWords(page.text.value)
        strokes += page.strokes.size
        tapes += page.strokes.count { it.brush == Brush.TAPE }
        for (para in page.text.paragraphsForLayout()) {
          if (para.span.style.list == ParagraphList.CHECKLIST) {
            checkTotal++
            if (para.span.style.checked) checkDone++
          }
        }
      }
      val remaining = (maxHeadings - headings.size).coerceAtLeast(0)
      if (remaining > 0) {
        val docTitle = doc.info.title.trim()
        for (item in DocumentOutline.extract(doc, maxItems = remaining)) {
          headings += SummaryHeading(
            noteId = doc.info.id,
            noteTitle = docTitle,
            pageIndex = item.pageIndex,
            level = item.level,
            title = item.title,
          )
        }
      }
    }

    return AriaStructuredSummary(
      noteCount = documents.size,
      pageCount = pages,
      wordCount = words,
      strokeCount = strokes,
      tapeCount = tapes,
      checklistDone = checkDone,
      checklistTotal = checkTotal,
      recordingCount = recordings,
      voiceDurationMs = voiceMs,
      headings = headings,
      truncatedNotes = truncatedNotes.coerceAtLeast(0),
    )
  }

  private fun countWords(text: String): Int {
    var words = 0
    var inWord = false
    for (ch in text) {
      if (ch == '\uFFFC') {
        inWord = false
      } else if (ch.isLetterOrDigit()) {
        if (!inWord) {
          words++
          inWord = true
        }
      } else {
        inWord = false
      }
    }
    return words
  }
}
