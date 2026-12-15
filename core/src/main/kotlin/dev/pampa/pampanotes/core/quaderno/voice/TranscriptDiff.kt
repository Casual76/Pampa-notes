package dev.pampa.pampanotes.core.quaderno.voice

/**
 * Q7 (`LEZIONE.md` §1) · Confronto deterministico offline tra due versioni di trascrizione (`RecordingVersion`).
 * Produce blocchi/parole uguali, rimossi (`base`) e aggiunti (`candidate`) con limite di sicurezza per testi molto lunghi.
 */
enum class TranscriptDiffKind { EQUAL, REMOVED, ADDED }

data class TranscriptDiffChunk(
  val kind: TranscriptDiffKind,
  val text: String,
)

data class TranscriptDiffResult(
  val chunks: List<TranscriptDiffChunk>,
  val addedWords: Int,
  val removedWords: Int,
  val truncated: Boolean = false,
  val textsDiffer: Boolean = addedWords > 0 || removedWords > 0,
) {
  val hasChanges: Boolean get() = addedWords > 0 || removedWords > 0 || textsDiffer
}

object TranscriptDiff {
  private const val MAX_TOKENS = 2_400

  fun compare(baseText: String, candidateText: String): TranscriptDiffResult {
    if (baseText == candidateText) {
      val chunks = if (baseText.isEmpty()) emptyList() else listOf(TranscriptDiffChunk(TranscriptDiffKind.EQUAL, baseText))
      return TranscriptDiffResult(chunks, addedWords = 0, removedWords = 0, truncated = false)
    }
    val allA = tokenize(baseText)
    val allB = tokenize(candidateText)
    val truncated = allA.size > MAX_TOKENS || allB.size > MAX_TOKENS
    val a = if (allA.size > MAX_TOKENS) allA.subList(0, MAX_TOKENS) else allA
    val b = if (allB.size > MAX_TOKENS) allB.subList(0, MAX_TOKENS) else allB

    // Rimuove prefisso e suffisso comuni prima della DP LCS così la matrice resta piccola e veloce.
    var prefix = 0
    val minLen = minOf(a.size, b.size)
    while (prefix < minLen && a[prefix] == b[prefix]) prefix++
    var suffix = 0
    while (suffix < minLen - prefix && a[a.size - 1 - suffix] == b[b.size - 1 - suffix]) suffix++

    val midA = a.subList(prefix, a.size - suffix)
    val midB = b.subList(prefix, b.size - suffix)

    val raw = mutableListOf<TranscriptDiffChunk>()
    if (prefix > 0) {
      raw += TranscriptDiffChunk(TranscriptDiffKind.EQUAL, a.subList(0, prefix).joinToString(""))
    }

    val n = midA.size
    val m = midB.size
    if (n.toLong() * m.toLong() <= 400_000L) {
      val dp = Array(n + 1) { IntArray(m + 1) }
      for (i in n - 1 downTo 0) {
        val row = dp[i]
        val next = dp[i + 1]
        val tokA = midA[i]
        for (j in m - 1 downTo 0) {
          row[j] = if (tokA == midB[j]) next[j + 1] + 1 else maxOf(next[j], row[j + 1])
        }
      }
      var i = 0
      var j = 0
      while (i < n && j < m) {
        when {
          midA[i] == midB[j] -> {
            raw += TranscriptDiffChunk(TranscriptDiffKind.EQUAL, midA[i])
            i++; j++
          }
          dp[i + 1][j] >= dp[i][j + 1] -> {
            raw += TranscriptDiffChunk(TranscriptDiffKind.REMOVED, midA[i])
            i++
          }
          else -> {
            raw += TranscriptDiffChunk(TranscriptDiffKind.ADDED, midB[j])
            j++
          }
        }
      }
      while (i < n) raw += TranscriptDiffChunk(TranscriptDiffKind.REMOVED, midA[i++])
      while (j < m) raw += TranscriptDiffChunk(TranscriptDiffKind.ADDED, midB[j++])
    } else {
      // Fallback lineare per trascrizioni lunghissime con modifiche diffuse: garantisce memoria O(N+M).
      if (n > 0) raw += TranscriptDiffChunk(TranscriptDiffKind.REMOVED, midA.joinToString(""))
      if (m > 0) raw += TranscriptDiffChunk(TranscriptDiffKind.ADDED, midB.joinToString(""))
    }

    if (suffix > 0) {
      raw += TranscriptDiffChunk(TranscriptDiffKind.EQUAL, a.subList(a.size - suffix, a.size).joinToString(""))
    }

    // Fonde chunk adiacenti dello stesso tipo per leggibilità e prestazioni UI.
    val merged = mutableListOf<TranscriptDiffChunk>()
    var added = 0
    var removed = 0
    for (chunk in raw) {
      if (chunk.text.isEmpty()) continue
      if (chunk.kind == TranscriptDiffKind.ADDED) added += countWords(chunk.text)
      if (chunk.kind == TranscriptDiffKind.REMOVED) removed += countWords(chunk.text)
      val prev = merged.lastOrNull()
      if (prev != null && prev.kind == chunk.kind) {
        merged[merged.lastIndex] = prev.copy(text = prev.text + chunk.text)
      } else {
        merged += chunk
      }
    }
    return TranscriptDiffResult(
      chunks = merged,
      addedWords = added,
      removedWords = removed,
      truncated = truncated,
      textsDiffer = baseText != candidateText,
    )
  }

  private fun tokenize(text: String): List<String> {
    if (text.isEmpty()) return emptyList()
    val out = mutableListOf<String>()
    var i = 0
    while (i < text.length) {
      val start = i
      val ws = text[i].isWhitespace()
      while (i < text.length && text[i].isWhitespace() == ws) i++
      out += text.substring(start, i)
    }
    return out
  }

  private fun countWords(text: String): Int {
    var count = 0
    var inWord = false
    for (ch in text) {
      val isWs = ch.isWhitespace()
      if (!isWs && !inWord) {
        count++
        inWord = true
      } else if (isWs) {
        inWord = false
      }
    }
    return count
  }
}
