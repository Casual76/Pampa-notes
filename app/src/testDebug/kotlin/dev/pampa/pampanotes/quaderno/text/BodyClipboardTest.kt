package dev.pampa.pampanotes.quaderno.text

import android.app.Application
import android.content.ClipData
import android.os.Parcel
import android.text.Annotation
import android.text.SpannableString
import android.text.Spanned
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BodyClipboardTest {
  private val list = ParagraphStyle(list = ParagraphList.BULLET)
  private fun parcel(text: CharSequence): CharSequence {
    val parcel = Parcel.obtain()
    return try {
      ClipData.newPlainText("", text).writeToParcel(parcel, 0)
      parcel.setDataPosition(0)
      checkNotNull(ClipData.CREATOR.createFromParcel(parcel).getItemAt(0).text)
    } finally { parcel.recycle() }
  }

  @Test fun clippingTheParagraphDoesNotMoveItsMarkerToAnotherSentence() {
    val src = PageText("prima\nseconda\nterza", paragraphs = listOf(0, 6, 14).map { ParagraphSpan(it, list) })
    val part = BodyClipboard.selection(src, 2, 15)
    assertEquals("ima\nseconda\nt", part.value)
    assertEquals(listOf(ParagraphSpan(4, list)), part.paragraphs)
    assertTrue(BodyClipboard.canCut(part, BodyClipboard.encode(part)))
    val target = PageTextEditor(PageText("xy"))
    target.select(1)
    assertTrue(target.paste(BodyClipboard.decode(parcel(BodyClipboard.encode(part)))))
    assertEquals("xima\nseconda\nty", target.page.value)
    assertEquals(listOf(ParagraphSpan(5, list)), target.page.paragraphs)
  }

  @Test fun aListItemCutAndReturnedBeforeAnUnrelatedParagraphKeepsItsBullet() {
    val src = PageText("Uno\nDue\nTre", paragraphs = listOf(ParagraphSpan(4, list)))
    val part = BodyClipboard.selection(src, 4, 8)
    val target = PageTextEditor(src)
    target.replace(4, 8, "")
    target.select(4)
    assertTrue(target.paste(BodyClipboard.decode(parcel(BodyClipboard.encode(part)))))
    assertEquals(src, target.page)
  }

  @Test fun aTableWithoutItsAnnotationRemainsReadableAndCannotAuthorizeACut() {
    val table = TextTable("not-sent", 1, listOf(listOf("caffè", "☕"), listOf("luce", "ambra")))
    val source = PageText("A\nZ", anchors = listOf(TextAnchor(0, 1, AudioAnchor("recording", 100))),
      tables = listOf(table))
    val encoded = BodyClipboard.encode(source) as Spanned
    val plain = encoded.toString()
    assertEquals("A\ncaffè\t☕\nluce\tambra\nZ", plain)
    assertFalse(BodyClipboard.canCut(source, plain))
    assertEquals(PageText(plain), BodyClipboard.decode(plain))
    assertTrue(BodyClipboard.decode(encoded).anchors.isEmpty())
    val meta = encoded.getSpans(0, encoded.length, Annotation::class.java).single()
    for (item in listOf("caffè", "ambra", "not-sent", "recording"))
      assertFalse(meta.key.contains(item) || meta.value.contains(item))
    // Invalid dimensions, overlapping blocks and an incomplete selection all
    // preserve every character in the visible representation.
    for (header in listOf("", "5,true,0", "12,true,2147483647", "1,true,1", "3,false," + "0,".repeat(800))) {
      val broken = SpannableString(plain).apply {
        setSpan(Annotation(meta.key, header), 1, length - 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      }
      assertEquals(PageText(plain), BodyClipboard.decode(broken))
    }
    val twice = SpannableString(encoded)
    twice.setSpan(Annotation(meta.key, meta.value), 1, twice.length - 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    assertEquals(PageText(plain), BodyClipboard.decode(twice))
    val clipped = encoded.subSequence(0, encoded.length - 3)
    assertEquals(PageText(clipped.toString()), BodyClipboard.decode(clipped))
  }

  @Test fun annotationsAndNativeCharacterStylesRoundTripTogether() {
    val random = Random(21)
    val words = listOf("a", "🎨", "は", "b\tc", "a\nb", "e\u0301", "", "زيت", "אור")
    repeat(120) { run ->
      val lines = List(random.nextInt(2, 12)) { words.random(random).replace('\n', ' ') }
      val body = lines.joinToString("\n")
      val borders = body.indices.filter { body[it] == '\n' }
      val tables = borders.filterIndexed { i, _ -> i == 0 || random.nextBoolean() }.map { at ->
        val cols = random.nextInt(1, 5)
        TextTable(offset = at, rows = List(random.nextInt(1, 5)) { List(cols) { words.random(random) } },
          headerRow = random.nextBoolean())
      }
      val style = ParagraphStyle(ParagraphAlignment.entries.random(random), random.nextInt(7),
        ParagraphList.NUMBERED, lineSpacing = listOf(100, 115, 150, 200).random(random), quote = random.nextBoolean())
      val paragraphs = (listOf(0) + borders.map { it + 1 }).map {
        ParagraphSpan(it, style, random.nextBoolean(), 1 + run, listOf(null, true, false).random(random))
      }
      val spans = listOf(TextSpan(0, body.length, TextStyle(bold = true, underline = true)))
      val source = PageText(body, spans, paragraphs = paragraphs, tables = tables)
      val encoded = parcel(BodyClipboard.encode(source))
      assertTrue("run $run", BodyClipboard.canCut(source, encoded))
      val target = PageTextEditor(PageText())
      assertTrue(target.paste(BodyClipboard.decode(encoded)))
      val restored = target.page.tables.mapIndexed { i, table -> table.copy(id = tables[i].id) }
      assertEquals("run $run", source, target.page.copy(tables = restored))
    }
  }
}
