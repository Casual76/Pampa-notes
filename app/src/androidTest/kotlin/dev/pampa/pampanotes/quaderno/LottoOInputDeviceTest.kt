package dev.pampa.pampanotes.quaderno

import android.view.inputmethod.EditorInfo
import dev.pampa.pampanotes.core.quaderno.diagnostics.PerfSeries
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.ParagraphList
import dev.pampa.pampanotes.core.quaderno.model.ParagraphSpan
import dev.pampa.pampanotes.core.quaderno.model.ParagraphStyle
import dev.pampa.pampanotes.core.quaderno.model.TextSpan
import dev.pampa.pampanotes.core.quaderno.model.TextStyle
import dev.pampa.pampanotes.core.quaderno.text.TextLink
import dev.pampa.pampanotes.core.quaderno.text.TextLinks
import dev.pampa.pampanotes.quaderno.text.LinkStyleSpan
import dev.pampa.pampanotes.quaderno.text.NotebookTextView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

/** Local InputConnection calls on the main thread. No system keyboard, clipboard or user library. */
class LottoOInputDeviceTest : LongNoteDeviceBench() {
  @Test fun o01ImeBatchAndLinkPositions() = probe("O01", generate = false) {
    withContext(Dispatchers.Main.immediate) {
      val view = NotebookTextView(context)
      val input = checkNotNull(view.onCreateInputConnection(EditorInfo()))
      val bold = TextStyle(bold = true)
      val styles = listOf(TextSpan(0, 1, bold), TextSpan(1, 2, TextStyle(italic = true)))
      val original = PageText("ab https://example.org/a", styles)
      view.bind(original, false)
      var edits = 0
      view.onChange = { edits++ }
      input.beginBatchEdit()
      input.setSelection(0, 1)
      input.commitText("A", 1)
      input.setSelection(1, 2)
      input.commitText("B", 1)
      assertEquals(0, edits)
      input.endBatchEdit()
      assertEquals(1, edits)
      assertEquals(original.copy(value = "AB https://example.org/a"), view.pageText)

      input.setSelection(0, 0)
      view.toggleBold()
      val chosen = view.formatting.style
      input.setComposingRegion(0, 2)
      input.commitText("AB", 0)
      assertEquals(1, edits)
      assertEquals(0, view.selectionStart)
      assertEquals(chosen, view.formatting.style)
      input.commitText("è📝", 1)
      assertEquals(2, edits)
      assertEquals("è📝AB https://example.org/a", view.pageText.value)
      verifyLinks(view, 1)

      val colon = view.pageText.value.indexOf(':')
      input.setSelection(colon, colon + 1)
      input.commitText("", 1)
      verifyLinks(view, 0)
      input.commitText(":", 1)
      verifyLinks(view, 1)
    }
    report("phase=verify styles=2 links=1")
  }

  /** Times synchronous commitText only. Both verification and the initial layout are outside it. */
  @Test fun o02TypingInALongLesson() = probe("O02", generate = false) {
    val page = lesson()
    val warmup = if (emulated) 2 else 35
    val count = if (emulated) 7 else 101
    for (offset in listOf(100_072, page.value.length)) {
      val times = PerfSeries(count)
      val view = withContext(Dispatchers.Main.immediate) {
        NotebookTextView(context).also {
          it.bind(page, false)
          it.setSelection(offset)
        }
      }
      var changes = 0
      val input = withContext(Dispatchers.Main.immediate) {
        view.onChange = { changes++ }
        checkNotNull(view.onCreateInputConnection(EditorInfo()))
      }
      for (i in -warmup until count) {
        withContext(Dispatchers.Main.immediate) {
          val start = System.nanoTime()
          val accepted = input.commitText("x", 1)
          val elapsed = System.nanoTime() - start
          assertTrue(accepted)
          if (i >= 0) times.record(elapsed)
        }
      }
      withContext(Dispatchers.Main.immediate) {
        val added = count + warmup
        assertEquals(added, changes)
        assertEquals(page.value.replaceRange(offset, offset, "x".repeat(added)), view.pageText.value)
        assertEquals(offset + added, view.selectionStart)
        assertEquals(page.spans.size, view.pageText.spans.size)
        assertEquals(page.paragraphs.size, view.pageText.paragraphs.size)
        verifyLinks(view, 250)
      }
      val stats = times.summary()
      assertEquals(count.toLong(), stats.count)
      report("phase=input chars=${page.value.length} start=$offset warmup=$warmup count=${stats.count} " +
        "p50Ms=${stats.p50Ms} p95Ms=${stats.p95Ms} maxMs=${stats.maxMs} links=250")
    }
  }

  private fun verifyLinks(view: NotebookTextView, count: Int) {
    val body = view.text
    val spans = body.getSpans(0, body.length, LinkStyleSpan::class.java).map {
      TextLink(body.getSpanStart(it), body.getSpanEnd(it), it.url)
    }.sortedBy { it.start }
    assertEquals(count, spans.size)
    assertEquals(TextLinks.find(view.pageText.value), spans)
  }

  private fun lesson(): PageText {
    val body = StringBuilder(200_000)
    val runs = mutableListOf<TextSpan>()
    val paragraphs = mutableListOf<ParagraphSpan>()
    repeat(1000) { i ->
      val start = body.length
      val label = if (i % 2 == 0) "Esercizio" else "Osservazione"
      val action = if (i % 4 == 1) "https://example.org/a/$i." else "Ripetere la misura a casa."
      val line = "$label $i. Una misura di temperatura richiede di annotare le unità e lo strumento. $action"
      body.append(line.padEnd(199, ' ')).append('\n')
      runs += TextSpan(start, start + label.length, if (i % 2 == 0) TextStyle(bold = true) else TextStyle(italic = true))
      val style = when (i % 8) {
        0, 1 -> ParagraphStyle(list = ParagraphList.NUMBERED)
        4 -> ParagraphStyle(quote = true, lineSpacing = 115)
        6 -> ParagraphStyle(list = ParagraphList.CHECKLIST)
        else -> null
      }
      if (style != null) paragraphs += ParagraphSpan(start, style)
    }
    body[body.lastIndex] = '.'
    return PageText(body.toString(), runs, paragraphs = paragraphs)
  }
}
