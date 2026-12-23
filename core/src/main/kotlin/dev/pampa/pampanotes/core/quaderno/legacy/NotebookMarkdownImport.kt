package dev.pampa.pampanotes.core.quaderno.legacy

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.text.TextPreset
import java.security.MessageDigest

enum class MarkdownImportWarning {
  AMBIGUOUS_INLINE_SYNTAX,
  TABLE_CLAMPED,
  TRUNCATED_LARGE_INPUT,
}

data class PreparedMarkdownImport(
  val document: NotebookDocument,
  val originalBytes: ByteArray?,
  val originalAsset: Asset?,
  val warnings: Set<MarkdownImportWarning>,
)

/**
 * Q11 (`DOCUMENTO.md` §5, T19) · Importatore Markdown sicuro verso `NotebookDocument` PN v2:
 * - Converte titoli H1–H3 (`TextPreset.TITLE`/`SUBTITLE`/`HEADING_3`), elenchi puntati/numerati/checklist con rientri,
 *   citazioni (`>`), tabelle GFM (`TextTable` ancorate a `\n`), blocchi di codice e stili inline
 *   (`**grassetto**`, `*corsivo*`, `~~barrato~~`, `` `mono` ``) con regole di flanking sicure così formule o
 *   identificatori (es. `a*b*c`, `foo_bar_baz`) non vengono mai alterati.
 * - Qualsiasi sintassi ambigua o non bilanciata resta testo letterale con warning esplicito.
 * - Conserva il Markdown sorgente UTF-8 esatto in `document.originals` (`text/markdown`) in modo non distruttivo.
 */
object NotebookMarkdownImport {
  private const val MAX_INPUT_CHARS = 512_000

