package dev.pampa.pampanotes.quaderno.text

import android.app.Application
import android.text.Layout
import android.text.style.ReplacementSpan
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.model.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class PhotoLinesTest {
  private fun editor(page: PageText) = NotebookTextView(ApplicationProvider.getApplicationContext()).apply {
    layoutParams = ViewGroup.LayoutParams(520, ViewGroup.LayoutParams.WRAP_CONTENT)
    assertTrue(bind(page, false))
    measureLines()
  }

  private fun NotebookTextView.measureLines(): Layout {
    measure(MeasureSpec.makeMeasureSpec(520, MeasureSpec.EXACTLY), 0)
    layout(0, 0, measuredWidth, measuredHeight)
    return requireNotNull(layout)
  }

  @Config(sdk = [26, 34, 35])
  @Test fun onlyTheLineEndingAtEachLfGetsExtraSpaceEvenWhenWrappedLargeOrEmpty() {
    val value = "\n" + "אחד שניים ".repeat(6) + "\r\n\nA📝\n"
    val plain = PageText(value,
      spans = listOf(TextSpan(1, value.indexOf('\r'), TextStyle(fontSize = 74f, bold = true))),
      paragraphs = listOf(ParagraphSpan(1, ParagraphStyle(list = ParagraphList.NUMBERED, indent = 1))))
    val figures = value.indices.filter { value[it] == '\n' }.mapIndexed { i, at -> TextFigure(at, 81 + i) }
    val original = editor(plain)
    val view = editor(plain.copy(figures = figures))
    val before = requireNotNull(original.layout)
    val after = requireNotNull(view.layout)
    assertTrue(before.lineCount > figures.size + 1)
    assertEquals(value, view.text.toString())
    assertTrue(view.text.getSpans(0, value.length, ReplacementSpan::class.java).isEmpty())
    assertEquals(before.lineCount, after.lineCount)
    var shift = 0
    for (line in 0 until before.lineCount) {
      val start = before.getLineStart(line)
      assertEquals(start, after.getLineStart(line))
      assertEquals(before.getLineEnd(line), after.getLineEnd(line))
      assertEquals(before.getPrimaryHorizontal(start), after.getPrimaryHorizontal(start), 0f)
      assertEquals(before.getLineTop(line) + shift, after.getLineTop(line))
      assertEquals(before.getLineBaseline(line) + shift, after.getLineBaseline(line))
      view.setSelection(start)
      assertEquals(before.getLineBottom(line) + shift + NotebookTextView.MARGIN, view.cursorRect()!!.bottom)
      shift += figures.singleOrNull { it.offset in start until before.getLineEnd(line) }?.height ?: 0
      assertEquals(before.getLineBottom(line) + shift, after.getLineBottom(line))
    }
    assertEquals(original.measuredHeight + figures.sumOf { it.height }, view.measuredHeight)
  }

  @Test fun changingAndRemovingTheLastBlockReflowsTheSameEditableAndKeepsSelection() {
    val plain = PageText("a\nb\n")
    val view = editor(plain)
    val editable = view.text
    val height = view.measuredHeight
    view.setSelection(4, 0)
    for (space in listOf(180, 59, 0)) {
      val figures = if (space == 0) emptyList() else listOf(TextFigure(3, space))
      assertTrue(view.bind(plain.copy(figures = figures), false))
      view.measureLines()
      assertSame(editable, view.text)
      assertEquals(height + space, view.measuredHeight)
      assertEquals(4, view.selectionStart)
      assertEquals(0, view.selectionEnd)
    }
  }

  @Test fun deletingOneOfTwoAdjacentBreaksKeepsTheRemainingSpaceExactlyOnce() {
    val view = editor(PageText("a\n\nb", figures = listOf(TextFigure(1, 150_000), TextFigure(2, 175))))
    val original = editor(PageText("a\n\nb"))
    assertEquals(original.measuredHeight + 150_175, view.measuredHeight)
    view.text.delete(1, 2)
    assertEquals(listOf(TextFigure(1, 175)), view.pageText.figures)
    val plain = editor(PageText("a\nb"))
    assertEquals(plain.layout!!.getLineTop(1) + 175, view.measureLines().getLineTop(1))
    assertEquals(plain.measuredHeight + 175, view.measuredHeight)
  }

  @Test fun compositionBeforeTheBreakMovesTheBlockOnceAndNeverPublishesDrafts() {
    val page = PageText("a\nb", figures = listOf(TextFigure(1, 200, "photo")))
    val view = editor(page)
    val changes = mutableListOf<PageText>()
    view.onChange = { changes.add(it) }
    view.setSelection(1)
    val input = requireNotNull(view.onCreateInputConnection(EditorInfo()))
    input.setComposingText("ex", 1)
    assertTrue(view.bind(page, true))
    assertTrue(changes.isEmpty())
    assertTrue(view.isComposingText)
    assertEquals(editor(PageText("aex\nb")).layout!!.getLineTop(1) + 200, view.measureLines().getLineTop(1))
    input.commitText("è", 1)
    input.finishComposingText()
    assertEquals(PageText("aè\nb", figures = listOf(TextFigure(2, 200, "photo"))), changes.single())
    assertEquals(2, view.selectionEnd)
    val plain = editor(PageText("aè\nb"))
    assertEquals(plain.layout!!.getLineTop(1) + 200, view.measureLines().getLineTop(1))
    view.text.delete(2, 3)
    assertTrue(view.pageText.figures.isEmpty())
    assertEquals(editor(PageText("aèb")).layout!!.height, view.measureLines().height)
  }

  @Test fun tappingTheSpaceBelowAChecklistItemDoesNotToggleIt() {
    val view = editor(PageText("uno\ndue",
      paragraphs = listOf(ParagraphSpan(0, ParagraphStyle(list = ParagraphList.CHECKLIST))),
      figures = listOf(TextFigure(3, 250))))
    val lines = requireNotNull(view.layout)
    val x = lines.getPrimaryHorizontal(0) - 15f
    assertEquals(0, view.text.checkboxAt(lines, x, lines.getLineBaseline(0)))
    assertNull(view.text.checkboxAt(lines, x, lines.getLineTop(1) - 50))
  }
}
