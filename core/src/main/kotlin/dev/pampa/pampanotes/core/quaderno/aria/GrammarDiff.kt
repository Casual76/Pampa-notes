package dev.pampa.pampanotes.core.quaderno.aria

import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.TextFont
import dev.pampa.pampanotes.core.quaderno.text.TextLinks
import dev.pampa.pampanotes.core.quaderno.text.isValidUtf16
import java.text.BreakIterator
import java.util.Locale

enum class GrammarReason {
  DOUBLE_SPACE,
  SPACE_BEFORE_PUNCTUATION,
  MISSING_SPACE_AFTER_PUNCTUATION,
  REPEATED_WORD,
  SENTENCE_CAPITALIZATION,
}

/** Singola proposta di correzione controllata su intervallo UTF-16 del testo digitato (mai trascrizioni). */
data class GrammarEdit(
  val id: String,
  val start: Int,
  val end: Int,
  val original: String,
  val replacement: String,
  val reason: GrammarReason,
) {
  init {
    require(id.isNotBlank())
    require(start >= 0 && start <= end)
    require(original.length == end - start)
    require(original != replacement)
    require(original.isValidUtf16() && replacement.isValidUtf16())
  }
}

/** Insieme ordinato e disgiunto di correzioni proposte su una specifica `(noteId, revision, pageId, sourceText)`. */
data class GrammarProposal(
  val note: NoteRevision,
  val pageId: String,
  val sourceText: PageText,
  val edits: List<GrammarEdit>,
) {
  init {
    val raw = sourceText.value
    var prevEnd = 0
    for (edit in edits) {
      require(edit.start >= prevEnd && edit.end <= raw.length) { "Intervalli di correzione sovrapposti o fuori testo" }
      require(raw.substring(edit.start, edit.end) == edit.original) { "Testo originale non corrispondente" }
      prevEnd = edit.end
    }
  }
}

/**
 * Q10 (`LEZIONE.md` §2) · Analizzatore locale deterministico offline per il flusso Grammar Diff controllato:
 * - Opera esclusivamente sul testo digitato (rispettando eventuali `range` selezionati).
 * - Salta URL sicuri (`TextLinks`), run `MONOSPACE` e gli `\n` di ancoraggio di `TextFigure`/`TextTable`.
 * - Produce solo `GrammarEdit` su confini di grafema (`BreakIterator`), disgiunti e ordinati, pronti per
 *   l'accettazione singola o totale in 1 passo di Undo su `NotebookSession.applyGrammarEdits`.
 */
object LocalGrammarChecker {
  private val MULTI_SPACE = Regex(" {2,}")
  private val SPACE_BEFORE_PUNCT = Regex(" +([,.;:!?])")
  private val REPEATED_WORD = Regex("""\b([\p{L}]{2,})\s+\1\b""", RegexOption.IGNORE_CASE)
  private val MISSING_SPACE_AFTER_PUNCT = Regex("""([,;!?])([\p{L}])""")
  private val SENTENCE_LOWER = Regex("""([.!?]\s+)([\p{Ll}])""")

  fun analyze(
    note: NoteRevision,
    page: NotePage,
    range: TextRange? = null,
    limit: Int = 64,
  ): GrammarProposal {
    val pageText = page.text
    val raw = pageText.value
    if (raw.isEmpty() || limit <= 0) return GrammarProposal(note, page.id, pageText, emptyList())
    val windowStart = (range?.start ?: 0).coerceIn(0, raw.length)
    val windowEnd = (range?.end ?: raw.length).coerceIn(windowStart, raw.length)
    if (windowStart >= windowEnd) return GrammarProposal(note, page.id, pageText, emptyList())

    val protectedRanges = buildProtectedRanges(pageText)
    val anchorOffsets = buildSet {
      pageText.figures.forEach { add(it.offset) }
      pageText.tables.forEach { add(it.offset) }
    }
    val boundaries = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(raw) }
    val candidates = mutableListOf<GrammarEdit>()
    var counter = 0

