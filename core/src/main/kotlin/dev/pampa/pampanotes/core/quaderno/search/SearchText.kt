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

  // Do not turn a pasted phrase, or half of its last emoji, into a different search.
  const val MAX_QUERY_LENGTH = 512

  fun normalizeQuery(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.length > MAX_QUERY_LENGTH) return ""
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
    var starts = IntArray(original.length.coerceAtLeast(16))
    var ends = IntArray(starts.size)
    val value = normalize(original, emit = { from, to, start, end ->
      if (to > starts.size) {
        val next = maxOf(to, starts.size * 2)
        starts = starts.copyOf(next)
        ends = ends.copyOf(next)
      }
      for (k in from until to) {
        starts[k] = start
        ends[k] = end
      }
    }, extend = { last, end -> ends[last] = end })
    if (starts.size == value.length) return Normalized(value, starts, ends)
    return Normalized(value, starts.copyOf(value.length), ends.copyOf(value.length))
  }

  /** Gli estremi interni a un grafema sono esclusi durante la compilazione. */
  internal class Compiled(val value: String, internal val offsets: SearchOffsets)

  internal class NormalizationLimit(val at: Int) : Exception()

  internal fun compile(original: String, limit: Int = Int.MAX_VALUE): Compiled {
    val offsets = SearchOffsets.Builder(original.length)
    val boundaries = Graphemes(original)
    val value = normalize(original, emit = { from, to, start, end ->
      if (to > limit) throw NormalizationLimit(start)
      val left = if (boundaries.isBoundary(start)) start else -1
      val right = if (boundaries.isBoundary(end)) end else -1
      for (k in from until to) {
        offsets.put(2 * k, left)
        offsets.put(2 * k + 1, right)
      }
    }, extend = { last, end ->
      offsets.put(2 * last + 1, if (boundaries.isBoundary(end)) end else -1)
    })
    return Compiled(value, offsets.finish(value.length))
  }

  /** Un solo passaggio per entrambe le rappresentazioni, senza array intermedi per l'indice. */
  private inline fun normalize(
    original: String,
    emit: (from: Int, to: Int, start: Int, end: Int) -> Unit,
    extend: (last: Int, end: Int) -> Unit,
  ): String {
    val chars = StringBuilder(original.length)
    scan(original, {}, { value, start, end ->
      val from = chars.length
      chars.append(value)
      emit(from, chars.length, start, end)
    }, { end -> extend(chars.length - 1, end) })
    return chars.toString()
  }

  /** Shared normalization for the persistent library and a single pass in the editor. */
  private inline fun scan(
    original: String,
    checkCancelled: () -> Unit,
    emit: (String, Int, Int) -> Unit,
    extend: (Int) -> Unit,
  ) {
    var symbols: FoldCache? = null
    var started = false
    var lastSpace = false
    var checkAt = 0
    var i = 0
    while (i < original.length) {
      if (i >= checkAt) {
        checkCancelled()
        checkAt = i + 8_192
      }
      val cp = original.codePointAt(i)
      val step = Character.charCount(cp)
      val end = i + step
      if (isSearchSpace(cp)) {
        if (started && !lastSpace) {
          emit(" ", i, end)
          lastSpace = true
        }
      } else {
        val value = if (cp < 256) Latin1.folded[cp] else {
          val cache = symbols ?: FoldCache().also { symbols = it }
          cache.fold(cp, original, i, step)
        }
        if (value.isNotEmpty()) {
          emit(value, i, end)
          started = true
          lastSpace = false
        } else if (started && Character.getType(cp) == Character.NON_SPACING_MARK.toInt()) {
          extend(end)
        }
      }
      i = end
    }
  }

  private object Latin1 {
    val folded = Array(256) { foldCodePoint(it.toChar().toString(), 0, 1) }
  }

  /**
   * Match in a potentially very long page. Keep only the most recent query-length
   * original positions. KMP permits overlapping candidates after an invalid grapheme
   * boundary and avoids rescanning a long prefix after every failed comparison.
   * Return false if the receiver asks us to stop at the result limit. What is [taken] does not count, and the next match
   * can begin inside it.
   */
  internal fun scanMatches(
    original: String,
    term: String,
    checkCancelled: () -> Unit,
    taken: (Int, Int) -> Boolean = { _, _ -> false },
    accept: (Int, Int) -> Boolean,
  ): Boolean {
    if (term.isEmpty()) return true
    val fallback = IntArray(term.length)
    for (i in 1 until term.length) {
      var common = fallback[i - 1]
      while (common > 0 && term[common] != term[i]) common = fallback[common - 1]
      if (term[common] == term[i]) common++
      fallback[i] = common
    }
    val starts = IntArray(term.length)
    val left = Graphemes(original)
    val right = Graphemes(original)
    var head = 0
    var matched = 0
    var pending = -1
    var until = 0
    var nextOffset = 0
    fun finish(): Boolean {
      if (pending < 0) return true
      val start = pending
      pending = -1
      if (!right.isBoundary(until) || taken(start, until)) return true
      nextOffset = until
      return accept(start, until)
    }
    scan(original, checkCancelled, { value, start, end ->
      // A following combining accent can still extend the previous word.
      if (pending >= 0 && !finish()) return false
      for (i in value.indices) {
        val unit = value[i]
        starts[head] = start
        if (++head == starts.size) head = 0
        while (matched > 0 && term[matched] != unit) matched = fallback[matched - 1]
        if (term[matched] == unit) matched++
        if (matched == term.length) {
          val first = starts[head]
          // A combining mark extends only the last normalized unit of a ligature,
          // exactly as in compile(). A partial ending must already be a boundary.
          if (pending < 0 && first >= nextOffset && left.isBoundary(first) &&
            (i == value.lastIndex || right.isBoundary(end))) {
            pending = first
            until = end
            // It ends inside a joined letter, where no accent can follow: the next one may begin in the same letter.
            if (i < value.lastIndex && !finish()) return false
          }
          matched = fallback[matched - 1]
        }
      }
    }, { end -> if (pending >= 0) until = end })
    return finish()
  }

  // Common mathematical symbols, CJK characters and emoji can recur thousands of times.
  // Cache a small set for this segment only. The original source never escapes the scan.
  private class FoldCache {
    private val codes = IntArray(64)
    private val values = arrayOfNulls<String>(64)
    fun fold(code: Int, source: String, start: Int, size: Int): String {
      val slot = code and 63
      if (codes[slot] == code) return checkNotNull(values[slot])
      val value = foldCodePoint(source, start, size)
      codes[slot] = code
      values[slot] = value
      return value
    }
  }

  private fun foldAscii(c: Char): Char = if (c in 'A'..'Z') c + 32 else c

  private fun foldCodePoint(source: String, start: Int, len: Int): String {
    if (len == 1 && source[start] < '\u0080') return foldAscii(source[start]).toString()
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

  internal fun isSearchSpace(cp: Int): Boolean =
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

  /** Scarta i tagli interni a un grafema e prova anche le occorrenze sovrapposte. */
  internal fun findRange(
    normalized: Compiled, normalizedTerm: String, allowedStart: (Int) -> Boolean = { true },
  ): IntRange? {
    if (normalizedTerm.isEmpty()) return null
    var cursor = 0
    while (true) {
      val hit = normalized.value.indexOf(normalizedTerm, cursor)
      if (hit < 0) return null
      val start = normalized.offsets[2 * hit]
      val end = normalized.offsets[2 * (hit + normalizedTerm.length) - 1]
      if (start >= 0 && end > start && allowedStart(start)) return start until end
      cursor = hit + 1
    }
  }

  fun isGraphemeBoundary(original: String, offset: Int): Boolean =
    offset in 0..original.length && Graphemes(original).isBoundary(offset)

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

  /** Use exactly the normalization of the final search, without allocating an offset map. */
  internal fun pdfFilter(text: String): PdfPageFilter {
    val filter = PdfPageFilter()
    var first = ' '
    var second = ' '
    var count = 0
    scan(text, {}, { value, _, _ ->
      for (unit in value) {
        if (count++ >= 2) filter.add(packTrigram(first, second, unit))
        first = second
        second = unit
      }
    }, { _ -> })
    return filter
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
    var winStart = safeStart - radiusBefore.coerceIn(0, safeStart)
    var winEnd = safeEnd + radiusAfter.coerceIn(0, original.length - safeEnd)
    // Avanza all'inizio della parola se possibile, senza superare matchStart.
    if (winStart > 0) {
      val space = original.indexOf(' ', winStart)
      if (space in winStart until safeStart && space - winStart <= 12) winStart = space + 1
    }
    if (winEnd < original.length) {
      val space = original.lastIndexOf(' ', (winEnd - 1).coerceAtLeast(safeEnd))
      if (space in safeEnd until winEnd && winEnd - space <= 12) winEnd = space
    }
    // Anche dopo il ritaglio alle parole, lascia fuori eventuali grafemi incompleti.
    val boundaries = Graphemes(original)
    if (!boundaries.isBoundary(winStart)) winStart = minOf(boundaries.right, safeStart)
    if (!boundaries.isBoundary(winEnd)) winEnd = maxOf(boundaries.left, safeEnd)
    val prefixEllipsis = winStart > 0
    val suffixEllipsis = winEnd < original.length
    val sb = StringBuilder(minOf(1024, winEnd - winStart) + 4)
    if (prefixEllipsis) sb.append('…')
    var hiStart = -1
    var hiEnd = -1
    var lastSpace = false
    var i = winStart
    while (i < winEnd) {
      if (sb.length >= 1_024) {
        // A single cluster can contain hundreds of thousands of combining marks.
        // Keep the address of the full match, but never copy that into a list row.
        val cut = Graphemes(original)
        if (!cut.isBoundary(i)) {
          val keep = (sb.length - (i - cut.left)).coerceAtLeast(if (prefixEllipsis) 1 else 0)
          sb.setLength(keep)
        }
        if (!suffixEllipsis) sb.append('…')
        break
      }
      if (i == safeStart && hiStart < 0) hiStart = sb.length
      val c = original[i]
      if (isSearchSpace(c.code)) {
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
}
