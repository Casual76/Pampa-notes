package dev.pampa.pampanotes.core.quaderno.samsung

import java.io.DataInputStream
import java.nio.file.Files
import java.nio.file.Paths
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Solo per il riscontro locale autorizzato di CAMPIONI.md. Impostare PAMPA_SDOCX_SAMPLES
 * su una directory esterna e, se serve, PAMPA_SDOCX_SAMPLE_GLOB sul filtro dei soli esempi.
 * Nessun nome, testo, impronta, data o eccezione proveniente dall'archivio nei risultati.
 */
class SdocxSamplesTest {
  /** Cross-check the JPEG SOF against the SPI header without decoding pixels or relying on desktop APIs. */
  private fun geometry(zip: ZipFile, media: SamsungMedia): Pair<Int, Int> {
    DataInputStream(zip.getInputStream(zip.getEntry(media.entryName)).buffered()).use { input ->
      check(input.readUnsignedShort() == 0xffd8)
      repeat(256) {
        check(input.readUnsignedByte() == 0xff)
        val tag = input.readUnsignedByte()
        val length = input.readUnsignedShort() - 2
        check(length >= 0 && tag != 0xda && tag != 0xd9)
        if (tag in 0xc0..0xc2) {
          check(length >= 6)
          input.readUnsignedByte()
          val height = input.readUnsignedShort()
          return input.readUnsignedShort() to height
        }
        check(input.skipBytes(length) == length)
      }
    }
    error("No JPEG frame header")
  }

  @Test fun structuralCountsOnly() {
    val directory = System.getenv("PAMPA_SDOCX_SAMPLES")
    assumeTrue(!directory.isNullOrBlank())
    val totals = sortedMapOf<String, Int>()
    fun count(key: String, n: Int = 1) { totals[key] = totals.getOrDefault(key, 0) + n }
    var longest = 0
    try {
      val root = Paths.get(directory).toRealPath()
      val pattern = System.getenv("PAMPA_SDOCX_SAMPLE_GLOB") ?: "*.sdocx"
      val files = Files.newDirectoryStream(root, pattern).use { it.take(22) }
      check(files.size == 21)
      for (file in files) {
        check(!Files.isSymbolicLink(file) && Files.isRegularFile(file))
        ZipFile(file.toFile()).use { zip ->
          val reader = SdocxReader(zip)
          count("notes")
          if (reader.note.version == 5500) count("newerNotes")
          if (reader.mediaVersion == 5500) count("newerIndexes")
          val body = reader.note.body
          val times = body.styles.mapNotNull { it.candidateTime }
          count("anchors", times.size)
          count("uniqueTimes", times.distinct().size)
          count("placeholders", body.value.count { it == '\uFFFC' })
          count("voices", reader.note.voices.size)
          for (voice in reader.note.voices) {
            if (reader.media[voice.mediaId]?.kind == SamsungMediaKind.AUDIO) count("indexedAudio")
            val start = voice.candidateStart
            val end = voice.candidateEnd
            if (start != null && end != null) count("inWindow", times.count { it in start..end })
          }
          if (body.value.length == 3163) {
            count("breaks", body.value.count { it == '\n' })
            if (body.styles.any { it.candidateBold == true }) count("styledBodies")
          }
          val verified = reader.media.mapValues { (id, item) ->
            val result = reader.copyMedia(id)
            if (item.kind == SamsungMediaKind.SPI) {
              val spi = checkNotNull(result.spi)
              check(spi.packetBytes.size == 4 && spi.packetBytes.sum() == result.bytes - 28)
              count("spi")
              count("spiPackets", spi.packetBytes.size)
              count("spi${spi.width}x${spi.height}")
            }
            result
          }
          count("media", verified.size)
          val originals = mutableSetOf<Int>()
          val sizes = mutableMapOf<Int, Pair<Int, Int>>()
          val cropFills = mutableSetOf<Int>()
          fun image(element: SamsungImage) {
            if (element.status == ImageStatus.MISSING_FILL) count("missing")
            val spi = verified[element.fillId]?.spi
            if (element.candidateCrop != null && spi != null) {
              check(spi.width == 2133 && spi.height == 1600)
              count("spiCrops")
              cropFills += checkNotNull(element.fillId)
              val original = reader.media[element.candidateOriginalId]
              if (original?.kind == SamsungMediaKind.JPEG) {
                count("jpgLinks")
                originals += original.id
                val size = sizes.getOrPut(original.id) { geometry(zip, original) }
                check(size == (spi.width to spi.height))
                count("jpgGeometry")
              }
            }
          }
          body.embedded.forEach { inline ->
            if (inline.atPlaceholder && inline.element is SamsungImage) {
              count("inline")
              image(inline.element)
            }
          }
          for (page in 0 until reader.pageCount) {
            val header = reader.readPage(page) { event ->
              when (val element = event.element) {
                is SamsungImage -> { count("images"); image(element) }
                is SamsungUnknown -> count("unknown")
                is SamsungStroke -> {
                  count("strokes")
                  count("samples", element.x.size)
                  longest = maxOf(longest, element.x.size)
                  if (element.x.size == 1) count("dots")
                  when (element.penName?.substringAfterLast('.')) {
                    "FountainPen" -> count("fountain")
                    "Marker4" -> count("marker4")
                    "Marker3" -> count("marker3")
                    "TapePen" -> count("tape")
                    "BrushPen" -> count("brush")
                    else -> count("otherPens")
                  }
                  if (element.pressure.any { it != element.pressure.first() }) count("pressureChanges")
                  if (element.tilt.any { it != element.tilt.first() }) count("tiltChanges")
                  if (element.tilt.first() in .02f..1.6f) count("initialTilt")
                }
              }
            }
            count("pages")
            if (header.pdf?.indexedPdf == true && header.pdf.pageIndex == page) count("pdf")
            if (header.pdf == null && reader.pageCount > 1 && page == reader.pageCount - 1) count("tails")
          }
          count("originals", originals.size)
          count("cropFills", cropFills.size)
        }
      }
    } catch (_: Exception) {
      count("errors")
    }
    count("longest", longest)
    println(totals)
    assertEquals(
      mapOf(
        "notes" to 21, "pages" to 71, "strokes" to 33645, "samples" to 4307218,
        "dots" to 10, "longest" to 6456, "initialTilt" to 33645, "media" to 113,
        "newerNotes" to 2, "newerIndexes" to 21, "indexedAudio" to 1, "inWindow" to 423,
        "fountain" to 33279, "marker4" to 201, "marker3" to 7, "tape" to 9, "brush" to 149,
        "spi" to 37, "spiPackets" to 148, "spi2133x1600" to 5, "spi1080x2290" to 4, "spi1600x3393" to 28,
        "cropFills" to 5, "jpgGeometry" to 5, "breaks" to 22, "styledBodies" to 1,
        "pressureChanges" to 33632, "tiltChanges" to 29639, "images" to 72,
        "inline" to 3, "placeholders" to 3, "spiCrops" to 5, "jpgLinks" to 5, "originals" to 4,
        "pdf" to 50, "tails" to 2, "anchors" to 423, "uniqueTimes" to 417, "voices" to 1,
      ),
      totals,
    )
  }
}
