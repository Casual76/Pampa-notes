package dev.pampa.pampanotes.core.quaderno.archives

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/**
 * The files of a ZIP, each one read where it is. A backup with a year of lessons can be larger than the room which is left: a second copy of it,
 * only to look inside, would not fit. Only what java.util.zip writes: stored or deflated, also beyond four gigabytes. The channel is of
 * whoever opens it.
 */
class SeekableZip(private val channel: FileChannel) {
  class Entry internal constructor(
    val name: String, val size: Long, internal val packed: Long, internal val crc: Long, internal val deflated: Boolean, internal val header: Long,
  )

  private val length = channel.size()

  /** The file cannot be reached any more, or it is shorter than it was: whatever comes after would not be read either. */
  class Lost(cause: Throwable?) : IOException("The ZIP cannot be read any more", cause)

  private fun fill(buffer: ByteBuffer, position: Long): Int {
    val n = try { channel.read(buffer, position) } catch (gone: IOException) { throw Lost(gone) }
    return if (n > 0) n else throw Lost(null)
  }

  val entries: Map<String, Entry> = read()

  /** What is read is what was written: a damaged file says so at its end, before anybody keeps it. */
  fun open(entry: Entry): InputStream {
    val header = at(entry.header, LOCAL_SIZE)
    if (header.getInt(0) != LOCAL) throw IOException("Not a ZIP entry")
    val start = entry.header + LOCAL_SIZE + header.u16(26) + header.u16(28)
    if (entry.packed > length - start) throw EOFException("Truncated ZIP entry")
    val raw = Slice(start, entry.packed, padded = entry.deflated)
    val inflater = if (entry.deflated) Inflater(true) else null
    val whole = if (inflater == null) raw else object : InflaterInputStream(raw, inflater, 65536) {
      override fun close() { super.close(); inflater.end() }
    }
    return Whole(CheckedInputStream(whole, CRC32()), entry)
  }

  private fun read(): Map<String, Entry> {
    if (length < END_SIZE) throw IOException("Not a ZIP")
    val size = minOf(length, END_SIZE + 65535L).toInt()
    val tail = at(length - size, size)
    val end = (size - END_SIZE downTo 0).firstOrNull { tail.getInt(it) == END && tail.u16(it + 20) == size - END_SIZE - it } ?: throw IOException("No ZIP directory")
    var count = tail.u16(end + 10).toLong()
    var bytes = tail.u32(end + 12)
    var offset = tail.u32(end + 16)
    val locator = length - size + end - LOCATOR_SIZE
    if (count == 0xffffL || bytes == MAX32 || offset == MAX32) if (locator >= 0) {
      val link = at(locator, LOCATOR_SIZE)
      if (link.getInt(0) == LOCATOR) {
        val record = at(link.getLong(8), END64_SIZE)
        if (record.getInt(0) != END64) throw IOException("Damaged ZIP directory")
        count = record.getLong(32); bytes = record.getLong(40); offset = record.getLong(48)
      }
    }
    if (count !in 0..MAX_ENTRIES || bytes !in 0..MAX_DIRECTORY || offset !in 0..length - bytes) throw IOException("Damaged ZIP directory")
    val directory = at(offset, bytes.toInt())
    val found = LinkedHashMap<String, Entry>()
    var i = 0
    repeat(count.toInt()) {
      if (i + ENTRY_SIZE > directory.capacity() || directory.getInt(i) != ENTRY) throw IOException("Damaged ZIP directory")
      val name = directory.u16(i + 28)
      val extra = directory.u16(i + 30)
      val next = i + ENTRY_SIZE + name + extra + directory.u16(i + 32)
      if (next > directory.capacity()) throw IOException("Damaged ZIP directory")
      val method = directory.u16(i + 10)
      val sizes = longArrayOf(directory.u32(i + 24), directory.u32(i + 20), directory.u32(i + 42))
      extended(directory, i + ENTRY_SIZE + name, extra, sizes)
      if (directory.u16(i + 8) and 1 != 0 || method != 0 && method != 8) throw IOException("Unsupported ZIP entry")
      if (sizes.any { it < 0 } || method == 0 && sizes[0] != sizes[1] || sizes[2] > length - LOCAL_SIZE) throw IOException("Damaged ZIP directory")
      val called = String(directory.array(), i + ENTRY_SIZE, name, Charsets.UTF_8)
      // Two of them with one name: nobody knows which one is meant.
      if (found.put(called, Entry(called, sizes[0], sizes[1], directory.u32(i + 16), method == 8, sizes[2])) != null) throw IOException("Repeated ZIP entry")
      i = next
    }
    return found
  }

  /** What does not fit in four bytes is written apart, in this order and only when it is needed. */
  private fun extended(directory: ByteBuffer, from: Int, length: Int, sizes: LongArray) {
    if (sizes.none { it == MAX32 }) return
    var i = from
    while (i + 4 <= from + length) {
      val bytes = directory.u16(i + 2)
      if (directory.u16(i) == 1) {
        var at = i + 4
        for (which in sizes.indices) if (sizes[which] == MAX32) {
          if (at + 8 > minOf(i + 4 + bytes, from + length)) throw IOException("Damaged ZIP directory")
          sizes[which] = directory.getLong(at)
          at += 8
        }
        return
      }
      i += 4 + bytes
    }
  }

  private fun at(position: Long, size: Int): ByteBuffer {
    if (position !in 0..length - size) throw EOFException("Truncated ZIP")
    val buffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
    while (buffer.hasRemaining()) fill(buffer, position + buffer.position())
    return buffer
  }

  private inner class Slice(private var position: Long, private var left: Long, private var padded: Boolean) : InputStream() {
    override fun read(): Int { val one = ByteArray(1); return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 255 }
    override fun read(bytes: ByteArray, off: Int, len: Int): Int {
      if (len == 0) return 0
      if (left == 0L) {
        // The inflater wants one more byte than there are.
        if (!padded) return -1
        padded = false
        bytes[off] = 0
        return 1
      }
      val n = fill(ByteBuffer.wrap(bytes, off, minOf(len.toLong(), left).toInt()), position)
      position += n
      left -= n
      return n
    }
  }

  private class Whole(private val input: CheckedInputStream, private val entry: Entry) : InputStream() {
    private var count = 0L
    override fun read(): Int { val one = ByteArray(1); return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 255 }
    override fun read(bytes: ByteArray, off: Int, len: Int): Int {
      if (len == 0) return 0
      val n = input.read(bytes, off, len)
      if (n > 0) count += n
      if (count > entry.size || n < 0 && (count != entry.size || input.checksum.value != entry.crc)) throw IOException("Damaged ZIP entry")
      return n
    }
    override fun close() = input.close()
  }

  private companion object {
    const val END = 0x06054b50
    const val END64 = 0x06064b50
    const val LOCATOR = 0x07064b50
    const val ENTRY = 0x02014b50
    const val LOCAL = 0x04034b50
    const val END_SIZE = 22
    const val END64_SIZE = 56
    const val LOCATOR_SIZE = 20
    const val ENTRY_SIZE = 46
    const val LOCAL_SIZE = 30
    const val MAX32 = 0xffffffffL
    const val MAX_ENTRIES = 250_000L
    const val MAX_DIRECTORY = 64L shl 20
    fun ByteBuffer.u16(index: Int) = getShort(index).toInt() and 0xffff
    fun ByteBuffer.u32(index: Int) = getInt(index).toLong() and MAX32
  }
}
