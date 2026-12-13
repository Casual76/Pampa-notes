package dev.pampa.pampanotes.quaderno.text

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.StaticLayout
import android.text.TextPaint
import dev.antigravity.fluidengine.ui.R as EngineR
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.ParagraphList
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.slice
import dev.pampa.pampanotes.quaderno.text.NotebookTextView.Companion.MARGIN
import kotlin.math.roundToInt

// NotebookDocument validates both the sheet height and image tops against this limit.
private const val MAX_PAGE_Y = 10_000_000f

/** Printing and figure placement must break paragraphs at exactly the same offsets. */
internal fun PageText.paperLayout(context: Context, pageWidth: Float, dark: Boolean = false): StaticLayout {
  val width = pageWidth.roundToInt() - 2 * MARGIN
  require(width > 0) { "Margini più grandi del foglio" }
  val body = SpannableStringBuilder(value)
  val regular = context.resources.getFont(EngineR.font.inter_regular)
  val bold = context.resources.getFont(EngineR.font.inter_bold)
  body.applyPageSpans(PageTextEditor(this), width, bold, dark = dark, regular = regular)
  val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
    color = if (dark) Color.WHITE else Color.BLACK
    typeface = regular
    textSize = NotebookTextView.BASE_SIZE
  }
  return StaticLayout.Builder.obtain(body, 0, body.length, paint, width)
    .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
    .apply { if (Build.VERSION.SDK_INT >= 28) setUseLineSpacingFromFallbacks(true) }
    .build()
}

/** Fit the picture on an otherwise empty page with the same line of text.
 * Earlier lines can move to the previous sheet via Continue on next page. */
internal fun NotePage.fitTextPhoto(context: Context, image: PageImage, offset: Int, paginated: Boolean): PageImage {
  val room = width - 2 * MARGIN
  require(room >= 1f && offset in 0..text.value.length)
  var factor = minOf(1f, room / image.width)
  if (paginated) {
    // Measure the real line break to be inserted. Before the LF, an empty
    // paragraph has only the platform's single-spaced caret line.
    val next = PageTextEditor(text).apply { replace(offset, offset, "\n") }.page
    val layout = next.paperLayout(context, width)
    val line = layout.getLineForOffset(offset)
    val last = next.paragraphs.lastOrNull()?.takeIf { it.start == next.value.length }?.style
    val includeMarker = offset == text.value.length && last != null &&
      (last.quote || last.list != ParagraphList.NONE)
    val bottom = if (includeMarker) layout.height else layout.textBottom(line)
    val lineHeight = bottom - layout.getLineTop(line)
    // Include the line, the photo padding, and room for the first line's font padding.
    val available = height.toInt() - 2 * MARGIN - 24 - lineHeight - 8
    require(available > 0) { "Spazio insufficiente per la foto" }
    factor = minOf(factor, available / image.height)
  }
  val fitted = image.width * factor
  return image.copy(left = (width - fitted) / 2f, width = fitted, height = image.height * factor)
}

internal fun NotePage.layoutFigures(context: Context, paginated: Boolean): NotePage {
  if (text.figures.isEmpty()) return this
  if (width.roundToInt() <= 2 * MARGIN) return this
  // Only a continuous sheet needs the height of the text after the last block.
  val body = if (paginated) {
    val last = text.figures.lastOrNull { it.imageId != null } ?: return this
    text.slice(0, last.offset + 1)
  } else text
  val layout = body.paperLayout(context, width)
  val centers = mutableMapOf<String, Float>()
  for (figure in body.figures) {
    val id = figure.imageId ?: continue
    val line = layout.getLineForOffset(figure.offset)
    centers[id] = MARGIN + layout.getLineBottom(line) - figure.height / 2f
  }
  val placed = images.map { image ->
    val center = centers[image.id] ?: return@map image
    val top = (center - image.height / 2f).coerceAtMost(MAX_PAGE_Y)
    if (top == image.top) image else image.copy(top = top)
  }
  val extent = if (paginated) height else maxOf(height, (layout.height + 2f * MARGIN).coerceAtMost(MAX_PAGE_Y))
  if (height == extent && images == placed) return this
  return copy(height = extent, images = placed)
}
