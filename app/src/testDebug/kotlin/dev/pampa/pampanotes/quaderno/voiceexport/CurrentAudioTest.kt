package dev.pampa.pampanotes.quaderno.voiceexport

import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.RecordingPart
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CurrentAudioTest {
  @get:Rule val files = TemporaryFolder()

  @Test fun ilWavMantieneOgniCampioneStereoSenzaFotoTestiOPaddingPrivato() {
    val pcm = ByteArray(48_000 * 4) { (it * 31).toByte() }
    val fmt = chunk("fmt ", format())
    val data = chunk("data", pcm)
    val source = files.newFile()
    val original = wave(
      chunk("JUNK", "FOTO-PRIVATA!".toByteArray()), fmt,
      chunk("LIST", "INFO-TESTO-PRIVATO".toByteArray()), data,
      chunk("id3 ", "AUTORE-PRIVATO".toByteArray()),
    )
    source.writeBytes(original)
    val target = files.newFile().apply { writeBytes(ByteArray(original.size + 100)) }

    assertEquals("audio/wav", CurrentAudio.project(part(source, 1000), source, target))
    assertArrayEquals(wave(fmt, data), target.readBytes())
    assertArrayEquals(original, source.readBytes())
  }

  @Test fun ilWavMonoDellAppEIdenticoAncheConUnUltimoMillisecondoIncompleto() {
    val source = files.newFile()
    source.writeBytes(wave(chunk("fmt ", format(channels = 1)), chunk("data", ByteArray(96_014) { it.toByte() })))
    val target = File(files.root, "nuovo")
    val part = part(source, 1000, "audio/wav")
    assertEquals("audio/wav", CurrentAudio.project(part, source, target))
    assertArrayEquals(source.readBytes(), target.readBytes())
  }

  @Test fun mantieneIlPcmA24BitEScartaGliAllegatiDopoIlRiff() {
    val pcm = format(bits = 24)
    val data = chunk("data", ByteArray(288_000) { (it * 23).toByte() })
    val source = files.newFile()
    source.writeBytes(wave(chunk("fmt ", pcm + byteArrayOf(0, 0)), data) + "TAG-PRIVATO".toByteArray())
    val target = files.newFile()
    assertEquals("audio/wav", CurrentAudio.project(part(source, 1000), source, target))
    assertArrayEquals(wave(chunk("fmt ", pcm), data), target.readBytes())
  }

  @Test fun ilPaddingDiUnUltimoCampioneDispariVieneAzzerato() {
    val fmt = chunk("fmt ", format(channels = 1, bits = 8))
    val data = chunk("data", ByteArray(481) { it.toByte() })
    val source = files.newFile().apply { writeBytes(wave(fmt, data)) }
    val target = files.newFile()
    CurrentAudio.project(part(source, 0), source, target)
    assertArrayEquals(wave(fmt, data).apply { this[lastIndex] = 0 }, target.readBytes())
  }

  /** Lotto BO */
  @Test fun aCutVoiceSaysHowLongItIs() {
    val source = files.newFile().apply {
      writeBytes(wave(chunk("fmt ", format(channels = 1)), chunk("data", ByteArray(96_000) { it.toByte() })))
    }
    val target = files.newFile()
    val cut = part(source, 1000, "audio/wav").copy(trimStartMs = 125, trimEndMs = 850)
    CurrentAudio.project(cut, source, target)
    assertEquals(cut.effectiveDurationMs, CurrentAudio.lasting(target))
  }

  @Test fun rifiutaFormatiAmbiguiTroncamentiDurateIncompatibiliECampioniParziali() {
    val fmt = chunk("fmt ", format())
    val data = chunk("data", ByteArray(192_000))
    val original = wave(fmt, data)
    val malformed = listOf(
      "foto-con-mime-audio".toByteArray(),
      wave(fmt), wave(data), wave(fmt, fmt, data), wave(fmt, data, data),
      wave(fmt, chunk("data", byteArrayOf())), wave(fmt, chunk("data", ByteArray(191_999))),
      wave(chunk("fmt ", format(tag = 3)), data),
      wave(chunk("fmt ", format() + byteArrayOf(4, 0)), data),
      wave(chunk("fmt ", format().apply { this[12] = 2 }), data),
      wave(chunk("fmt ", format().apply { this[8] = 1 }), data),
      wave(fmt, data, chunk("plst", ByteArray(4))),
      wave(fmt, data, chunk("LIST", "wavl".toByteArray())),
      original.copyOf(original.size - 1),
      original.copyOf().apply { this[43] = -1 },
      wave(fmt, chunk("data", ByteArray(384_000))),
    )
    for (bytes in malformed) {
      val source = files.newFile().apply { writeBytes(bytes) }
      val target = files.newFile()
      assertThrows(IllegalArgumentException::class.java) { CurrentAudio.project(part(source, 1000, "audio/mp4"), source, target) }
      assertEquals(0L, target.length())
      assertArrayEquals(bytes, source.readBytes())
    }
  }

  @Test fun nonSovrascriveMaiIlFilePrivato() {
    val bytes = wave(chunk("fmt ", format()), chunk("data", ByteArray(192_000)))
    val source = files.newFile().apply { writeBytes(bytes) }
    assertThrows(IllegalArgumentException::class.java) {
      CurrentAudio.project(part(source, 1000), source, File(files.root, "./" + source.name))
    }
    assertArrayEquals(bytes, source.readBytes())
  }

  private fun part(file: File, ms: Long, mime: String = "audio/unknown") =
    RecordingPart(asset = Asset("a".repeat(64), file.length(), mime), durationMs = ms)

  private fun format(channels: Int = 2, bits: Int = 16, tag: Int = 1): ByteArray {
    val frame = bits / 8 * channels
    return ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
      .putShort(tag.toShort()).putShort(channels.toShort()).putInt(48_000)
      .putInt(48_000 * frame).putShort(frame.toShort()).putShort(bits.toShort()).array()
  }

  private fun chunk(name: String, data: ByteArray): ByteArray =
    ByteBuffer.allocate(8 + data.size + data.size % 2).order(ByteOrder.LITTLE_ENDIAN)
      .put(name.toByteArray()).putInt(data.size).put(data)
      .apply { if (hasRemaining()) put(99) }.array()

  private fun wave(vararg chunks: ByteArray) =
    chunk("RIFF", chunks.fold("WAVE".toByteArray()) { bytes, next -> bytes + next })
}
