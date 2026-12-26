package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.core.quaderno.storage.InkJournalCodec.Cursor
import dev.pampa.pampanotes.core.quaderno.storage.InkJournalCodec.Head
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.*
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID

/**
 * One active session per note in an existing, dedicated private library directory (noBackupFilesDir).
 * The owner supplies current access on every operation. No PN, document locks, attachments or replay.
 * The head is the commit point. Bytes after its boundary are staging, even if they look complete.
 */
internal class InkJournal(
  directory: File,
  private val scope: Scope,
  private val observe: (Step) -> Unit = {},
  private val authorized: () -> Boolean,
) {
  data class Scope(val library: String, val generation: String, val noteId: String) {
    init {
      require(library.isNotBlank() && library.length <= 256 && generation.isNotBlank() && generation.length <= 256)
      require(NotebookDocument.validId(noteId))
    }
  }

  data class Index(val revision: Long, val sha256: String) {
    init { require(revision > 0 && sha256.length == 64 && sha256.all { it in '0'..'9' || it in 'a'..'f' }) }
  }

  data class Base(val scope: Scope, val session: UUID, val index: Index, val afterCommand: Long = 0) {
    init { require(afterCommand in 0 until Long.MAX_VALUE) }
  }

  sealed interface Record
  data class Addition(
    val command: Long, val pageId: String, val height: Float, val updatedAt: Long, val stroke: PenStroke,
    val width: Float? = null,
  ) : Record
  data class Barrier(val command: Long) : Record
  data class Receipt(val through: Long, val candidate: Index, val prefixSha256: String) : Record
  /** Applies only to the exact base, before any additions. A receipt includes this change too. */
  data class Edit(val updatedAt: Long, val separate: Boolean, val removed: Set<String>, val height: Float?) : Record

  data class Snapshot(
    val base: Base, val additions: List<Addition>, val barrier: Long?, val receipts: List<Receipt>,
    val edit: Edit? = null,
  )

  internal enum class Step { RECORD_WRITTEN, DATA_SYNCED, HEAD_SYNCED, RENAMED, DIRECTORY_SYNCED }

  private val root = directory.toPath()
  private val name = ".ink-" + scope.noteId
  private val records = root.resolve("$name.records")
  private val head = root.resolve("$name.head")
  private val next = root.resolve("$name.next")

  private fun checkAccess() {
    if (!authorized()) throw SecurityException("Ink journal unavailable")
  }

  private fun checkDirectory() {
    checkAccess()
    require(Files.isDirectory(root, NOFOLLOW_LINKS))
  }

  /** A missing head with nonempty data, a gap or a damaged committed tail is never a clean snapshot. */
  fun read(): Snapshot? {
    checkDirectory()
    val committed = readHead()
    if (committed == null) {
      require(Files.notExists(records, NOFOLLOW_LINKS) ||
        Files.isRegularFile(records, NOFOLLOW_LINKS) && Files.size(records) == 0L)
      return null
    }
    require(Files.isRegularFile(records, NOFOLLOW_LINKS))
    val additions = mutableListOf<Addition>()
    val cursor = FileChannel.open(records, READ, NOFOLLOW_LINKS).use { load(it, committed, additions) }
    checkAccess()
    return Snapshot(committed.base, additions, cursor.barrier, cursor.receipts.values.toList(), cursor.edit)
  }

  /** Reopening requires the very same base, including session, library generation and private index. */
  fun start(base: Base): Writer = Writer(base)

  private fun readHead(): Head? {
    checkAccess()
    if (Files.notExists(head, NOFOLLOW_LINKS)) return null
    require(Files.isRegularFile(head, NOFOLLOW_LINKS))
    return FileChannel.open(head, READ, NOFOLLOW_LINKS).use { file ->
      val length = file.size()
      require(length in 1L..InkJournalCodec.MAX_HEAD_BYTES.toLong())
      val bytes = ByteArray(length.toInt())
      val input = DataInputStream(Channels.newInputStream(file))
      input.readFully(bytes)
      require(input.read() == -1)
      checkAccess()
      InkJournalCodec.readHead(bytes).also { require(it.base.scope == scope) }
    }
  }

  private fun load(file: FileChannel, committed: Head, additions: MutableList<Addition>? = null): Cursor {
    require(file.size() >= committed.bytes)
    file.position(0)
    val input = DataInputStream(Channels.newInputStream(file).buffered())
    val cursor = Cursor(committed.base)
    repeat(committed.count) {
      checkAccess()
      cursor.read(input, committed.bytes, ::checkAccess)?.let { additions?.add(it) }
    }
    require(cursor.head == committed)
    return cursor
  }

  /** The OS lock is per journal. A competing writer cannot truncate another writer's in-flight group. */
  private fun exclusive(create: Boolean, action: (FileChannel, Head?) -> Unit) {
    checkDirectory()
    val missing = Files.notExists(records, NOFOLLOW_LINKS)
    if (missing) require(create && Files.notExists(head, NOFOLLOW_LINKS))
    else require(Files.isRegularFile(records, NOFOLLOW_LINKS))
    val options = if (missing) arrayOf(CREATE_NEW, READ, WRITE) else arrayOf(READ, WRITE)
    FileChannel.open(records, *options, NOFOLLOW_LINKS).use { file ->
      checkNotNull(file.tryLock()).use { action(file, readHead()) }
    }
  }

  private fun syncDirectory() {
    FileChannel.open(root, READ, NOFOLLOW_LINKS).use { it.force(true) }
  }

  private fun publish(committed: Head) {
    val bytes = InkJournalCodec.writeHead(committed)
    if (!Files.notExists(next, NOFOLLOW_LINKS)) {
      require(Files.isRegularFile(next, NOFOLLOW_LINKS))
      Files.delete(next)
    }
    FileChannel.open(next, CREATE_NEW, WRITE).use { file ->
      Channels.newOutputStream(file).write(bytes)
      file.force(true)
    }
    observe(Step.HEAD_SYNCED)
    checkAccess()
    Files.move(next, head, ATOMIC_MOVE, REPLACE_EXISTING)
    observe(Step.RENAMED)
    syncDirectory()
    observe(Step.DIRECTORY_SYNCED)
  }

  private fun attributes() = Files.readAttributes(records, BasicFileAttributes::class.java, NOFOLLOW_LINKS)

  private class Cached(val cursor: Cursor, private val state: BasicFileAttributes) {
    fun matches(head: Head, now: BasicFileAttributes) =
      cursor.head == head && state.fileKey() != null && state.fileKey() == now.fileKey() &&
        state.size() == now.size() && state.lastModifiedTime() == now.lastModifiedTime()
  }

  /** Synchronous, for the I/O worker. Retry the same call on failure, including a lost reply after rename. */
  inner class Writer internal constructor(val base: Base) {
    private var cached: Cached? = null

    init {
      require(base.scope == scope)
      exclusive(create = true) { file, current ->
        val cursor = if (current == null) {
          require(file.size() == 0L)
          file.force(true)
          Cursor(base).also { publish(it.head) }
        } else {
          require(current.base == base)
          load(file, current).also { syncDirectory() }
        }
        cached = Cached(cursor, attributes())
      }
    }

    /** One atomic group. A retry may cover already durable, byte-identical additions. */
    fun append(group: List<Addition>) {
      require(group.size in 1..InkJournalCodec.MAX_GROUP)
      change { cursor, output ->
        var previous: Long? = null
        for (addition in group) {
          require(previous == null || addition.command == previous + 1)
          cursor.write(addition, output)
          previous = addition.command
        }
      }
    }

    /** Suspends additions for this session. Earlier prefixes can still have outstanding receipts. */
    fun barrier(command: Long) = change { cursor, output -> cursor.write(Barrier(command), output) }

    fun edit(edit: Edit) = change { cursor, output -> cursor.write(edit, output) }

    /** After a mixed command the two bases can have different numbers of missing strokes. */
    fun appendTail(group: List<Addition>) = change { cursor, output ->
      require(group.size in 1..InkJournalCodec.MAX_GROUP)
      for (item in group) cursor.write(item.copy(command = cursor.nextCommand), output)
    }

    fun stop() = change { cursor, output -> cursor.write(Barrier(cursor.nextCommand), output) }

    /** Before PREPARED. A receipt records a candidate, never proof that the PN was installed. */
    fun receipt(through: Long, candidate: Index, recovery: Boolean = false) = change { cursor, output ->
      cursor.write(Receipt(through, candidate, cursor.prefix(through)), output, recovery)
    }

    private fun change(action: (Cursor, DataOutputStream) -> Unit) = exclusive(create = false) { file, current ->
      require(current != null && current.base == base && file.size() >= current.bytes)
      val cursor = cached?.takeIf { it.matches(current, attributes()) }?.cursor ?: load(file, current)
      // A failure at any point invalidates the tentative cursor. Reload the sealed head on retry.
      cached = null
      file.truncate(current.bytes)
      file.position(current.bytes)
      val output = DataOutputStream(Channels.newOutputStream(file).buffered())
      action(cursor, output)
      checkAccess()
      if (cursor.head != current) {
        output.flush()
        observe(Step.RECORD_WRITTEN)
        file.force(true)
        observe(Step.DATA_SYNCED)
        publish(cursor.head)
      } else {
        // The previous rename may have succeeded but its directory sync may have failed.
        syncDirectory()
      }
      cached = Cached(cursor, attributes())
    }
  }
}
