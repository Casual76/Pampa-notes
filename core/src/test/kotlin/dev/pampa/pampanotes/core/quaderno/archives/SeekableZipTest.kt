package dev.pampa.pampanotes.core.quaderno.archives

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Lotto CU · A backup of gigabytes is read where it is, one file at a time. */
class SeekableZipTest {
  @get:Rule val folder = TemporaryFolder()

  private fun zip(name: String = "a.zip", write: ZipOutputStream.() -> Unit): File = File(folder.root, name).also { file -> ZipOutputStream(file.outputStream().buffered()).use(write) }
  private fun ZipOutputStream.put(name: String, bytes: ByteArray) { putNextEntry(ZipEntry(name)); write(bytes); closeEntry() }
  private fun <T> reading(file: File, block: (SeekableZip) -> T): T = RandomAccessFile(file, "r").use { block(SeekableZip(it.channel)) }

  @Test fun eachFileIsReadByItself() {
    val long = ByteArray(300_000) { (it * 7 % 251).toByte() }
    val file = zip {
      put("manifest.json", "{}".toByteArray())
      setLevel(Deflater.NO_COMPRESSION)
      put("files/audio/è.m4a", long)
      put("vuoto", ByteArray(0))
    }
    reading(file) { zip ->
      assertEquals(listOf("manifest.json", "files/audio/è.m4a", "vuoto"), zip.entries.keys.toList())
      assertArrayEquals(long, zip.open(zip.entries.getValue("files/audio/è.m4a")).use { it.readBytes() })
      assertEquals("{}", zip.open(zip.entries.getValue("manifest.json")).use { it.readBytes() }.decodeToString())
      assertEquals(0, zip.open(zip.entries.getValue("vuoto")).use { it.readBytes() }.size)
      assertEquals(long.size.toLong(), zip.entries.getValue("files/audio/è.m4a").size)
    }
  }

  @Test fun moreFilesThanTheOldFormatCanCount() {
    val file = zip { repeat(66_000) { put("$it", byteArrayOf(it.toByte())) } }
    reading(file) { zip ->
      assertEquals(66_000, zip.entries.size)
      assertArrayEquals(byteArrayOf(65_999.toByte()), zip.open(zip.entries.getValue("65999")).use { it.readBytes() })
    }
  }

  /** What is after four gigabytes: the file is mostly a hole, and takes no room on the disk. */
  @Test fun whatIsBeyondFourGigabytesIsFound() {
    val small = zip { put("ultimo", "in fondo".toByteArray()) }
    val far = 5L shl 30
    val whole = small.readBytes()
    val directory = (0 until whole.size - 4).first { i -> whole[i] == 'P'.code.toByte() && whole[i + 1] == 'K'.code.toByte() && whole[i + 2].toInt() == 1 }
    val end = (0 until whole.size - 4).first { i -> whole[i] == 'P'.code.toByte() && whole[i + 1] == 'K'.code.toByte() && whole[i + 2].toInt() == 5 }
    val file = File(folder.root, "far.zip")
    RandomAccessFile(file, "rw").use { out ->
      fun le(size: Int, vararg values: Pair<Int, Long>) = java.nio.ByteBuffer.allocate(size).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
        for ((bytes, value) in values) when (bytes) { 2 -> putShort(value.toShort()); 4 -> putInt(value.toInt()); else -> putLong(value) }
      }.array()
      out.seek(far)
      out.write(whole, 0, directory)
      val at = out.filePointer
      val entry = whole.copyOfRange(directory, end)
      val name = entry[28].toInt()
      java.nio.ByteBuffer.wrap(entry).order(java.nio.ByteOrder.LITTLE_ENDIAN).putShort(30, 12).putInt(42, -1)
      out.write(entry, 0, 46 + name)
      out.write(le(12, 2 to 1L, 2 to 8L, 8 to far))
      val size = out.filePointer - at
      val record = out.filePointer
      out.write(le(56, 4 to 0x06064b50L, 8 to 44L, 2 to 45L, 2 to 45L, 4 to 0L, 4 to 0L, 8 to 1L, 8 to 1L, 8 to size, 8 to at))
      out.write(le(20, 4 to 0x07064b50L, 4 to 0L, 8 to record, 4 to 1L))
      out.write(le(22, 4 to 0x06054b50L, 2 to 0L, 2 to 0L, 2 to 1L, 2 to 1L, 4 to size, 4 to -1L, 2 to 0L))
    }
    reading(file) { zip -> assertEquals("in fondo", zip.open(zip.entries.getValue("ultimo")).use { it.readBytes() }.decodeToString()) }
  }

  @Test fun aBrokenOneSaysSo() {
    val file = zip { setLevel(Deflater.NO_COMPRESSION); put("voce", ByteArray(10_000) { 5 }); put("altra", ByteArray(100)) }
    val bytes = file.readBytes()
    val cut = File(folder.root, "cut.zip").apply { writeBytes(bytes.copyOf(bytes.size - 60)) }
    assertThrows(IOException::class.java) { reading(cut) {} }
    val changed = File(folder.root, "changed.zip").apply { writeBytes(bytes.copyOf().also { it[5_000] = 6 }) }
    reading(changed) { zip ->
      assertThrows(IOException::class.java) { zip.open(zip.entries.getValue("voce")).use { it.readBytes() } }
      assertEquals(100, zip.open(zip.entries.getValue("altra")).use { it.readBytes() }.size)
    }
    assertThrows(IOException::class.java) { reading(File(folder.root, "no").apply { writeText("not a zip") }) {} }
  }
}
