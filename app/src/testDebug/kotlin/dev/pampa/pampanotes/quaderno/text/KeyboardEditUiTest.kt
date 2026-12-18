package dev.pampa.pampanotes.quaderno.text

import android.app.Application
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.model.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 34, 35], application = Application::class)
class KeyboardEditUiTest {
  private val view = NotebookTextView(ApplicationProvider.getApplicationContext())
  private val changes = mutableListOf<PageText>()
  private val input = checkNotNull(view.onCreateInputConnection(EditorInfo()))
  private val bold = TextStyle(bold = true)
  private val italic = TextStyle(italic = true)

  init { view.onChange = { changes.add(it) } }

  @Test fun reconfirmingTheComposedWordDoesNotSwitchOffBoldForTheNextCharacter() {
    view.bind(PageText("ab"), false)
    view.setSelection(2)
    view.toggleBold()
    assertTrue(view.formatting.style.bold)
    input.setComposingRegion(0, 2)
    input.commitText("ab", 1)
    assertTrue(changes.isEmpty())
    assertEquals(2, view.selectionStart)
    assertEquals(2, view.selectionEnd)
    assertTrue(view.formatting.style.bold)
    input.commitText("x", 1)
    assertEquals(PageText("abx", listOf(TextSpan(2, 3, bold))), changes.single())
  }

  @Test fun eachCorrectionKeepsItsOwnStyleAcrossOneImeBatch() {
    val original = PageText("ab", listOf(TextSpan(0, 1, bold), TextSpan(1, 2, italic)))
    view.bind(original, false)
    input.beginBatchEdit()
    input.setSelection(0, 1)
    input.commitText("A", 1)
    input.setSelection(1, 2)
    input.commitText("B", 1)
    assertTrue(changes.isEmpty())
    input.endBatchEdit()
    assertEquals(original.copy(value = "AB"), changes.single())
    input.finishComposingText()
    assertEquals(1, changes.size)
    assertEquals(2, view.selectionStart)
    assertEquals(2, view.selectionEnd)
  }

  @Test fun correctionsDoNotBorrowTheStyleReservedForANewCharacter() {
    val source = PageText("un po", listOf(TextSpan(3, 5, italic)))
    view.bind(source, false)
    view.setSelection(3)
    view.toggleBold()
    input.beginBatchEdit()
    input.setSelection(0, 3)
    input.commitText("un ", 1)
    input.setSelection(3, 5)
    input.commitText("Po", 1)
    input.endBatchEdit()
    assertEquals(source.copy(value = "un Po"), changes.single())
  }

  @Test fun styleAtTheCaretIsKeptThroughBatchOrRepeatedComposition() {
    for (batch in listOf(true, false)) {
      changes.clear()
      view.bind(PageText("ab"), false)
      view.setSelection(2)
      view.toggleBold()
      assertTrue(view.formatting.style.bold)
      if (batch) {
        input.beginBatchEdit()
        input.setComposingRegion(0, 2)
        input.commitText("ab", 1)
        input.commitText("x", 1)
        input.endBatchEdit()
      } else {
        input.setComposingRegion(0, 2)
        input.setComposingText("ab", 1)
        input.setComposingText("abx", 1)
        input.finishComposingText()
      }
      assertEquals("batch=$batch", PageText("abx", listOf(TextSpan(2, 3, bold))), changes.single())
    }
  }

  @Test fun theFinalSelectionDecidesWhetherToKeepTheStyleAfterAnEcho() {
    view.bind(PageText("abc"), false)
    view.setSelection(1)
    view.toggleItalic()
    input.beginBatchEdit()
    input.setComposingRegion(0, 3)
    input.commitText("abc", 1)
    input.setSelection(1, 1)
    input.endBatchEdit()
    assertTrue(changes.isEmpty())
    assertTrue(view.formatting.style.italic)
    input.beginBatchEdit()
    input.setComposingRegion(0, 3)
    input.commitText("abc", 1)
    input.setSelection(2, 2)
    input.endBatchEdit()
    assertFalse(view.formatting.style.italic)
    input.commitText("D", 1)
    assertEquals(PageText("abDc"), changes.single())
  }

  @Test fun addingOrDeletingASpaceDoesNotSpreadTheFirstWordsStyle() {
    for (add in listOf(true, false)) {
      changes.clear()
      val second = if (add) 1 else 2
      view.bind(PageText(if (add) "ab" else "a b", listOf(TextSpan(0, 1, bold), TextSpan(second, second + 1, italic))), false)
      input.beginBatchEdit()
      input.setSelection(0, 1)
      input.commitText("A", 1)
      if (add) input.commitText(" ", 1) else input.deleteSurroundingText(0, 1)
      val pos = if (add) 2 else 1
      input.setSelection(pos, pos + 1)
      input.commitText("B", 1)
      input.endBatchEdit()
      assertEquals(PageText(if (add) "A B" else "AB", listOf(
        TextSpan(0, pos, bold), TextSpan(pos, pos + 1, italic),
      )), changes.single())
    }
  }

