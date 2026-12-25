package dev.pampa.pampanotes.core.quaderno.output

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.text.unflowed
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.TextLinks
import dev.pampa.pampanotes.core.quaderno.text.TextPreset
import dev.pampa.pampanotes.core.quaderno.text.paragraphsForLayout
import java.io.StringWriter
import java.io.Writer
import kotlin.math.abs

/**
 * Q8 (`LEZIONE.md` §3) · Esportazione pulita in Markdown (`.md`) di un [NotebookDocument]:
 * - Esporta solo il contenuto visibile corrente (mai `originals`, `draft`, cronologia, versioni trascrizione superate o note D54 bloccate).
 * - Conserva titoli (H1/H2/H3), stili inline (grassetto, corsivo, barrato, monospace), link sicuri, elenchi/checklist, citazioni e tabelle GFM.
 * - Rende espliciti con segnaposto leggibili gli elementi non testuali (sfondi PDF, immagini, grafia, nastri studio, registrazioni).
 */
object NotebookMarkdown {
  /** The words of the app which end up in the file: the core cannot read them from its resources. */
  data class Labels(
    val recordings: String = "Registrazioni",
    val recording: (Int) -> String = { "Registrazione $it" },
    val audioMissing: String = "audio non disponibile",
    val pdf: (Int) -> String = { "Sfondo PDF · pagina $it" },
    val image: String = "Immagine",
    val images: (Int) -> String = { "Immagini sul foglio: $it" },
    val missing: String = "non disponibile",
    val missingImages: (Int) -> String = { "$it non disponibili" },
    val ink: (Int) -> String = { "Appunti a mano libera · $it tratti" },
    val tape: (Int) -> String = { "Nastri di ripasso · $it" },
    /** Where the page can be seen as it is, when there is such a place. */
    val sheet: ((Int) -> String)? = null,
  )

  fun render(note: NotebookDocument, includeCurrentTranscript: Boolean = false, labels: Labels = Labels()): String =
    StringWriter().also { write(note, it, includeCurrentTranscript, labels) }.toString()

  fun write(note: NotebookDocument, output: Writer, includeCurrentTranscript: Boolean = false, labels: Labels = Labels()) {
    require(!note.info.locked && note.info.trashedAt == null) { "Nota non esportabile in Markdown" }
    note.validate()
    val sb = StringBuilder()
    val title = note.info.title.replace('\r', ' ').replace('\n', ' ').trim()
    if (title.isNotEmpty()) {
      sb.append("# ").append(escapeInline(title)).append("\n\n")
    }
    if (note.info.tags.isNotEmpty()) {
      val tags = note.info.tags.sorted().joinToString(" · ") { tag ->
        "#${escapeInline(tag.replace('\r', ' ').replace('\n', ' ').trim())}"
      }
      sb.append("_").append(tags).append("_\n\n")
    }

    writePages(sb, note, labels)

    if (note.recordings.isNotEmpty()) {
      ensureBlankLine(sb)
      sb.append("## ").append(labels.recordings).append("\n\n")
      note.recordings.forEachIndexed { index, rec ->
        val label = rec.title.trim().ifEmpty { labels.recording(index + 1) }
        val durationMs = rec.parts.sumOf { it.effectiveDurationMs.coerceAtLeast(0L) }
        val missing = rec.parts.any { it.asset.sha256 in note.missingMedia }
        sb.append("- ").append(escapeInline(label))
        if (durationMs > 0L) sb.append(" (").append(formatDuration(durationMs)).append(")")
        if (missing) sb.append(" — _").append(labels.audioMissing).append("_")
        sb.append('\n')
        if (includeCurrentTranscript) {
          val current = rec.versions.firstOrNull { it.id == rec.currentVersion }
          val spoken = current?.text?.trim().orEmpty()
          if (spoken.isNotEmpty()) {
            sb.append('\n')
            for (line in spoken.lines()) {
              sb.append("  > ").append(escapeInline(line)).append('\n')
            }
            sb.append('\n')
          }
        }
      }
    }

    output.write(sb.toString().trimEnd() + "\n")
    output.flush()
  }

  /** Only what is written on the pages, without the title and the recordings: for whoever has a place of its own for them. */
  fun body(note: NotebookDocument, labels: Labels = Labels(), sheets: Map<String, Int> = emptyMap()): String {
    require(!note.info.locked && note.info.trashedAt == null) { "Nota non esportabile in Markdown" }
    note.validate()
    return StringBuilder().also { writePages(it, note, labels, sheets) }.toString().trim()
  }

