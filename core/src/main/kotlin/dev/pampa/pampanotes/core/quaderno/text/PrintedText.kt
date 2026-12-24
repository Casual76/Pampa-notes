package dev.pampa.pampanotes.core.quaderno.text

/**
 * The words of a printed page without the ends of its lines: a sentence copied from a handout goes into the notes as a sentence, and not
 * as six short lines. A break stays where something begins: after a full stop, after a short line, before an item of a list.
 */
object PrintedText {
  /** What PDFium leaves in the place of the hyphen of a word divided at the end of a line. */
  private const val DIVIDED = '\u0002'
  private const val DIVIDED_RAW = '\uFFFE'
  private const val SOFT_HYPHEN = '\u00AD'

  private fun isSign(c: Char) = c == DIVIDED || c == DIVIDED_RAW || c == SOFT_HYPHEN

  /** Where the second half begins of the word which the sign at [at] divides, or -1 when it divides none. */
  fun secondHalf(text: CharSequence, at: Int): Int {
    if (at < 1 || at >= text.length || !text[at - 1].isLetter()) return -1
    val sign = isSign(text[at])
    if (!sign && (text[at] != '-' || at + 1 >= text.length || text[at + 1] != '\r' && text[at + 1] != '\n')) return -1
    var next = at + 1
    while (next < text.length && text[next].isWhitespace()) next++
    if (next == text.length) return -1
    return if (if (sign) text[next].isLetter() else text[next].isLowerCase()) next else -1
  }

  fun unwrap(text: String): String {
    // The page can also put the two halves one after the other, with no break between: they are two lines all the same.
    val whole = buildString(text.length) {
      var i = 0
      while (i < text.length) {
        val next = secondHalf(text, i)
        if (next >= 0) { append(DIVIDED).append('\n'); i = next } else { if (!isSign(text[i])) append(text[i]); i++ }
      }
    }
    val lines = whole.replace("\r\n", "\n").replace('\r', '\n').split('\n').map { it.trim() }
    val longest = lines.maxOf { it.length }
    val out = StringBuilder(whole.length)
    var previous = 0
    for (next in lines) {
      // The end of the paper, and not of a title: the line had no more room.
      val full = previous >= longest * FULL
      previous = next.length
      if (out.isEmpty()) {
        out.append(next)
        continue
      }
      if (out.last() == DIVIDED) {
        out.setLength(out.length - 1)
        out.append(next)
        continue
      }
      val goesOn = next.isNotEmpty() && out.last() != '\n' && out.last() !in SENTENCE_ENDS && !ITEM.containsMatchIn(next) &&
        (next.first().isLowerCase() || full)
      out.append(if (goesOn) ' ' else '\n').append(next)
    }
    return out.toString().replace(BLANK_LINES, "\n\n").trim()
  }

  private const val SENTENCE_ENDS = ".!?:;"
  private const val FULL = .7f
  /** «1.», «2)», «a)», «–», «•»: a sign of a list, which begins its own line. */
  private val ITEM = Regex("^(?:[0-9]{1,3}[.)]|[a-zA-Z][.)]|[^\\p{L}\\p{N}(\"«“'‘’])")
  private val BLANK_LINES = Regex("\n{3,}")
}