  @Test fun anInsertedLetterKeepsItsStyleWhenItsLeftNeighbourIsDeletedLater() {
    val original = PageText("ab", listOf(TextSpan(0, 1, bold), TextSpan(1, 2, italic)))
    for (useDelete in listOf(true, false)) {
      changes.clear()
      view.bind(original, false)
      view.setSelection(1)
      input.beginBatchEdit()
      input.commitText("x", 0)
      // API 26 can leave the caret after the insertion for newCursorPosition = 0.
      // Set the same position on all releases before deleting the original letter.
      input.setSelection(1, 1)
      assertEquals("axb", view.text.toString())
      if (useDelete) input.deleteSurroundingText(1, 0) else {
        input.setSelection(0, 1)
        input.commitText("", 1)
      }
      input.endBatchEdit()
      assertEquals(original.copy(value = "xb"), changes.single())
    }
  }

  @Test fun aStyleChosenForTypingSurvivesDeletingTheNextCharacterInEitherOrder() {
    for (insertFirst in listOf(false, true)) for (removeBold in listOf(false, true)) {
      changes.clear()
      val styles = if (removeBold) listOf(TextSpan(0, 3, bold)) else emptyList()
      view.bind(PageText("a b", styles), false)
      view.setSelection(1)
      view.toggleBold()
      input.beginBatchEdit()
      if (insertFirst) input.commitText(",", 1)
      input.deleteSurroundingText(0, 1)
      if (!insertFirst) input.commitText(",", 1)
      input.endBatchEdit()
      val expected = if (removeBold) listOf(TextSpan(0, 1, bold), TextSpan(2, 3, bold)) else listOf(TextSpan(1, 2, bold))
      assertEquals("insertFirst=$insertFirst removeBold=$removeBold", PageText("a,b", expected), changes.single())
    }
  }

  @Test fun anEarlierCorrectionOnThePageCannotResetAnInsertedCharactersStyle() {
    view.bind(PageText("ab"), false)
    view.setSelection(2)
    view.toggleBold()
    input.beginBatchEdit()
    input.commitText("x", 1)
    input.setSelection(0, 1)
    input.commitText("A", 1)
    input.setSelection(3, 3)
    input.endBatchEdit()
    assertEquals(PageText("Abx", listOf(TextSpan(2, 3, bold))), changes.single())
  }

  @Test fun aCombiningMarkAndAnEmojiModifierKeepTheBaseStyle() {
    for ((base, suffix) in listOf("e" to "\u0301", "👍" to "🏿", "👩" to "\u200d🔬")) {
      changes.clear()
      view.bind(PageText(base), false)
      view.setSelection(base.length)
      view.toggleBold()
      input.setComposingRegion(0, base.length)
      input.setComposingText(base + suffix + "x", 1)
      input.finishComposingText()
      val n = base.length + suffix.length
      assertEquals(PageText(base + suffix + "x", listOf(TextSpan(n, n + 1, bold))), changes.single())
    }
  }

  @Test fun anEchoOfAnAdjacentRepeatedLetterDoesNotSwapTheTwoVoiceReferences() {
    val old = AudioAnchor("part", 40, 100)
    val fresh = AudioAnchor("part", 240, 280)
    view.bind(PageText("a", anchors = listOf(TextAnchor(0, 1, old))), false)
    view.recordingTime = { fresh }
    view.setSelection(0)
    view.toggleBold()
    input.beginBatchEdit()
    input.setComposingRegion(0, 1)
    input.commitText("a", 0)
    input.commitText("a", 1)
    input.endBatchEdit()
    assertEquals(PageText("aa", listOf(TextSpan(0, 1, bold)),
      listOf(TextAnchor(0, 1, fresh), TextAnchor(1, 2, old))), changes.single())
  }

  @Test fun matchingPartOfANeighbouringCorrectionKeepsItsOwnTimeEvenAfterAShift() {
    val old = AudioAnchor("part", 40, 100)
    val fresh = AudioAnchor("part", 240, 280)
    view.bind(PageText("ab", anchors = listOf(TextAnchor(0, 1, old))), false)
    view.recordingTime = { fresh }
    view.setSelection(0)
    view.toggleBold()
    input.beginBatchEdit()
    input.commitText("a", 1)
    input.setSelection(1, 3)
    input.commitText("aB", 1)
    input.endBatchEdit()
    assertEquals(PageText("aaB", listOf(TextSpan(0, 1, bold)), listOf(
      TextAnchor(0, 1, fresh), TextAnchor(1, 2, old), TextAnchor(2, 3, fresh)
    )), changes.single())
  }

