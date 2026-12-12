package dev.pampa.pampanotes.quaderno.voiceexport

import java.io.RandomAccessFile
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class M4aTimelineTest {
  @get:Rule val files = TemporaryFolder()

  @Test fun nonConfondeIlVideoConLaVoceEAccettaSoloUnaListaDiMontaggioNeutra() {
    val video = track(handler = "vide", edit = edit(start = 300))
    val timeline = read(movie(video, track(edit = edit())))
    assertEquals(1_024_000L, timeline.durationUs)
    assertEquals(48, timeline.samples)
    assertEquals(timeline, read(movie(track())))
  }

  @Test fun perImportareServeUnBrandCompatibilePrincipaleODichiaratoFraICompatibili() {
    val body = movie(track()).let { it.copyOfRange(16, it.size) }
    fun inspect(vararg fields: ByteArray) = read(box("ftyp", *fields) + body, forImport = true)
    val major = "mp42".toByteArray()
    val other = "xxxx".toByteArray()
    val expected = M4aTimeline(1_024_000L, 48)
    assertEquals(expected, inspect(major, ints(0)))
    assertEquals(expected, inspect(other, ints(0), other, "M4A ".toByteArray()))
    assertEquals(expected, inspect("isom".toByteArray(), ints(1)))
    assertThrows(IllegalArgumentException::class.java) { inspect(other, major) }
    assertThrows(IllegalArgumentException::class.java) { inspect(major) }
    assertThrows(IllegalArgumentException::class.java) { inspect(major, ints(0), byteArrayOf(1)) }
    assertThrows(IllegalArgumentException::class.java) { inspect(major, ints(0), ByteArray(4096)) }
  }

  @Test fun importRifiutaTracceEstraneeMontaggiEContenitoriAmbiguiPrimaDelCodec() {
    val file = files.newFile("audio.m4a")
    val scratch = files.newFolder()
    for (bytes in listOf(
      movie(track(handler = "vide")), movie(track(), track(handler = "vide")),
      movie(track(handler = "meta"), track()), movie(track(), track()),
      movie(track(edit = edit(start = 1024))), movie(track(), duration = 2048),
      movie(track(edit = box("edts", box("elst", ints(0, 1, 1024, 0, 65536, 200, 1024, 65536))))),
      movie(track(samples = Int.MAX_VALUE)), movie(track()) + box("ftyp", "isom".toByteArray(), ints(0)),
    )) {
      file.writeBytes(bytes)
      assertThrows(IllegalArgumentException::class.java) {
        VoiceImport.prepare(file, scratch, "Audio", "root")
      }
      assertTrue(scratch.listFiles()!!.isEmpty())
    }
  }

  @Test fun inImportLaDurataELaCadenzaDevonoCorrispondereAiCampioniAacLc() {
    val timeline = M4aTimeline(64_000, 3)
    val clock = AacClock(timeline, 48_000, 0, forImport = true)
    clock.packet(0)
    assertThrows(IllegalArgumentException::class.java) { clock.packet(2_000) }
    assertThrows(IllegalArgumentException::class.java) { AacClock(timeline, 44_100, 0, forImport = true) }
    val count = 44_100 * 3600 / 1024
    val hour = AacClock(M4aTimeline(count * 1024_000_000L / 44_100, count), 44_100, 0, forImport = true)
    repeat(count) { hour.packet(it * 1024_000_000L / 44_100) }
    hour.finish()
  }

  @Test fun leggeDurateA64BitEDimensioniEstese() {
    val wide = ints(0x01000000, 0, 0, 0, 0)
    val file = box("ftyp", "isom".toByteArray(), ints(1)) +
      ints(1) + "mdat".toByteArray() + ints(0, 516) + ByteArray(500) +
      box("moov", box("mvhd", wide, ints(1000, 0, 1024)),
        box("trak",
          box("tkhd", ints(0x01000007, 0, 0, 0, 0, 1, 0, 0, 1024)),
          box("edts", box("elst", ints(0x01000000, 1, 0, 1024, 0, 0, 65536))),
          box("mdia",
            box("hdlr", ints(0, 0), "soun".toByteArray()),
            box("mdhd", wide, ints(48_000, 0, 49_152)),
            box("minf", box("stbl", box("stsz", ints(0, 10, 48)))),
          ),
        ),
      )
    assertEquals(M4aTimeline(1_024_000L, 48), read(file))
  }

  @Test fun unMontaggioNonPuoFarRiemergereLaParteTagliata() {
    for (edits in listOf(edit(start = 1024), edit(start = -1), edit(duration = 900),
      edit(rate = 0), edit(count = 2))) {
      assertThrows(IllegalArgumentException::class.java) { read(movie(track(edit = edits))) }
    }
  }

  @Test fun nessunaSceltaArbitrariaFraVociEContenitoriIncompleti() {
    val ok = movie(track())
    val invalid = listOf(
      movie(track(), track()), movie(track(handler = "vide")), movie(track(enabled = false)),
      movie(track(samples = 0)), movie(track(samples = -1)), movie(track(), box("mvex")),
      movie(track(), duration = 500), movie(track(), duration = 0),
      ok.copyOf(ok.size - 1), ok + box("moof"), ok + ok, ok + ints(1) + "free".toByteArray(),
    )
    for (input in invalid) assertThrows(IllegalArgumentException::class.java) { read(input) }
  }

  @Test fun conUnOraDiAacNonSiAccumulaUnArrotondamentoPerPacchetto() {
    val rate = 44_100
    val count = rate * 3600 / 1024
    fun timeUs(index: Int) = index * 1024_000_000L / rate
    val timeline = M4aTimeline(timeUs(count), count)
    val clock = AacClock(timeline, rate, timeline.durationUs / 1000 - 30)
    repeat(count) { clock.packet(timeUs(it)) }
    clock.finish()
    assertThrows(IllegalArgumentException::class.java) { AacClock(timeline, rate, 1000) }
  }

  @Test fun rifiutaPacchettiFuoriTempoDuplicatiMancantiOTagliati() {
    val timeline = M4aTimeline(64_000, 3)
    fun check(vararg times: Long) {
      val clock = AacClock(timeline, 48_000, 64L)
      times.forEach(clock::packet)
      clock.finish()
    }
    check(0, 21_333, 42_666)
    assertThrows(IllegalArgumentException::class.java) { check(0, 21_333, 64_000) }
    assertThrows(IllegalArgumentException::class.java) { check(0, 21_333, 63_000) }
    assertThrows(IllegalArgumentException::class.java) { check(0, 0, 42_666) }
    assertThrows(IllegalArgumentException::class.java) { check(0, 42_666) }
    assertThrows(IllegalArgumentException::class.java) { check(0, 1, 21_333, 42_666) }
    assertThrows(IllegalArgumentException::class.java) { check(1, 21_333, 42_666) }
  }

  @Test fun nonTrasportaDatiArbitrariComeConfigurazioneDelCodec() {
    val mono = byteArrayOf(0x11, 0x88.toByte())
    val stereo = byteArrayOf(0x12, 0x10)
    assertArrayEquals(mono, aacLcConfig(48_000, 1, ByteBuffer.wrap(mono)))
    assertArrayEquals(stereo, aacLcConfig(44_100, 2, ByteBuffer.wrap(stereo + byteArrayOf(0x56, -27, 0))))
    for (invalid in listOf(mono, stereo + "FOTO".toByteArray(), byteArrayOf(), byteArrayOf(0x2a, 0x10))) {
      assertThrows(IllegalArgumentException::class.java) { aacLcConfig(44_100, 2, ByteBuffer.wrap(invalid)) }
    }
  }

  private fun read(bytes: ByteArray, forImport: Boolean = false): M4aTimeline {
    val file = files.newFile().apply { writeBytes(bytes) }
    return RandomAccessFile(file, "r").use { inspectM4a(it, forImport) }
  }

  private fun movie(vararg tracks: ByteArray, duration: Int = 1024) =
    box("ftyp", "M4A ".toByteArray(), ints(0)) + box("mdat", ByteArray(500)) +
      box("moov", box("mvhd", ints(0, 0, 0, 1000, duration)), *tracks)

  private fun track(
    handler: String = "soun",
    edit: ByteArray = byteArrayOf(),
    enabled: Boolean = true,
    samples: Int = 48,
  ) = box("trak",
    box("tkhd", ints(if (enabled) 7 else 0, 0, 0, 1, 0, 1024)),
    edit,
    box("mdia",
      box("hdlr", ints(0, 0), handler.toByteArray()),
      box("mdhd", ints(0, 0, 0, 48_000, 49_152)),
      box("minf", box("stbl", box("stsz", ints(0, 10, samples)))),
    ),
  )

  private fun edit(start: Int = 0, duration: Int = 1024, count: Int = 1, rate: Int = 65536) =
    box("edts", box("elst", ints(0, count, duration, start, rate)))

  private fun ints(vararg values: Int): ByteArray = ByteBuffer.allocate(values.size * 4).apply {
    values.forEach { putInt(it) }
  }.array()

  private fun box(type: String, vararg entries: ByteArray): ByteArray {
    val payload = entries.fold(type.toByteArray()) { data, entry -> data + entry }
    return ints(4 + payload.size) + payload
  }
}
