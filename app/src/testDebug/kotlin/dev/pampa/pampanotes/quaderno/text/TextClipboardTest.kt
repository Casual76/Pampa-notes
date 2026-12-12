package dev.pampa.pampanotes.quaderno.text

import android.app.Application
import android.content.ClipData
import android.graphics.Typeface
import android.os.Parcel
import android.text.Selection
import android.text.SpannableString
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.SubscriptSpan
import android.text.style.SuperscriptSpan
import android.text.style.URLSpan
import android.text.style.UnderlineSpan
import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.ParagraphList
import dev.pampa.pampanotes.core.quaderno.model.ParagraphSpan
import dev.pampa.pampanotes.core.quaderno.model.ParagraphStyle
import dev.pampa.pampanotes.core.quaderno.model.TextAnchor
import dev.pampa.pampanotes.core.quaderno.model.TextScript
import dev.pampa.pampanotes.core.quaderno.model.TextSpan
import dev.pampa.pampanotes.core.quaderno.model.TextStyle
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, manifest = Config.NONE)
class TextClipboardTest {
  private val ink = 0xff124578.toInt()
  private val mark = 0x66ffffff
  private val bold = TextStyle(bold = true)
  private val rich = TextStyle(
    bold = true, italic = true, underline = true, strike = true,
    color = ink, highlight = mark, fontSize = 31.5f, script = TextScript.SUPERSCRIPT,
  )

  @Test fun onlyCharactersAndStandardInlineStylesSurviveAClipDataParcel() {
    val page = PageText(
      "a🧪e\u0301\nב",
      listOf(TextSpan(1, 5, rich), TextSpan(6, 7, TextStyle(script = TextScript.SUBSCRIPT))),
      anchors = listOf(TextAnchor(1, 5, AudioAnchor("private", 123))),
      paragraphs = listOf(ParagraphSpan(0, ParagraphStyle(list = ParagraphList.BULLET))),
    )
    val restored = parcel(page)
    assertEquals(1, restored.itemCount)
    val item = restored.getItemAt(0)
    assertNull(item.htmlText)
    assertNull(item.uri)
    assertNull(item.intent)
    val text = item.text as Spanned
    assertEquals(page.value, text.toString())
    val spans = text.getSpans(0, text.length, Any::class.java)
    assertEquals(8, spans.size)
    assertEquals(setOf(
      StyleSpan::class.java, UnderlineSpan::class.java, StrikethroughSpan::class.java,
      ForegroundColorSpan::class.java, BackgroundColorSpan::class.java, RelativeSizeSpan::class.java,
      SuperscriptSpan::class.java, SubscriptSpan::class.java,
    ), spans.map { it.javaClass }.toSet())
    assertEquals(Typeface.BOLD_ITALIC, spans.filterIsInstance<StyleSpan>().single().style)
    for (span in spans) {
      assertEquals(if (span is SubscriptSpan) 6 else 1, text.getSpanStart(span))
      assertEquals(if (span is SubscriptSpan) 7 else 5, text.getSpanEnd(span))
      assertEquals(Spanned.SPAN_EXCLUSIVE_EXCLUSIVE, text.getSpanFlags(span))
    }
    assertEquals(PageText(page.value, page.spans), TextClipboard.decode(text))
  }

  @Test fun overlappingNativeStylesCombineAndRestoreEarlierValuesAtTheirEnds() {
    val text = SpannableString("a🦊bcde").apply {
      style(StyleSpan(Typeface.BOLD), 0, 4)
      style(StyleSpan(Typeface.ITALIC), 1, 5)
      style(ForegroundColorSpan(ink), 0, 5)
      style(ForegroundColorSpan(mark), 1, 3)
      style(UnderlineSpan(), 1, 3)
      style(StrikethroughSpan(), 1, 3)
      style(BackgroundColorSpan(ink), 1, 3)
      style(SuperscriptSpan(), 1, 3)
      style(SubscriptSpan(), 5, 6)
    }
    assertEquals(PageText(text.toString(), listOf(
      TextSpan(0, 1, bold.copy(color = ink)),
      TextSpan(1, 3, rich.copy(color = mark, highlight = ink, fontSize = null)),
      TextSpan(3, 4, bold.copy(italic = true, color = ink)),
      TextSpan(4, 5, TextStyle(italic = true, color = ink)),
      TextSpan(5, 6, TextStyle(script = TextScript.SUBSCRIPT)),
    )), TextClipboard.decode(text))
  }