  fun parse(
    markdown: String,
    title: String? = null,
    folderId: String = NoteInfo.ROOT,
    preserveOriginal: Boolean = true,
    rawOriginalBytes: ByteArray? = null,
  ): PreparedMarkdownImport {
    val warnings = linkedSetOf<MarkdownImportWarning>()
    val cleanRaw = sanitizeUtf16(markdown.removePrefix("\uFEFF")).replace("\r\n", "\n").replace('\r', '\n')
    val bounded = if (cleanRaw.length > MAX_INPUT_CHARS) {
      warnings += MarkdownImportWarning.TRUNCATED_LARGE_INPUT
      cleanRaw.take(MAX_INPUT_CHARS).trimEnd { it.isHighSurrogate() }
    } else cleanRaw

    // H6 / M1 · Conserva i byte esatti della sorgente (SHA-256 1:1) ed evita Asset da 0 byte su file vuoti o solo BOM.
    val candidateOriginalBytes = if (!preserveOriginal) null else rawOriginalBytes ?: bounded.encodeToByteArray()
    val originalBytes = candidateOriginalBytes?.takeIf { it.isNotEmpty() }
    val originalAsset = originalBytes?.let { bytes ->
      val sha = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
      Asset(sha256 = sha, bytes = bytes.size.toLong(), mime = "text/markdown")
    }

    val lines = bounded.split('\n')
    val fallbackTitle = title?.let(::sanitizeUtf16)?.trim()?.take(2048)?.trimEnd { it.isHighSurrogate() }.orEmpty()
    var headingTitle = ""
    val sb = StringBuilder()
    val spans = mutableListOf<TextSpan>()
    val paragraphs = mutableListOf<ParagraphSpan>()
    val tables = mutableListOf<TextTable>()

    var i = 0
    var inFence = false
    var fenceChar = '`'
    var fenceLen = 3
    var firstLineUsedAsTitle = false

    while (i < lines.size) {
      val line = lines[i]
      val trimmed = line.trimStart()

      // Gestione blocchi di codice ``` o ~~~
      if (!inFence && (trimmed.startsWith("```") || trimmed.startsWith("~~~"))) {
        val ch = trimmed[0]
        val run = trimmed.takeWhile { it == ch }.length
        if (run >= 3) {
          inFence = true
          fenceChar = ch
          fenceLen = run
          i++
          continue
        }
      } else if (inFence) {
        var closeRun = 0
        while (closeRun < trimmed.length && trimmed[closeRun] == fenceChar) closeRun++
        var onlyTrailingWs = closeRun >= fenceLen
        if (onlyTrailingWs) {
          for (k in closeRun until trimmed.length) {
            if (trimmed[k] != ' ' && trimmed[k] != '\t') {
              onlyTrailingWs = false
              break
            }
          }
        }
        if (onlyTrailingWs) {
          inFence = false
          i++
          continue
        }
      }

      if (inFence) {
        val lineStart = sb.length
        sb.append(line)
        if (line.isNotEmpty()) {
          spans += TextSpan(lineStart, sb.length, TextStyle(font = TextFont.MONOSPACE.id))
        }
        sb.append('\n')
        i++
        continue
      }

      // Tabella GFM: riga con `|` seguita da separatore `| --- |`
      if (i + 1 < lines.size && isTableRow(line) && isTableSeparator(lines[i + 1])) {
        val tableRows = mutableListOf<List<String>>()
        tableRows += splitTableCells(line)
        i += 2
        while (i < lines.size && isTableRow(lines[i]) && lines[i].isNotBlank()) {
          tableRows += splitTableCells(lines[i])
          i++
        }
        // Lotto BL · A table which is too long goes on in another one, under the same header. One which is too wide, or
        // with too much in a cell, stays as text. Nothing of it is left out.
        val pieces = if (tableRows.size <= TextTable.MAX_ROWS) listOf(tableRows)
          else tableRows.drop(1).chunked(TextTable.MAX_ROWS - 1).map { listOf(tableRows.first()) + it }
        val cells = { rows: List<List<String>> -> rows.flatten().map { it.replace("<br>", "\n", ignoreCase = true).length } }
        val fits = tableRows.none { it.size > TextTable.MAX_COLS } && pieces.all { rows ->
          cells(rows).let { sizes -> sizes.all { it <= TextTable.MAX_CELL_CHARS } && sizes.sumOf(Int::toLong) <= TextTable.MAX_TABLE_CHARS }
        }
        if (pieces.size > 1 || !fits) warnings += MarkdownImportWarning.TABLE_CLAMPED
        if (fits && tables.size + pieces.size <= TextTable.MAX_TABLES_PER_PAGE) for (rows in pieces) {
          val maxCols = rows.maxOf { it.size }.coerceIn(1, TextTable.MAX_COLS)
          // H6 · Rispetta rigorosamente MAX_CELL_CHARS e il budget complessivo MAX_TABLE_CHARS.
          var remainingTableChars = TextTable.MAX_TABLE_CHARS
          val normalizedRows = rows.map { row ->
            List(maxCols) { c ->
              val rawCell = row.getOrElse(c) { "" }.replace("<br>", "\n", ignoreCase = true)
              val allowed = minOf(TextTable.MAX_CELL_CHARS.toLong(), remainingTableChars).toInt().coerceAtLeast(0)
              val clamped = if (rawCell.length > allowed) {
                warnings += MarkdownImportWarning.TABLE_CLAMPED
                rawCell.take(allowed).trimEnd { it.isHighSurrogate() }
              } else rawCell
              remainingTableChars = (remainingTableChars - clamped.length).coerceAtLeast(0)
              clamped
            }
          }
          if (sb.isNotEmpty() && sb.last() != '\n') sb.append('\n')
          val anchorOffset = sb.length
          sb.append('\n')
          tables += TextTable(offset = anchorOffset, rows = normalizedRows, headerRow = true)
        } else {
          // M1 · Oltre MAX_TABLES_PER_PAGE preserva il contenuto come testo semplice invece di perderlo.
          warnings += MarkdownImportWarning.TABLE_CLAMPED
          if (sb.isNotEmpty() && sb.last() != '\n') sb.append('\n')
          for (row in tableRows) {
            appendInline(row.joinToString(" | "), sb, spans, warnings, baseStyle = TextStyle())
            sb.append('\n')
          }
        }
        continue
      }

      // Titoli H1–H3
      val headingMatch = HEADING_REGEX.matchEntire(trimmed)
      if (headingMatch != null) {
        val level = headingMatch.groupValues[1].length
        val content = headingMatch.groupValues[2].trim()
        val preset = when (level) {
          1 -> TextPreset.TITLE
          2 -> TextPreset.SUBTITLE
          else -> TextPreset.HEADING_3
        }
        val lineStart = sb.length
        appendInline(content, sb, spans, warnings, baseStyle = TextStyle(bold = preset.bold, fontSize = preset.size))
        if (level == 1 && !firstLineUsedAsTitle) {
          headingTitle = sb.substring(lineStart, sb.length).trim().take(2048).trimEnd { it.isHighSurrogate() }
          firstLineUsedAsTitle = true
        }
        sb.append('\n')
        i++
        continue
      }

      // Riga orizzontale `---` / `***` -> separatore bianco pulito
      if (HR_REGEX.matches(trimmed)) {
        if (sb.isNotEmpty() && !sb.endsWith("\n\n")) sb.append('\n')
        i++
        continue
      }

      // Citazioni, rientri, checklist ed elenchi puntati/numerati
      val lineStart = sb.length
      var rest = line
      var quote = false
      if (rest.trimStart().startsWith(">")) {
        quote = true
        rest = rest.trimStart().removePrefix(">").let { if (it.startsWith(' ')) it.substring(1) else it }
      }
      val leadingSpaces = rest.takeWhile { it == ' ' || it == '\t' }.sumOf { if (it == '\t') 2 else 1 }
      val indent = (leadingSpaces / 2).coerceIn(0, ParagraphStyle.MAX_INDENT)
      val body = rest.trimStart()

      var listKind = ParagraphList.NONE
      var checked = false
      var content = body

      when {
        CHECKLIST_REGEX.matches(body) -> {
          val m = CHECKLIST_REGEX.matchEntire(body)!!
          listKind = ParagraphList.CHECKLIST
          checked = m.groupValues[1].equals("x", ignoreCase = true)
          content = m.groupValues[2]
        }
        BULLET_REGEX.matches(body) -> {
          val m = BULLET_REGEX.matchEntire(body)!!
          listKind = ParagraphList.BULLET
          content = m.groupValues[1]
        }
        NUMBERED_REGEX.matches(body) -> {
          val m = NUMBERED_REGEX.matchEntire(body)!!
          listKind = ParagraphList.NUMBERED
          content = m.groupValues[2]
        }
      }

      val pStyle = ParagraphStyle(indent = indent, list = listKind, checked = checked, quote = quote)
      if (pStyle != ParagraphStyle()) {
        paragraphs += ParagraphSpan(start = lineStart, style = pStyle)
      }
      if (content.isNotEmpty()) {
        appendInline(content, sb, spans, warnings, baseStyle = TextStyle())
      }
      sb.append('\n')
      i++
    }

    // Rimuove eventuali newline finali superflui solo se non sono ancore di tabella.
    val tableOffsets = tables.mapTo(hashSetOf()) { it.offset }
    while (sb.length > 0 && sb.last() == '\n' && (sb.length - 1) !in tableOffsets && paragraphs.none { it.start >= sb.length }) {
      sb.setLength(sb.length - 1)
    }

    val finalText = sb.toString()
    val validSpans = spans
      .filter { it.start < it.end && it.end <= finalText.length && it.style != TextStyle() }
      .sortedBy { it.start }
    val validParagraphs = paragraphs
      .filter { it.start <= finalText.length }
      .distinctBy { it.start }
      .sortedBy { it.start }

    val page = NotePage(
      text = PageText(
        value = finalText,
        spans = validSpans,
        paragraphs = validParagraphs,
        tables = tables,
      ),
    )
    val doc = NotebookDocument(
      info = NoteInfo(title = headingTitle.ifEmpty { fallbackTitle }, folderId = folderId),
      pages = listOf(page),
      originals = listOfNotNull(originalAsset),
    )
    doc.validate()
    return PreparedMarkdownImport(doc, originalBytes, originalAsset, warnings)
  }

