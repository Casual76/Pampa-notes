package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.ParagraphList
import dev.pampa.pampanotes.core.quaderno.model.TextStyle
import dev.pampa.pampanotes.core.quaderno.model.isBookmarked
import dev.pampa.pampanotes.core.quaderno.model.pageBookmarkLabel

/**
 * N6b · Voce dell'indice del documento estratta dai titoli/sottotitoli/intestazioni di ogni pagina.
 * [level]: `1` = Titolo (H1), `2` = Sottotitolo (H2), `3` = Intestazione in grassetto (H3).
 */
data class OutlineItem(
  val pageIndex: Int,
  val pageId: String,
  val offset: Int,
  val endOffset: Int,
  val level: Int,
  val title: String,
)

/** Lotto E · Pagina contrassegnata da segnalibro (`page.bookmark`). */
data class PageBookmarkEntry(
  val pageIndex: Int,
  val pageId: String,
  val label: String?,
)

/** Lotto E · Riepilogo dei nastri di studio presenti su una pagina. */
data class TapePageEntry(
  val pageIndex: Int,
  val pageId: String,
  val tapeCount: Int,
)

/** Lotto E · Segnalibro vocale nel navigatore unificato del documento. */
data class VoiceBookmarkEntry(
  val recordingId: String,
  val recordingTitle: String,
  val bookmarkId: String,
  val label: String,
  val partId: String,
  val timeMs: Long,
)

/** Lotto E · Indice unificato del documento (titoli H1–H3, pagine con segnalibro, nastri studio e segnalibri vocali). */
data class DocumentNavigator(
  val headings: List<OutlineItem> = emptyList(),
  val pageBookmarks: List<PageBookmarkEntry> = emptyList(),
  val tapePages: List<TapePageEntry> = emptyList(),
  val voiceBookmarks: List<VoiceBookmarkEntry> = emptyList(),
) {
  val isEmpty: Boolean
    get() = headings.isEmpty() && pageBookmarks.isEmpty() && tapePages.isEmpty() && voiceBookmarks.isEmpty()
}

/**
 * N6b · Estrae in modo deterministico l'indice strutturato (H1/H2/H3) di un [NotebookDocument] leggendo gli stili del
 * testo già presenti nel contratto PN v2 (`TextPreset.TITLE`, `TextPreset.SUBTITLE`, titoli brevi in grassetto).
 */
object DocumentOutline {
  const val DEFAULT_MAX_ITEMS = 2_000
  private const val MAX_TITLE_CHARS = 120
  private const val MAX_H3_CHARS = 80
  private const val H1_MIN_SIZE = 44f
  private const val H2_MIN_SIZE = 33f

  fun extract(document: NotebookDocument, maxItems: Int = DEFAULT_MAX_ITEMS): List<OutlineItem> {
    if (maxItems <= 0) return emptyList()
    val result = ArrayList<OutlineItem>()
    for ((pageIndex, page) in document.pages.withIndex()) {
      extractPage(page, pageIndex, maxItems, result)
      if (result.size >= maxItems) break
    }
    return result
  }

  /** Lotto E · Estrae l'indice unificato (titoli, segnalibri pagina, nastri studio, segnalibri vocali). */
  fun extractNavigator(document: NotebookDocument, maxHeadings: Int = DEFAULT_MAX_ITEMS): DocumentNavigator {
    val headings = extract(document, maxHeadings)
    val pageBookmarks = ArrayList<PageBookmarkEntry>()
    val tapePages = ArrayList<TapePageEntry>()
    for ((index, page) in document.pages.withIndex()) {
      if (page.isBookmarked) {
        pageBookmarks += PageBookmarkEntry(index, page.id, page.pageBookmarkLabel)
      }
      val tapes = page.strokes.count { it.brush == Brush.TAPE }
      if (tapes > 0) {
        tapePages += TapePageEntry(index, page.id, tapes)
      }
    }
    val voiceBookmarks = ArrayList<VoiceBookmarkEntry>()
    for (rec in document.recordings) {
      for (bm in rec.bookmarks) {
        voiceBookmarks += VoiceBookmarkEntry(
          recordingId = rec.id,
          recordingTitle = rec.title,
          bookmarkId = bm.id,
          label = bm.label,
          partId = bm.audio.partId,
          timeMs = bm.audio.startMs,
        )
      }
    }
    return DocumentNavigator(
      headings = headings,
      pageBookmarks = pageBookmarks,
      tapePages = tapePages,
      voiceBookmarks = voiceBookmarks,
    )
  }

