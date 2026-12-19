package dev.pampa.pampanotes.core.quaderno.search

/**
 * A page contributes just 128 bytes of bits to the candidate filter, regardless of
 * the number of unique triples. Collisions only request another full text check.
 * The extractor's UTF-16 offsets are always resolved in the actual page text.
 */
internal class PdfPageFilter {
  private val bits = LongArray(16)

  fun add(trigram: Long) {
    val index = bucket(trigram)
    bits[index ushr 6] = bits[index ushr 6] or (1L shl (index and 63))
  }

  /** For an AND query other words may be on other pages or in the note itself. */
  class Query(private val words: List<String>) {
    private val terms = words.map { word ->
      SearchText.trigrams(word).let { values -> IntArray(values.size) { bucket(values[it]) } }
    }

    fun accepts(page: PdfPageFilter, found: Set<String>): Boolean {
      var matched = false
      for (i in terms.indices) {
        if (terms[i].any { page.bits[it ushr 6] and (1L shl (it and 63)) == 0L }) continue
        // A single already matched word cannot raise the score or improve the first
        // location. Always check new words and possible multi-word phrases in full.
        if (matched || words[i] !in found) return true
        matched = true
      }
      return false
    }
  }

  private companion object {
    fun bucket(value: Long) = ((value * -7046029254386353131L) ushr 54).toInt()
  }
}