  private fun appendInline(
    raw: String,
    sb: StringBuilder,
    spans: MutableList<TextSpan>,
    warnings: MutableSet<MarkdownImportWarning>,
    baseStyle: TextStyle,
  ) {
    val startBase = sb.length
    var i = 0
    // M1 · Short-circuit O(N) per delimitatori senza chiusura su righe lunghe.
    var noBoldItalic = false
    var noBold = false
    var noStrike = false
    var noItalic = false
    var noLinkBracket = false
    var noLinkParen = false
    val failedCodeLengths = hashSetOf<Int>()
    while (i < raw.length) {
      // Backslash escape `\*`, `\_`, `` \` ``, `\[`, `\]`, `\\`
      if (raw[i] == '\\' && i + 1 < raw.length && raw[i + 1] in "\\`*_~[]()<>#|") {
        appendStyled(sb, spans, raw[i + 1].toString(), baseStyle)
        i += 2
        continue
      }
      // Inline code `` `...` `` (O(N), nessuna allocazione `drop(i)` e salto intero run su mancata chiusura)
      if (raw[i] == '`') {
        var runEnd = i
        while (runEnd < raw.length && raw[runEnd] == '`') runEnd++
        val runLen = runEnd - i
        if (runLen !in failedCodeLengths && runEnd + runLen <= raw.length) {
          val fence = "`".repeat(runLen)
          val close = raw.indexOf(fence, runEnd)
          if (close > runEnd) {
            var code = raw.substring(runEnd, close)
            if (code.length >= 2 && code.startsWith(' ') && code.endsWith(' ') && code.any { it != ' ' }) {
              code = code.substring(1, code.length - 1)
            }
            appendStyled(sb, spans, code, baseStyle.copy(font = TextFont.MONOSPACE.id))
            i = close + runLen
            continue
          } else {
            failedCodeLengths += runLen
            warnings += MarkdownImportWarning.AMBIGUOUS_INLINE_SYNTAX
          }
        } else {
          warnings += MarkdownImportWarning.AMBIGUOUS_INLINE_SYNTAX
        }
        appendStyled(sb, spans, raw.substring(i, runEnd), baseStyle)
        i = runEnd
        continue
      }
      // Bold + Italic `***...***` (compatibile con l'esportazione Markdown di Quaderno)
      if (!noBoldItalic && raw.startsWith("***", i) && isSafeOpen(raw, i)) {
        val close = findSafeClose(raw, "***", i + 3)
        if (close > i + 3) {
          val inner = unescapeInline(raw.substring(i + 3, close))
          appendStyled(sb, spans, inner, baseStyle.copy(bold = true, italic = true))
          i = close + 3
          continue
        } else {
          noBoldItalic = true
          warnings += MarkdownImportWarning.AMBIGUOUS_INLINE_SYNTAX
        }
      }
      // Bold `**...**`
      if (!noBold && raw.startsWith("**", i) && isSafeOpen(raw, i)) {
        val close = findSafeClose(raw, "**", i + 2)
        if (close > i + 2) {
          val inner = unescapeInline(raw.substring(i + 2, close))
          appendStyled(sb, spans, inner, baseStyle.copy(bold = true))
          i = close + 2
          continue
        } else {
          noBold = true
          warnings += MarkdownImportWarning.AMBIGUOUS_INLINE_SYNTAX
        }
      }
      // Strikethrough `~~...~~`
      if (!noStrike && raw.startsWith("~~", i) && isSafeOpen(raw, i)) {
        val close = findSafeClose(raw, "~~", i + 2)
        if (close > i + 2) {
          val inner = unescapeInline(raw.substring(i + 2, close))
          appendStyled(sb, spans, inner, baseStyle.copy(strike = true))
          i = close + 2
          continue
        } else {
          noStrike = true
          warnings += MarkdownImportWarning.AMBIGUOUS_INLINE_SYNTAX
        }
      }
      // Italic `*...*` (solo se non in mezzo a parole/formule come `a*b*c`!)
      if (!noItalic && raw[i] == '*' && !raw.startsWith("**", i) && isSafeOpen(raw, i)) {
        val close = findSafeClose(raw, "*", i + 1)
        if (close > i + 1) {
          val inner = unescapeInline(raw.substring(i + 1, close))
          appendStyled(sb, spans, inner, baseStyle.copy(italic = true))
          i = close + 1
          continue
        } else {
          noItalic = true
          warnings += MarkdownImportWarning.AMBIGUOUS_INLINE_SYNTAX
        }
      }
      // Link `[label](https://...)` -> testo leggibile con URL sicuro (mai perde il link, O(N) su `[` non chiusi!)
      if (!noLinkBracket && !noLinkParen && raw[i] == '[') {
        val closeBracket = raw.indexOf("](", i + 1)
        if (closeBracket < 0) {
          noLinkBracket = true
        } else if (closeBracket > i + 1) {
          val closeParen = raw.indexOf(')', closeBracket + 2)
          if (closeParen < 0) {
            noLinkParen = true
          } else if (closeParen > closeBracket + 2) {
            val label = raw.substring(i + 1, closeBracket)
            val url = raw.substring(closeBracket + 2, closeParen).trim()
            if (url.startsWith("https://") || url.startsWith("http://")) {
              val textOut = if (label == url) url else "$label ($url)"
              appendStyled(sb, spans, textOut, baseStyle)
              i = closeParen + 1
              continue
            }
          }
        }
      }
      // Carattere ordinario (preserva coppie di surrogati UTF-16 intatte)
      if (raw[i].isHighSurrogate() && i + 1 < raw.length && raw[i + 1].isLowSurrogate()) {
        appendStyled(sb, spans, raw.substring(i, i + 2), baseStyle)
        i += 2
      } else {
        appendStyled(sb, spans, raw[i].toString(), baseStyle)
        i++
      }
    }
    // Se baseStyle è non banale e non c'era testo, nessun span vuoto.
    if (sb.length == startBase) return
  }

