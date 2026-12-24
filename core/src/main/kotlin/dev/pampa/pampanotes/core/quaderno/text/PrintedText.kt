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

  /** It is never seen on the page, whether it divides a word or not. */
  fun isSign(c: Char) = c == DIVIDED || c == DIVIDED_RAW || c == SOFT_HYPHEN

  /** Where the second half begins of the word which the sign at [at] divides, or -1 when it divides none. */
  fun secondHalf(text: CharSequence, at: Int): Int {
    val sign = at in text.indices && isSign(text[at])
    if (!sign && text.getOrNull(at) != '-' || !text.endsWithLetter(at)) return -1
    fun spaces(from: Int): Int { var i = from; while (i < text.length && text[i].isWhitespace() && text[i] != '\n' && text[i] != '\r') i++; return i }
    var next = spaces(at + 1)
    // One end of line, and not an empty line after it.
    if (next < text.length && (text[next] == '\n' || text[next] == '\r')) {
      next = spaces(if (text[next] == '\r' && text.getOrNull(next + 1) == '\n') next + 2 else next + 1)
    } else if (!sign) return -1
    val first = text.getOrNull(next) ?: return -1
    return if (if (sign) first.isLetter() else first.isLowerCase()) next else -1
  }

  /** An accent can be a character of its own, after its letter. */
  private fun CharSequence.endsWithLetter(end: Int): Boolean {
    var i = end - 1
    while (i > 0 && isAccent(this[i])) i--
    return i >= 0 && this[i].isLetter()
  }

  fun isAccent(c: Char) = c.category == CharCategory.NON_SPACING_MARK || c.category == CharCategory.COMBINING_SPACING_MARK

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
