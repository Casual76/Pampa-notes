package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal object DocumentLocks {
  private class Entry {
    val mutex = ReentrantLock(true)
    var users = 0
    var generation = Any()
  }

  private val entries = mutableMapOf<File, Entry>()

  internal class Revision(
    private val checked: (() -> Unit) -> Unit,
    private val release: () -> Unit,
  ) : Closeable {
    fun deliver(action: () -> Unit) = checked(action)
    override fun close() = release()
  }

  /** Retain the lock entry, never the lock itself, while the verified snapshot is in use. */
  fun pin(directory: File, id: String, verify: () -> Unit): Revision = hold(directory, listOf(id)) {
    verify()
    val file = File(directory.canonicalFile, "$id.pn")
    fun attributes() = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    val original = attributes()
    require(original.isRegularFile)
    val entry = synchronized(entries) { entries.getValue(file).also { it.users++ } }
    val generation = entry.generation
    var closed = false
    Revision({ read ->
      entry.mutex.withLock {
        if (closed || generation !== entry.generation) throw StaleRevision()
        val now = attributes()
        if (!now.isRegularFile || now.fileKey() != original.fileKey() || now.size() != original.size() ||
          now.lastModifiedTime() != original.lastModifiedTime()) throw StaleRevision()
        read()
      }
    }, {
      entry.mutex.withLock {
        if (!closed) {
          closed = true
          synchronized(entries) { if (--entry.users == 0) entries.remove(file) }
        }
      }
    })
  }

  fun changing(directory: File, id: String) {
    val file = File(directory.canonicalFile, "$id.pn")
    val entry = synchronized(entries) { entries.getValue(file) }
    check(entry.mutex.isHeldByCurrentThread)
    entry.generation = Any()
  }

  fun <T> hold(directory: File, ids: Collection<String>, block: () -> T): T {
    require(ids.size in 1..NotebookArchive.MAX_NOTES && ids.all { NotebookDocument.validId(it) })
    val root = directory.canonicalFile
    val paths = ids.toSortedSet().map { File(root, "$it.pn") }
    val held = synchronized(entries) {
      paths.map { file -> entries.getOrPut(file, ::Entry).also { it.users++ } }
    }
    held.forEach { it.mutex.lock() }
    try {
      return block()
    } finally {
      held.asReversed().forEach { it.mutex.unlock() }
      synchronized(entries) {
        held.forEachIndexed { index, entry ->
          if (--entry.users == 0) entries.remove(paths[index])
        }
      }
    }
  }
}
