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

  fun isDivision(c: Char) = c == DIVIDED || c == DIVIDED_RAW || c == SOFT_HYPHEN

  fun unwrap(text: String): String {
    val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    val longest = lines.maxOf { it.trim().length }
    val out = StringBuilder(text.length)
    var previous = 0
    for (line in lines) {
      if (out.isEmpty()) {
        out.append(line.trim())
        previous = out.length
        continue
      }
      val next = line.trim()
      val last = out.last()
      // The end of the paper, and not of a title: the line had no more room.
      val full = previous >= longest * FULL
      previous = next.length
      when {
        next.isEmpty() || last == '\n' -> out.append('\n').append(next)
        isDivision(last) && next.first().isLetter() -> out.append(next)
        last == '-' && out.getOrNull(out.length - 2)?.isLetter() == true && next.first().isLowerCase() -> {
          out.setLength(out.length - 1)
          out.append(next)
        }
        last !in SENTENCE_ENDS && (next.first().isLowerCase() || full && !ITEM.containsMatchIn(next)) -> out.append(' ').append(next)
        else -> out.append('\n').append(next)
      }
    }
    // Inside a line too: the page can put the two halves of the word one after the other, with no break between.
    for (i in out.indices.reversed()) if (isDivision(out[i])) out.deleteCharAt(i)
    return out.toString().replace(BLANK_LINES, "\n\n").trim()
  }

  private const val SENTENCE_ENDS = ".!?:;"
  private const val FULL = .7f
  /** «1.», «2)», «a)», «–», «•»: a sign of a list, which begins its own line. */
  private val ITEM = Regex("^(?:[0-9]{1,3}[.)]|[a-zA-Z][.)]|[^\\p{L}\\p{N}(\"«“'‘’])")
  private val BLANK_LINES = Regex("\n{3,}")
}
