package dev.pampa.pampanotes.core.quaderno.storage

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PrivateZipTest {
  @get:Rule val folder = TemporaryFolder()

  private val file get() = File(folder.root, "lesson.pn")
  private val media = "blobs/voice"
  private val header = "pampa-note.json"
  private val bytes = ByteArray(256 * 1024).also { java.util.Random(37).nextBytes(it) }

  private fun ZipOutputStream.entry(name: String, data: ByteArray) {
    putNextEntry(ZipEntry(name))
    write(data)
    closeEntry()
  }

  private fun start() {
    PrivateZip(file).publish(emptySet()) { zip ->
      zip.entry(media, bytes)
      zip.entry("obsolete", byteArrayOf(9))
      zip.entry(header, byteArrayOf(1))
    }
  }

  private fun checkRevision(value: Int) = ZipFile(file).use { zip ->
    assertArrayEquals(bytes, zip.getInputStream(zip.getEntry(media)).readBytes())
    assertEquals(value, zip.getInputStream(zip.getEntry(header)).read())
    assertEquals(value == 1, zip.getEntry("obsolete") != null)
    assertEquals(if (value == 1) 3 else 2, zip.size())
  }

  @Test fun revisingMetadataDoesNotCopyUnchangedMedia() {
    start()
    val first = file.length()
    repeat(100) { index ->
      PrivateZip(file).publish(setOf(media)) { zip -> zip.entry(header, byteArrayOf((index + 2).toByte())) }
    }
    assertTrue(file.length() < first * 2)
    checkRevision(101)
    assertEquals(listOf(file), folder.root.listFiles()!!.toList())
  }

  /** A note with a recorded lesson, on a disk with [room] bytes left. */
  private class Disk(path: String, val room: Long) : File(path) {
    override fun getUsableSpace() = room
  }

  @Test fun aFullDiskPutsOffReclaimingSpaceInsteadOfStoppingTheSaves() {
    start()
    val scraps = ByteArray(33 * 1024 * 1024).also { java.util.Random(41).nextBytes(it) }
    repeat(2) { index ->
      PrivateZip(file).publish(setOf(media)) { zip ->
        zip.entry(header, byteArrayOf((index + 2).toByte()))
        zip.entry("scraps-$index", scraps)
      }
    }
    val long = file.length()
    // Less than a second copy of the lesson: the next stroke is appended.
    PrivateZip(Disk(file.path, 200L * 1024)).publish(setOf(media)) { zip -> zip.entry(header, byteArrayOf(9)) }
    assertTrue("appended", file.length() > long)
    checkRevision(9)
    // There is little room, but enough: the space comes back.
    PrivateZip(Disk(file.path, 8L * 1024 * 1024)).publish(setOf(media)) { zip -> zip.entry(header, byteArrayOf(10)) }
    assertTrue("reclaimed", file.length() < bytes.size * 2)
    checkRevision(10)
  }

  @Test fun interruptedAppendRollsBackBeforeOpeningEvenWhenFooterIsOutOfRange() {
    start()
    val first = file.length()
    val marker = File(file.path + ".rollback")
    marker.writeBytes(PrivateZip(file).checkpoint(first + bytes.size))
    RandomAccessFile(file, "rw").use { output ->
      output.seek(first)
      output.write(bytes)
    }
    PrivateZip(file).recover()
    PrivateZip(file).recover()
    checkRevision(1)
    assertEquals(first, file.length())
    assertFalse(marker.exists())
  }

  @Test fun aFailedWriteOrVerificationLeavesThePreviousGenerationIntact() {
    start()
    val previous = file.readBytes()
    assertThrows(IOException::class.java) {
      PrivateZip(file).publish(setOf(media)) { zip ->
        zip.entry(header, byteArrayOf(2))
        throw IOException("cancelled")
      }
    }
    assertThrows(IOException::class.java) {
      PrivateZip(file).publish(setOf(media), verify = { throw IOException("invalid") }) { zip ->
        zip.entry(header, byteArrayOf(2))
      }
    }
    assertArrayEquals(previous, file.readBytes())
    checkRevision(1)
  }

  @Test fun compactingPreservesOnlyLiveEntries() {
    start()
    PrivateZip(file).publish(setOf(media), compact = true) { zip -> zip.entry(header, byteArrayOf(2)) }
    checkRevision(2)
    java.util.zip.ZipInputStream(file.inputStream()).use { input ->
      val names = generateSequence { input.nextEntry?.name }.toList()
      assertEquals(setOf(media, header), names.toSet())
    }
  }

  @Test fun rejectsMissingOrDuplicateReferences() {
    start()
    for (name in listOf("nonexistent", header)) {
      assertThrows(IllegalArgumentException::class.java) {
        PrivateZip(file).publish(setOf(name)) { zip -> zip.entry(header, byteArrayOf(2)) }
      }
      checkRevision(1)
    }
  }

  @Test fun aDamagedOrUnrelatedCheckpointCannotTruncateAValidNote() {
    start()
    val snapshot = file.readBytes()
    val marker = File(file.path + ".rollback")
    val guard = PrivateZip(file).checkpoint(file.length() + 100)
    for (contents in listOf((file.length() - 1).toString().toByteArray(), ByteArray(5000), guard.clone().apply { set(7, 1) })) {
      marker.writeBytes(contents)
      assertThrows(Exception::class.java) { PrivateZip(file).recover() }
      assertArrayEquals(snapshot, file.readBytes())
    }
  }

  @Test fun compactionChecksCrcInsteadOfBlessingAlteredContent() {
    val entry = ZipEntry(media).apply {
      method = ZipEntry.STORED
      size = bytes.size.toLong()
      crc = java.util.zip.CRC32().also { it.update(bytes) }.value
    }
    ZipOutputStream(file.outputStream()).use {
      it.putNextEntry(entry)
      it.write(bytes)
      it.closeEntry()
    }
    RandomAccessFile(file, "rw").use { target ->
      target.seek(101)
      val value = target.read()
      target.seek(101)
      target.write(value xor 1)
    }
    val damaged = file.readBytes()
    assertThrows(Exception::class.java) {
      PrivateZip(file).publish(setOf(media), compact = true) { output -> output.entry(header, byteArrayOf(2)) }
    }
    assertArrayEquals(damaged, file.readBytes())
  }
}
