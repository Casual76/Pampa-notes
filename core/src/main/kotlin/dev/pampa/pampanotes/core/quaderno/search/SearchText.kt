package dev.pampa.pampanotes.core.quaderno.search

import java.text.Normalizer
import java.util.Locale
import java.util.regex.Matcher
import java.util.regex.Pattern

/**
 * N5 · Normalizzazione senza accenti/maiuscole che conserva la corrispondenza esatta con gli indici UTF-16 del testo
 * originale, così gli estratti e il salto nell'editor evidenziano esattamente la parola reale (es. «gravita» -> «gravità»).
 */
object SearchText {
  data class Normalized(
    val value: String,
    /** Per ogni carattere in [value], indice UTF-16 di inizio nel testo originale. */
    val starts: IntArray,
    /** Per ogni carattere in [value], indice UTF-16 esclusivo di fine nel testo originale. */
    val ends: IntArray,
  )

  fun normalizeQuery(raw: String): String {
    val trimmed = raw.trim().take(512)
    if (trimmed.isEmpty()) return ""
    val out = StringBuilder(trimmed.length)
    var lastSpace = false
    var i = 0
    while (i < trimmed.length) {
      val cp = trimmed.codePointAt(i)
      val step = Character.charCount(cp)
      if (isSearchSpace(cp)) {
        if (out.isNotEmpty() && !lastSpace) {
          out.append(' ')
          lastSpace = true
        }
      } else {
        val folded = foldCodePoint(trimmed, i, step)
        if (folded.isNotEmpty()) {
          out.append(folded)
          lastSpace = false
        }
      }
      i += step
    }
    if (out.isNotEmpty() && out[out.length - 1] == ' ') out.setLength(out.length - 1)
    return out.toString()
  }

  fun queryWords(normalizedQuery: String): List<String> =
    if (normalizedQuery.isEmpty()) emptyList()
    else normalizedQuery.split(' ').filter { it.isNotEmpty() }.distinct()

  /** Normalizza il testo collassando spazi multipli e mantenendo gli intervalli UTF-16 nel testo originale. */
  fun normalizeWithMap(original: String): Normalized {
    if (original.isEmpty()) return Normalized("", IntArray(0), IntArray(0))
    val chars = StringBuilder(original.length)
    var starts = IntArray(original.length.coerceAtLeast(16))
    var ends = IntArray(original.length.coerceAtLeast(16))
    var size = 0

    fun ensureCapacity(needed: Int) {
      if (needed <= starts.size) return
      val next = maxOf(needed, starts.size * 2)
      starts = starts.copyOf(next)
      ends = ends.copyOf(next)
    }

    var lastSpace = false
    var i = 0
    while (i < original.length) {
      val cp = original.codePointAt(i)
      val step = Character.charCount(cp)
      val origEnd = i + step
      // M10 · Tratta anche NBSP (\u00A0, \u202F) e segnaposto inline immagini (\uFFFC) come separatori di parola.
      if (isSearchSpace(cp)) {
        if (size > 0 && !lastSpace) {
          ensureCapacity(size + 1)
          chars.append(' ')
          starts[size] = i
          ends[size] = origEnd
          size++
          lastSpace = true
        }
      } else {
        val folded = foldCodePoint(original, i, step)
        if (folded.isNotEmpty()) {
          ensureCapacity(size + folded.length)
          for (k in 0 until folded.length) {
            chars.append(folded[k])
            starts[size] = i
            ends[size] = origEnd
            size++
          }
          lastSpace = false
        } else if (size > 0 && Character.getType(cp) == Character.NON_SPACING_MARK.toInt()) {
          // Un segno diacritico combinante (es. a + \u0300) estende il range UTF-16 del carattere base precedente.
          ends[size - 1] = origEnd
        }
      }
      i = origEnd
    }
    return Normalized(chars.toString(), starts.copyOf(size), ends.copyOf(size))
  }

  private fun foldCodePoint(source: String, start: Int, len: Int): String {
    if (len == 1) {
      val c = source[start]
      if (c < '\u0080') {
        return if (c in 'A'..'Z') (c.code + 32).toChar().toString() else c.toString()
      }
    }
    val sub = source.substring(start, start + len)
    // M10 · NFKD scompone anche le legature tipografiche dei PDF (ﬁ -> fi, ﬂ -> fl, ﬀ -> ff).
    val nfkd = Normalizer.normalize(sub, Normalizer.Form.NFKD)
    val sb = StringBuilder(nfkd.length)
    var k = 0
    while (k < nfkd.length) {
      val cp = nfkd.codePointAt(k)
      val step = Character.charCount(cp)
      if (Character.getType(cp) != Character.NON_SPACING_MARK.toInt()) {
        sb.append(nfkd, k, k + step)
      }
      k += step
    }
    return sb.toString().lowercase(Locale.ROOT)
  }

  private fun isSearchSpace(cp: Int): Boolean =
    cp == 0xFFFC || Character.isWhitespace(cp) || Character.isSpaceChar(cp)

  /** Trova la prima occorrenza di [normalizedTerm] in [normalized] e restituisce l'intervallo UTF-16 originale. */
  fun findRange(normalized: Normalized, normalizedTerm: String): IntRange? {
    if (normalizedTerm.isEmpty() || normalized.value.length < normalizedTerm.length) return null
    val idx = normalized.value.indexOf(normalizedTerm)
    if (idx < 0) return null
    val endIdx = idx + normalizedTerm.length - 1
    val origStart = normalized.starts[idx]
    val origEnd = normalized.ends[endIdx]
    return origStart until origEnd
  }

