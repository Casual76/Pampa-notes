package dev.pampa.pampanotes.core.quaderno.conversion

import dev.pampa.pampanotes.core.quaderno.model.Crop

import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.TextSpan
import dev.pampa.pampanotes.core.quaderno.model.TextStyle
import dev.pampa.pampanotes.core.quaderno.samsung.SamsungFixture
import dev.pampa.pampanotes.core.quaderno.samsung.SdocxFailure
import dev.pampa.pampanotes.core.quaderno.samsung.SdocxReadException
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class SamsungImportTest {
  private val fixture = SamsungFixture()
  private val png = java.util.Base64.getDecoder().decode(
    "iVBORw0KGgoAAAANSUhEUgAAABQAAAAUCAIAAAAC64paAAAAEklEQVR4XmNgGAWjYBSMgqELAATE" +
    "AAEHjhpDAAAAAElFTkSuQmCC"
  )
  private val jpg = java.util.Base64.getDecoder().decode(
    "/9j/4AAQSkZJRgABAgAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0a" +
    "HBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/2wBDAQkJCQwLDBgNDRgyIRwhMjIyMjIy" +
    "MjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjL/wAARCAAUABQDASIA" +
    "AhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQA" +
    "AAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3" +
    "ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWm" +
    "p6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEA" +
    "AwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSEx" +
    "BhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElK" +
    "U1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3" +
    "uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwD5/ooo" +
    "oAKKKKACiiigAooooA//2Q=="
  )
  private val pdf = "%PDF-1.4\n%%EOF".toByteArray()

  private fun convert(
    members: Map<String, ByteArray>,
    test: (PreparedSamsung) -> Unit,
  ) = fixture.zip(members) { archive ->
    val source = File(archive.name)
    val original = source.readBytes()
    val scratch = Files.createTempDirectory("import").toFile()
    try {
      val prepared = SamsungImport.prepare(source, scratch)
      val document = prepared.document
      document.validate()
      assertEquals(document.assets().map { it.sha256 }.toSet(), prepared.assets.keys)
      assertEquals(document.pages.size, prepared.warnings[SamsungWarning.RENDERING_UNVERIFIED])
      for (asset in document.assets()) {
        val file = prepared.assets.getValue(asset.sha256)
        assertEquals(scratch, file.parentFile)
        assertEquals(asset.bytes, file.length())
        assertEquals(asset.sha256, MessageDigest.getInstance("SHA-256").digest(file.readBytes()).toHexString())
      }
      assertArrayEquals(original, prepared.assets.getValue(document.originals.single().sha256).readBytes())
      assertArrayEquals(original, source.readBytes())
      test(prepared)
    } finally {
      scratch.deleteRecursively()
    }
  }

  @Test fun preservesAllChannelsDotsAndPageOrderWithRelativeUnsignedTimes() = with(fixture) {
    val first = page(item(1, stroke()), item(1, stroke(1, -2.0)), token = 2)
    convert(entries(listOf(first, page()), note(version = 5500))) { prepared ->
      val doc = prepared.document
      assertTrue(doc.paginated)
      assertTrue(doc.pages.last().strokes.isEmpty())
      val page = doc.pages.first()
      assertEquals(1080f, page.width)
      assertEquals(80000f, page.height)
      val stroke = page.strokes.first()
      assertEquals(0x7f102030, stroke.color)
      assertEquals(3.5f, stroke.width)
      assertNull(stroke.audio)
      with(stroke.points) {
        assertEquals(2, size)
        assertEquals(3.25f, x(0))
        assertEquals(2.75f, x(1))
        assertEquals(7.5f, y(1))
        assertEquals(.75f, pressure(1))
        assertEquals(.5f, tilt(1))
        assertEquals(-1f, orientation(0))
        assertEquals(0f, orientation(1))
        assertEquals(0, timeMs(0))
        assertEquals(7, timeMs(1))
      }
      assertEquals(1, page.strokes.last().points.size)
      assertEquals(-2f, page.strokes.last().points.x(0))
      assertEquals(2, prepared.warnings[SamsungWarning.BRUSH_FALLBACK])
      assertEquals(2, prepared.pageWarnings.getValue(0)[SamsungWarning.INK_UNVERIFIED])
    }
  }

  @Test fun clampsOnlyOutlyingSamplesAndReportsEveryCorrection() = with(fixture) {
    val first = stroke(5)
    val second = absoluteStroke()
    bytes { int(700) }.copyInto(second, 105 + 18 + 2 + 32 + 8 + 4)
    convert(entries(listOf(page(item(1, first), item(1, second))))) { prepared ->
      assertFalse(prepared.document.paginated)
      val strokes = prepared.document.pages.single().strokes
      assertEquals(5, strokes.first().points.size)
      assertEquals(1f, strokes.first().points.pressure(4))
      assertEquals(0f, strokes.first().points.tilt(4))
      assertEquals(0, strokes.last().points.timeMs(1))
      assertEquals(2, prepared.warnings[SamsungWarning.PRESSURE_CLAMPED])
      assertEquals(2, prepared.warnings[SamsungWarning.TILT_CLAMPED])
      assertEquals(1, prepared.warnings[SamsungWarning.TIME_ADJUSTED])
      assertEquals(1, prepared.warnings[SamsungWarning.STROKE_STYLE_ADJUSTED])
    }
  }

  @Test fun resolvesTheLocalRegistryAndKeepsLongStrokesWhole() = with(fixture) {
    val before = bytes { string("synthetic.Brush") }
    val after = bytes { string("pkg.FountainPen") }
    val raw = note().dropLast(32).toByteArray()
    after.copyInto(raw, raw.size - before.size - 12)
    val note = raw + MessageDigest.getInstance("SHA-256").digest(raw)
    convert(entries(listOf(page(item(1, stroke(6456)))), note)) { prepared ->
      val ink = prepared.document.pages.single().strokes.single()
      assertEquals(6456, ink.points.size)
      assertEquals(Brush.FOUNTAIN, ink.brush)
      assertFalse(SamsungWarning.BRUSH_FALLBACK in prepared.warnings)
      assertTrue(SamsungWarning.ORIENTATION_CLAMPED in prepared.warnings)
    }
  }

  @Test fun keepsWhitespaceAndUtf16RangesCombiningOverlappingStylesOnlyOnce() = with(fixture) {
    val value = " \n\uD83D\uDCA1 \n\n"
    convert(entries(listOf(page(), page()), note(text(value, styled = true)))) { prepared ->
      assertEquals("T", prepared.document.info.title)
      val text = prepared.document.pages.first().text
      assertEquals(value, text.value)
      assertTrue(text.anchors.isEmpty())
      val size = TextStyle(fontSize = 14f)
      assertEquals(listOf(TextSpan(0, 2, size), TextSpan(2, 4, size.copy(bold = true)),
        TextSpan(4, value.length, size)), text.spans)
      assertTrue(prepared.document.pages.last().text.value.isEmpty())
      assertEquals(1, prepared.warnings[SamsungWarning.TEXT_ON_FIRST_PAGE])
      assertEquals(1, prepared.warnings[SamsungWarning.AUDIO_LINK_SKIPPED])
    }
  }

  @Test fun neverSplitsASurrogateToApplyAStyle() = with(fixture) {
    val value = "\n\uD83D\uDCA1\n"
    convert(entries(note = note(text(value, styled = true)))) { prepared ->
      assertEquals(1, prepared.warnings[SamsungWarning.TEXT_STYLE_SKIPPED])
      assertEquals(value, prepared.document.pages.single().text.value)
      assertEquals(TextStyle(fontSize = 14f), prepared.document.pages.single().text.spans.single().style)
    }
  }

  @Test fun rejectsIllFormedUtf16BeforeReturningAnUnsaveableDocument() = with(fixture) {
    val body = text("\u2603")
    val offset = (0 until body.lastIndex).single { body[it] == 3.toByte() && body[it + 1] == 38.toByte() }
    bytes { short(0xd800) }.copyInto(body, offset)
    val failure = assertThrows(SdocxReadException::class.java) {
      convert(entries(note = note(body))) { fail() }
    }
    assertEquals(SdocxFailure.FORMAT, failure.reason)
  }

  @Test fun separateOccurrencesShareBytesButNeverReplaceCropsOrInlineObjects() = with(fixture) {
    val media = mapOf(9 to ("raw.jpg" to jpg), 25 to ("mask.spi" to ByteArray(16)),
      12 to ("other.png" to png), 14 to ("clone.png" to png))
    val body = text("\n\uFFFC", image(), anchor = 1)
    val objects = page(item(3, image()), item(3, image(9, 9)), item(3, image(25, null)),
      item(3, image(12, null)), item(3, image(14, null)), item(3, image(50, null)))
    convert(entries(listOf(objects), note(body), media)) { prepared ->
      val page = prepared.document.pages.single()
      assertEquals("\n\uFFFC", page.text.value)
      assertEquals(2, page.images.size)
      assertNotEquals(page.images.first().id, page.images.last().id)
      assertEquals(page.images.first().asset, page.images.last().asset)
      assertEquals("image/png", page.images.first().asset.mime)
      with(page.images.first()) {
        assertEquals(2f, left)
        assertEquals(3f, top)
        assertEquals(4f, width)
        assertEquals(5f, height)
      }
      assertEquals(2, prepared.assets.size)
      assertEquals(3, prepared.warnings[SamsungWarning.CROP_SKIPPED])
      assertEquals(1, prepared.warnings[SamsungWarning.INLINE_SKIPPED])
      assertEquals(1, prepared.warnings[SamsungWarning.SPI_IMAGE_SKIPPED])
      assertEquals(1, prepared.warnings[SamsungWarning.IMAGE_UNAVAILABLE])
      assertEquals(2, prepared.warnings[SamsungWarning.MEDIA_SOURCE_ONLY])
    }
  }

  @Test fun refusesUnverifiedTransformsAndGroupedImagesEvenForAJpegFill() = with(fixture) {
    val plain = image(9, null)
    val transformed = plain.copyOf().apply { this[100] = 1 }
    val otherGeometry = plain.copyOf().apply { this[105 + 18] = 1 }
    val otherFill = plain.copyOf().apply { this[105 + 26 + 18 + 14 + 14] = 1 }
    val group = item(40, byteArrayOf(), 1) + item(3, plain)
    val restricted = page(group, item(3, transformed), item(3, otherGeometry), item(3, otherFill))
    convert(entries(listOf(restricted), media = mapOf(9 to ("p.jpg" to jpg)))) {
      assertTrue(it.document.pages.single().images.isEmpty())
      assertEquals(1, it.assets.size)
      assertEquals(4, it.warnings[SamsungWarning.IMAGE_TRANSFORM_SKIPPED])
      assertEquals(1, it.warnings[SamsungWarning.UNKNOWN_OBJECT_SKIPPED])
    }
    convert(entries(listOf(page(item(3, plain))), media = mapOf(9 to ("p.jpg" to jpg)))) {
      assertEquals("image/jpeg", it.document.pages.single().images.single().asset.mime)
    }
  }

  @Test fun requiresConsistentBoundsEdgeMidpointsCornersAndFullFill() = with(fixture) {
    val base = frame(0, image().copyOfRange(18, 105), 0xe000, ByteArray(17), 0x1bf)
    val edges = frame(6, bytes {
      int(4)
      double(4.0); double(3.0); double(6.0); double(5.5)
      double(4.0); double(8.0); double(2.0); double(5.5)
      int(4); zeros(5)
    }, 12, bytes { int(19); short(1); int(2); int(255); zeros(9); int(12); zeros(12) })
    fun rectangle(right: Double, scale: Float) = item(3, base + edges + frame(7, bytes {
      int(4); double(2.0); double(3.0); double(6.0); double(8.0)
      int(0); int(73); int(5)
      write(1); double(2.0); double(3.0)
      write(2); double(right); double(3.0)
      write(2); double(6.0); double(8.0)
      write(2); double(2.0); double(8.0)
      short(6)
    }, 0x1020, bytes {
      int(62); short(2); int(9); zeros(24); float(scale); float(100f); zeros(21)
      write(64); short(6); short(512)
    }) + frame(3, byteArrayOf()))
    val surface = page(rectangle(6.0, 100f), rectangle(5.0, 100f), rectangle(6.0, 80f))
    convert(entries(listOf(surface), media = mapOf(9 to ("p.jpg" to jpg)))) {
      assertEquals(1, it.document.pages.single().images.size)
      assertEquals(2, it.warnings[SamsungWarning.IMAGE_TRANSFORM_SKIPPED])
    }
  }

  @Test fun preservesPdfReferencesAndTheBlankTailAndReportsMissingBackgrounds() = with(fixture) {
    val pages = listOf(page(pdf = 0 to 4), page(pdf = 1 to 5), page())
    convert(entries(pages, media = mapOf(0 to ("a.pdf" to pdf)))) { prepared ->
      assertEquals(listOf(4, null, null), prepared.document.pages.map { it.pdf?.index })
      assertEquals("application/pdf", prepared.document.pages.first().pdf!!.asset.mime)
      assertEquals(1, prepared.warnings[SamsungWarning.PDF_UNAVAILABLE])
      assertEquals(1, prepared.warnings[SamsungWarning.PDF_UNVERIFIED])
      assertEquals(2, prepared.assets.size)
    }
  }

  @Test fun takesDurationFromMovieHeaderNeverFromNamesLabelsOrCandidateTimestamps() = with(fixture) {
    for (version in 0..1) {
      val data = m4a(version)
      val members = entries(note = note(text("abcd", styled = true), voiceId = 12),
        media = mapOf(12 to ("a.m4a" to data)))
      convert(members) { prepared ->
        val recording = prepared.document.recordings.single()
        assertEquals("A", recording.title)
        val part = recording.parts.single()
        assertEquals(2233608L, part.durationMs)
        assertEquals("audio/mp4", part.asset.mime)
        assertTrue(prepared.document.pages.single().text.anchors.isEmpty())
        assertEquals(1, prepared.warnings[SamsungWarning.AUDIO_LINK_SKIPPED])
        assertEquals(1, prepared.warnings[SamsungWarning.AUDIO_UNVERIFIED])
      }
    }
  }

  @Test fun malformedMediaAndDanglingVoiceAreNotExposedAsPlayable() = with(fixture) {
    for (media in listOf(emptyMap(), mapOf(12 to ("a.m4a" to m4a(1).copyOf(49))),
      mapOf(12 to ("a.m4a" to m4a(0, "vide"))),
      mapOf(12 to ("a.wav" to byteArrayOf(1))))) {
      convert(entries(note = note(voiceId = 12), media = media)) {
        assertTrue(it.document.recordings.isEmpty())
        assertEquals(1, it.warnings[SamsungWarning.AUDIO_SKIPPED])
        assertEquals(1, it.assets.size)
      }
    }
  }

  @Test fun verifiesEvenUnusedMediaAndPropagatesCancellation() = with(fixture) {
    val members = entries(media = mapOf(7 to ("asset.spi" to ByteArray(150000))))
    members.getValue("media/asset.spi")[0] = 1
    val failure = assertThrows(SdocxReadException::class.java) { convert(members) { fail() } }
    assertEquals(SdocxFailure.INTEGRITY, failure.reason)
    zip(entries()) { file ->
      val scratch = Files.createTempDirectory("cancel").toFile()
      try {
        var ticks = 0
        assertThrows(CancellationException::class.java) {
          SamsungImport.prepare(File(file.name), scratch) { if (++ticks == 4) throw CancellationException() }
        }
      } finally {
        scratch.deleteRecursively()
      }
    }
  }

  @Test fun rejectsAnExceededBudgetAcrossPageBoundaries() = with(fixture) {
    val members = entries(listOf(page(item(1, stroke(2))), page(item(1, stroke(2)))))
    zip(members) { file ->
      val scratch = Files.createTempDirectory("budget").toFile()
      try {
        val failed = assertThrows(SdocxReadException::class.java) {
          SamsungImport.prepare(File(file.name), scratch, ImportBudget(maxPoints = 3)) {}
        }
        assertEquals(SdocxFailure.LIMIT, failed.reason)
      } finally {
        scratch.deleteRecursively()
      }
    }
  }

  private fun m4a(version: Int, handler: String = "soun"): ByteArray {
    fun atom(name: String, data: ByteArray) = ByteBuffer.allocate(data.size + 8).apply {
      putInt(capacity()); put(name.toByteArray()); put(data)
    }.array()
    val mvhd = ByteBuffer.allocate(if (version == 0) 100 else 112).apply {
      putInt(version shl 24)
      position(if (version == 0) 12 else 20)
      putInt(10000)
      if (version == 0) putInt(22336078) else putLong(22336078)
    }.array()
    val extended = ByteBuffer.allocate(18).putInt(1).put("mdat".toByteArray()).putLong(18).putShort(0).array()
    val track = atom("trak", atom("mdia", atom("hdlr", ByteArray(8) + handler.toByteArray())))
    return atom("ftyp", "M4A     ".toByteArray()) + extended + atom("moov", atom("mvhd", mvhd) + track)
  }

  @Test fun recognizesOnlyRectangularDirectPixelCropsAndNeverSubstitutesASpi() = with(fixture) {
    val rectangle = image(12, null).dropLast(18).toByteArray()
    fun cropped(right: Int, x: Double, flags: Int = 0x20002): ByteArray = item(3,
      rectangle + frame(3, byteArrayOf(), flags, bytes {
        int(2); int(3); int(right); int(8)
        double(x); double(0.0); double(20.0); double(20.0)
      }))
    val items = page(cropped(6, 0.0), cropped(60, 0.0), cropped(6, 10.0), cropped(6, 0.0, flags = 0x20006))
    convert(entries(listOf(items), media = mapOf(12 to ("p.png" to png)))) {
      val picture = it.document.pages.single().images.single()
      assertEquals(Crop(.1f, .15f, .3f, .4f), picture.crop)
      assertEquals(2f, picture.left)
      assertEquals(3f, picture.top)
      assertEquals(3, it.warnings[SamsungWarning.CROP_SKIPPED])
      assertEquals(3, it.document.info.conversion!!.missingImages)
    }
  }

  @Test fun refusesImageSignaturesWithoutUsablePixels() = with(fixture) {
    val surface = page(item(3, image(1, null)), item(3, image(2, null)))
    val media = mapOf(1 to ("empty.png" to png.copyOf(28)), 2 to ("empty.jpg" to jpg.copyOf(4)))
    convert(entries(listOf(surface), media = media)) {
      assertTrue(it.document.pages.single().images.isEmpty())
      assertEquals(2, it.warnings[SamsungWarning.IMAGE_UNAVAILABLE])
      assertEquals(1, it.assets.size)
    }
  }

  @Test fun anInlinePictureWithAnIndexedFillStillCountsAsAnOmission() = with(fixture) {
    val input = note(text("\uFFFC", image(12, null), 0))
    convert(entries(note = input, media = mapOf(12 to ("pic.png" to png)))) { prepared ->
      assertEquals(1, prepared.warnings[SamsungWarning.INLINE_SKIPPED])
      assertEquals(1, prepared.document.info.conversion!!.missingImages)
      assertTrue(prepared.document.pages.single().images.isEmpty())
    }
  }
}