  private fun unescapeInline(text: String): String {
    if ('\\' !in text) return text
    val out = StringBuilder(text.length)
    var idx = 0
    while (idx < text.length) {
      if (text[idx] == '\\' && idx + 1 < text.length && text[idx + 1] in "\\`*_~[]()<>#|") {
        out.append(text[idx + 1])
        idx += 2
      } else {
        out.append(text[idx])
        idx++
      }
    }
    return out.toString()
  }

  private fun sanitizeUtf16(input: String): String {
    var needsFix = false
    var i = 0
    while (i < input.length) {
      val c = input[i]
      if (c.isHighSurrogate()) {
        if (i + 1 >= input.length || !input[i + 1].isLowSurrogate()) { needsFix = true; break }
        i += 2
      } else if (c.isLowSurrogate()) {
        needsFix = true; break
      } else {
        i++
      }
    }
    if (!needsFix) return input
    val out = StringBuilder(input.length)
    i = 0
    while (i < input.length) {
      val c = input[i]
      if (c.isHighSurrogate()) {
        if (i + 1 < input.length && input[i + 1].isLowSurrogate()) {
          out.append(c).append(input[i + 1])
          i += 2
        } else {
          out.append('\uFFFD')
          i++
        }
      } else if (c.isLowSurrogate()) {
        out.append('\uFFFD')
        i++
      } else {
        out.append(c)
        i++
      }
    }
    return out.toString()
  }