  /** Estrae trigrammi distinti (3 char impacchettati in un Long) per il filtro rapido dell'indice invertito. */
  fun trigrams(normalized: String): LongArray {
    if (normalized.length < 3) return LongArray(0)
    val seen = HashSet<Long>(minOf(normalized.length, 4096))
    for (i in 0..normalized.length - 3) {
      val packed = packTrigram(normalized[i], normalized[i + 1], normalized[i + 2])
      seen.add(packed)
    }
    val out = LongArray(seen.size)
    var pos = 0
    for (t in seen) out[pos++] = t
    return out
  }

  fun packTrigram(a: Char, b: Char, c: Char): Long =
    (a.code.toLong() shl 32) or (b.code.toLong() shl 16) or c.code.toLong()

  /**
   * Costruisce un estratto leggibile su una riga intorno a `[matchStart, matchEnd)` in [original], evitando di spezzare
   * coppie surrogate UTF-16 e calcolando con precisione `highlightStart..highlightEnd` dentro lo snippet finale.
   */
  fun buildSnippet(
    original: String,
    matchStart: Int,
    matchEnd: Int,
    radiusBefore: Int = 36,
    radiusAfter: Int = 64,
  ): SearchSnippet {
    if (original.isEmpty()) return SearchSnippet("", 0, 0)
    val safeStart = matchStart.coerceIn(0, original.length)
    val safeEnd = matchEnd.coerceIn(safeStart, original.length)
    var winStart = (safeStart - radiusBefore).coerceAtLeast(0)
    var winEnd = (safeEnd + radiusAfter).coerceAtMost(original.length)
    if (winStart > 0 && winStart < original.length && original[winStart].isLowSurrogate()) winStart++
    // L5 · Evita che winStart cada su un segno diacritico combinante (che si attaccherebbe a «…»).
    while (winStart in 1 until safeStart && Character.getType(original.codePointAt(winStart)) == Character.NON_SPACING_MARK.toInt()) {
      winStart += Character.charCount(original.codePointAt(winStart))
    }
    if (winEnd > 0 && winEnd < original.length && original[winEnd].isLowSurrogate()) winEnd--
    // Avanza all'inizio della parola se possibile, senza superare matchStart.
    if (winStart > 0) {
      val space = original.indexOf(' ', winStart)
      if (space in winStart until safeStart && space - winStart <= 12) winStart = space + 1
    }
    if (winEnd < original.length) {
      val space = original.lastIndexOf(' ', (winEnd - 1).coerceAtLeast(safeEnd))
      if (space in safeEnd until winEnd && winEnd - space <= 12) winEnd = space
    }
    val prefixEllipsis = winStart > 0
    val suffixEllipsis = winEnd < original.length
    val sb = StringBuilder((winEnd - winStart) + 4)
    if (prefixEllipsis) sb.append('…')
    var hiStart = -1
    var hiEnd = -1
    var lastSpace = false
    var i = winStart
    while (i < winEnd) {
      if (i == safeStart && hiStart < 0) hiStart = sb.length
      val c = original[i]
      if (c == '\uFFFC' || c == '\n' || c == '\r' || c == '\t' || c == '\u2028' || c == '\u2029') {
        if (!lastSpace && sb.isNotEmpty()) {
          sb.append(' ')
          lastSpace = true
        }
      } else if (c.isISOControl()) {
        // Salta caratteri di controllo invisibili.
      } else {
        sb.append(c)
        lastSpace = (c == ' ')
      }
      i++
      if (i == safeEnd && hiEnd < 0) hiEnd = sb.length
    }
    if (hiStart < 0) hiStart = sb.length
    if (safeEnd == safeStart) hiEnd = hiStart
    if (hiEnd < 0) hiEnd = sb.length
    if (suffixEllipsis) sb.append('…')
    val finalText = sb.toString()
    val clampedStart = hiStart.coerceIn(0, finalText.length)
    val clampedEnd = hiEnd.coerceIn(clampedStart, finalText.length)
    return SearchSnippet(finalText, clampedStart, clampedEnd)
  }

  // Il BreakIterator di Java 17 separa fra loro anche le parti di un'emoji ZWJ.
  // Il Pattern è immutabile. Il Matcher rimane locale alla singola scansione.
  private val grapheme = Pattern.compile("\\X")

  /** Riceve posizioni non decrescenti. Tra due caratteri Latin-1 solo CR/LF può unire i lati. */
  internal class Graphemes(private val text: String) {
    private var matcher: Matcher? = null
    var left = 0
      private set
    var right = 0
      private set

    private fun simple(offset: Int): Boolean =
      text[offset - 1].code <= 255 && text[offset].code <= 255 &&
        (text[offset - 1] != '\r' || text[offset] != '\n')

    fun isBoundary(offset: Int): Boolean {
      if (offset == 0 || offset == text.length || simple(offset)) return true
      if (right < offset) {
        var scan = matcher
        if (scan == null) {
          // Per gli estratti vicini alla coda, parti dal confine certo più vicino a sinistra.
          var seed = offset - 1
          while (seed > 0 && !simple(seed)) seed--
          right = seed
          scan = grapheme.matcher(text).region(seed, text.length)
          matcher = scan
        } else if (offset - right > 8 && simple(offset - 1)) {
          // A run of ordinary characters has already been checked by the fast path.
          // Do not feed the entire run to ICU a second time for the next symbol.
          right = offset - 1
          scan.region(right, text.length)
        }
        while (right < offset) {
          left = right
          do {
            check(scan.find())
            right = scan.end()
          } while (IndicConjunct.continues(text, right) || EmojiSequence.continues(text, left, right))
        }
      }
      return right == offset
    }
  }
}