    fun addCandidate(start: Int, end: Int, replacement: String, reason: GrammarReason) {
      if (start < windowStart || end > windowEnd || start >= end) return
      if (!boundaries.isBoundary(start) || !boundaries.isBoundary(end)) return
      if (overlapsAny(start, end, protectedRanges)) return
      if (anchorOffsets.any { it in start until end }) return
      val orig = raw.substring(start, end)
      if (orig == replacement || !replacement.isValidUtf16()) return
      if ('\n' in orig) return
      candidates += GrammarEdit("g-${++counter}", start, end, orig, replacement, reason)
    }

    val slice = raw.substring(windowStart, windowEnd)

    // 1. Spazi doppi o multipli interni alla riga (mai all'inizio riga per non alterare indentazioni manuali).
    for (m in MULTI_SPACE.findAll(slice)) {
      val s = windowStart + m.range.first
      val e = windowStart + m.range.last + 1
      if (s > 0 && raw[s - 1] != '\n') addCandidate(s, e, " ", GrammarReason.DOUBLE_SPACE)
    }

    // 2. Spazio spurio prima di punteggiatura semplice (, . ; : ! ?).
    for (m in SPACE_BEFORE_PUNCT.findAll(slice)) {
      val s = windowStart + m.range.first
      val e = windowStart + m.range.last + 1
      if (s > 0 && raw[s - 1] != '\n') {
        addCandidate(s, e, m.groupValues[1], GrammarReason.SPACE_BEFORE_PUNCTUATION)
      }
    }

    // 3. Parola duplicata consecutiva ("il il", "della della").
    for (m in REPEATED_WORD.findAll(slice)) {
      val s = windowStart + m.range.first
      val e = windowStart + m.range.last + 1
      addCandidate(s, e, m.groupValues[1], GrammarReason.REPEATED_WORD)
    }

    // 4. Spazio mancante dopo virgola/punto e virgola/!/?.
    for (m in MISSING_SPACE_AFTER_PUNCT.findAll(slice)) {
      val s = windowStart + m.range.first
      val e = windowStart + m.range.last + 1
      addCandidate(s, e, "${m.groupValues[1]} ${m.groupValues[2]}", GrammarReason.MISSING_SPACE_AFTER_PUNCTUATION)
    }

    // 5. Minuscola dopo fine frase (`. `, `? `, `! `).
    for (m in SENTENCE_LOWER.findAll(slice)) {
      val letterIndex = windowStart + m.range.first + m.groupValues[1].length
      val endIndex = windowStart + m.range.last + 1
      val lower = m.groupValues[2]
      val upper = lower.uppercase(Locale.ITALIAN)
      if (upper != lower) addCandidate(letterIndex, endIndex, upper, GrammarReason.SENTENCE_CAPITALIZATION)
    }

    // Seleziona un insieme ordinato, non sovrapposto e limitato a `limit`.
    val accepted = mutableListOf<GrammarEdit>()
    var lastEnd = -1
    for (edit in candidates.sortedWith(compareBy<GrammarEdit> { it.start }.thenBy { it.end })) {
      if (accepted.size >= limit) break
      if (edit.start >= lastEnd) {
        accepted += edit
        lastEnd = edit.end
      }
    }
    return GrammarProposal(note, page.id, pageText, accepted)
  }

  private fun buildProtectedRanges(text: PageText): List<IntRange> = buildList {
    for (link in TextLinks.find(text.value)) add(link.start until link.end)
    for (span in text.spans) {
      if (span.style.font == TextFont.MONOSPACE.id && span.start < span.end) {
        add(span.start until span.end)
      }
    }
  }

  private fun overlapsAny(start: Int, end: Int, ranges: List<IntRange>): Boolean =
    ranges.any { range -> start <= range.last && end > range.first }
}
