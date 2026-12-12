package dev.pampa.pampanotes.core.quaderno.samsung

import org.junit.Assert.*
import org.junit.Test

internal fun SamsungFixture.textRange(
  kind: Int, start: Int, end: Int, payload: SamsungFixture.Bytes.() -> Unit,
) = bytes {
  val data = bytes(payload)
  short(16 + data.size)
  int(kind); int(start); int(end); int(0x10203040)
  write(data)
}

internal fun SamsungFixture.styledBody(
  value: String, vararg styles: ByteArray,
  paragraph: ByteArray = textRange(7, 0, value.length + 1) { int(1) },
): ByteArray {
  val record = bytes {
    int(value.length); write(value.toByteArray(Charsets.UTF_16LE))
    int(styles.size); styles.forEach { write(it) }
    int(1); write(paragraph)
    zeros(17)
    short(1); int(0); int(value.length)
    zeros(8)
  }
  return frame(0, byteArrayOf()) + frame(6, byteArrayOf()) +
    frame(7, byteArrayOf(), 1, bytes { block(record) }) + frame(2, byteArrayOf())
}

class SamsungTextStylesTest {
  private val fixture = SamsungFixture()

  private fun read(body: ByteArray, limits: SdocxLimits = SdocxLimits()): SamsungText {
    lateinit var result: SamsungText
    fixture.zip(fixture.entries(note = fixture.note(body))) { result = SdocxReader(it, limits).note.body }
    return result
  }

  @Test fun shortStrikeDoesNotConsumeTheFollowingStyleOrParagraph() = with(fixture) {
    val body = read(styledBody("ab",
      textRange(20, 0, 1) { int(0xfedcba01.toInt()) },
      textRange(17, 1, 2) { int(0x88123456.toInt()); int(27) },
      textRange(7, 0, 2) { int(0x123400); int(-1) }))
    val (strike, highlight, underline) = body.styles
    assertEquals(0xfedcba01L, strike.value)
    assertEquals(0x10203040, strike.flags)
    assertEquals(true, strike.candidateStrike)
    assertEquals(0x1b88123456L, highlight.value)
    assertEquals(0x88123456.toInt(), highlight.candidateHighlight)
    assertNull(highlight.candidateArgb)
    assertEquals(0x123400L or (-1L shl 32), underline.value)
    assertEquals(false, underline.candidateUnderline)
    assertNull(body.paragraphs.single().candidateUnderline)
    assertEquals(3, body.paragraphs.single().endExclusive)
    assertEquals(2, body.sections.single().length)
  }

  @Test fun variableFontKeepsTheNextRecordAlignedAndObeysMetadataAndRecordLimits() = with(fixture) {
    val tail = bytes { string("Sintetico"); write(255) }
    val font = textRange(4, 0, 3) { long(300); write(tail) }
    val record = styledBody("abc", font, textRange(5, 0, 3) { long(1) })
    val body = read(record)
    assertEquals("abc", body.value)
    assertEquals(300L, body.styles.first().value)
    assertArrayEquals(tail, body.styles.first().extra)
    assertNull(body.styles.last().extra)
    assertEquals(true, body.styles.last().candidateBold)
    for (limits in listOf(SdocxLimits(maxTextRecords = 5), SdocxLimits(maxMetadataBytes = note(record).size - 1))) {
      val error = assertThrows(SdocxReadException::class.java) { read(record, limits) }
      assertEquals(SdocxFailure.LIMIT, error.reason)
    }
  }

  @Test fun variableLengthsRemainSpecificToCharacterStylesWithKnownLayouts() = with(fixture) {
    for (kind in listOf(1, 3, 5, 6, 7, 17, 19, 88)) {
      for (size in listOf(4, 9)) {
        val body = styledBody("a", textRange(kind, 0, 1) { zeros(size) })
        assertEquals(SdocxFailure.UNSUPPORTED_LAYOUT, assertThrows(SdocxReadException::class.java) { read(body) }.reason)
      }
    }
    val shortHeader = bytes { short(3); zeros(3) }
    for (body in listOf(
      styledBody("a", shortHeader),
      styledBody("a", paragraph = shortHeader),
      styledBody("a", textRange(4, 0, 1) {}),
      styledBody("a", textRange(4, 0, 1) { zeros(7) }),
      styledBody("a", textRange(20, 0, 1) { zeros(3) }),
      styledBody("a", textRange(20, 0, 1) { zeros(5) }),
      styledBody("a", paragraph = textRange(4, 0, 2) { zeros(16) }),
      styledBody("a", paragraph = textRange(20, 0, 2) { long(1) }),
    )) {
      val error = assertThrows(SdocxReadException::class.java) { read(body) }
      assertEquals(SdocxFailure.UNSUPPORTED_LAYOUT, error.reason)
    }
  }

  @Test fun refusesOverrunsAndInvalidRangesEvenOnOpaqueOrShortRecords() = with(fixture) {
    val overrun = textRange(4, 0, 1) { zeros(16) }
    bytes { short(65535) }.copyInto(overrun)
    for (style in listOf(overrun, textRange(4, 0, 2) { zeros(16) }, textRange(20, 1, 0) { int(1) },
      textRange(7, -1, 1) { long(1) })) {
      val error = assertThrows(SdocxReadException::class.java) { read(styledBody("a", style)) }
      assertEquals(SdocxFailure.FORMAT, error.reason)
    }
  }
}
