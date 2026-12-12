package dev.pampa.pampanotes.quaderno.text

import android.app.Application
import android.graphics.Color
import android.os.Parcelable
import android.text.TextPaint
import android.text.style.LeadingMarginSpan
import android.text.style.MetricAffectingSpan
import android.util.SparseArray
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.ParagraphAlignment
import dev.pampa.pampanotes.core.quaderno.model.ParagraphList
import dev.pampa.pampanotes.core.quaderno.model.TextAnchor
import dev.pampa.pampanotes.core.quaderno.model.TextScript
import dev.pampa.pampanotes.core.quaderno.model.TextSpan
import dev.pampa.pampanotes.core.quaderno.model.TextStyle
import dev.pampa.pampanotes.core.quaderno.text.TextAttribute
import dev.pampa.pampanotes.core.quaderno.text.TextPreset
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NotebookTextViewTest {
  private val view = NotebookTextView(ApplicationProvider.getApplicationContext())
  private val changes = mutableListOf<PageText>()

  init {
    view.onChange = { page ->
      changes.add(page)
      assertTrue(view.bind(page, false))
    }
  }

  @Test fun recordingAndCompositionKeepTheCaretAndTimingWhenFormattingAnEmptyParagraph() {
    val old = AudioAnchor("old", 30)
    val active = AudioAnchor("active", 98)
    view.recordingTime = { active }
    view.bind(PageText("א\n", anchors = listOf(TextAnchor(0, 2, old))), false)
    view.setSelection(2)
    view.applyPreset(TextPreset.SUBTITLE)
    view.toggleScript(TextScript.SUPERSCRIPT)
    view.toggleList(ParagraphList.CHECKLIST)
    view.setAlignment(ParagraphAlignment.END)
    val before = view.pageText
    val input = requireNotNull(view.onCreateInputConnection(EditorInfo()))
    input.setComposingText("caff", 1)
    assertTrue(view.bind(before, true))
    input.commitText("caffè", 1)
    input.finishComposingText()
    assertEquals(7, view.selectionEnd)
    assertEquals(3, changes.size)
    assertEquals("א\ncaffè", view.pageText.value)
    assertEquals(TextScript.SUPERSCRIPT, view.pageText.spans.single().style.script)
    assertEquals(36f, view.pageText.spans.single().style.fontSize)
    assertEquals(listOf(TextAnchor(0, 2, old), TextAnchor(2, 7, active)), view.pageText.anchors)
    assertEquals(ParagraphList.CHECKLIST, view.formatting.paragraph.list)
    assertEquals(ParagraphAlignment.END, view.formatting.paragraph.alignment)
    assertEquals(1, view.text.getSpans(2, 7, LeadingMarginSpan::class.java).size)
  }

  @Test fun hardwareTabsAdjustListsWithoutInsertingCharactersOrCollapsingTheSelection() {
    view.bind(PageText("one\ntwo"), false)
    view.setSelection(7, 0)
    view.toggleList(ParagraphList.NUMBERED)
    fun tab(shift: Boolean) {
      val event = KeyEvent(1, 1, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB, 0,
        if (shift) KeyEvent.META_SHIFT_ON else 0)
      assertTrue(view.onKeyDown(event.keyCode, event))
    }
    tab(false)
    assertEquals(listOf(1, 1), view.pageText.paragraphs.map { it.style.indent })
    tab(true)
    assertEquals(listOf(0, 0), view.pageText.paragraphs.map { it.style.indent })
    assertEquals("one\ntwo", view.text.toString())
    assertEquals(7, view.selectionStart)
    assertEquals(0, view.selectionEnd)
    view.toggleList(ParagraphList.CHECKLIST)
    view.toggleChecked()
    assertTrue(view.pageText.paragraphs.all { it.style.checked })
    view.clearFormatting()
    assertEquals(PageText("one\ntwo"), view.pageText)
    assertTrue(view.text.getSpans(0, 7, LeadingMarginSpan::class.java).isEmpty())
  }

  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  @Test fun tappingACheckboxOnEitherMarginPreservesTheCurrentSelectionAndInkTiming() {
    view.layoutParams = android.view.ViewGroup.LayoutParams(640, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
    val page = PageText("one\nאחד", anchors = listOf(TextAnchor(0, 7, AudioAnchor("p", 11))))
    view.bind(page, false)
    view.setSelection(7, 0)
    view.toggleList(ParagraphList.CHECKLIST)
    view.measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY), 0)
    view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    fun tap(line: Int, x: Float) {
      val layout = requireNotNull(view.layout)
      val y = NotebookTextView.MARGIN + (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f
      for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
        val event = MotionEvent.obtain(0, 0, action, x, y, 0)
        assertTrue(view.onTouchEvent(event))
        event.recycle()
      }
    }
    tap(0, NotebookTextView.MARGIN + 20f)
    assertEquals(listOf(true, false), view.pageText.paragraphs.map { it.style.checked })
    tap(1, 640 - NotebookTextView.MARGIN - 20f)
    assertEquals(listOf(true, true), view.pageText.paragraphs.map { it.style.checked })
    assertEquals(page.anchors, view.pageText.anchors)
    assertEquals(7, view.selectionStart)
    assertEquals(0, view.selectionEnd)
    assertEquals(3, changes.size)
  }

  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  @Test fun listMarginsFollowCommittedTextIntoAnEmptyTrailingParagraph() {
    view.layoutParams = android.view.ViewGroup.LayoutParams(640, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
    view.bind(PageText("one"), false)
    view.setSelection(view.length())
    view.toggleList(ParagraphList.NUMBERED)
    val input = requireNotNull(view.onCreateInputConnection(EditorInfo()))
    input.commitText("\n", 1)
    assertEquals(ParagraphList.NUMBERED, view.formatting.paragraph.list)
    view.measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY), 0)
    view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    input.commitText("two", 1)
    assertEquals("one\ntwo", view.text.toString())
    assertEquals(7, view.selectionEnd)
    val lines = requireNotNull(view.layout)
    assertTrue(lines.getPrimaryHorizontal(0) > 30f)
    assertEquals(lines.getPrimaryHorizontal(0), lines.getPrimaryHorizontal(4), 0f)
    assertEquals(2, view.text.getSpans(0, view.length(), LeadingMarginSpan::class.java).size)
  }

  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  @Test fun anEditNearTheTopDoesNotInvalidateEveryFollowingParagraph() {
    view.bind(PageText("one\ntwo\nthree"), false)
    view.setSelection(0, view.length())
    view.toggleList(ParagraphList.NUMBERED)
    val last = view.text.getSpans(8, view.length(), LeadingMarginSpan::class.java).single()
    view.setSelection(1)
    view.text.insert(1, "X")
    assertEquals(9, view.text.getSpanStart(last))
    assertEquals(view.length(), view.text.getSpanEnd(last))
  }

  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  @Test fun replacingAnEntireListRemovesObsoleteDecorationsIncludingTheEmptyFinalLine() {
    view.bind(PageText("one\ntwo\n"), false)
    view.setSelection(0, view.length())
    view.toggleList(ParagraphList.BULLET)
    view.setSelection(view.length())
    view.toggleList(ParagraphList.CHECKLIST)
    view.text.replace(0, view.length(), "z")
    val spans = view.text.getSpans(0, view.length(), LeadingMarginSpan::class.java)
    assertEquals(view.pageText.paragraphs.size, spans.size)
    view.setSelection(0, 1)
    view.clearFormatting()
    assertTrue(view.text.getSpans(0, 1, LeadingMarginSpan::class.java).isEmpty())
  }

  @Test fun scriptsChangeBothMeasurementAndDrawingAndExactDecimalSizeSurvives() {
    view.bind(PageText("xy"), false)
    view.setSelection(2, 0)
    view.setFontSize(35.5f)
    for (script in listOf(TextScript.SUPERSCRIPT, TextScript.SUBSCRIPT)) {
      view.toggleScript(script)
      val span = view.text.getSpans(0, 2, MetricAffectingSpan::class.java).single()
      val measure = TextPaint(view.paint).also(span::updateMeasureState)
      val draw = TextPaint(view.paint).also(span::updateDrawState)
      assertEquals(draw.textSize, measure.textSize, 0f)
      assertTrue(draw.textSize < 35.5f)
      assertEquals(draw.baselineShift, measure.baselineShift)
      if (script == TextScript.SUPERSCRIPT) assertTrue(draw.baselineShift < 0) else assertTrue(draw.baselineShift > 0)
    }
    assertEquals(35.5f, view.formatting.style.fontSize)
    assertEquals(2, view.selectionStart)
    assertEquals(0, view.selectionEnd)
  }

  @Test fun anImeDraftSurvivesRebindingAndIsPublishedOnceWhenCompositionEnds() {
    val page = PageText("a ")
    view.bind(page, false)
    view.setSelection(2)
    view.toggleBold()
    val input = requireNotNull(view.onCreateInputConnection(EditorInfo()))
    input.setComposingText("caff", 1)
    input.setComposingText("caffè", 1)
    assertTrue(view.isComposingText)
    assertFalse(view.bind(PageText("other"), true))
    assertTrue(view.bind(page, false))
    assertTrue(changes.isEmpty())
    assertEquals("a caffè", view.text.toString())
    input.finishComposingText()
    assertEquals(PageText("a caffè", listOf(TextSpan(2, 7, TextStyle(bold = true)))), changes.single())
    assertEquals(7, view.selectionEnd)
    assertFalse(view.isComposingText)
  }

  @Test fun formattingDuringAnImeBatchUsesTheCommittedParagraphAndNeverPublishesTheDraft() {
    view.bind(PageText("one"), false)
    view.setSelection(3)
    val now = AudioAnchor("recording", 100)
    view.recordingTime = { now }
    val input = requireNotNull(view.onCreateInputConnection(EditorInfo()))
    input.beginBatchEdit()
    input.commitText("\ntwo", 1)
    view.toggleList(ParagraphList.BULLET)
    assertTrue(changes.isEmpty())
    input.endBatchEdit()
    assertEquals("one\ntwo", view.pageText.value)
    assertEquals(4, view.pageText.paragraphs.single().start)
    assertEquals(listOf(TextAnchor(3, 7, now)), view.pageText.anchors)
    assertEquals(7, view.selectionStart)
    assertEquals(7, view.selectionEnd)
    assertTrue(changes.all { it.value == "one\ntwo" })
  }

  @Test fun committingAndThenEndingCompositionDoesNotDuplicateTextOrCallbacks() {
    view.bind(PageText(), false)
    val input = requireNotNull(view.onCreateInputConnection(EditorInfo()))
    input.setComposingText("te", 1)
    input.commitText("tè 🧪", 1)
    input.finishComposingText()
    assertEquals(PageText("tè 🧪"), changes.single())
    assertEquals(5, view.selectionEnd)
    input.setComposingText("!", 1)
    view.finishEditing()
    assertEquals("tè 🧪!", changes.last().value)
    assertEquals(2, changes.size)
  }

  @Test fun commandsWorkAcrossParagraphsAndAllUndoShortcutsUseTheExternalHistory() {
    val page = PageText("a\nb", listOf(TextSpan(0, 1, TextStyle(bold = true))))
    view.bind(page, false)
    view.setSelection(3, 0)
    assertEquals(setOf(TextAttribute.BOLD), view.formatting.mixed)
    var undo = 0
    var redo = 0
    view.onUndo = { undo++ }
    view.onRedo = { redo++ }
    fun ctrl(key: Int, shift: Boolean = false) {
      val modifiers = KeyEvent.META_CTRL_ON or (if (shift) KeyEvent.META_SHIFT_ON else 0)
      assertTrue(view.onKeyDown(key, KeyEvent(1, 1, KeyEvent.ACTION_DOWN, key, 0, modifiers)))
    }
    ctrl(KeyEvent.KEYCODE_B)
    ctrl(KeyEvent.KEYCODE_I)
    ctrl(KeyEvent.KEYCODE_U)
    val style = TextStyle(bold = true, italic = true, underline = true)
    assertEquals(listOf(TextSpan(0, 3, style)), view.pageText.spans)
    assertEquals(3, view.selectionStart)
    assertEquals(0, view.selectionEnd)
    ctrl(KeyEvent.KEYCODE_Z)
    ctrl(KeyEvent.KEYCODE_Z, shift = true)
    ctrl(KeyEvent.KEYCODE_Y)
    view.onTextContextMenuItem(android.R.id.undo)
    assertEquals(2, undo)
    assertEquals(2, redo)
    assertEquals(3, changes.size)
    view.bind(page, false)
    assertEquals(setOf(TextAttribute.BOLD), view.formatting.mixed)
    assertEquals(3, changes.size)
  }

  @Test fun appearanceIsInSheetUnitsAndChangingTheThemeDoesNotRewriteContent() {
    val style = TextStyle(bold = true, italic = true, underline = true, strike = true,
      fontSize = 39.5f, color = Color.BLACK, highlight = Color.WHITE)
    val page = PageText("ink", listOf(TextSpan(0, 3, style)))
    view.bind(page, true)
    view.setSelection(1, 3)
    fun painted() = TextPaint(view.paint).also { paint ->
      view.text.getSpans(0, 3, MetricAffectingSpan::class.java).single().updateDrawState(paint)
    }
    val dark = painted()
    assertEquals(Color.WHITE, dark.color)
    assertEquals(Color.BLACK, dark.bgColor)
    assertEquals(39.5f, dark.textSize, 0f)
    assertTrue(dark.textSkewX < 0 && dark.isUnderlineText && dark.isStrikeThruText)
    assertEquals(28f, view.textSize, 0f)
    view.bind(page, false)
    assertEquals(Color.BLACK, painted().color)
    assertEquals(Color.WHITE, painted().bgColor)
    assertEquals(1, view.selectionStart)
    assertEquals(3, view.selectionEnd)
    assertTrue(changes.isEmpty())
    assertSame(page, view.pageText)
  }

  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  @Test fun theCursorMovesDownTheSheetAndNoPageGoesIntoSavedHierarchyState() {
    view.id = View.generateViewId()
    view.layoutParams = android.view.ViewGroup.LayoutParams(1080, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
    view.bind(PageText("start\nend"), false)
    view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
      View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
    view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    val first = requireNotNull(view.cursorRect())
    assertEquals(NotebookTextView.MARGIN, first.left)
    view.setSelection(6)
    assertTrue(requireNotNull(view.cursorRect()).top > first.top)
    val state = SparseArray<Parcelable>()
    view.saveHierarchyState(state)
    assertEquals(0, state.size())
  }

  @Test fun reflectedCaptureTimingUpdatesAreMergedBeforePublishingComposingText() {
    val before = PageText("a", anchors = listOf(TextAnchor(0, 1, AudioAnchor("ended", 120, 310))))
    val closed = before.copy(anchors = listOf(TextAnchor(0, 1, AudioAnchor("ended", 120, 300))))
    view.bind(before, false)
    view.setSelection(1)
    val input = requireNotNull(view.onCreateInputConnection(EditorInfo()))
    input.setComposingText("z", 1)
    assertTrue(view.bind(closed, false))
    assertTrue(view.isComposingText)
    input.finishComposingText()
    assertEquals("az", changes.last().value)
    assertEquals(closed.anchors, changes.last().anchors)
  }

  @Test fun formattingAfterImeSplitsACombiningCharacterIsAppliedAtTheNormalizedCursor() {
    view.bind(PageText("e\u0301"), false)
    view.setSelection(1)
    view.toggleBold()
    assertEquals(2, view.selectionStart)
    view.text.insert(view.selectionStart, "b")
    assertEquals("e\u0301b", changes.last().value)
    assertTrue(changes.last().spans.single().style.bold)
  }
}