  /** [sheets]: where each page is in the PDF which goes with it. */
  private fun writePages(sb: StringBuilder, note: NotebookDocument, labels: Labels, sheets: Map<String, Int> = emptyMap()) {
    // A photo which goes on with the words is seen on the page where it is, also when here the words are only one page.
    val photos = if (sheets.isEmpty()) emptyMap() else note.pages.flatMap { page -> page.images.map { it.id to page.id } }.toMap()
    // Here there is no paper: a sentence which goes on in the next page is one sentence.
    note.pages.unflowed().forEachIndexed { pageIndex, page ->
      if (pageIndex > 0 && note.paginated) {
        ensureBlankLine(sb)
        sb.append("---\n\n")
      }
      if (labels.sheet != null && note.paginated && page.hasSomethingToSee()) {
        val own = page.id.takeIf { page.strokes.isNotEmpty() || page.pdf != null }
        val numbers = (listOfNotNull(own) + page.images.mapNotNull { photos[it.id] }).mapNotNull(sheets::get).distinct().sorted()
        if (numbers.isNotEmpty()) sb.append("> [").append(numbers.joinToString(" · ") { labels.sheet.invoke(it) }).append("]\n\n")
      }
      writePage(sb, page, note.missingMedia, labels)
    }
  }

  private enum class Block { NONE, LIST, QUOTE }

