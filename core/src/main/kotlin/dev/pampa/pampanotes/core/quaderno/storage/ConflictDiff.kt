package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument

/** Lotto F · Contatori di una copia (sessione o disco) per il confronto prima della risoluzione conflitti. */
data class ConflictSideStats(
  val revision: Long,
  val paginated: Boolean,
  val pageCount: Int,
  val wordCount: Int,
  val strokeCount: Int,
  val recordingCount: Int,
  val updatedAt: Long,
  val locked: Boolean,
)

/** Lotto F · Riepilogo comparativo Sessione vs Disco nel foglio `ConflictResolutionSheet` (D54 fail-closed). */
data class ConflictDiffSummary(
  val session: ConflictSideStats,
  val disk: ConflictSideStats?,
  val diskMissing: Boolean = false,
  val contentProtected: Boolean = false,
)

/** Calcola in memoria i contatori della copia locale/su disco senza accedere a risorse esterne. */
fun NotebookDocument.toConflictSideStats(): ConflictSideStats {
  var words = 0
  var strokes = 0
  for (page in pages) {
    words += countConflictWords(page.text.value)
    strokes += page.strokes.size
  }
  return ConflictSideStats(
    revision = revision,
    paginated = paginated,
    pageCount = pages.size,
    wordCount = words,
    strokeCount = strokes,
    recordingCount = recordings.size,
    updatedAt = info.updatedAt,
    locked = info.locked,
  )
}

private fun countConflictWords(text: String): Int {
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
