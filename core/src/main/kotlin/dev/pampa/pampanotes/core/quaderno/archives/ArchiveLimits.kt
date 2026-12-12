package dev.pampa.pampanotes.core.quaderno.archives

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

object ArchiveLimits {
  private const val MAX_ENTRIES = 250_000L
  private const val MAX_METADATA = 32L * 1024 * 1024
  private const val END_SIZE = 22
  private const val ENTRY_SIZE = 46
  private const val LOCATOR_SIZE = 20
  private const val ZIP64_END_SIZE = 56
  private const val END_SIGNATURE = 0x06054b50
  private const val ENTRY_SIGNATURE = 0x02014b50
  private const val LOCAL_SIGNATURE = 0x04034b50
  private const val LOCATOR_SIGNATURE = 0x07064b50
  private const val ZIP64_END_SIGNATURE = 0x06064b50

  private const val TAG_BYTES = 148
  private val samsungSignature = "Document for S-Pen SDK".encodeToByteArray()

  fun check(source: File, allowSamsungTrailer: Boolean = false) {
    val trailer = RandomAccessFile(source, "r").use { input ->
      val length = input.length()
      require(length >= END_SIZE) { "Missing ZIP footer" }
      val size = minOf(length, END_SIZE + 65535L).toInt()
      val tail = input.readAt(length - size, size)
      val directory = input.directory(tail, length - size, allowSamsungTrailer)
      require(directory.count in 0..MAX_ENTRIES) { "Too many ZIP entries" }
      require(directory.offset in 0..directory.end && directory.bytes == directory.end - directory.offset) {
        "Invalid ZIP directory bounds"
      }
      require(length - directory.offset <= MAX_METADATA) { "ZIP metadata limit" }
      val duplicated = if (directory.hasEndTag) tail.array().copyOfRange(size - TAG_BYTES, size) else null
      input.checkEntries(directory, tail)
      duplicated
    }
    if (trailer != null) ZipFile(source).use { zip ->
      require(zip.getEntry("note.note") != null)
      val entry = requireNotNull(zip.getEntry("end_tag.bin"))
      require(entry.size == TAG_BYTES.toLong())
      zip.getInputStream(entry).use { input ->
        require(trailer.all { input.read() == (it.toInt() and 255) } && input.read() < 0)
      }
    }
  }

  private class Directory(val end: Long, val offset: Long, val bytes: Long, val count: Long, val hasEndTag: Boolean = false)

  private fun RandomAccessFile.directory(tail: ByteBuffer, base: Long, allowSamsungTrailer: Boolean): Directory {
    val last = tail.capacity() - END_SIZE
    for (i in last downTo 0) {
      if (tail.getInt(i) != END_SIGNATURE) continue
      val position = base + i
      val bytes = tail.u32(i + 12)
      val offset = tail.u32(i + 16)
      val comment = tail.u16(i + 20)
      val samsung = allowSamsungTrailer && comment == 0 && last - i == TAG_BYTES &&
        tail.u16(i + END_SIZE) == TAG_BYTES - 2 && samsungSignature.indices.all {
          tail.get(tail.capacity() - samsungSignature.size + it) == samsungSignature[it]
        }
      if (!samsung && comment != last - i) {
        require(!hasDirectory(position - bytes, offset)) { "Ambiguous ZIP footer" }
        continue
      }
      val onDisk = tail.u16(i + 8)
      val count = tail.u16(i + 10)
      val extended = zip64(position)
      if (extended == null) {
        require(tail.getInt(i + 4) == 0 && onDisk == count) { "Split ZIP archive" }
        return Directory(position, offset, bytes, count.toLong(), samsung)
      }
      require(!samsung)
      require(tail.u16(i + 4).matchesZip64(0) && tail.u16(i + 6).matchesZip64(0)) { "Split ZIP archive" }
      require(onDisk.matchesZip64(extended.count) && count.matchesZip64(extended.count) &&
        (bytes == 0xffffffffL || bytes == extended.bytes) &&
        (offset == 0xffffffffL || offset == extended.offset)) { "Conflicting ZIP64 footer" }
      return extended
    }
    throw IllegalArgumentException("Missing ZIP footer")
  }

  private fun RandomAccessFile.hasDirectory(start: Long, offset: Long): Boolean =
    start >= offset && readAt(start, 4).getInt(0) == ENTRY_SIGNATURE &&
      readAt(start - offset, 4).getInt(0) == LOCAL_SIGNATURE

  private fun Int.matchesZip64(value: Long) = this == 0xffff || toLong() == value

  private fun RandomAccessFile.zip64(end: Long): Directory? {
    val locator = end - LOCATOR_SIZE
    if (locator < 0) return null
    val link = readAt(locator, LOCATOR_SIZE)
    if (link.getInt(0) != LOCATOR_SIGNATURE) return null
    val position = link.getLong(8)
    if (position !in 0..length() - ZIP64_END_SIZE) return null
    val record = readAt(position, ZIP64_END_SIZE)
    if (record.getInt(0) != ZIP64_END_SIGNATURE) return null
    require(position <= locator - ZIP64_END_SIZE) { "Misplaced ZIP64 footer" }
    require(link.getInt(4) == 0 && link.getInt(16) == 1 && record.getLong(16) == 0L) { "Split ZIP64 archive" }
    require(record.getLong(4) == locator - position - 12) { "Invalid ZIP64 footer length" }
    val count = record.getLong(32)
    require(record.getLong(24) == count) { "Inconsistent ZIP64 entry count" }
    return Directory(position, record.getLong(48), record.getLong(40), count)
  }

  private fun RandomAccessFile.checkEntries(directory: Directory, buffer: ByteBuffer) {
    var position = directory.offset
    var start = position
    var limit = position
    repeat(directory.count.toInt()) {
      val remaining = directory.end - position
      require(remaining >= ENTRY_SIZE) { "Truncated ZIP directory" }
      if (limit - position < ENTRY_SIZE) {
        val size = minOf(remaining, buffer.capacity().toLong()).toInt()
        seek(position)
        readFully(buffer.array(), 0, size)
        start = position
        limit = position + size
      }
      val i = (position - start).toInt()
      require(buffer.getInt(i) == ENTRY_SIGNATURE) { "Invalid ZIP directory entry" }
      val size = ENTRY_SIZE + buffer.u16(i + 28) + buffer.u16(i + 30) + buffer.u16(i + 32)
      require(size <= remaining) { "Truncated ZIP directory entry" }
      position += size
    }
    require(position == directory.end) { "Inconsistent ZIP entry count" }
  }

  private fun RandomAccessFile.readAt(position: Long, size: Int): ByteBuffer {
    seek(position)
    return ByteBuffer.wrap(ByteArray(size).also(::readFully)).order(ByteOrder.LITTLE_ENDIAN)
  }

  private fun ByteBuffer.u16(index: Int) = getShort(index).toInt() and 0xffff
  private fun ByteBuffer.u32(index: Int) = getInt(index).toLong() and 0xffffffffL
}
