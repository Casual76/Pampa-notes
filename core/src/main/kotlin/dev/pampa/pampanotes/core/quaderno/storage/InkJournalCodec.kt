package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.storage.InkJournal.*
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.UUID

/** Private journal v1. One bounded frame per command or receipt, regardless of commit grouping. */
internal object InkJournalCodec {
  private const val MAGIC = 0x51494e4b // QINK
  private const val VERSION = 1
  private const val ADD = 1
  private const val STOP = 2
  private const val PLAN = 3
  private const val ADD_WITH_WIDTH = 4
  private const val EDIT = 5
  private const val HASH_BYTES = 32
  private const val FRAME_OVERHEAD = 8 + HASH_BYTES // sequence, length, chained SHA-256
  private const val MAX_BODY = InkBlocks.MAX_BYTES + 256
  const val MAX_HEAD_BYTES = 2048
  const val MAX_GROUP = 128
  const val MAX_RECORDS = 8192
  const val MAX_BYTES = 32L * 1024 * 1024
  const val MAX_POINTS = 1_000_000
  // In addition to normal frames reserve two repair receipts and a stop record. Receipt frames
  // contain one tag, two longs, two SHA-256 digests and the framing overhead (121 bytes).
  private const val EXTRA = 3
  private const val FINAL_FRAME = FRAME_OVERHEAD + 1 + 16 + 2 * HASH_BYTES

  private fun bytes(write: DataOutputStream.() -> Unit): ByteArray =
    ByteArrayOutputStream().apply { DataOutputStream(this).use(write) }.toByteArray()

  private fun sha256(data: ByteArray, previous: String? = null): String =
    MessageDigest.getInstance("SHA-256").run {
      if (previous != null) update(previous.hexToByteArray())
      digest(data).toHexString()
    }

  private fun DataInputStream.hash() = ByteArray(HASH_BYTES).also(::readFully).toHexString()
  private fun DataInputStream.index() = Index(readLong(), hash())
  private fun DataOutputStream.index(value: Index) {
    writeLong(value.revision)
    write(value.sha256.hexToByteArray())
  }

  private fun encode(base: Base) = bytes {
    writeInt(MAGIC)
    writeInt(VERSION)
    writeUTF(base.scope.library)
    writeUTF(base.scope.generation)
    writeUTF(base.scope.noteId)
    writeLong(base.session.mostSignificantBits)
    writeLong(base.session.leastSignificantBits)
    index(base.index)
    writeLong(base.afterCommand)
  }

  data class Head(val base: Base, val count: Int, val bytes: Long, val tail: String) {
    init { require(count in 0..MAX_RECORDS + EXTRA && bytes in 0..MAX_BYTES + EXTRA * FINAL_FRAME) }
  }

  fun writeHead(head: Head): ByteArray {
    val body = bytes {
      write(encode(head.base))
      writeInt(head.count)
      writeLong(head.bytes)
      write(head.tail.hexToByteArray())
    }
    return (body + sha256(body).hexToByteArray()).also { require(it.size <= MAX_HEAD_BYTES) }
  }

  fun readHead(data: ByteArray): Head {
    require(data.size in HASH_BYTES + 1..MAX_HEAD_BYTES)
    val body = data.copyOf(data.size - HASH_BYTES)
    require(sha256(body) == data.copyOfRange(body.size, data.size).toHexString())
    return DataInputStream(body.inputStream()).run {
      require(readInt() == MAGIC && readInt() == VERSION)
      val scope = Scope(readUTF(), readUTF(), readUTF())
      val base = Base(scope, UUID(readLong(), readLong()), index(), readLong())
      Head(base, readInt(), readLong(), hash()).also { require(read() == -1) }
    }
  }

  private fun Addition.validate() {
    require(NotebookDocument.validId(pageId) && height in 1f..10_000_000f && updatedAt >= 0)
    require(NotebookDocument.validId(stroke.id) && stroke.width in 0.01f..1024f)
    require(width == null || width in 1f..100_000f)
    require(stroke.storedAttributes.size <= 32)
    stroke.audio?.let { require(NotebookDocument.validId(it.partId) && it.startMs in 0..it.endMs) }
  }

  private fun encode(record: Record) = bytes {
    when (record) {
      is Addition -> {
        record.validate()
        val block = InkBlocks.encode(listOf(record.stroke))
        // Editing a full list of unknown attributes can add a 33rd, canonical tape attribute.
        if (record.stroke.storedAttributes.size == 32) InkBlocks.decode(block, InkBlocks.Budget(1, MAX_POINTS))
        writeByte(if (record.width == null) ADD else ADD_WITH_WIDTH)
        writeLong(record.command)
        writeUTF(record.pageId)
        record.width?.let(::writeFloat)
        writeFloat(record.height)
        writeLong(record.updatedAt)
        write(block)
      }
      is Barrier -> {
        writeByte(STOP)
        writeLong(record.command)
      }
      is Edit -> {
        require(record.removed.size <= MAX_RECORDS)
        writeByte(EDIT)
        writeLong(record.updatedAt)
        writeBoolean(record.separate)
        writeFloat(record.height ?: 0f)
        writeInt(record.removed.size)
        record.removed.forEach { writeUTF(it) }
      }
      is Receipt -> {
        writeByte(PLAN)
        writeLong(record.through)
        index(record.candidate)
        write(record.prefixSha256.hexToByteArray())
      }
    }
  }

