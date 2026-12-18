package dev.pampa.pampanotes.quaderno.text

import android.app.Application
import android.text.Editable
import android.text.SpannableStringBuilder
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.text.TextLink
import dev.pampa.pampanotes.core.quaderno.text.TextLinks
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class KeyboardLinksTest {
  private val view = NotebookTextView(ApplicationProvider.getApplicationContext())
  private val input = checkNotNull(view.onCreateInputConnection(EditorInfo()))
  private var scans = 0

  init {
    view.setEditableFactory(object : Editable.Factory() {
      override fun newEditable(source: CharSequence): Editable = object : SpannableStringBuilder(source) {
        override fun <T> getSpans(start: Int, end: Int, kind: Class<T>?): Array<T> {
          if (kind == LinkStyleSpan::class.java && start == 0 && end == length) scans++
          return super.getSpans(start, end, kind)
        }
      }
    })
  }

  private fun verify() {
    val value = view.text
    val applied = value.getSpans(0, value.length, LinkStyleSpan::class.java).map {
      TextLink(value.getSpanStart(it), value.getSpanEnd(it), it.url)
    }.sortedBy { it.start }
    assertEquals(value.toString(), view.pageText.value)
    assertEquals(TextLinks.find(view.pageText.value), applied)
  }

  private fun edit(start: Int, end: Int, value: String) {
    input.setSelection(start, end)
    input.commitText(value, 1)
  }

  @Test fun ordinaryTypingInALongLessonDoesNotRebuildLinkSpansForTheWholePage() {
    val text = "https://example.org/a " + "lezione con appunti di fisica\n".repeat(1500) + " mailto:a@example.org"
    view.bind(PageText(text), false)
    verify()
    view.setSelection(text.indexOf("fisica") + 2)
    scans = 0
    repeat(40) { input.commitText("a", 1) }
    assertEquals(0, scans)
    verify()
    scans = 0
    edit(0, 1, "x")
    assertTrue(scans > 0)
    verify()
  }

  @Test fun touchingDelimitersSchemesAndTheLinkLimitMatchesAFullScan() {
    val many = (0..500).joinToString(" ") { "https://example.org/$it" }
    for ((value, selected, replacement) in listOf(
      Triple("xhttps://example.org", 1..0, " "),
      Triple(" https://example.org", 0..0, "x"),
      Triple("https//example.org", 5..4, ":"),
      Triple("HTTPS://example.org", 5..5, ""),
      Triple("a mailto:a@example.org", 10..9, "b"),
      Triple("https://example.org/test(foo)).", 25..26, ""),
      Triple("a\nhttps://example.org", 1..1, ""),
      Triple("abc https://example.org", 0..2, "📝"),
      Triple("abc $many", 1..1, "x"),
      Triple(many, 0..0, "a"),
      Triple("z".repeat(500) + "https://example.org", 300..299, " "),
      Triple("שלום https://example.org", 0..2, "ש"),
    )) {
      view.bind(PageText(value), false)
      verify()
      edit(selected.first, selected.last + 1, replacement)
      verify()
    }
  }

  @Test fun aSequenceOfLocalCorrectionsAndComposingBatchesMatchesAFullScan() {
    val random = Random(4705)
    val chunks = listOf("a", "Z", " ", "\t", "\n", "\r", ":", "://", "https://example.org/",
      "mailto:a@example.com", "(", "))", ".", "שלום", "à", "e\u0301", "📝", "")
    view.bind(PageText("Note https://example.org/a e indirizzo mailto:m@example.org"), false)
    repeat(300) {
      val value = view.pageText.value
      val boundaries = (0..value.length).filter { at -> value.getOrNull(at)?.isLowSurrogate() != true }
      val left = boundaries.random(random)
      val end = boundaries.filter { it in left..left + 10 }.random(random)
      val inserted = chunks.random(random)
      if (it % 5 == 0) {
        input.beginBatchEdit()
        input.setSelection(left, end)
        input.setComposingText(inserted, 1)
        input.commitText(chunks.random(random), 1)
        input.endBatchEdit()
      } else edit(left, end, inserted)
      verify()
    }
  }
}
