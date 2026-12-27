package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.importing.PampaNoteContainer
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.Inflater
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

internal class PrivateZip(
  private val file: File,
  private val observe: (PublicationStep) -> Unit = {},
) {
  private val staging = File(file.path + ".next")
  private val rollback = File(file.path + ".rollback")
  private val pending = File(file.path + ".pending")
  val interrupted get() = pending.exists() || rollback.exists()

  fun recover(verify: (File) -> Unit = { ZipFile(it).close() }) {
    if (pending.exists()) {
      require(!rollback.exists())
      resume(PreparedSave.read(pending), verify)
    }
    if (rollback.exists()) {
      val record = ByteArray(CHECKPOINT_BYTES)
      RandomAccessFile(rollback, "r").use { input ->
        require(input.length() == CHECKPOINT_BYTES.toLong()) { "Invalid checkpoint length" }
        input.readFully(record)
      }
      val length = little(record).getLong(0)
      val ceiling = little(record).getLong(8)
      require(length in END_SIZE.toLong()..file.length() && file.length() <= ceiling)
      require(record.contentEquals(checkpoint(ceiling, length))) { "Unrelated or damaged checkpoint" }
      require(file.length() == length || Directory.read(file) == null) { "A later notebook generation exists" }
      truncate(length)
      Files.delete(rollback.toPath())
      syncParent()
    }
    Files.deleteIfExists(staging.toPath())
    Files.deleteIfExists(File(staging.path + ".full").toPath())
    Files.deleteIfExists(File(rollback.path + ".new").toPath())
    Files.deleteIfExists(File(pending.path + ".new").toPath())
  }

  /**
   * BLOCKER #2 · Rileva in sola lettura (zero scritture su disco) se una base `.pn` troncata/parzialmente appesa
   * (tramite `.pending` o `.rollback`) appartiene a un documento di tipo o versione più nuovi di questa app.
   */
  fun hasUnsupportedState(): Boolean {
    fun checkAt(source: File, length: Long): Boolean {
      if (!source.isFile || length !in END_SIZE.toLong()..source.length()) return false
      val dir = runCatching { Directory.read(source, length) }.getOrNull() ?: return false
      val headerBytes = dir.entries[PampaNoteContainer.HEADER]?.readBytes(source, dir.offset) ?: return false
      val indexBytes = dir.entries[PampaNoteContainer.chunk(0)]?.readBytes(source, dir.offset) ?: return false
      return NotebookArchive.isUnsupportedRaw(headerBytes, indexBytes)
    }
    if (pending.exists()) {
      val save = runCatching { PreparedSave.read(pending) }.getOrNull()
      if (save != null && save.append && save.baseSize > 0L && checkAt(file, save.baseSize)) return true
    }
    if (rollback.exists()) {
      val length = runCatching {
        val record = ByteArray(CHECKPOINT_BYTES)
        RandomAccessFile(rollback, "r").use { input ->
          if (input.length() != CHECKPOINT_BYTES.toLong()) return@runCatching -1L
          input.readFully(record)
        }
        little(record).getLong(0)
      }.getOrDefault(-1L)
      if (length > 0L && checkAt(file, length)) return true
    }
    return false
  }

  private fun truncate(length: Long) {
    RandomAccessFile(file, "rw").use { output ->
      output.setLength(length)
      output.fd.sync()
    }
  }

  private fun resume(save: PreparedSave, verify: (File) -> Unit) {
    val size = if (file.exists()) file.length() else -1L
    if (size == save.finalSize && (save.append || !staging.exists())) {
      if (save.append) checkBase(save)
      try {
        save.checkPayload(file, if (save.append) save.baseSize else 0)
      } catch (damaged: IllegalArgumentException) {
        if (!save.append) throw damaged
        save.checkPayload(staging)
        require(hasHole(save.baseSize) || !isWhole(save.baseSize)) { "A different generation exists" }
        addAgain(save.baseSize)
      }
      verify(file)
      RandomAccessFile(file, "rw").use { it.fd.sync() }
    } else {
      if (save.append) {
        require(size in save.baseSize until save.finalSize)
        require(size == save.baseSize || Directory.read(file) == null) { "A different generation exists" }
      } else require(size == save.baseSize)
      checkBase(save)
      save.checkPayload(staging)
      if (save.append) {
        addAgain(save.baseSize)
        verify(file)
      } else {
        verify(staging)
        replace(staging, file)
      }
    }
    confirm()
  }

  /**
   * Lotto DB · When the battery goes away in the middle of a save, the file can already be long without all of its bytes being there: what was added is a hole,
   * or something else. The note of before is under it and what was to be added is whole beside it, so it is added again from the beginning.
   */
  private fun addAgain(base: Long) {
    if (file.length() > base) truncate(base)
    appendDelta(base)
  }

  /** Where the file is not what was to be added there is nothing: it was never written. */
  private fun hasHole(base: Long): Boolean = file.inputStream().buffered(BUFFER_SIZE).use { there ->
    var skipped = 0L
    while (skipped < base) {
      val step = there.skip(base - skipped)
      if (step <= 0) return false
      skipped += step
    }
    staging.inputStream().buffered(BUFFER_SIZE).use { wanted ->
      var byte = wanted.read()
      while (byte >= 0) {
        val here = there.read()
        if (here != byte && here != 0) return false
        byte = wanted.read()
      }
      there.read() < 0
    }
  }

  /** Every entry says what its bytes are. Another version of the note has all the ones which come after [base]; one with a hole does not. */
  private fun isWhole(base: Long): Boolean {
    val added = Directory.read(file)?.entries?.filterValues { it.start >= base }?.keys ?: return false
    return try {
      ZipFile(file).use { zip ->
        val bytes = ByteArray(BUFFER_SIZE)
        added.all { name ->
          val entry = zip.getEntry(name) ?: return false
          val crc = CRC32()
          var length = 0L
          zip.getInputStream(entry).use { input ->
            while (true) {
              val count = input.read(bytes)
              if (count < 0) break
              crc.update(bytes, 0, count)
              length += count
            }
          }
          length == entry.size && crc.value == entry.crc
        }
      }
    } catch (_: ZipException) {
      false
    } catch (_: EOFException) {
      false
    }
  }

  private fun checkBase(save: PreparedSave) {
    require(save.previousHash.contentEquals(previousHash(save.baseSize))) { "Notebook base has changed" }
  }

  private fun previousHash(size: Long): ByteArray {
    if (size == -1L) return ByteArray(32)
    val digest = MessageDigest.getInstance("SHA-256")
    val directory = Directory.read(file, size)
    if (directory != null) {
      directory.entries.values.forEach { digest.update(it.data) }
      directory.entries[PampaNoteContainer.chunk(0)]?.updateIndex(file, directory.offset, digest)
    } else {
      require(size == file.length())
      ZipFile(file).use { zip ->
        digest.update(PampaNoteContainer.readEntry(zip, PampaNoteContainer.chunk(0),
          PampaNoteContainer.CHUNK_BYTES.toLong(), {}))
      }
    }
    return digest.digest()
  }

  private fun confirm(notify: Boolean = true) {
    syncParent()
    if (notify) observe(PublicationStep.INSTALLED)
    Files.delete(pending.toPath())
    syncParent()
  }

  internal fun checkpoint(ceiling: Long, length: Long = file.length()): ByteArray {
    val directory = requireNotNull(Directory.read(file, length)) { "Invalid previous directory" }
    val record = little(ByteArray(CHECKPOINT_BYTES)).putLong(length).putLong(ceiling)
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(record.array(), 0, record.position())
    directory.entries.values.forEach { digest.update(it.data) }
    return record.put(digest.digest()).array()
  }

  fun publish(
    keep: Set<String>,
    compact: Boolean = false,
    incoming: Long = 0L,
    verify: (File) -> Unit = {},
    write: (ZipOutputStream) -> Unit,
  ) {
    recover()
    try {
      val old = if (keep.isEmpty() || compact) null else Directory.read(file)
      val retained = old?.entries?.filterKeys { it in keep }
      val live = retained?.values?.sumOf { it.compressedSize } ?: 0L
      // Reclaiming space takes room for a second copy, [incoming] files included. Without it a longer file is better
      // than a note which no longer saves.
      val append = retained != null && file.length() < ZIP32_LIMIT &&
        (file.length() - live < COMPACT_AFTER || file.usableSpace < live + incoming + COMPACT_MARGIN)
      val copy = if (append) emptySet() else keep
      var hash = writeArchive(staging) { output ->
        if (copy.isNotEmpty()) copyFromPrevious(copy, output)
        write(output)
      }
      if (append) {
        require(retained!!.keys == keep) { "Missing retained entry" }
        val added = Directory.read(staging)
        if (added != null && added.entries.size + keep.size < 65535 &&
          file.length() + staging.length() + old.bytes < ZIP32_LIMIT &&
          added.bytes + retained.values.sumOf { it.data.size } <= MAX_DIRECTORY) {
          require(added.entries.keys.none { it in keep }) { "Duplicate retained entry" }
          prepareDelta(retained.values, added)
          install(true, digest(staging), verify)
          return
        }
        val next = File(staging.path + ".full")
        try {
          hash = ZipFile(staging).use { delta ->
            writeArchive(next) { output ->
              copyFromPrevious(keep, output)
              for (entry in delta.entries()) output.copyEntry(delta, entry)
            }
          }
          replace(next, staging)
        } finally {
          next.delete()
        }
      }
      verify(staging)
      install(false, hash, verify)
    } finally {
      if (!pending.exists()) staging.delete()
    }
  }

  private fun install(append: Boolean, hash: ByteArray, verify: (File) -> Unit) {
    observe(PublicationStep.STAGED)
    val base = if (file.exists()) file.length() else -1L
    val intent = PreparedSave(append, base, staging.length(), previousHash(base), hash)
    try {
      intent.write(pending)
      syncParent()
      observe(PublicationStep.PREPARED)
      if (append) {
        appendDelta(base)
        verify(file)
      } else replace(staging, file)
    } catch (failure: Throwable) {
      // The writer is still alive and can report failure. Only an interrupted
      // process leaves the prepared operation for a later reader.
      try {
        if (append && file.length() > base) truncate(base)
        Files.deleteIfExists(pending.toPath())
        syncParent()
      } catch (secondary: Throwable) {
        failure.addSuppressed(secondary)
      }
      throw failure
    }
    try {
      confirm()
    } catch (error: IOException) {
      try {
        require(file.length() == intent.finalSize)
        if (append) checkBase(intent)
        intent.checkPayload(file, if (append) base else 0)
        verify(file)
        if (pending.exists()) confirm(notify = false) else syncParent()
      } catch (recheck: Exception) {
        error.addSuppressed(recheck)
        throw UnconfirmedPublication(error)
      }
    }
  }

  private fun copyFromPrevious(keep: Set<String>, output: ZipOutputStream) {
    ZipFile(file).use { previous ->
      for (name in keep) output.copyEntry(previous, requireNotNull(previous.getEntry(name)))
    }
  }

  private fun ZipOutputStream.copyEntry(source: ZipFile, entry: ZipEntry) {
    putNextEntry(ZipEntry(entry.name))
    val crc = CRC32()
    val digest = MessageDigest.getInstance("SHA-256")
    var length = 0L
    source.getInputStream(entry).use { input ->
      val bytes = ByteArray(BUFFER_SIZE)
      while (true) {
        val count = input.read(bytes)
        if (count < 0) break
        length += count
        require(length <= entry.size)
        crc.update(bytes, 0, count)
        digest.update(bytes, 0, count)
        write(bytes, 0, count)
      }
    }
    require(length == entry.size && crc.value == entry.crc) { "Damaged retained entry" }
    if (entry.name.startsWith("blobs/") && entry.name.length == 70) {
      require(entry.name == "blobs/" + digest.digest().toHexString())
    }
    closeEntry()
  }

  private fun writeArchive(target: File, write: (ZipOutputStream) -> Unit): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256")
    FileOutputStream(target).use { output ->
      ZipOutputStream(DigestOutputStream(output, digest).buffered(BUFFER_SIZE)).use { zip ->
        write(zip)
        zip.finish()
        zip.flush()
        output.fd.sync()
      }
    }
    return digest.digest()
  }

  private fun prepareDelta(kept: Collection<Entry>, added: Directory) {
    val base = file.length()
    RandomAccessFile(staging, "rw").use { delta ->
      delta.seek(added.offset)
      kept.forEach { delta.write(it.data) }
      added.entries.values.forEach { delta.write(it.shifted(base)) }
      val count = kept.size + added.entries.size
      delta.write(little(ByteArray(END_SIZE)).apply {
        putInt(END_SIGNATURE)
        putInt(0)
        putShort(count.toShort())
        putShort(count.toShort())
        putInt((delta.filePointer - added.offset).toInt())
        putInt((base + added.offset).toInt())
        putShort(0)
      }.array())
      delta.setLength(delta.filePointer)
      delta.fd.sync()
    }
  }

  private fun digest(source: File): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256")
    source.inputStream().use { input ->
      val buffer = ByteArray(BUFFER_SIZE)
      while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        digest.update(buffer, 0, count)
      }
    }
    return digest.digest()
  }

  private fun appendDelta(base: Long) {
    RandomAccessFile(file, "rw").use { target ->
      target.seek(base)
      staging.inputStream().use { input ->
        val buffer = ByteArray(BUFFER_SIZE)
        var prefix = target.length() - base
        if (prefix > 0) {
          val existing = ByteArray(BUFFER_SIZE)
          while (prefix > 0) {
            val count = input.read(buffer, 0, minOf(prefix, buffer.size.toLong()).toInt())
            if (count < 0) throw IOException("Truncated notebook delta")
            target.readFully(existing, 0, count)
            require((0 until count).all { buffer[it] == existing[it] }) { "Different notebook delta" }
            prefix -= count
          }
        }
        while (true) {
          val count = input.read(buffer)
          if (count < 0) break
          target.write(buffer, 0, count)
        }
      }
      target.fd.sync()
    }
  }

  private fun replace(from: File, to: File) {
    Files.move(from.toPath(), to.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
  }

  private fun syncParent() {
    FileChannel.open(file.absoluteFile.parentFile!!.toPath(), READ).use { it.force(true) }
  }

  private class Entry(val data: ByteArray) {
    /** Where it begins in the file. */
    val start get() = little(data).getInt(42).toUInt().toLong()
    val compressedSize get() = little(data).getInt(20).toUInt().toLong()
    fun updateIndex(source: File, directoryStart: Long, digest: MessageDigest) {
      require(compressedSize in 1..(2L * PampaNoteContainer.CHUNK_BYTES))
      RandomAccessFile(source, "r").use { input ->
        input.seek(little(data).getInt(42).toUInt().toLong())
        val header = little(ByteArray(30).also(input::readFully))
        require(header.getInt(0) == 0x04034b50)
        val offset = input.filePointer + header.getShort(26).toUShort().toInt() + header.getShort(28).toUShort().toInt()
        require(offset + compressedSize <= directoryStart)
        input.seek(offset)
        digest.update(ByteArray(compressedSize.toInt()).also(input::readFully))
      }
    }

    fun readBytes(source: File, directoryStart: Long): ByteArray? = runCatching {
      val method = little(data).getShort(10).toUShort().toInt()
      val comp = compressedSize
      val uncomp = little(data).getInt(24).toUInt().toLong()
      if (comp !in 1..(2L * PampaNoteContainer.CHUNK_BYTES) || uncomp !in 1..PampaNoteContainer.CHUNK_BYTES.toLong()) {
        return@runCatching null
      }
      val raw = RandomAccessFile(source, "r").use { input ->
        input.seek(little(data).getInt(42).toUInt().toLong())
        val header = little(ByteArray(30).also(input::readFully))
        if (header.getInt(0) != 0x04034b50) return@runCatching null
        val offset = input.filePointer + header.getShort(26).toUShort().toInt() + header.getShort(28).toUShort().toInt()
        if (offset + comp > directoryStart) return@runCatching null
        input.seek(offset)
        ByteArray(comp.toInt()).also(input::readFully)
      }
      when (method) {
        ZipEntry.STORED -> raw
        ZipEntry.DEFLATED -> {
          val inflater = Inflater(true)
          try {
            inflater.setInput(raw)
            val out = ByteArray(uncomp.toInt())
            var pos = 0
            while (pos < out.size && !inflater.finished()) {
              val n = inflater.inflate(out, pos, out.size - pos)
              if (n <= 0) break
              pos += n
            }
            if (pos == out.size) out else null
          } finally {
            inflater.end()
          }
        }
        else -> null
      }
    }.getOrNull()

    fun shifted(delta: Long): ByteArray = little(data.copyOf()).apply {
      putInt(42, (getInt(42).toUInt().toLong() + delta).toInt())
    }.array()
  }

  private class Directory(val entries: Map<String, Entry>, val offset: Long, val bytes: Int) {
    companion object {
      fun read(source: File, length: Long = source.length()): Directory? = RandomAccessFile(source, "r").use { input ->
        if (length !in END_SIZE.toLong() until ZIP32_LIMIT) return null
        input.seek(length - END_SIZE)
        val end = little(ByteArray(END_SIZE).also(input::readFully))
        if (end.getInt(0) != END_SIGNATURE || end.getShort(20).toInt() != 0) return null
        val count = end.getShort(10).toUShort().toInt()
        val bytes = end.getInt(12)
        val offset = end.getInt(16).toUInt().toLong()
        if (count == 65535 || bytes !in 0..MAX_DIRECTORY || offset + bytes + END_SIZE != length) return null
        input.seek(offset)
        val index = little(ByteArray(bytes).also(input::readFully))
        val entries = linkedMapOf<String, Entry>()
        repeat(count) {
          val start = index.position()
          if (index.remaining() < ENTRY_SIZE || index.getInt() != ENTRY_SIGNATURE) return null
          val nameLength = index.getShort(start + 28).toUShort().toInt()
          val extra = index.getShort(start + 30).toUShort().toInt()
          val comment = index.getShort(start + 32).toUShort().toInt()
          val length = ENTRY_SIZE + nameLength + extra + comment
          if (length > bytes - start || index.getInt(start + 42).toUInt().toLong() >= offset) return null
          val name = String(index.array(), start + ENTRY_SIZE, nameLength, Charsets.UTF_8)
          val entry = Entry(index.array().copyOfRange(start, start + length))
          if (entries.put(name, entry) != null) return null
          index.position(start + length)
        }
        if (index.hasRemaining()) return null
        Directory(entries, offset, bytes)
      }
    }
  }

  private companion object {
    const val END_SIGNATURE = 0x06054b50
    const val CHECKPOINT_BYTES = 48
    const val ENTRY_SIGNATURE = 0x02014b50
    const val END_SIZE = 22
    const val ENTRY_SIZE = 46
    const val BUFFER_SIZE = 64 * 1024
    const val MAX_DIRECTORY = 16 * 1024 * 1024
    const val COMPACT_AFTER = 64 * 1024 * 1024
    const val COMPACT_MARGIN = 4 * 1024 * 1024
    const val ZIP32_LIMIT = 0xffffffffL
    fun little(bytes: ByteArray): ByteBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
  }
}
