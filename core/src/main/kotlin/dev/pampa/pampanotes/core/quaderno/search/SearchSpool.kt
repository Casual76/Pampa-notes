package dev.pampa.pampanotes.core.quaderno.search

import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.BitSet

/** Archivio di lavoro dell'indice. Accessi serializzati, stream validi solo durante il codec. */
internal class SearchSpool(private val directory: File) : Closeable {
  internal class Record

  private class Entry {
    var size = 0
    var pages = IntArray(1)
    var count = 0
  }

  private val live = HashMap<Record, Entry>()
  private val used = BitSet()
  private var firstFree = 0
  private var file: RandomAccessFile? = null
  private var closed = false
  private var active: Closeable? = null
  private val buffer = ByteArray(PAGE)

  private inline fun <T> withBuffer(stream: Closeable, action: () -> T): T {
    check(!closed && active == null)
    active = stream
    try {
      return action()
    } finally {
      buffer.fill(0)
      active = null
    }
  }

  fun write(encode: (DataOutputStream) -> Unit): Record {
    val entry = Entry()
    val sink = object : OutputStream() {
      var failure: IOException? = null

      private fun fullPage() {
        try {
          store(entry, PAGE)
        } catch (e: IOException) {
          failure = e
          throw e
        }
      }

      override fun write(b: Int) {
        check(active === this)
        if (entry.size == MAX_BYTES) throw IOException("Record troppo grande")
        buffer[entry.size++ % PAGE] = b.toByte()
        if (entry.size % PAGE == 0) fullPage()
      }

      override fun write(b: ByteArray, off: Int, len: Int) {
        check(active === this)
        if (off < 0 || len < 0 || off > b.size - len) throw IndexOutOfBoundsException()
        if (len > MAX_BYTES - entry.size) throw IOException("Record troppo grande")
        var copied = 0
        while (copied < len) {
          val start = entry.size % PAGE
          val n = minOf(len - copied, PAGE - start)
          b.copyInto(buffer, start, off + copied, off + copied + n)
          entry.size += n
          copied += n
          if (start + n == PAGE) fullPage()
        }
      }
    }
    try {
      withBuffer(sink) {
        encode(DataOutputStream(sink))
        // Un codec che intercetta un errore del file non può pubblicare pagine incomplete.
        sink.failure?.let { throw it }
        val tail = entry.size % PAGE
        if (tail != 0) store(entry, tail)
      }
      return Record().also { live[it] = entry }
    } catch (failure: Throwable) {
      try {
        free(entry)
      } catch (cleanup: IOException) {
        failure.addSuppressed(cleanup)
      }
      throw failure
    }
  }

  fun <T> read(record: Record, decode: (DataInputStream) -> T): T {
    val entry = checkNotNull(live[record]) { "Record non disponibile" }
    val source = object : InputStream() {
      var position = 0
      override fun available() = entry.size - position

      private fun ready(): Boolean {
        check(active === this)
        if (position == entry.size) return false
        if (position % PAGE == 0) {
          val input = checkNotNull(file)
          input.seek(entry.pages[position / PAGE].toLong() * PAGE)
          input.readFully(buffer, 0, minOf(PAGE, available()))
        }
        return true
      }

      override fun read(): Int = if (ready()) buffer[position++ % PAGE].toInt() and 255 else -1

      override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (off < 0 || len < 0 || off > b.size - len) throw IndexOutOfBoundsException()
        if (len == 0) return 0
        if (!ready()) return -1
        val start = position % PAGE
        val n = minOf(len, PAGE - start, available())
        buffer.copyInto(b, off, start, start + n)
        position += n
        return n
      }
    }
    return withBuffer(source) {
      val value = decode(DataInputStream(source))
      if (source.available() != 0) throw IOException("Record letto solo in parte")
      value
    }
  }

  // Le pagine libere fra record vivi si riusano anche per record di dimensioni diverse.
  private fun store(entry: Entry, length: Int) {
    val output = file ?: open()
    if (entry.count == entry.pages.size) entry.pages = entry.pages.copyOf(entry.count * 2)
    val page = used.nextClearBit(firstFree)
    used.set(page)
    firstFree = page + 1
    entry.pages[entry.count++] = page
    output.seek(page.toLong() * PAGE)
    output.write(buffer, 0, length)
  }

  private fun open(): RandomAccessFile {
    val temp = File.createTempFile("qn-search-", ".tmp", directory)
    var opened: RandomAccessFile? = null
    try {
      opened = RandomAccessFile(temp, "rw")
      Files.delete(temp.toPath())
      file = opened
      return opened
    } catch (failure: Throwable) {
      temp.delete()
      opened.use { throw failure }
    }
  }

  fun release(record: Record) {
    check(active == null)
    live.remove(record)?.let { free(it) }
  }

  private fun free(entry: Entry) {
    for (i in 0 until entry.count) {
      val page = entry.pages[i]
      used.clear(page)
      firstFree = minOf(firstFree, page)
    }
    if (used.isEmpty) closeFile()
  }

  private fun closeFile() {
    val old = file
    file = null
    old?.close()
  }

  fun clear() {
    check(active == null)
    live.clear()
    used.clear()
    firstFree = 0
    closeFile()
  }

  override fun close() {
    check(active == null)
    closed = true
    clear()
  }

  private companion object {
    const val PAGE = 4096
    const val MAX_BYTES = 32 * 1024 * 1024
  }
}
