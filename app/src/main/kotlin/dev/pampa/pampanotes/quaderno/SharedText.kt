package dev.pampa.pampanotes.quaderno

import android.content.ClipData
import android.content.Context
import android.net.Uri
import dev.pampa.pampanotes.core.importing.PlainTextExtractor
import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.ParagraphSpan
import dev.pampa.pampanotes.core.quaderno.model.ParagraphStyle
import dev.pampa.pampanotes.core.quaderno.model.TextFigure
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.TextLinks
import dev.pampa.pampanotes.core.quaderno.text.slice
import dev.pampa.pampanotes.quaderno.text.NotebookTextView.Companion.MARGIN
import dev.pampa.pampanotes.quaderno.text.TextClipboard
import dev.pampa.pampanotes.quaderno.text.paperLayout
import java.io.File
import kotlin.math.ceil
import kotlin.math.hypot

/** What another app handed over, as it came. Nothing here has been checked yet, except where [uris] point. */
internal class SharedContent(
  val uris: List<Uri> = emptyList(),
  /** Files which Quaderno does not even try to open. */
  val refused: Int = 0,
  val text: CharSequence? = null,
  val subject: CharSequence? = null,
  /** Gives back the permission to read a file which was dropped here, once it has been copied. */
  val release: () -> Unit = {},
) {
  val hasText get() = !text.isNullOrBlank()
}

internal class SharedTextTooLong : IllegalArgumentException()

/** Text from another app, for a share and for a drop. */
internal object SharedText {
  /** The same number is written in `qnav_share_text_long`. */
  const val MAX_LENGTH = 100_000
  private const val MAX_TITLE = 200
  private const val MAX_FIGURE = 150_000
  private const val MAX_GAP = 9_000_000f
  private const val AIR = 16f

  /**
   * Reads styles as a paste does. Null when there is nothing to read. The HTML which can come along is left out, as in a
   * paste: `Html.fromHtml` needs minutes for two kilobytes written on purpose, cannot be stopped, and mixes up tables.
   */
  fun read(text: CharSequence?, max: Int = MAX_LENGTH): PageText? {
    if ((text?.length ?: 0) > max) throw SharedTextTooLong()
    return text?.let { TextClipboard.decode(it).cleaned() }?.takeIf { it.value.isNotEmpty() }
  }

  fun of(clip: ClipData): PageText? {
    val items = List(minOf(clip.itemCount, MAX_SHARED_FILES)) { clip.getItemAt(it) }
    val text = items.mapNotNull { item -> item.text ?: item.uri?.let { TextLinks.normalizeSafeUrl(it.toString()) } }
    return read(text.singleOrNull() ?: text.joinToString("\n"))
  }

  /** A plain text file, or null if it only says to be one. */
  fun of(file: File): PageText? {
    if (file.length() > 4L * MAX_LENGTH) throw SharedTextTooLong()
    val bytes = file.readBytes()
    val text = String(bytes, PlainTextExtractor.detectCharset(bytes))
    return if ('\u0000' in text) null else read(text)
  }

  fun title(subject: CharSequence?): String {
    val line = TextClipboard.decode(subject?.take(4 * MAX_TITLE) ?: return "").cleaned().value
    return line.split('\n', '\t', ' ').filter { it.isNotEmpty() }.joinToString(" ").take(MAX_TITLE)
      .trimEnd { it.isHighSurrogate() }
  }

  fun join(parts: List<PageText>): PageText? {
    if (parts.size < 2) return parts.singleOrNull()
    val text = StringBuilder()
    val spans = parts.flatMap { part ->
      if (text.isNotEmpty()) text.append('\n')
      val from = text.length
      text.append(part.value)
      part.spans.map { it.copy(start = it.start + from, end = it.end + from) }
    }
    if (text.length > MAX_LENGTH) throw SharedTextTooLong()
    return PageText(text.toString(), spans)
  }

  /** One kind of line break, no control characters, no blank edges, and no colour chosen for another page. */
  private fun PageText.cleaned(): PageText {
    val kept = StringBuilder(value.length)
    val at = IntArray(value.length + 1)
    for ((i, c) in value.withIndex()) {
      at[i] = kept.length
      when (c) {
        '\r' -> if (value.getOrNull(i + 1) != '\n') kept.append('\n')
        '\u000B', '\u000C', '\u0085', '\u2028', '\u2029' -> kept.append('\n')
        '\n', '\t' -> kept.append(c)
        '\uFFFC', '\uFEFF' -> Unit
        // Messaging apps wrap a link in these invisible marks: they would become a part of its address.
        in '\u202A'..'\u202E', in '\u2066'..'\u2069' -> Unit
        else -> if (!c.isISOControl()) kept.append(c)
      }
    }
    at[value.length] = kept.length
    val runs = spans.map { it.copy(start = at[it.start], end = at[it.end], style = it.style.copy(color = null, highlight = null)) }
    val first = kept.indexOfFirst { !it.isWhitespace() }
    if (first < 0) return PageText()
    val lineStart = kept.lastIndexOf("\n", first) + 1
    return PageText(kept.toString(), runs.filter { it.start < it.end }).slice(lineStart, kept.indexOfLast { !it.isWhitespace() } + 1)
  }