  private fun writePage(sb: StringBuilder, page: NotePage, missingMedia: Set<String>, labels: Labels) {
    val pdf = page.pdf
    if (pdf != null) {
      val missingSuffix = if (pdf.asset.sha256 in missingMedia) " · ${labels.missing}" else ""
      sb.append("> [").append(labels.pdf(pdf.index + 1)).append(missingSuffix).append("]\n\n")
    }

    val text = page.text
    val imagesById = page.images.associateBy { it.id }
    val linkedImageIds = text.figures.mapNotNullTo(hashSetOf()) { it.imageId }
    val figuresByOffset = text.figures.groupBy { it.offset }
    val tablesByOffset = text.tables.groupBy { it.offset }
    val runs = PageTextEditor(text).runs
    val styledByStart = text.paragraphsForLayout().associateBy { it.start }
    val raw = text.value
    val links = TextLinks.find(raw)
    val emittedFigureOffsets = hashSetOf<Int>()
    val emittedTableOffsets = hashSetOf<Int>()

    // In Markdown a line right below an item or a quotation belongs to it. Only a blank line ends them.
    var above = Block.NONE
    var aboveIsItem = false
    var lineStart = 0
    while (lineStart <= raw.length) {
      val newline = raw.indexOf('\n', lineStart)
      val lineEnd = if (newline >= 0) newline else raw.length
      val rendered = styledByStart[lineStart]
      val style = rendered?.style ?: ParagraphStyle()
      val continuation = rendered?.span?.continuation == true
      val lineText = raw.substring(lineStart, lineEnd)

      if (lineText.isNotEmpty()) {
        val headingLevel = detectHeadingLevel(lineStart, lineEnd, runs, style)
        val isList = style.list != ParagraphList.NONE
        val block = if (style.quote) Block.QUOTE else if (isList) Block.LIST else Block.NONE
        when {
          continuation -> Unit
          above == Block.QUOTE && block == Block.QUOTE && !(isList && aboveIsItem) -> sb.append(">\n")
          above != Block.NONE && above != block -> ensureBlankLine(sb)
        }
        val prefix = buildString {
          if (style.quote) append("> ")
          if (style.indent > 0 && headingLevel == 0) append("  ".repeat(style.indent.coerceAtMost(6)))
          when {
            continuation -> Unit
            style.list == ParagraphList.BULLET -> append("- ")
            style.list == ParagraphList.NUMBERED -> append("${rendered?.number ?: 1}. ")
            style.list == ParagraphList.CHECKLIST -> append(if (style.checked) "- [x] " else "- [ ] ")
            style.list == ParagraphList.NONE && headingLevel > 0 -> append("#".repeat(headingLevel)).append(' ')
          }
        }
        sb.append(prefix)
        sb.append(renderInline(raw, lineStart, lineEnd, runs, links, stripHeadingBold = headingLevel > 0))
        sb.append('\n')
        if (block == Block.NONE) sb.append('\n')
        above = block
        aboveIsItem = isList
      } else if (!tablesByOffset.containsKey(lineEnd) && !figuresByOffset.containsKey(lineEnd)) {
        if (sb.isNotEmpty() && !sb.endsWith("\n\n")) sb.append('\n')
        above = Block.NONE
      }

      if (newline >= 0) {
        tablesByOffset[newline]?.let { tables ->
          emittedTableOffsets += newline
          above = Block.NONE
          for (table in tables) {
            ensureBlankLine(sb)
            writeTable(sb, table)
            sb.append('\n')
          }
        }
        figuresByOffset[newline]?.let { figs ->
          emittedFigureOffsets += newline
          above = Block.NONE
          for (fig in figs) {
            ensureBlankLine(sb)
            val img = fig.imageId?.let(imagesById::get)
            val missing = img != null && img.asset.sha256 in missingMedia
            sb.append("> [").append(labels.image).append(if (missing) " · ${labels.missing}" else "").append("]\n\n")
          }
        }
        lineStart = newline + 1
      } else {
        break
      }
    }

    // Eventuali tabelle/figure rimaste fuori offset paragrafo (es. offset == raw.length su pagina vuota).
    for ((offset, tables) in tablesByOffset.entries.sortedBy { it.key }) {
      if (offset in emittedTableOffsets) continue
      for (table in tables) {
        ensureBlankLine(sb)
        writeTable(sb, table)
        sb.append('\n')
      }
    }
    for ((offset, figs) in figuresByOffset.entries.sortedBy { it.key }) {
      if (offset in emittedFigureOffsets) continue
      for (fig in figs) {
        ensureBlankLine(sb)
        val img = fig.imageId?.let(imagesById::get)
        val missing = img != null && img.asset.sha256 in missingMedia
        sb.append("> [").append(labels.image).append(if (missing) " · ${labels.missing}" else "").append("]\n\n")
      }
    }

    val freeImages = page.images.filterNot { it.id in linkedImageIds }
    if (freeImages.isNotEmpty()) {
      ensureBlankLine(sb)
      val missingCount = freeImages.count { it.asset.sha256 in missingMedia }
      sb.append("> [").append(labels.images(freeImages.size))
      if (missingCount > 0) sb.append(" (").append(labels.missingImages(missingCount)).append(")")
      sb.append("]\n\n")
    }

    val visibleInk = page.strokes.count { it.brush != Brush.TAPE && it.color ushr 24 != 0 }
    val visibleTape = page.strokes.count { it.brush == Brush.TAPE }
    if (visibleInk > 0 || visibleTape > 0) {
      ensureBlankLine(sb)
      val parts = buildList {
        if (visibleInk > 0) add(labels.ink(visibleInk))
        if (visibleTape > 0) add(labels.tape(visibleTape))
      }
      sb.append("> [").append(parts.joinToString(" · ")).append("]\n\n")
    }
  }

  private fun detectHeadingLevel(
    start: Int,
    end: Int,
    runs: List<TextSpan>,
    style: ParagraphStyle,
  ): Int {
    if (style.list != ParagraphList.NONE || style.quote || start >= end) return 0
    val overlapping = runs.filter { it.end > start && it.start < end }
    if (overlapping.isEmpty()) return 0
    // Il titolo deve coprire l'intero paragrafo con la stessa dimensione di preset.
    val covered = overlapping.sumOf { minOf(it.end, end) - maxOf(it.start, start) }
    if (covered < end - start) return 0
    val size = overlapping.first().style.fontSize ?: return 0
    if (overlapping.any { it.style.fontSize != size }) return 0
    return when {
      size >= TextPreset.TITLE.size - 2f -> 1
      abs(size - TextPreset.SUBTITLE.size) <= 2f || size in 34f..45f -> 2
      size >= TextPreset.HEADING_3.size - 2f && overlapping.all { it.style.bold } -> 3
      else -> 0
    }
  }