  private fun extractPage(page: NotePage, pageIndex: Int, maxItems: Int, out: MutableList<OutlineItem>) {
    if (out.size >= maxItems) return
    val text = page.text
    val raw = text.value
    if (raw.isBlank() || text.spans.isEmpty()) return
    // HIGH #3 · Normalizza span non ordinati o sovrapposti (es. importati) prima della ricerca binaria.
    val spans = normalizeSpans(text.spans, raw.length)

    val anchorOffsets = HashSet<Int>(text.figures.size + text.tables.size)
    for (fig in text.figures) anchorOffsets += fig.offset
    for (tbl in text.tables) anchorOffsets += tbl.offset

    val paragraphsByStart = HashMap<Int, dev.pampa.pampanotes.core.quaderno.model.ParagraphSpan>(text.paragraphs.size * 2)
    for (p in text.paragraphs) paragraphsByStart[p.start] = p

    var lineStart = 0
    val len = raw.length
    while (lineStart < len && out.size < maxItems) {
      val nl = raw.indexOf('\n', lineStart)
      val lineEnd = if (nl < 0) len else nl
      if (lineStart !in anchorOffsets && lineEnd > lineStart) {
        var trimStart = lineStart
        while (trimStart < lineEnd && (raw[trimStart].isWhitespace() || raw[trimStart] == '\uFFFC')) trimStart++
        var trimEnd = lineEnd
        while (trimEnd > trimStart && (raw[trimEnd - 1].isWhitespace() || raw[trimEnd - 1] == '\uFFFC')) trimEnd--
        if (trimEnd > trimStart) {
          val paragraph = paragraphsByStart[lineStart]
          val level = classifyLine(raw, trimStart, trimEnd, spans, paragraph)
          if (level != null) {
            val cleaned = cleanTitle(raw.substring(trimStart, trimEnd))
            if (cleaned.isNotEmpty()) {
              out += OutlineItem(
                pageIndex = pageIndex,
                pageId = page.id,
                offset = trimStart,
                endOffset = trimEnd,
                level = level,
                title = cleaned,
              )
              if (out.size >= maxItems) return
            }
          }
        }
      }
      if (nl < 0) break
      lineStart = nl + 1
    }
  }

  private fun normalizeSpans(
    spans: List<dev.pampa.pampanotes.core.quaderno.model.TextSpan>,
    length: Int,
  ): List<dev.pampa.pampanotes.core.quaderno.model.TextSpan> {
    if (spans.size <= 1) return spans
    var clean = true
    for (i in 1 until spans.size) {
      if (spans[i - 1].end > spans[i].start) {
        clean = false
        break
      }
    }
    if (clean) return spans
    val cuts = java.util.TreeSet<Int>()
    for (s in spans) {
      val a = s.start.coerceIn(0, length)
      val b = s.end.coerceIn(0, length)
      if (a < b) {
        cuts += a
        cuts += b
      }
    }
    val points = cuts.toIntArray()
    if (points.size < 2) return emptyList()
    val merged = ArrayList<dev.pampa.pampanotes.core.quaderno.model.TextSpan>(points.size)
    for (i in 0 until points.size - 1) {
      val a = points[i]
      val b = points[i + 1]
      var style: TextStyle? = null
      for (s in spans) {
        if (s.start <= a && s.end >= b) {
          style = if (style == null) s.style else mergeStyle(style, s.style)
        }
      }
      if (style != null) merged += dev.pampa.pampanotes.core.quaderno.model.TextSpan(a, b, style)
    }
    return merged
  }