  @Test fun nativeSizesApplyInOrderAndRelativeSizesStartFromTheBody() {
    val text = SpannableString("abcd").apply {
      style(AbsoluteSizeSpan(24), 0, 2)
      style(RelativeSizeSpan(1.5f), 1, 3)
      style(AbsoluteSizeSpan(18, true), 3, 4)
    }
    val expected = listOf(24f, 36f, 42f, 18f).mapIndexed { i, size -> TextSpan(i, i + 1, TextStyle(fontSize = size)) }
    assertEquals(PageText("abcd", expected), TextClipboard.decode(text))
  }

  @Test fun sizesRemainExactEvenWhenDivisionByTheBodySizeRounds() {
    val sizes = listOf(1f, 15.5f, 28.1f, 31f, 31.5f, 144f, 512f)
    val page = PageText("a".repeat(sizes.size), sizes.mapIndexed { i, size ->
      TextSpan(i, i + 1, TextStyle(fontSize = size))
    })
    assertEquals(page, TextClipboard.decode(requireNotNull(parcel(page).getItemAt(0).text)))
  }

  @Test fun overlappingModelRunsUseEditorPrecedenceAndEqualNeighborsAreMerged() {
    val page = PageText("abcd", listOf(
      TextSpan(1, 4, TextStyle(color = ink)), TextSpan(0, 2, bold), TextSpan(2, 3, bold),
    ))
    assertEquals(PageText("abcd", listOf(
      TextSpan(0, 1, bold), TextSpan(1, 3, bold.copy(color = ink)), TextSpan(3, 4, TextStyle(color = ink)),
    )), TextClipboard.decode(TextClipboard.encode(page)))
    val text = SpannableString("ab").apply {
      style(StyleSpan(Typeface.BOLD), 0, 1)
      style(StyleSpan(Typeface.BOLD), 1, 2)
    }
    assertEquals(PageText("ab", listOf(TextSpan(0, 2, bold))), TextClipboard.decode(text))
  }

  @Test fun plainTextIsLiteralAndCustomSpansAndSelectionAreNeverCopiedOrInvoked() {
    val value = "<b>🧡</b>\r\n\uFFFC"
    val text = SpannableString(value).apply {
      style(URLSpan("ignored"))
      style(object : ForegroundColorSpan(ink) {
        override fun getForegroundColor(): Int = error("Custom span was read")
      })
      style(StyleSpan(Typeface.BOLD), 3, 5)
      Selection.setSelection(this, 1, 5)
    }
    val page = TextClipboard.decode(text)
    assertEquals(PageText(value, listOf(TextSpan(3, 5, bold))), page)
    val encoded = TextClipboard.encode(page) as Spanned
    assertEquals(-1, Selection.getSelectionStart(encoded))
    assertTrue(encoded.getSpans(0, encoded.length, Any::class.java).single() is StyleSpan)
    assertEquals(PageText(value), TextClipboard.decode(value))
    assertEquals("", TextClipboard.encode(PageText()))
    assertEquals(PageText(), TextClipboard.decode(""))
  }