  private fun appendStyled(
    sb: StringBuilder,
    spans: MutableList<TextSpan>,
    piece: String,
    style: TextStyle,
  ) {
    if (piece.isEmpty()) return
    val start = sb.length
    sb.append(piece)
    val end = sb.length
    if (style != TextStyle()) {
      val prev = spans.lastOrNull()
      if (prev != null && prev.end == start && prev.style == style) {
        spans[spans.lastIndex] = prev.copy(end = end)
      } else {
        spans += TextSpan(start, end, style)
      }
    }
  }

  private fun isSafeOpen(raw: String, index: Int): Boolean {
    val prev = raw.getOrNull(index - 1)
    return prev == null || !prev.isLetterOrDigit()
  }

  private fun findSafeClose(raw: String, delim: String, from: Int): Int {
    var pos = raw.indexOf(delim, from)
    while (pos > from) {
      val before = raw.getOrNull(pos - 1)
      val after = raw.getOrNull(pos + delim.length)
      if (before != null && !before.isWhitespace() && (after == null || !after.isLetterOrDigit())) {
        return pos
      }
      pos = raw.indexOf(delim, pos + 1)
    }
    return -1
  }

  private fun isTableRow(line: String): Boolean {
    val t = line.trim()
    return t.contains('|') && t.count { it == '|' } >= 2
  }

  private fun isTableSeparator(line: String): Boolean {
    val cells = splitTableCells(line)
    if (cells.isEmpty()) return false
    return cells.all { cell ->
      val c = cell.trim()
      c.length >= 3 && c.all { it == '-' || it == ':' } && c.count { it == '-' } >= 3
    }
  }

  private fun splitTableCells(line: String): List<String> {
    var t = line.trim()
    if (t.startsWith('|')) t = t.substring(1)
    if (t.endsWith('|') && !t.endsWith("\\|")) t = t.substring(0, t.length - 1)
    val cells = mutableListOf<String>()
    val cur = StringBuilder()
    var i = 0
    while (i < t.length) {
      if (t[i] == '\\' && i + 1 < t.length && (t[i + 1] == '|' || t[i + 1] == '\\')) {
        cur.append(t[i + 1])
        i += 2
      } else if (t[i] == '|') {
        cells += cur.toString().trim()
        cur.setLength(0)
        i++
      } else {
        cur.append(t[i])
        i++
      }
    }
    cells += cur.toString().trim()
    return cells
  }

  private val HEADING_REGEX = Regex("^(#{1,3})\\s+(.+)$")
  private val HR_REGEX = Regex("^([-*_])(?:\\s*\\1){2,}\\s*$")
  private val CHECKLIST_REGEX = Regex("^[-*+]\\s+\\[([ xX])]\\s*(.*)$")
  private val BULLET_REGEX = Regex("^[-*+]\\s+(.+)$")
  private val NUMBERED_REGEX = Regex("^(\\d+)[.)]\\s+(.+)$")
}