  private fun renderInline(
    raw: String,
    start: Int,
    end: Int,
    runs: List<TextSpan>,
    links: List<dev.pampa.pampanotes.core.quaderno.text.TextLink>,
    stripHeadingBold: Boolean,
  ): String {
    if (start >= end) return ""
    val cuts = sortedSetOf(start, end)
    for (run in runs) {
      if (run.end <= start || run.start >= end) continue
      cuts += maxOf(run.start, start)
      cuts += minOf(run.end, end)
    }
    for (link in links) {
      if (link.end <= start || link.start >= end) continue
      cuts += maxOf(link.start, start)
      cuts += minOf(link.end, end)
    }
    val points = cuts.toList()
    val out = StringBuilder()
    for (i in 0 until points.lastIndex) {
      val segStart = points[i]
      val segEnd = points[i + 1]
      if (segStart >= segEnd) continue
      val piece = raw.substring(segStart, segEnd)
      val link = links.firstOrNull { segStart >= it.start && segEnd <= it.end }
      if (link != null) {
        val safeUrl = link.url
          .replace(" ", "%20")
          .replace("(", "%28")
          .replace(")", "%29")
          .replace("<", "%3C")
          .replace(">", "%3E")
        out.append('[').append(escapeInline(piece)).append("](").append(safeUrl).append(')')
        continue
      }
      val style = runs.firstOrNull { segStart >= it.start && segEnd <= it.end }?.style
      out.append(applyInlineStyle(piece, style, stripHeadingBold))
    }
    return out.toString()
  }

  private fun applyInlineStyle(text: String, style: TextStyle?, stripHeadingBold: Boolean): String {
    if (style == null) return escapeInline(text)
    if (style.font == TextFont.MONOSPACE.id) {
      var maxRun = 0
      var cur = 0
      for (ch in text) {
        if (ch == '`') {
          cur++
          if (cur > maxRun) maxRun = cur
        } else {
          cur = 0
        }
      }
      val fence = "`".repeat(maxRun + 1)
      val pad = if (text.startsWith('`') || text.endsWith('`') || (text.startsWith(' ') && text.endsWith(' ') && text.any { it != ' ' })) " " else ""
      return "$fence$pad$text$pad$fence"
    }
    val bold = style.bold && !stripHeadingBold
    val italic = style.italic
    val strike = style.strike
    if (!bold && !italic && !strike) return escapeInline(text)
    val leading = text.takeWhile { it.isWhitespace() }
    val trailing = text.takeLastWhile { it.isWhitespace() }
    val core = text.substring(leading.length, (text.length - trailing.length).coerceAtLeast(leading.length))
    if (core.isEmpty()) return text
    var formatted = escapeInline(core)
    if (strike) formatted = "~~$formatted~~"
    formatted = when {
      bold && italic -> "***$formatted***"
      bold -> "**$formatted**"
      italic -> "*$formatted*"
      else -> formatted
    }
    return leading + formatted + trailing
  }

  private fun writeTable(sb: StringBuilder, table: TextTable) {
    if (table.rows.isEmpty()) return
    val cols = table.rows.maxOf { it.size }.coerceAtLeast(1)
    fun rowLine(cells: List<String>): String =
      "| " + (0 until cols).joinToString(" | ") { idx -> escapeTableCell(cells.getOrElse(idx) { "" }) } + " |\n"
    if (table.headerRow) {
      sb.append(rowLine(table.rows.first()))
      sb.append("| ").append((0 until cols).joinToString(" | ") { "---" }).append(" |\n")
      for (r in 1 until table.rows.size) sb.append(rowLine(table.rows[r]))
    } else {
      // GFM richiede sempre una riga di intestazione: usa intestazione vuota se `headerRow == false`.
      sb.append("| ").append((0 until cols).joinToString(" | ") { "" }).append(" |\n")
      sb.append("| ").append((0 until cols).joinToString(" | ") { "---" }).append(" |\n")
      for (row in table.rows) sb.append(rowLine(row))
    }
  }

  private fun escapeInline(raw: String): String = buildString(raw.length) {
    for (ch in raw) {
      if (ch in "\\`*_[]<>") append('\\')
      append(ch)
    }
  }

  private fun escapeTableCell(raw: String): String =
    raw
      .replace("\\", "\\\\")
      .replace("|", "\\|")
      .replace("<", "&lt;")
      .replace(">", "&gt;")
      .replace("\r\n", "<br>")
      .replace("\n", "<br>")
      .replace("\r", "<br>")

  private fun ensureBlankLine(sb: StringBuilder) {
    if (sb.isEmpty()) return
    if (!sb.endsWith('\n')) sb.append('\n')
    if (!sb.endsWith("\n\n")) sb.append('\n')
  }

  private fun formatDuration(ms: Long): String {
    val totalSec = ms / 1000L
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
  }
}
