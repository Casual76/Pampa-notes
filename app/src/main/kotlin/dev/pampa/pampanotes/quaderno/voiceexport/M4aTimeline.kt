package dev.pampa.pampanotes.quaderno.voiceexport

import java.io.RandomAccessFile
import kotlin.math.abs

internal data class M4aTimeline(val durationUs: Long, val samples: Int)

private val audioBrands = setOf("M4A ", "isom", "mp41", "mp42", "iso2", "iso3", "iso4", "iso5", "iso6")
private val imageBrands = setOf("avif", "avis", "heic", "heix", "hevc", "hevx", "heim", "heis", "hevm", "hevs",
  "mif1", "msf1", "miaf")

internal fun RandomAccessFile.hasAudioBrand(start: Long, end: Long): Boolean {
  val size = end - start
  if (size !in 8..4096 || size % 4 != 0L || end > length()) return false
  seek(start)
  val major = fourCC()
  if (major in imageBrands) return false
  readInt() // minor_version is not a brand.
  return major in audioBrands || (2 until size / 4).any { fourCC() in audioBrands }
}

internal fun inspectM4a(
  input: RandomAccessFile,
  forImport: Boolean = false,
  checkCancelled: () -> Unit = {},
): M4aTimeline {
  data class Box(val type: String, val start: Long, val end: Long)
  var budget = 4096
  fun unsigned() = input.readInt().toUInt().toLong()

  fun Box.children(): List<Box> {
    val result = mutableListOf<Box>()
    var offset = start
    while (offset < end) {
      checkCancelled()
      require(--budget >= 0 && end - offset >= 8)
      input.seek(offset)
      val size = unsigned()
      val name = input.fourCC()
      val length = when (size) {
        0L -> end - offset
        1L -> {
          require(end - offset >= 16)
          input.readLong()
        }
        else -> size
      }
      require(length in (input.filePointer - offset)..(end - offset))
      offset += length
      result += Box(name, input.filePointer, offset)
    }
    return result
  }

  fun List<Box>.one(type: String) = requireNotNull(singleOrNull { it.type == type })
  fun Box.at(offset: Int, bytes: Int) {
    require(end - start >= offset + bytes)
    input.seek(start + offset)
  }

  fun Box.version(): Int {
    at(0, 4)
    return (input.readInt() ushr 24).also { require(it in 0..1) }
  }

  fun duration(scale: Long, wide: Boolean): Long {
    val ticks = if (wide) input.readLong() else unsigned()
    require(scale > 0 && ticks in 1..Long.MAX_VALUE / 1_000_000)
    return ticks * 1_000_000 / scale
  }

  val boxes = Box("", 0, input.length()).children()
  require(boxes.firstOrNull()?.type == "ftyp" && boxes.any { it.type == "mdat" })
  require(boxes.none { it.type == "moof" })
  if (forImport) {
    val type = boxes.one("ftyp")
    require(input.hasAudioBrand(type.start, type.end)) { "Unsupported audio container" }
  }
  val movie = boxes.one("moov").children()
  require(movie.none { it.type == "mvex" })
  if (forImport) require(movie.count { it.type == "trak" } == 1) { "Expected a single audio track" }
  val header = movie.one("mvhd")
  val wideMovie = header.version() == 1
  header.at(if (wideMovie) 20 else 12, if (wideMovie) 12 else 8)
  val movieScale = unsigned()
  val movieDurationUs = duration(movieScale, wideMovie)
  val roundingUs = minOf(1000, 1_000_000 / movieScale + 1)
  var audio: M4aTimeline? = null
  for (track in movie.filter { it.type == "trak" }) {
    val children = track.children()
    val media = children.one("mdia").children()
    media.one("hdlr").at(8, 4)
    if (input.fourCC() != "soun") continue
    require(audio == null) { "Ambiguous audio tracks" }

    val clock = media.one("mdhd")
    val wide = clock.version() == 1
    clock.at(if (wide) 20 else 12, if (wide) 12 else 8)
    val durationUs = duration(unsigned(), wide)
    require(durationUs <= movieDurationUs + roundingUs)
    if (forImport) require(abs(movieDurationUs - durationUs) <= roundingUs)
    val tkhd = children.one("tkhd")
    tkhd.at(0, 4)
    require(input.readInt() and 1 != 0)
    val wideTrack = tkhd.version() == 1
    tkhd.at(if (wideTrack) 28 else 20, if (wideTrack) 8 else 4)
    require(abs(duration(movieScale, wideTrack) - durationUs) <= roundingUs)

    if (children.any { it.type == "edts" }) {
      val edits = children.one("edts").children().one("elst")
      val wideEdit = edits.version() == 1
      edits.at(4, if (wideEdit) 24 else 16)
      require(input.readInt() == 1)
      require(abs(duration(movieScale, wideEdit) - durationUs) <= roundingUs)
      val start = if (wideEdit) input.readLong() else input.readInt().toLong()
      require(start == 0L && input.readInt() == 65536) { "Edited audio timeline" }
      if (forImport) require(input.filePointer == edits.end) { "Ambiguous audio edits" }
    }
    val table = media.one("minf").children().one("stbl").children()
    val sizes = requireNotNull(table.singleOrNull { it.type == "stsz" || it.type == "stz2" })
    sizes.at(8, 4)
    val samples = input.readInt()
    require(samples > 0 && durationUs > 0)
    if (forImport) {
      require(samples <= boxes.filter { it.type == "mdat" }.sumOf { it.end - it.start })
      require(durationUs / 1000 <= Int.MAX_VALUE)
    }
    audio = M4aTimeline(durationUs, samples)
  }
  return requireNotNull(audio)
}