  @Test fun temporaryOrEmptyNativeMarkersDoNotBecomeFormatting() {
    val text = SpannableString("ab").apply {
      setSpan(UnderlineSpan(), 0, 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE or Spanned.SPAN_COMPOSING)
      setSpan(StyleSpan(Typeface.BOLD), 1, 1, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
      style(StyleSpan(Typeface.NORMAL))
    }
    assertEquals(PageText("ab"), TextClipboard.decode(text))
  }

  @Test fun anUnreadableSpanTableDoesNotDiscardItsCharacters() {
    val source = SpannableString("word").apply { style(UnderlineSpan()) }
    val broken = object : Spanned by source {
      override fun toString() = source.toString()
      override fun getSpanStart(tag: Any?): Int = throw IllegalStateException()
    }
    assertEquals(PageText("word"), TextClipboard.decode(broken))
  }

  @Test fun brokenUtf16IsRepairedWithoutMovingOrDroppingValidCharacters() {
    val broken = "A\uDC00🦊B\uD800"
    val valid = "A\uFFFD🦊B\uFFFD"
    assertEquals(PageText(valid), TextClipboard.decode(SpannableString(broken).apply { style(UnderlineSpan()) }))
    assertEquals(valid, TextClipboard.encode(PageText(broken)))
  }

  @Test fun invalidOffsetsIncludingHalfASurrogateFallBackToTheWholePlainText() {
    val value = "a🦊b"
    for ((start, end) in listOf(0 to 2, 2 to 4)) {
      val text = SpannableString(value).apply {
        style(UnderlineSpan())
        style(StyleSpan(Typeface.ITALIC), start, end)
      }
      assertEquals(PageText(value), TextClipboard.decode(text))
    }
    for ((start, end) in listOf(0 to 2, 2 to 4, -1 to 1, 0 to 5, 1 to 1, 4 to 1)) {
      assertEquals(value, TextClipboard.encode(PageText(value, listOf(TextSpan(start, end, bold)))))
    }
  }

  @Test fun dubiousFormattingDoesNotLeakPartialRunsOrInvalidSizes() {
    for (span in listOf(
      RelativeSizeSpan(Float.NaN), RelativeSizeSpan(Float.POSITIVE_INFINITY), RelativeSizeSpan(-1f),
      RelativeSizeSpan(0.01f), AbsoluteSizeSpan(0), AbsoluteSizeSpan(513), StyleSpan(128), SubscriptSpan(),
    )) {
      val text = SpannableString("abc").apply {
        style(UnderlineSpan(), 0, 1)
        style(SuperscriptSpan(), 1, 3)
        style(span, 2, 3)
      }
      assertEquals(PageText("abc"), TextClipboard.decode(text))
    }
    for (size in listOf(Float.NaN, 0f, 513f)) {
      val page = PageText("a", listOf(TextSpan(0, 1, rich.copy(fontSize = size))))
      assertEquals("a", TextClipboard.encode(page))
    }
  }

  @Test fun hugeOrExcessivelyStyledInputPreservesAllTextAndDropsFormatting() {
    val value = "a🧪".repeat(100_000)
    assertEquals(PageText(value), TextClipboard.decode(SpannableString(value).apply { style(UnderlineSpan()) }))
    assertEquals(value, TextClipboard.encode(PageText(value, listOf(TextSpan(0, 1, rich)))))
    for (count in listOf(100, 2_000)) {
      val dense = SpannableString("abcdef").apply { repeat(count) { style(UnderlineSpan()) } }
      assertEquals(PageText("abcdef"), TextClipboard.decode(dense))
    }
    val word = "a".repeat(500)
    val page = PageText(word, word.indices.map { TextSpan(it, it + 1, rich.copy(color = ink + it)) })
    assertEquals(word, TextClipboard.encode(page))
  }

  private fun parcel(page: PageText): ClipData {
    val clip = ClipData.newPlainText(null, TextClipboard.encode(page))
    val parcel = Parcel.obtain()
    return try {
      clip.writeToParcel(parcel, 0)
      parcel.setDataPosition(0)
      ClipData.CREATOR.createFromParcel(parcel)
    } finally {
      parcel.recycle()
    }
  }

  private fun SpannableString.style(span: Any, start: Int = 0, end: Int = length) =
    setSpan(span, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
}
