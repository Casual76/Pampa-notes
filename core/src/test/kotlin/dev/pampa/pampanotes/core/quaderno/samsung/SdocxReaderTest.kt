package dev.pampa.pampanotes.core.quaderno.samsung

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class SdocxReaderTest {
  private val fixture = SamsungFixture()

  @Test fun followsIndexAndDeliversOneStrokeAtATimeWithAllSixChannels() = with(fixture) {
    val first = page(item(1, stroke()), item(1, stroke(points = 1)), token = 2)
    zip(entries(listOf(first, page()), note(version = 5500))) { zip ->
      val reader = SdocxReader(zip)
      assertEquals(5500, reader.note.version)
      assertEquals(5500, reader.mediaVersion)
      assertEquals(2, reader.pageCount)
      var received = 0
      val header = reader.readPage(0) { placed ->
        assertEquals(received, placed.ordinal)
        val ink = placed.element as SamsungStroke
        assertEquals(7, ink.penId)
        assertEquals(11, ink.styleId)
        assertEquals("synthetic.Brush", reader.note.strings[ink.penId])
        assertEquals(0x7f102030, ink.argb)
        assertEquals(3.5f, ink.size)
        assertEquals(57, ink.fields[13])
        assertEquals(2.0, ink.bounds.left, 0.0)
        if (received++ == 0) {
          assertArrayEquals(doubleArrayOf(3.25, 2.75), ink.x, 0.0)
          assertArrayEquals(doubleArrayOf(5.5, 7.5), ink.y, 0.0)
          assertArrayEquals(floatArrayOf(.5f, .75f), ink.pressure, 0f)
          assertArrayEquals(longArrayOf(4294967293L, 4294967300L), ink.time)
          assertArrayEquals(floatArrayOf(1f, 0.5f), ink.tilt, 0f)
          assertArrayEquals(floatArrayOf(-1f, 0f), ink.orientation, 0f)
        } else {
          assertEquals(1, ink.x.size)
          assertEquals(-1f, ink.orientation.single(), 0f)
        }
      }
      assertEquals(2, received)
      assertEquals(1080, header.width)
      assertEquals(80000, header.height)
      assertEquals(4000, header.version)
      assertNull(header.pdf)
      reader.readPage(1) { fail("superficie vuota") }
    }
  }

  @Test fun preservesUtf16RangesParagraphTerminatorAndUnverifiedAnchor() = with(fixture) {
    val body = " \n\uD83D\uDCA1 \n\n"
    zip(entries(note = note(text(body, styled = true)))) {
      val note = SdocxReader(it).note
      assertEquals(4000, note.version)
      assertEquals("T", note.title.value)
      assertEquals(body, note.body.value)
      assertEquals(body.length + 1, note.body.paragraphs.single().endExclusive)
      assertNull(note.body.paragraphs.single().candidateItalic)
      assertEquals(body.length, note.body.sections.single().length)
      val anchor = note.body.styles.single { span -> span.kind == 19 }
      assertEquals(2, anchor.start)
      assertEquals(4, anchor.endExclusive)
      assertEquals(9000000000L, anchor.candidateTime)
      assertEquals(14f, note.body.styles[1].candidateSize)
      assertEquals(3, note.body.styles[2].flags)
      assertEquals(1L, note.body.styles[2].value)
      assertEquals(true, note.body.styles[2].candidateBold)
    }
  }

  @Test fun retainsVoiceMetadataWithoutAligningItToTheLastTextAnchor() = with(fixture) {
    val members = entries(
      note = note(text("abcd", styled = true), withRegistry = false, voiceId = 12),
      media = mapOf(12 to ("a.m4a" to byteArrayOf(1))),
    )
    zip(members) {
      val reader = SdocxReader(it)
      val voice = reader.note.voices.single()
      assertEquals(SamsungMediaKind.AUDIO, reader.media[voice.mediaId]?.kind)
      assertEquals("00:00:15", voice.durationLabel)
      assertEquals(8000000000L, voice.candidateStart)
      assertEquals(8000015000L, voice.candidateEnd)
      assertEquals(9000000000L, reader.note.body.styles.first().candidateTime)
    }
  }

  @Test fun supportsAbsoluteChannelsWithoutInventingMissingStyleFields() = with(fixture) {
    zip(entries(listOf(page(item(1, absoluteStroke()))))) { zip ->
      val events = mutableListOf<SamsungPlacement>()
      SdocxReader(zip).readPage(0) { events += it }
      val stroke = events.single().element as SamsungStroke
      assertNull(stroke.argb)
      assertNull(stroke.penName)
      assertNull(stroke.size)
      assertArrayEquals(doubleArrayOf(2.0, 5.5), stroke.x, 0.0)
      assertArrayEquals(doubleArrayOf(3.0, 8.0), stroke.y, 0.0)
      assertArrayEquals(floatArrayOf(.35f, .2f), stroke.pressure, 0f)
      assertArrayEquals(longArrayOf(800, 802), stroke.time)
      assertArrayEquals(floatArrayOf(.8f, 1f), stroke.tilt, 0f)
      assertArrayEquals(floatArrayOf(-3f, 3f), stroke.orientation, 0f)
    }
  }

  @Test fun separatesResourceFromRepeatedPageAndInlineUsesAndNeverSubstitutesAJpeg() = with(fixture) {
    val spi = ByteArray(32).apply { this[15] = 8 }
    val jpg = byteArrayOf(1, 2)
    val media = mapOf(9 to ("raw.jpg" to jpg), 25 to ("mask.spi" to spi))
    val body = text("\n\uFFFC", image(), anchor = 1)
    val page = page(item(3, image()), item(3, image(25, null)), item(3, image(17, 9)))
    zip(entries(listOf(page), note(body), media)) { zip ->
      val reader = SdocxReader(zip)
      assertEquals(2, reader.media.size)
      val inline = reader.note.body.embedded.single()
      assertEquals(1, inline.offset)
      assertTrue(inline.atPlaceholder)
      val image = inline.element as SamsungImage
      assertEquals(25, image.fillId)
      assertEquals(9, image.candidateOriginalId)
      assertEquals(SamsungCrop(3, 7, 40, 51), image.candidateCrop)
      assertEquals(ImageStatus.UNVERIFIED_CROP, image.status)
      val found = mutableListOf<SamsungImage>()
      reader.readPage(0) { found += it.element as SamsungImage }
      assertEquals(listOf(25, 25, 17), found.map { it.fillId })
      assertNull(found[1].candidateOriginalId)
      assertEquals(ImageStatus.MISSING_FILL, found[2].status)
      val target = ByteArrayOutputStream()
      val verified = reader.copyMedia(25, target)
      assertEquals(8, verified.spiFamily)
      assertArrayEquals(spi, target.toByteArray())
    }
  }

  @Test fun keepsTheSurfaceAfterTheLastPdfBackgroundAndFlagsAnUnknownReference() = with(fixture) {
    val pages = listOf(page(pdf = 0 to 4), page(), page(pdf = 2 to 5))
    zip(entries(pages, media = mapOf(0 to ("a.pdf" to byteArrayOf(0))))) {
      val reader = SdocxReader(it)
      val pdf = reader.readPage(0).pdf!!
      assertEquals(0, pdf.mediaId)
      assertEquals(4, pdf.pageIndex)
      assertTrue(pdf.indexedPdf)
      assertNull(reader.readPage(1).pdf)
      assertFalse(reader.readPage(2).pdf!!.indexedPdf)
    }
  }

  @Test fun preservesLayerAndParentOrderWhenAnObjectIsUnsupported() = with(fixture) {
    val group = item(40, byteArrayOf(1, 2), 1) + item(1, stroke())
    zip(entries(listOf(page(group, layers = 2)), note(withRegistry = false))) {
      val events = mutableListOf<SamsungPlacement>()
      SdocxReader(it).readPage(0) { event -> events += event }
      assertEquals(listOf(0, 0, 1, 1), events.map { p -> p.layer })
      assertEquals(listOf(null, 0, null, 2), events.map { p -> p.parentOrdinal })
      assertEquals(40, (events[0].element as SamsungUnknown).kind)
      assertNull((events[1].element as SamsungStroke).penName)
    }
  }

  @Test fun lazyPageReadRejectsCorruptCountsAndNonFiniteChannelsWithoutSkippingToNextObject() = with(fixture) {
    for (bad in listOf(stroke(corrupt = true), stroke(x = Double.NaN), stroke().copyOf(99))) {
      val second = page(item(1, bad), item(1, stroke()))
      zip(entries(listOf(page(), second))) { zip ->
        val reader = SdocxReader(zip)
        reader.readPage(0)
        assertThrows(SdocxReadException::class.java) { reader.readPage(1) { fail() } }
      }
    }
  }

  @Test fun rejectsFrameOverrunsAndOffsetsPointingBackIntoTheHeader() = with(fixture) {
    val marker = bytes { int(Int.MAX_VALUE) }
    val body = stroke()
    // La base sintetica è lunga 105 byte. Il tratto deve rimanere dentro il proprio oggetto.
    for (offset in listOf(0, 105, 105 + 6)) {
      val invalid = body.copyOf()
      marker.copyInto(invalid, offset)
      zip(entries(listOf(page(item(1, invalid), item(1, body))))) {
        assertThrows(SdocxReadException::class.java) { SdocxReader(it).readPage(0) { fail() } }
      }
    }
    val backwards = body.copyOf()
    bytes { int(4) }.copyInto(backwards, 105 + 6)
    zip(entries(listOf(page(item(1, backwards))))) {
      assertThrows(SdocxReadException::class.java) { SdocxReader(it).readPage(0) { fail() } }
    }
  }

  @Test fun keepsALongStrokeWholeAndChecksTheCumulativePageBudget() = with(fixture) {
    val objects = page(item(1, stroke(6456)), item(1, stroke(1)))
    zip(entries(listOf(objects))) { zip ->
      val reader = SdocxReader(zip, SdocxLimits(maxSamplesPerPage = 6456))
      val lengths = mutableListOf<Int>()
      val error = assertThrows(SdocxReadException::class.java) {
        reader.readPage(0) { lengths += (it.element as SamsungStroke).x.size }
      }
      assertEquals(SdocxFailure.LIMIT, error.reason)
      assertEquals(listOf(6456), lengths)
    }
  }

  @Test fun cancellationInterruptsStreamingMediaAndLeavesTheReaderUsable() = with(fixture) {
    val data = ByteArray(150_000) { it.toByte() }
    zip(entries(media = mapOf(0 to ("long.pdf" to data)))) { zip ->
      var delivered = 0
      var cancel = false
      val reader = SdocxReader(zip) { if (cancel) throw CancellationException() }
      val out = object : OutputStream() {
        override fun write(b: Int) = fail("atteso un blocco")
        override fun write(b: ByteArray, off: Int, len: Int) {
          delivered += len
          cancel = true
        }
      }
      assertThrows(CancellationException::class.java) { reader.copyMedia(0, out) }
      assertTrue(delivered in 1 until data.size)
      cancel = false
      assertEquals(data.size.toLong(), reader.copyMedia(0).bytes)
    }
  }

  @Test fun checksDeclaredLimitsDepthAndCancellationWithoutCatchingTheCaller() = with(fixture) {
    val group = item(40, byteArrayOf(), 1) + item(1, stroke())
    zip(entries(listOf(page(group)))) { zip ->
      assertThrows(SdocxReadException::class.java) { SdocxReader(zip, SdocxLimits(maxTotalBytes = 10)) }
      assertThrows(SdocxReadException::class.java) { SdocxReader(zip, SdocxLimits(maxDepth = 0)).readPage(0) }
      assertThrows(SdocxReadException::class.java) { SdocxReader(zip, SdocxLimits(maxSamplesPerPage = 1)).readPage(0) }
      var cancelled = false
      val reader = SdocxReader(zip) { if (cancelled) throw CancellationException() }
      assertThrows(CancellationException::class.java) { reader.readPage(0) { cancelled = true } }
    }
  }

  @Test fun checksIntegrityOfNoteIndexPageAndMediaAtTheirRespectiveReadBoundaries() = with(fixture) {
    val media = mapOf(7 to ("asset.png" to byteArrayOf(1, 2)))
    for (member in listOf("note.note", "pageIdInfo.dat", "p0.page", "media/asset.png")) {
      val members = entries(media = media)
      val data = members.getValue(member)
      val at = if (member == "p0.page") data.size - 58 else 0
      data[at] = (data[at].toInt() xor 1).toByte()
      zip(members) { zip ->
        assertThrows(SdocxReadException::class.java) {
          val reader = SdocxReader(zip)
          reader.readPage(0)
          reader.copyMedia(7)
        }
      }
    }
  }

  @Test fun rejectsExtraPagesAndMalformedTextWithoutGuessingFromUtf16Fragments() = with(fixture) {
    zip(entries().apply { put("extra.page", page()) }) {
      assertThrows(SdocxReadException::class.java) { SdocxReader(it) }
    }
    zip(entries(note = note(text("a").dropLast(2).toByteArray()))) {
      assertThrows(SdocxReadException::class.java) { SdocxReader(it) }
    }
  }

  @Test fun rejectsUnknownVersionAndDuplicateOrMissingResources() = with(fixture) {
    zip(entries(note = note(version = 9900))) {
      val error = assertThrows(SdocxReadException::class.java) { SdocxReader(it) }
      assertEquals(SdocxFailure.UNSUPPORTED_VERSION, error.reason)
    }
    val files = mapOf(1 to ("p.png" to byteArrayOf(1)), 2 to ("q.png" to byteArrayOf(2)))
    val members = entries(media = files)
    val info = members.getValue("media/mediaInfo.dat")
    val secondRecord = 6 + 4 + 81 + "p.png".length * 2
    info[secondRecord + 4] = 1
    zip(members) { assertThrows(SdocxReadException::class.java) { SdocxReader(it) } }
    zip(entries(media = files).apply { remove("media/q.png") }) {
      assertThrows(SdocxReadException::class.java) { SdocxReader(it) }
    }
  }

  @Test fun malformedRangesAndOversizedMetadataFailBeforeBeingExposed() = with(fixture) {
    zip(entries(note = note(text("a", styled = true)))) {
      assertThrows(SdocxReadException::class.java) { SdocxReader(it) }
    }
    zip(entries()) {
      assertThrows(SdocxReadException::class.java) { SdocxReader(it, SdocxLimits(maxMetadataBytes = 32)) }
      assertThrows(SdocxReadException::class.java) { SdocxReader(it, SdocxLimits(maxTextRecords = 1)) }
    }
  }
}
