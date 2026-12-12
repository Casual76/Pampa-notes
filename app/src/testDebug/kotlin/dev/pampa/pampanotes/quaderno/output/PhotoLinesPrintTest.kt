package dev.pampa.pampanotes.quaderno.output

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View.MeasureSpec
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.text.NotebookTextView
import dev.pampa.pampanotes.quaderno.text.layoutFigures
import dev.pampa.pampanotes.quaderno.text.fitTextPhoto
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class PhotoLinesPrintTest {
  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val photo = PageImage("photo", Asset("a".repeat(64), 100, "image/png"),
    left = 73f, top = 999f, width = 131f, height = 87f,
    crop = Crop(.1f, .2f, .8f, .9f), rotation = 90f, locked = true)

  private fun editor(page: NotePage) = NotebookTextView(context).apply {
    bind(page.text, false)
    measure(MeasureSpec.makeMeasureSpec(page.width.toInt(), MeasureSpec.EXACTLY), 0)
    layout(0, 0, measuredWidth, measuredHeight)
  }

  @Test fun highlightingStaysOnTheTextAndLeavesThePhotoVisibleInPrintAndEditor() {
    val text = PageText("abc\ndef", spans = listOf(TextSpan(0, 7, TextStyle(highlight = Color.YELLOW))),
      figures = listOf(TextFigure(3, 180)))
    val page = NotePage(width = 520f, text = text)
    val body = PrintText(context, page)
    val view = editor(page)
    val bitmap = Bitmap.createBitmap(520, view.measuredHeight, Bitmap.Config.ARGB_8888)
    try {
      for (draw in listOf(body::draw, view::draw)) {
        bitmap.eraseColor(Color.TRANSPARENT)
        draw(Canvas(bitmap))
        fun hasHighlight(y: Int) = (64..120).any { x -> bitmap.getPixel(x, y) == Color.YELLOW }
        assertTrue(hasHighlight(body.lines.first().top.toInt() + 10))
        assertFalse(hasHighlight(body.lines.last().top.toInt() - 90))
        assertTrue(hasHighlight(body.lines.last().top.toInt() + 10))
      }
    } finally {
      bitmap.recycle()
    }
  }

  @Config(sdk = [26, 34, 35])
  @Test fun printEditorAndImagesAgreeAcrossEmptyWrappedAndRtlParagraphs() {
    val value = "\n" + "אחד שניים ".repeat(6) + "\r\n\nDopo"
    val lf = value.indexOf('\n', 1)
    val text = PageText(value,
      spans = listOf(TextSpan(1, lf, TextStyle(bold = true, fontSize = 68f))),
      paragraphs = listOf(ParagraphSpan(1, ParagraphStyle(list = ParagraphList.NUMBERED, indent = 1))),
      figures = listOf(TextFigure(0, 170, "other"), TextFigure(lf, 151), TextFigure(lf + 1, 202, "photo")))
    val free = photo.copy(id = "free")
    val other = photo.copy(id = "other", height = 60f)
    val page = NotePage(width = 508f, height = 300f, text = text, images = listOf(photo, free, other))
    val view = editor(page)
    val layout = requireNotNull(view.layout)
    val body = PrintText(context, page)
    assertEquals(layout.lineCount, body.lines.size)
    body.lines.forEachIndexed { index, band ->
      assertEquals(layout.getLineTop(index) + NotebookTextView.MARGIN.toFloat(), band.top, 0f)
      assertEquals(layout.getLineBottom(index) + NotebookTextView.MARGIN.toFloat(), band.bottom, 0f)
    }
    val fixed = page.layoutFigures(context, paginated = true)
    val first = body.lines.first().bottom - 170f / 2
    val last = body.lines.last().top - 202f / 2
    assertEquals(page.copy(images = listOf(photo.copy(top = last - photo.height / 2), free,
      other.copy(top = first - other.height / 2))), fixed)
    assertSame(free, fixed.images[1])
    val continuous = page.layoutFigures(context, paginated = false)
    assertEquals(fixed.images, continuous.images)
    assertTrue(continuous.height >= last + 202f / 2)
    assertEquals(continuous, continuous.layoutFigures(context, paginated = false))
    val taller = continuous.copy(height = 50_000f)
    assertEquals(taller, taller.layoutFigures(context, paginated = false))
  }

  @Test fun trailingBreaksCountEvenWhenTheLastBlockIsOnlyRetainedSpace() {
    val text = PageText("a\n\n", figures = listOf(TextFigure(1, 185, "photo"), TextFigure(2, 205)))
    val page = NotePage(height = 100f, text = text, images = listOf(photo))
    val body = PrintText(context, page)
    val floor = body.lines.first().bottom + 205f + NotebookTextView.MARGIN
    assertTrue(body.forPrint(page, paginated = false).height > floor)
    assertThrows(IllegalArgumentException::class.java) { body.forPrint(page, paginated = true) }
    val placed = page.layoutFigures(context, paginated = false)
    assertTrue(placed.height > floor)
    assertEquals(body.lines.first().bottom - 185f / 2, placed.images.single().top + photo.height / 2, 0f)
    val pinned = placed.copy(text = text.copy(figures = text.figures.map { it.copy(imageId = null) }))
    assertEquals(placed.images, pinned.layoutFigures(context, paginated = false).images)
    val empty = page.copy(text = PageText("a\n\n"))
    assertSame(empty, empty.layoutFigures(context, paginated = false))
  }

  @Config(sdk = [26, 34, 35])
  @Test fun theFinalLfLeavesFontPaddingOnTheEmptyLineAfterThePhoto() {
    for (value in listOf("\n", "A\r\n")) {
      val text = PageText(value, spans = listOf(TextSpan(0, value.length, TextStyle(fontSize = 108f))),
        figures = listOf(TextFigure(value.lastIndex, 180, "photo")))
      val page = NotePage(width = 520f, height = 1f, text = text, images = listOf(photo))
      val view = editor(page)
      val bottom = view.layout!!.getLineTop(1) + NotebookTextView.MARGIN.toFloat()
      assertEquals(bottom, PrintText(context, page).lines.single().bottom, 0f)
      val placed = page.layoutFigures(context, paginated = false)
      assertEquals(bottom - 90, placed.images.single().top + photo.height / 2f, 0f)
      assertEquals(view.measuredHeight.toFloat(), placed.height, 0f)
    }
  }

  @Test fun textOnTopOfTheMaximumSpaceBudgetCannotMakeTheDocumentUnsaveable() {
    val figures = List(66) { TextFigure(it, 150_000) } + TextFigure(66, 99_820) + TextFigure(67, 180, "photo")
    val page = NotePage(text = PageText("\n".repeat(68), figures = figures), images = listOf(photo))
    val placed = page.layoutFigures(context, paginated = false)
    assertEquals(10_000_000f, placed.height, 0f)
    NotebookDocument(pages = listOf(placed)).validate()
  }

  @Test fun portraitImagesFitBeforeTheCaptionOnBlankAndTitledA4Pages() {
    val tall = photo.copy(width = 336.8f, height = 673.6f, rotation = 0f, locked = false, crop = Crop())
    for (title in listOf("", "Ottica")) {
      val text = PageText(title, spans = if (title.isEmpty()) emptyList() else
        listOf(TextSpan(0, title.length, TextStyle(fontSize = 128f))))
      val page = NotePage(width = 595f, height = 842f, text = text)
      val fitted = page.fitTextPhoto(context, tall, title.length, paginated = true)
      assertEquals(2f, fitted.height / fitted.width, .001f)
      val slot = TextFigure(title.length, kotlin.math.ceil(fitted.height).toInt() + 24, fitted.id)
      val placed = page.copy(text = text.copy(value = title + "\n", figures = listOf(slot)), images = listOf(fitted))
        .layoutFigures(context, true)
      assertSame(placed, PrintText(context, placed).forPrint(placed, paginated = true))
      assertEquals(595f / 2, fitted.left + fitted.width / 2, .01f)
      assertTrue(placed.images.single().top + fitted.height < 842 - NotebookTextView.MARGIN)
      assertEquals(tall.height, page.fitTextPhoto(context, tall, title.length, paginated = false).height)
    }
  }
}