  private fun decode(body: ByteArray, points: Int): Record = DataInputStream(body.inputStream()).run {
    val kind = readUnsignedByte()
    val command = readLong()
    val record = when (kind) {
      ADD, ADD_WITH_WIDTH -> {
        val page = readUTF()
        val width = if (kind == ADD_WITH_WIDTH) readFloat() else null
        val height = readFloat()
        val updated = readLong()
        require(available() in 1..InkBlocks.MAX_BYTES)
        val block = ByteArray(available()).also(::readFully)
        val stroke = InkBlocks.decode(block, InkBlocks.Budget(1, points)).single()
        Addition(command, page, height, updated, stroke, width).also { it.validate() }
      }
      STOP -> Barrier(command)
      EDIT -> {
        val separate = readBoolean()
        val height = readFloat().takeUnless { it == 0f }
        val removed = linkedSetOf<String>()
        repeat(readInt().also { require(it in 0..MAX_RECORDS) }) { require(removed.add(readUTF())) }
        Edit(command, separate, removed, height)
      }
      PLAN -> Receipt(command, index(), hash())
      else -> throw IllegalArgumentException("Unknown ink journal record")
    }
    require(read() == -1)
    record
  }

  /**
   * Writers retain no points. The physical chain includes barriers and receipts.
   * A separate prefix hash covers just the base and commands, independent of when a plan arrived.
   */
  class Cursor(private val base: Base) {
    private val prefixes = mutableListOf(sha256(encode(base)))
    private val strokeIds = hashSetOf<String>()
    private var pointsLeft = MAX_POINTS
    var head = Head(base, 0, 0, prefixes.first())
      private set
    var barrier: Long? = null
      private set
    var edit: Edit? = null
      private set
    val receipts = linkedMapOf<Index, Receipt>()
    val nextCommand get() = base.afterCommand + prefixes.size

    private fun offset(command: Long): Int {
      require(command > base.afterCommand && command - base.afterCommand <= prefixes.size)
      return (command - base.afterCommand).toInt()
    }

    fun prefix(command: Long): String {
      if (command == base.afterCommand && edit != null) return prefixes.first()
      val position = offset(command)
      require(position < prefixes.size)
      return prefixes[position]
    }

    /** False only for an identical retry. Duplicate frames on disk are always invalid. */
    private fun accept(record: Record, body: ByteArray): Boolean {
      when (record) {
        is Edit -> {
          require(head.count == 0 && record.updatedAt >= 0)
          require(record.removed.all(NotebookDocument::validId))
          require(record.height == null || record.height in 1f..10_000_000f)
          require(!record.separate || record.removed.isEmpty() && record.height == null)
          edit = record
          prefixes[0] = sha256(body, prefixes.first())
        }
        is Addition -> {
          val position = offset(record.command)
          val hash = sha256(body, prefixes[position - 1])
          if (position < prefixes.size) {
            require(prefixes[position] == hash)
            return false
          }
          require(barrier == null && strokeIds.add(record.stroke.id))
          require(record.stroke.points.size <= pointsLeft)
          pointsLeft -= record.stroke.points.size
          prefixes.add(hash)
        }
        is Barrier -> {
          require(offset(record.command) == prefixes.size)
          if (barrier == record.command) return false
          barrier = record.command
        }
        is Receipt -> {
          require(edit?.separate != true)
          require(record.candidate.revision > base.index.revision && record.prefixSha256 == prefix(record.through))
          val previous = receipts.putIfAbsent(record.candidate, record)
          if (previous != null) {
            require(previous == record)
            return false
          }
        }
      }
      return true
    }

    private fun advance(body: ByteArray) =
      Head(base, head.count + 1, head.bytes + FRAME_OVERHEAD + body.size, sha256(body, head.tail))

    fun write(record: Record, output: DataOutputStream, recovery: Boolean = false) {
      val body = encode(record)
      require(body.size in 1..MAX_BODY)
      if (!accept(record, body)) return
      head = advance(body)
      val reserve = when {
        record is Barrier -> EXTRA
        recovery && record is Receipt -> EXTRA - 1
        else -> 0
      }
      require(head.count <= MAX_RECORDS + reserve && head.bytes <= MAX_BYTES + reserve * FINAL_FRAME)
      output.writeInt(head.count)
      output.writeInt(body.size)
      output.write(body)
      output.write(head.tail.hexToByteArray())
    }

    fun read(input: DataInputStream, limit: Long, checkAccess: () -> Unit): Addition? {
      require(input.readInt() == head.count + 1)
      val size = input.readInt()
      require(size in 1..MAX_BODY && head.bytes + FRAME_OVERHEAD + size <= limit)
      val body = ByteArray(size).also(input::readFully)
      val next = advance(body)
      require(input.hash() == next.tail)
      checkAccess()
      val record = decode(body, pointsLeft)
      require(accept(record, body))
      head = next
      return record as? Addition
    }
  }
}