  /** Whether something typed can still begin on [page], under everything it has. The words of a PDF are part of it. */
  fun hasRoom(context: Context, page: NotePage): Boolean =
    page.pdf == null && maxOf(page.lowestMark(), page.textEnd(context)) < page.height - 2 * MARGIN

  /**
   * The text of [page] with [added] after it, as paragraphs of their own. They begin below [y]: what is typed flows from the
   * top of the sheet, and would otherwise end up over the handwriting.
   */
  fun append(
    context: Context, page: NotePage, added: PageText, y: Float = page.lowestMark(), recordedAt: AudioAnchor? = null,
  ): PageText? {
    val text = page.text
    val gap = ceil((y - page.textEnd(context)).coerceIn(0f, MAX_GAP)).toInt()
    val heights = List((gap + MAX_FIGURE - 1) / MAX_FIGURE) { minOf(MAX_FIGURE, gap - it * MAX_FIGURE) }
    val before = when {
      heights.isNotEmpty() -> "\n".repeat(heights.size)
      text.value.isEmpty() || text.value.endsWith('\n') -> ""
      else -> "\n"
    }
    val value = before + added.value
    // Marked as plain at both ends, not to go on with the list or the title which closes the page.
    val ends = listOf(before.length, value.lastIndexOf('\n') + 1).distinct().map { ParagraphSpan(it, ParagraphStyle()) }
    val clip = PageText(value, added.spans.map { it.copy(start = it.start + before.length, end = it.end + before.length) },
      paragraphs = ends)
    val from = text.value.length
    val editor = PageTextEditor(text).apply { select(from) }
    if (!editor.paste(clip, recordedAt)) return null
    return editor.page.copy(figures = editor.page.figures + heights.mapIndexed { i, height -> TextFigure(from + i, height) })
  }

  /**
   * The text of [page] with [added] in the white space kept under the line which ends at [lf], [above] from where the space
   * begins. What is below stays where it was, as long as there is room. A photo or a table is not divided: the text goes after it.
   */
  fun within(
    context: Context, page: NotePage, added: PageText, lf: Int, above: Float, recordedAt: AudioAnchor? = null,
  ): PageText? {
    val text = page.text
    val space = text.figures.firstOrNull { it.offset == lf && it.imageId == null }
    val last = lf + 1 == text.value.length
    val value = if (last) added.value else added.value + "\n"
    val editor = PageTextEditor(text).apply { select(lf + 1) }
    if (!editor.paste(PageText(value, added.spans, paragraphs = listOf(ParagraphSpan(0, ParagraphStyle()))), recordedAt)) return null
    if (space == null) return editor.page
    val before = above.toInt().coerceIn(0, space.height)
    // Measured by itself, a text also has some air at both ends, which it does not have between two paragraphs.
    val height = added.paperLayout(context, page.width).run { height + topPadding - bottomPadding }
    val after = if (last) 0 else space.height - before - height
    return editor.page.copy(figures = editor.page.figures.mapNotNull {
      if (it.offset != lf) it else it.copy(height = before).takeIf { before > 0 }
    }.plus(listOfNotNull(TextFigure(lf + value.length, after).takeIf { after > 0 })).sortedBy { it.offset })
  }

  private fun NotePage.textEnd(context: Context): Float =
    if (text.value.isEmpty()) 0f else MARGIN + text.paperLayout(context, width).height.toFloat()

  private fun NotePage.lowestMark(): Float {
    val inText = text.figures.mapNotNullTo(hashSetOf()) { it.imageId }
    var lowest = 0f
    for (stroke in strokes) for (i in 0 until stroke.points.size) lowest = maxOf(lowest, stroke.points.y(i) + stroke.width / 2)
    for (image in images) if (image.id !in inText) {
      val height = if (image.rotation == 0f) image.height else hypot(image.width, image.height)
      lowest = maxOf(lowest, image.top + (image.height + height) / 2)
    }
    return if (lowest > 0f) lowest + AIR else 0f
  }
}