  @Test fun recomposingAnInsertionKeepsItsPlaceInTheSequenceOfCommands() {
    view.bind(PageText("ab", listOf(TextSpan(0, 1, bold), TextSpan(1, 2, italic))), false)
    view.setSelection(1)
    input.beginBatchEdit()
    input.commitText("x", 1)
    input.setSelection(0, 1)
    input.commitText("", 1)
    input.setComposingRegion(0, 1)
    input.commitText("xy", 1)
    input.endBatchEdit()
    assertEquals(PageText("xyb", listOf(TextSpan(0, 2, bold), TextSpan(2, 3, italic))), changes.single())
  }

  @Test fun theSpaceReinsertedWithAWordDoesNotConsumeTheTypingStyle() {
    view.bind(PageText("a b"), false)
    view.setSelection(1)
    view.toggleBold()
    input.beginBatchEdit()
    input.deleteSurroundingText(0, 1)
    input.commitText(" x", 1)
    input.endBatchEdit()
    assertEquals(PageText("a xb", listOf(TextSpan(2, 3, bold))), changes.single())
  }

  @Test fun anExtraMarkInItsOwnCommitDoesNotConsumeTheNextLettersStyle() {
    view.bind(PageText("e"), false)
    view.setSelection(1)
    view.toggleBold()
    input.commitText("\u0301", 1)
    assertEquals(PageText("e\u0301"), view.pageText)
    input.commitText("x", 1)
    assertEquals(PageText("e\u0301x", listOf(TextSpan(2, 3, bold))), view.pageText)
  }

  @Test fun aFlagPairSharesOneStyleAndTheNextFlagCanStartANewOne() {
    view.bind(PageText("🇮"), false)
    view.setSelection(2)
    view.toggleBold()
    input.commitText("🇹🇫🇷x", 1)
    assertEquals(PageText("🇮🇹🇫🇷x", listOf(TextSpan(4, 9, bold))), changes.single())
  }

  @Test fun anEchoBetweenTwoCorrectionsCannotRemoveAParagraphStyle() {
    val quote = ParagraphSpan(2, ParagraphStyle(quote = true))
    val original = PageText("a\nbc", paragraphs = listOf(quote))
    view.bind(original, false)
    input.beginBatchEdit()
    input.setSelection(0, 1)
    input.commitText("A", 1)
    input.setSelection(1, 3)
    input.commitText("\nb", 1)
    input.setSelection(3, 4)
    input.commitText("C", 1)
    input.endBatchEdit()
    assertEquals(original.copy(value = "A\nbC"), changes.single())
  }

  @Test fun deletingOnBothSidesOfAWordDuringRecordingDoesNotTimeTheWord() {
    view.bind(PageText(" abc "), false)
    view.recordingTime = { AudioAnchor("part", 80, 120) }
    view.setSelection(4)
    input.beginBatchEdit()
    input.setComposingRegion(1, 4)
    input.deleteSurroundingText(1, 1)
    input.commitText("abc", 1)
    input.endBatchEdit()
    assertEquals(PageText("abc"), changes.single())
  }

  @Test fun explicitlyReconfirmingALineBreakKeepsItDistinctFromTheInsertedOne() {
    val old = AudioAnchor("part", 10, 20)
    val fresh = AudioAnchor("part", 80, 120)
    view.bind(PageText("a\nb", anchors = listOf(TextAnchor(1, 2, old))), false)
    view.recordingTime = { fresh }
    view.setSelection(1)
    input.beginBatchEdit()
    input.commitText("\n", 1)
    input.setSelection(2, 3)
    input.commitText("\n", 1)
    input.endBatchEdit()
    assertEquals(PageText("a\n\nb", anchors = listOf(
      TextAnchor(1, 2, fresh), TextAnchor(2, 3, old),
    )), changes.single())
  }

  @Test fun confirmingTheFollowingWordDoesNotConsumeTheStyleAfterACombiningMark() {
    view.bind(PageText("eb"), false)
    view.setSelection(1)
    view.toggleBold()
    input.beginBatchEdit()
    input.commitText("\u0301", 1)
    input.setSelection(2, 3)
    input.commitText("b", 1)
    input.setSelection(2, 2)
    input.endBatchEdit()
    input.commitText("x", 1)
    assertEquals(PageText("e\u0301xb", listOf(TextSpan(2, 3, bold))), view.pageText)
  }
}
