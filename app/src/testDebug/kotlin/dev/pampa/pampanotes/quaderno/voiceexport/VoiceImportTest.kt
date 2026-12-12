package dev.pampa.pampanotes.quaderno.voiceexport

import dev.pampa.pampanotes.core.audio.ChunkEncoder
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VoiceImportTest {
  @get:Rule val files = TemporaryFolder()

  @Test fun ilPcmPulitoSiRiusaSenzaCopieENonAvviaUnaTrascrizione() {
    val source = files.newFile("falso.m4a").apply { writeBytes(wave(44_101)) }
    val scratch = files.newFolder()
    val prepared = VoiceImport.prepare(source, scratch, "Lezione", "scuola")
    val note = prepared.document
    note.validate()
    assertEquals("Lezione", note.info.title)
    assertEquals("scuola", note.info.folderId)
    assertEquals(NotePage(id = note.pages.single().id), note.pages.single())
    assertNull(note.draft)
    assertTrue(note.originals.isEmpty())
    val voice = note.recordings.single()
    assertEquals("Lezione", voice.title)
    assertNull(voice.startedAt)
    assertNull(voice.currentVersion)
    assertTrue(voice.versions.isEmpty() && voice.deferred.isEmpty())
    val part = voice.parts.single()
    assertEquals(1000L, part.durationMs)
    assertEquals("audio/wav", part.asset.mime)
    assertEquals(source.length(), part.asset.bytes)
    assertEquals(NotebookArchive.sha256(source), part.asset.sha256)
    assertEquals(mapOf(part.asset.sha256 to source), prepared.files)
    assertTrue(scratch.listFiles()!!.isEmpty())
  }

  @Test fun ilWavConTagVieneRipulitoPrimaDellAscoltoERestaConsegnabileInPn() {
    val original = wave(22_050, tagged = true)
    val source = files.newFile().apply { writeBytes(original) }
    val prepared = VoiceImport.prepare(source, files.newFolder(), "Prova", "root")
    val part = prepared.document.recordings.single().parts.single()
    val clean = prepared.files.getValue(part.asset.sha256)
    assertEquals(500L, part.durationMs)
    assertEquals(listOf(part.asset), prepared.document.assets())
    assertEquals(1, prepared.files.size)
    assertArrayEquals(wave(22_050), clean.readBytes())
    assertArrayEquals(original, source.readBytes())

    val store = NotebookStore(files.newFolder())
    val saved = store.importCopies(listOf(prepared.document), "root") {
      prepared.files.getValue(it.sha256).inputStream()
    }.single()
    val pn = files.newFile()
    store.export(listOf(saved.info.id), pn, audio = CurrentAudio::project)
    val copy = NotebookStore(files.newFolder()).importCurrent(pn).single()
    assertEquals(part, copy.recordings.single().parts.single())
    assertTrue(copy.originals.isEmpty())
  }

  @Test fun unSoloCampioneDuraAlmenoUnMillisecondoEScartaIlPaddingPrivato() {
    val header = ChunkEncoder.wavHeader(1, 8_000, bitsPerSample = 8).apply { this[4] = 38 }
    val source = files.newFile().apply { writeBytes(header + byteArrayOf(123, 99)) }
    val prepared = VoiceImport.prepare(source, files.newFolder(), "", "root")
    assertEquals(1L, prepared.document.recordings.single().parts.single().durationMs)
    assertArrayEquals(header + byteArrayOf(123, 0), prepared.files.values.single().readBytes())
  }

  @Test fun rifiutaUnFalsoWavUnTaglioUnFormatoNonPcmEUnFileOltreIlLimite() {
    val scratch = files.newFolder()
    val source = files.newFile("falso.wav")
    fun reject() {
      assertThrows(IllegalArgumentException::class.java) {
        VoiceImport.prepare(source, scratch, "", "root")
      }
      assertTrue(scratch.listFiles()!!.isEmpty())
    }
    for (bytes in listOf(
      byteArrayOf(), "RIFF".toByteArray(), wave(1).apply { this[8] = 0 },
      wave(0), wave(1).copyOf(47), wave(1).apply { this[20] = 3 },
      ChunkEncoder.wavHeader(2, 44_100, channels = 2) + ByteArray(2),
      wave(1, tagged = true).apply { "plst".toByteArray().copyInto(this, 48) },
    )) {
      source.writeBytes(bytes)
      reject()
    }
    source.writeBytes(wave(1))
    RandomAccessFile(source, "rw").use { it.setLength(NotebookDocument.MAX_ASSET + 1) }
    reject()
  }

  @Test fun ancheIlCalcoloDellImprontaDelWavPulitoSiPuoAnnullare() {
    val original = wave(250_000)
    val source = files.newFile().apply { writeBytes(original) }
    val scratch = files.newFolder()
    var checks = 0
    assertThrows(CancellationException::class.java) {
      VoiceImport.prepare(source, scratch, "", "root") {
        if (++checks == 8) throw CancellationException()
      }
    }
    assertTrue(scratch.listFiles()!!.isEmpty())
    assertArrayEquals(original, source.readBytes())
  }

  @Test fun annullareDuranteLaCopiaRimuoveSoloIlNuovoFile() {
    val original = wave(100_000, tagged = true)
    val source = files.newFile().apply { writeBytes(original) }
    val scratch = files.newFolder()
    val other = scratch.resolve("altro").apply { writeText("altro") }
    val stop = CancellationException()
    assertSame(stop, assertThrows(CancellationException::class.java) {
      VoiceImport.prepare(source, scratch, "", "root") {
        if (scratch.listFiles()!!.any { it != other && it.length() in 65536L..300000L }) throw stop
      }
    })
    assertArrayEquals(original, source.readBytes())
    assertEquals(listOf(other), scratch.listFiles()!!.toList())
  }

  private fun wave(frames: Int, tagged: Boolean = false): ByteArray {
    val pcm = ByteArray(frames * 4) { (it * 31).toByte() }
    val header = ChunkEncoder.wavHeader(pcm.size, 44_100, channels = 2)
    if (!tagged) return header + pcm
    val tag = "LIST\u000c\u0000\u0000\u0000INFOPRIVATO!".toByteArray()
    ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).putInt(4, 36 + pcm.size + tag.size)
    return header + pcm + tag + "CODA".toByteArray()
  }

  @Test fun classifierAcceptsCompatibleBrandsAndKeepsImageContainersOutOfTheAudioPath() {
    val file = java.io.File.createTempFile("voice-classifier-", ".data")
    try {
      fun box(major: String, compatible: String, extended: Boolean): Boolean {
        java.io.DataOutputStream(file.outputStream()).use {
          it.writeInt(if (extended) 1 else 20)
          it.writeBytes("ftyp")
          if (extended) it.writeLong(28)
          it.writeBytes(major)
          it.writeInt(0)
          it.writeBytes(compatible)
        }
        return VoiceImport.recognizes(file)
      }
      assertTrue(box("mp42", "isom", false))
      assertTrue(box("iso3", "MP42", false))
      assertTrue(box("test", "M4A ", false))
      assertTrue(box("demo", "M4A ", true))
      for (brand in listOf("heic", "mif1", "avif", "avis")) assertFalse(box(brand, "isom", false))
      file.writeText("RIFF1234WEBP")
      assertFalse(VoiceImport.recognizes(file))
      file.writeText("RIFF1234WAVE")
      assertTrue(VoiceImport.recognizes(file))
    } finally { file.delete() }
  }
}
