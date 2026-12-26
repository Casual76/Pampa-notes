package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.storage.InkJournal.Index
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.*
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

/** Aggregate only. Never expose a note title, an identifier, a location or the contents of a stroke. */
data class InkRecoveryReport(
  val restoredStrokes: Int = 0, val interrupted: Int = 0, val unavailable: Boolean = false,
  /** Of the interrupted ones, those whose ink is whole and waits to be given a note of its own. */
  val aside: Int = 0,
)

/** Bytes which can never be a run again, unlike a disk which does not answer now. */
internal fun Exception.isDamagedInk() = this is IllegalArgumentException || this is java.io.EOFException ||
  this is java.io.UTFDataFormatException || this is IndexOutOfBoundsException

internal fun NotebookDocument.inkIndex(): Index? = privateIndexSha256?.let { Index(revision, it) }

/**
 * Private side files belonging to exactly one physical library. The generation lives with the PN files.
 * The ink itself lives only under the app's no-backup directory. Replacing a whole library changes
 * generation even when a restored PN happens to be byte-identical.
 */
internal class InkRecovery private constructor(
  private val marker: Path, private val root: Path, private val library: String, private val generation: String,
) {
  private val separate = ConcurrentHashMap<String, ConcurrentLinkedQueue<InkRun>>()

  private fun remember(id: String, run: InkRun) {
    separate.getOrPut(id) { ConcurrentLinkedQueue() }.add(run)
  }

  /** An unavailable older copy must not prevent a later run from being offered. No disk access. */
  fun postpone(id: String, run: InkRun) {
    val items = separate[id] ?: return
    if (items.peek() == run && items.remove(run)) items.add(run)
  }

  /** The notes with ink which was not put back into them, and waits to be given a note of its own. */
  fun waiting(): Set<String> = separate.filterValues { it.isNotEmpty() }.keys.toSet()

  fun offer(document: NotebookDocument): SeparateInk? {
    if (!document.canJournalInk() || document.draft != null) return null
    val id = document.info.id
    val run = separate[id]?.peek() ?: return null
    return SeparateInk(this, id, document.inkIndex() ?: return null, run)
  }

  private fun parseRun(name: String, prefix: String): Pair<String, InkRun>? {
    if (!name.startsWith(prefix)) return null
    val parts = name.removePrefix(prefix).split('.')
    if (parts.size !in 2..3 || !NotebookDocument.validId(parts[0])) return null
    val run = runCatching { InkRun(UUID.fromString(parts[1]), parts.getOrNull(2)?.toInt() ?: 0) }.getOrNull()
      ?: return null
    return if (name == "$prefix${parts[0]}.${run.suffix}") parts[0] to run else null
  }

  fun checkGeneration() {
    if (readGeneration(marker) != generation) throw StaleRevision()
  }

  private fun current(): Boolean {
    checkGeneration()
    return validDirectory(root)
  }

  fun candidates(): List<String> {
    check(current())
    val ids = mutableListOf<String>()
    Files.newDirectoryStream(root).use { entries ->
      for (entry in entries) {
        val name = entry.fileName.toString()
        when {
          NotebookDocument.validId(name) -> ids.add(name)
          name.startsWith(AHEAD) -> name.removePrefix(AHEAD).takeIf(NotebookDocument::validId)?.let { ids.add(it) }
          name.startsWith(WRITING) -> name.removePrefix(WRITING).removePrefix(AHEAD)
            .takeIf(NotebookDocument::validId)?.let { ids.add(it) }
          name.startsWith(DAMAGED) && validDirectory(entry) -> parseRun(name, DAMAGED)?.let { ids.add(it.first) }
          name.startsWith(SEPARATE) && validDirectory(entry) -> parseRun(name, SEPARATE)?.let { (id, run) ->
            remember(id, run)
            ids.add(id)
          }
          name.startsWith(".retired.") -> {
            val id = name.removePrefix(".retired.").substringBefore('.')
            if (NotebookDocument.validId(id)) {
              // No participant may replay a retired directory. Retry a failed cleanup on the next opening.
              try { deleteRetired(entry, id) } catch (_: Exception) { continue }
            }
          }
        }
      }
    }
    return ids.distinct()
  }

  /** The only editor and all stores live in the app process. The isolated PDF worker has no access. */
  fun claim(id: String): Lease? {
    require(NotebookDocument.validId(id))
    val path = root.resolve(id)
    val lease = Lease(path, InkJournal.Scope(library, generation, id))
    return synchronized(active) { if (active.putIfAbsent(path, lease) == null) lease else null }
  }

  inner class Lease internal constructor(private val path: Path, val scope: InkJournal.Scope) : Closeable {
    private val ahead = root.resolve("$AHEAD${scope.noteId}")
    @Volatile internal var purgeOnRelease = false
    fun checkOwner() = check(active[path] === this && current())

    fun create(): InkJournal = create(path)

    private fun create(directory: Path): InkJournal {
      checkOwner()
      Files.createDirectory(directory)
      sync(root)
      return journal(directory) { true }
    }

    fun existing(allowed: () -> Boolean = { true }): InkJournal = journal(path, allowed)

    private fun journal(directory: Path, allowed: () -> Boolean): InkJournal {
      checkOwner()
      require(validDirectory(directory))
      return InkJournal(directory.toFile(), scope) { active[path] === this && !purgeOnRelease && allowed() }
    }

    private fun staging(target: Path) = root.resolve("$WRITING${target.fileName}")

    /** Staging starts beside an existing run. A missing target means we already retired the old run. */
    private fun resume(target: Path) {
      val next = staging(target)
      if (Files.notExists(next, NOFOLLOW_LINKS)) return
      if (Files.notExists(target, NOFOLLOW_LINKS)) {
        checkOwner()
        require(validDirectory(next))
        Files.move(next, target, ATOMIC_MOVE)
        sync(root)
      } else retireDirectory(next)
    }

    fun present(): Boolean {
      resume(path)
      resume(ahead)
      return listOf(path, ahead).any { !Files.notExists(it, NOFOLLOW_LINKS) }
    }

    /** Never retire a durable prefix until its entire replacement has a synced head. */
    fun replace(index: Index, changes: InkChanges, forward: Boolean): InkJournal.Writer {
      val target = if (forward) ahead else path
      resume(target)
      if (Files.notExists(target, NOFOLLOW_LINKS)) create(target)
      val next = staging(target)
      val base = InkJournal.Base(scope, UUID.randomUUID(), index)
      val writer = create(next).start(base)
      changes.edit?.let(writer::edit)
      for (group in changes.additions.chunked(InkJournalCodec.MAX_GROUP)) writer.append(group)
      retireDirectory(target)
      resume(target)
      return journal(target) { true }.start(base)
    }

    /** A second run over a generation still being published. In the end only one of the two bases is installed. */
    fun createAhead(): InkJournal {
      dropAhead()
      return create(ahead)
    }

    fun dropAhead() {
      retireDirectory(staging(ahead))
      retireDirectory(ahead)
    }

    /** The second generation is installed, and the run over the previous one has nothing more to say. */
    fun advance(): InkJournal {
      retireDirectory(path)
      Files.move(ahead, path, ATOMIC_MOVE)
      sync(root)
      return existing()
    }

    /** After an interruption only the installed generation says which of the two runs is the good one. */
    fun settle(installed: Index, allowed: () -> Boolean) {
      if (Files.notExists(ahead, NOFOLLOW_LINKS)) return
      val follows = try {
        journal(ahead, allowed).read()?.base?.index == installed
      } catch (problem: Exception) {
        if (!problem.isDamagedInk()) throw problem
        false
      }
      if (follows || Files.notExists(path, NOFOLLOW_LINKS)) advance() else dropAhead()
    }

    private fun savedRun(run: InkRun, prefix: String) = root.resolve("$prefix${scope.noteId}.${run.suffix}")

    /** Only quarantine broken data that is actually present. A missing file may become readable again. */
    fun damaged() {
      checkOwner()
      for (suffix in listOf("head", "records")) {
        if (!Files.isRegularFile(path.resolve(".ink-${scope.noteId}.$suffix"), NOFOLLOW_LINKS)) throw InkRecoveryPending()
      }
      moveTo(InkRun(UUID.randomUUID(), 0), DAMAGED)
    }

    /** Give a divergent run its own path. It can never become an automatic replay candidate again. */
    fun setAside(run: InkRun) {
      moveTo(run, SEPARATE)
      remember(scope.noteId, run)
    }

    private fun moveTo(run: InkRun, prefix: String) {
      checkOwner()
      val target = savedRun(run, prefix)
      require(validDirectory(path) && Files.notExists(target, NOFOLLOW_LINKS))
      Files.move(path, target, ATOMIC_MOVE)
      sync(root)
    }

    fun readSeparate(run: InkRun, allowed: () -> Boolean): InkJournal.Snapshot {
      checkOwner()
      val item = savedRun(run, SEPARATE)
      if (!validDirectory(item)) throw StaleRevision()
      val journal = InkJournal(item.toFile(), scope) { active[path] === this && !purgeOnRelease && allowed() }
      return checkNotNull(journal.read()).also { checkOwner() }
    }

    fun finishSeparate(run: InkRun) {
      separate[scope.noteId]?.remove(run)
      retireDirectory(savedRun(run, SEPARATE))
    }

    private fun runs(prefix: String) = Files.newDirectoryStream(root, "$prefix${scope.noteId}.*").use { entries ->
      entries.mapNotNull { parseRun(it.fileName.toString(), prefix)?.second }
    }

    /** The run ahead goes first: alone it would look like the good one. */
    fun retire() {
      dropAhead()
      retireDirectory(staging(path))
      retireDirectory(path)
    }

    /** Rename before unlink. After interruption a retired directory can only ever be cleaned up. */
    private fun retireDirectory(original: Path) {
      checkOwner()
      if (Files.notExists(original, NOFOLLOW_LINKS)) return
      require(validDirectory(original))
      val retired = root.resolve(".retired.${scope.noteId}.${UUID.randomUUID()}")
      Files.move(original, retired, ATOMIC_MOVE)
      sync(root)
      deleteRetired(retired, scope.noteId)
    }

    fun purgeAll() {
      separate.remove(scope.noteId)
      retire()
      for (prefix in listOf(SEPARATE, DAMAGED)) {
        for (run in runs(prefix)) retireDirectory(savedRun(run, prefix))
      }
    }

    override fun close() {
      synchronized(active) {
        if (active[path] !== this) return
        if (!purgeOnRelease) {
          active.remove(path, this)
          return
        }
      }
      try { purgeAll() } finally { active.remove(path, this) }
    }
  }

  fun purge(id: String) {
    val lease = synchronized(active) {
      active[root.resolve(id)]?.let {
        it.purgeOnRelease = true
        return
      }
      checkNotNull(claim(id))
    }
    lease.use { it.purgeAll() }
  }

  private fun deleteRetired(path: Path, id: String) {
    if (Files.notExists(path, NOFOLLOW_LINKS)) return
    require(validDirectory(path))
    for (suffix in listOf("head", "records", "next")) {
      val file = path.resolve(".ink-$id.$suffix")
      if (!Files.notExists(file, NOFOLLOW_LINKS)) {
        require(Files.isRegularFile(file, NOFOLLOW_LINKS))
        Files.delete(file)
      }
    }
    Files.delete(path)
    sync(root)
  }

  companion object {
    private const val SEPARATE = ".separate."
    private const val DAMAGED = ".damaged."
    private const val AHEAD = ".ahead."
    private const val WRITING = ".writing."
    private val active = ConcurrentHashMap<Path, InkRecovery.Lease>()
    private fun validDirectory(path: Path) = Files.isDirectory(path, NOFOLLOW_LINKS)
    private fun sync(directory: Path) = FileChannel.open(directory, READ, NOFOLLOW_LINKS).use { it.force(true) }

    private fun readGeneration(marker: Path): String {
      require(Files.isRegularFile(marker, NOFOLLOW_LINKS) && Files.size(marker) == 36L)
      val encoded = String(Files.readAllBytes(marker), Charsets.US_ASCII)
      require(UUID.fromString(encoded).toString() == encoded)
      return encoded
    }

    @Synchronized fun open(directory: File, privateDir: File): InkRecovery {
      val source = directory.canonicalFile.toPath()
      // Android can provide a legitimate alias for the app's parent directory.
      val target = privateDir.absoluteFile.parentFile!!.canonicalFile.toPath().resolve(privateDir.name).normalize()
      require(validDirectory(source) && !target.startsWith(source) && !source.startsWith(target))
      require(target == privateDir.canonicalFile.toPath())
      if (Files.notExists(target, NOFOLLOW_LINKS)) {
        Files.createDirectory(target)
        sync(target.parent)
      }
      require(validDirectory(target))
      val marker = source.resolve(".ink-library")
      if (Files.notExists(marker, NOFOLLOW_LINKS)) {
        val staging = source.resolve(".ink-library.next")
        if (Files.isRegularFile(staging, NOFOLLOW_LINKS)) Files.delete(staging)
        try {
          Files.write(staging, UUID.randomUUID().toString().toByteArray(Charsets.US_ASCII), CREATE_NEW, WRITE, SYNC)
          Files.move(staging, marker, ATOMIC_MOVE)
          sync(source)
        } catch (failure: IOException) {
          Files.deleteIfExists(staging)
          throw failure
        }
      }
      val generation = readGeneration(marker)
      val library = MessageDigest.getInstance("SHA-256").digest(source.toString().toByteArray()).toHexString()
      val root = target.resolve("$library-$generation")
      if (Files.notExists(root, NOFOLLOW_LINKS)) {
        Files.createDirectory(root)
        sync(target)
      }
      require(validDirectory(root))
      return InkRecovery(marker, root, library, generation)
    }
  }
}
