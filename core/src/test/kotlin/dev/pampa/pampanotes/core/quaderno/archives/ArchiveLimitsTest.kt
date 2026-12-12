package dev.pampa.pampanotes.core.quaderno.archives

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ArchiveLimitsTest {
  @get:Rule val folder = TemporaryFolder()

  private fun zip(write: ZipOutputStream.() -> Unit): File = folder.newFile().also {
    ZipOutputStream(it.outputStream().buffered()).use(write)
  }

  private fun ZipOutputStream.empty(name: String, comment: String = "") {
    putNextEntry(ZipEntry(name).apply {
      method = ZipEntry.STORED
      size = 0
      crc = 0
      this.comment = comment
    })
    closeEntry()
  }

  private fun little(bytes: ByteArray) = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

  @Test fun supportsEmptyAndMixedArchivesWithDescriptorsAndMaximumComment() {
    ArchiveLimits.check(zip {})
    val comment = "PK\u0005\u0006".padEnd(65535, 'x')
    val file = zip {
      empty("media/")
      putNextEntry(ZipEntry("note.note").apply {
        this.comment = "caffè"
        extra = byteArrayOf(1, 2, 1, 0, 3)
      })
      write(byteArrayOf(1, 2, 3))
      closeEntry()
      empty("media/è.pdf", "PK\u0006\u0007".padEnd(20, 'x'))
      setComment(comment)
    }
    ArchiveLimits.check(file)
    ZipFile(file).use {
      assertEquals(3, it.size())
      assertEquals(comment, it.comment)
      assertArrayEquals(byteArrayOf(1, 2, 3), it.getInputStream(it.getEntry("note.note")).readBytes())
    }
  }

  @Test fun countsAllCentralHeadersAndTheArchiveCommentAgainstTheBudget() {
    val full = "x".repeat(65535 - 46 - 4)
    val file = zip {
      repeat(512) { empty(it.toString().padStart(4, '0'), full) }
      empty("last", "x".repeat(512 - 22 - 46 - 4))
    }
    ArchiveLimits.check(file)
    RandomAccessFile(file, "rw").use {
      it.seek(it.length() - 2)
      it.write(byteArrayOf(1, 0, 65))
    }
    assertThrows(IllegalArgumentException::class.java) { ArchiveLimits.check(file) }
  }

  @Test fun rejectsAnAlternateDirectoryWithTrailingBytesInsideTheComment() {
    val file = zip { empty("a") }
    val original = file.readBytes()
    val comment = zip { empty("b") }.readBytes() + byteArrayOf(1)
    little(original).putShort(original.size - 2, comment.size.toShort())
    file.writeBytes(original + comment)
    assertThrows(IllegalArgumentException::class.java) { ArchiveLimits.check(file) }
  }

  @Test fun rejectsAZip64LocatorPointingIntoTheArchiveComment() {
    val file = zip {
      empty("a", "x".repeat(20))
      setComment("x".repeat(56))
    }
    val bytes = little(file.readBytes())
    val end = bytes.capacity() - 56 - 22
    val footer = zip64End(1, bytes.getInt(end + 12), bytes.getInt(end + 16))
    footer.putLong(64, (end + 22).toLong())
    footer.array().copyInto(bytes.array(), end - 20, 56, 76)
    footer.array().copyInto(bytes.array(), end + 22, 0, 56)
    file.writeBytes(bytes.array())
    assertThrows(IllegalArgumentException::class.java) { ArchiveLimits.check(file) }
  }

  @Test fun rejectsInconsistentOrTruncatedDirectoryAndFooter() {
    val file = zip {
      empty("a")
      empty("b")
    }
    val original = file.readBytes()
    val end = original.size - 22
    val start = little(original).getInt(end + 16)
    fun reject(edit: ByteBuffer.() -> Unit) {
      file.writeBytes(little(original.clone()).apply(edit).array())
      assertThrows(IllegalArgumentException::class.java) { ArchiveLimits.check(file) }
    }
    reject { putShort(end + 4, 1) }
    reject { putShort(end + 8, 1) }
    reject { putShort(end + 8, 1).putShort(end + 10, 1) }
    reject { putShort(end + 8, 3).putShort(end + 10, 3) }
    reject { putInt(end + 12, -1) }
    reject { putInt(end + 16, start - 1) }
    reject { putShort(end + 20, 1) }
    reject { putInt(start + 47, 0) }
    reject { putShort(start + 30, -1) }
    reject { putShort(start + 47 + 32, 1) }
    for (length in listOf(0, 21, end, original.size - 1)) {
      file.writeBytes(original.copyOf(length))
      assertThrows(IllegalArgumentException::class.java) { ArchiveLimits.check(file) }
    }
  }

  private fun zip64End(count: Int, bytes: Int, offset: Int): ByteBuffer {
    val position = offset.toLong() + bytes
    val end = little(ByteArray(56 + 20 + 22))
    end.putInt(0x06064b50).putLong(44).putShort(45).putShort(45)
    end.putInt(0).putInt(0).putLong(count.toLong()).putLong(count.toLong())
    end.putLong(bytes.toLong()).putLong(offset.toLong())
    end.putInt(0x07064b50).putInt(0).putLong(position).putInt(1)
    end.putInt(0x06054b50).putInt(0).putShort(-1).putShort(-1).putInt(bytes).putInt(offset).putShort(0)
    return end
  }

  @Test fun handlesZip64WithOrWithoutPlaceholdersAndRejectsConflictingFields() {
    val file = zip { empty("pampa-note.json") }
    val original = file.readBytes().dropLast(22).toByteArray()
    val offset = 30 + "pampa-note.json".length
    val bytes = original.size - offset
    fun write(edit: ByteBuffer.() -> Unit) {
      file.writeBytes(original + zip64End(1, bytes, offset).apply(edit).array())
    }
    write { putShort(84, 1).putShort(86, 1) }
    ArchiveLimits.check(file)
    write { putInt(88, -1).putInt(92, -1) }
    ArchiveLimits.check(file)
    ZipFile(file).use { assertEquals(1, it.size()) }
    fun reject(edit: ByteBuffer.() -> Unit) {
      write(edit)
      assertThrows(IllegalArgumentException::class.java) { ArchiveLimits.check(file) }
    }
    reject { putLong(4, 45) }
    reject { putInt(20, 1) }
    reject { putLong(24, 2) }
    reject { putLong(24, -1).putLong(32, -1) }
    reject { putLong(40, Long.MAX_VALUE).putInt(88, -1) }
    reject { putLong(48, Long.MIN_VALUE).putInt(92, -1) }
    reject { putInt(56, 0) }
    reject { putLong(64, Long.MAX_VALUE) }
    reject { putInt(72, 2) }
    reject { putShort(84, 2).putShort(86, 2) }
    reject { putInt(88, bytes + 1) }
    reject { putInt(92, offset - 1) }
  }

  private fun manyEntries(count: Int, zip64: Boolean = true): File {
    val template = zip { empty("000000") }.readBytes()
    val local = template.copyOfRange(0, 36)
    val central = little(template.copyOfRange(36, 36 + 52))
    return folder.newFile().also { file ->
      file.outputStream().buffered().use { output ->
        repeat(count) {
          it.toString().padStart(6, '0').toByteArray().copyInto(local, 30)
          output.write(local)
        }
        repeat(count) {
          central.putInt(42, it * local.size)
          it.toString().padStart(6, '0').toByteArray().copyInto(central.array(), 46)
          output.write(central.array())
        }
        val footer = zip64End(count, count * central.capacity(), count * local.size).array()
        if (zip64) output.write(footer) else output.write(footer, 56 + 20, 22)
      }
    }
  }

  @Test fun acceptsTheExactZip32CountEvenWithoutAZip64Locator() {
    ArchiveLimits.check(manyEntries(65535, zip64 = false))
  }

  @Test fun acceptsThePnEntryCeilingAndRejectsOneMoreEvenWithSmallNames() {
    ArchiveLimits.check(manyEntries(250_000))
    val excessive = manyEntries(250_001)
    assertThrows(IllegalArgumentException::class.java) { ArchiveLimits.check(excessive) }
  }

  @Test fun permitsTheDuplicatedSamsungEndTagOnlyForTheRightArchiveAndFormat() {
    val tag = ByteArray(148)
    little(tag).putShort(146)
    val sdk = "Document for S-Pen SDK".encodeToByteArray()
    sdk.copyInto(tag, tag.size - sdk.size)
    val archive = zip {
      empty("note.note")
      putNextEntry(ZipEntry("end_tag.bin"))
      write(tag)
      closeEntry()
    }
    val raw = archive.readBytes()
    archive.appendBytes(tag)
    assertThrows(IllegalArgumentException::class.java) { ArchiveLimits.check(archive) }
    ArchiveLimits.check(archive, allowSamsungTrailer = true)
    archive.writeBytes(raw + tag.clone().also { it[57] = 18 })
    assertThrows(IllegalArgumentException::class.java) { ArchiveLimits.check(archive, allowSamsungTrailer = true) }
    archive.writeBytes(raw + tag + byteArrayOf(0))
    assertThrows(IllegalArgumentException::class.java) { ArchiveLimits.check(archive, allowSamsungTrailer = true) }
    val disguised = zip { empty("unrelated") }
    disguised.appendBytes(tag)
    assertThrows(IllegalArgumentException::class.java) { ArchiveLimits.check(disguised, allowSamsungTrailer = true) }
  }
}