  private fun mergeStyle(base: TextStyle, overlay: TextStyle): TextStyle = TextStyle(
    bold = base.bold || overlay.bold,
    italic = base.italic || overlay.italic,
    underline = base.underline || overlay.underline,
    strike = base.strike || overlay.strike,
    fontSize = overlay.fontSize ?: base.fontSize,
    color = overlay.color ?: base.color,
    highlight = overlay.highlight ?: base.highlight,
    script = if (overlay.script != dev.pampa.pampanotes.core.quaderno.model.TextScript.NORMAL) overlay.script else base.script,
    font = overlay.font ?: base.font,
  )

  private fun classifyLine(
    raw: String,
    start: Int,
    end: Int,
    spans: List<dev.pampa.pampanotes.core.quaderno.model.TextSpan>,
    paragraph: dev.pampa.pampanotes.core.quaderno.model.ParagraphSpan?,
  ): Int? {
    var nonWs = 0
    var h1Chars = 0
    var h2Chars = 0
    var boldChars = 0
    var boldLargeChars = 0

    for (i in start until end) {
      val ch = raw[i]
      if (ch.isWhitespace() || ch == '\uFFFC') continue
      nonWs++
      val style = styleAt(spans, i)
      val size = style?.fontSize ?: BODY_SIZE
      val bold = style?.bold == true
      when {
        size >= H1_MIN_SIZE -> h1Chars++
        size >= H2_MIN_SIZE -> h2Chars++
        bold && size > BODY_SIZE -> boldLargeChars++
        bold && size >= BODY_SIZE -> boldChars++
      }
    }
    if (nonWs == 0) return null
    val threshold = (nonWs * 7 + 9) / 10 // >= 70% of visible characters

    if (h1Chars >= threshold) return 1
    if (h1Chars + h2Chars >= threshold) return 2

    val isListOrQuote = paragraph != null && (paragraph.style.list != ParagraphList.NONE || paragraph.style.quote)
    if (!isListOrQuote) {
      if (h1Chars + h2Chars + boldLargeChars >= threshold) return 3
      if (end - start <= MAX_H3_CHARS && h1Chars + h2Chars + boldLargeChars + boldChars >= threshold) return 3
    }
    return null
  }

  private fun styleAt(spans: List<dev.pampa.pampanotes.core.quaderno.model.TextSpan>, offset: Int): TextStyle? {
    // Spans are sorted & non-overlapping in valid PageText; binary search keeps extraction O(N log S).
    var low = 0
    var high = spans.size - 1
    while (low <= high) {
      val mid = (low + high) ushr 1
      val span = spans[mid]
      when {
        offset < span.start -> high = mid - 1
        offset >= span.end -> low = mid + 1
        else -> return span.style
      }
    }
    return null
  }

  /** HIGH #2 · Collassa spazi e tronca a [MAX_TITLE_CHARS] senza mai spezzare coppie surrogate UTF-16 né troncare falsamente. */
  private fun cleanTitle(text: String): String {
    val sb = StringBuilder(minOf(text.length, MAX_TITLE_CHARS + 2))
    var prevSpace = false
    var truncated = false
    var i = 0
    while (i < text.length) {
      val ch = text[i]
      if (ch == '\uFFFC') {
        i++
        continue
      }
      if (ch.isWhitespace()) {
        if (sb.isNotEmpty() && !prevSpace) prevSpace = true
        i++
        continue
      }
      val isPair = ch.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()
      val unitLen = if (isPair) 2 else 1
      val extraSpace = if (prevSpace) 1 else 0
      if (sb.length + extraSpace + unitLen > MAX_TITLE_CHARS) {
        truncated = true
        break
      }
      if (prevSpace) {
        sb.append(' ')
        prevSpace = false
      }
      sb.append(ch)
      if (isPair) sb.append(text[i + 1])
      i += unitLen
    }
    if (!truncated) return sb.toString()
    while (sb.length >= MAX_TITLE_CHARS) {
      val lastIdx = sb.length - 1
      if (lastIdx > 0 && sb[lastIdx].isLowSurrogate() && sb[lastIdx - 1].isHighSurrogate()) {
        sb.delete(lastIdx - 1, sb.length)
      } else {
        sb.deleteCharAt(lastIdx)
      }
    }
    val trimmed = sb.toString().trimEnd { it.isWhitespace() || it.isHighSurrogate() }
    return "$trimmed…"
  }
}
