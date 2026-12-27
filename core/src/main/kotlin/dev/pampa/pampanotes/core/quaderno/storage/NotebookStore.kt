package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.aria.NoteRevision
import dev.pampa.pampanotes.core.quaderno.aria.NoteSelection
import dev.pampa.pampanotes.core.quaderno.aria.TextRange
import dev.pampa.pampanotes.core.quaderno.aria.TranscriptCandidate
import dev.pampa.pampanotes.core.quaderno.aria.TranscriptContext
import dev.pampa.pampanotes.core.quaderno.aria.TranscriptWindow
import dev.pampa.pampanotes.core.quaderno.aria.TypedContext
import dev.pampa.pampanotes.core.quaderno.aria.AriaContext
import dev.pampa.pampanotes.core.quaderno.backup.BackupManifest
import dev.pampa.pampanotes.core.quaderno.aria.ChatContext
import dev.pampa.pampanotes.core.quaderno.aria.ContextBudget
import dev.pampa.pampanotes.core.quaderno.aria.LightRegion
import dev.pampa.pampanotes.core.quaderno.aria.onlyObjects
import dev.pampa.pampanotes.core.quaderno.diagnostics.PerfSeries
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.SaveTiming
import dev.pampa.pampanotes.core.quaderno.editing.duplicated
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.text.isValidUtf16
import dev.pampa.pampanotes.core.quaderno.transcription.*
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.text.Normalizer
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class StaleRevision : IOException("The notebook has changed")
class SamsungAlreadyImported : IOException("This Samsung source is already in the library")
class SamsungCheckUnavailable : IOException("Some previous imports cannot be checked")
class IncompleteSearch(val matches: Set<String>) : IOException("Unreadable documents")
/** A full copy would miss a voice which is not in its note yet. */
class TooManyPages : IllegalArgumentException("The note would have too many pages")
class RecordingToRecover(val info: NoteInfo) : IllegalArgumentException("A recording is not in its note yet")
class ImportAwaitingConfirmation internal constructor(cause: Throwable) : IOException("Import already published", cause)
/** NUCLEO §5.1 · Documento con tipo o versione contenitore più nuovi di questa app: mai aperto né riscritto. */
class UnsupportedDocument(
  val info: NoteInfo,
  val containerVersion: Int = NotebookArchive.VERSION,
) : IOException("Unsupported document kind '${info.kind}' (v$containerVersion)")

/** Lotto E · Scheda proprietà e statistiche di una nota (D54 fail-closed se bloccata senza consenso). */
data class NoteDetailsSummary(
  val info: NoteInfo,
  val fileBytes: Long,
  val paginated: Boolean,
  val pageCount: Int,
  val wordCount: Int,
  val strokeCount: Int,
  val tapeCount: Int,
  val imageCount: Int,
  val recordingCount: Int,
  val recordingDurationMs: Long,
  val hasPdf: Boolean,
  val missingMediaCount: Int,
  val contentProtected: Boolean,
)

/** NUCLEO §5.1 · Lettura leggera di sola intestazione/indice di un file `.pn`, sicura anche per tipi o versioni futuri. */
data class DocumentInspection(
  val info: NoteInfo,
  val revision: Long,
  val supported: Boolean,
  val containerVersion: Int,
  /** The digest of its pages, where this version can read them: two copies of a note can have the same revision. */
  val content: String? = null,
)

data class ReviewedChat(val chat: ChatContext, val pageNumbers: Map<LightRegion, Int>)

internal data class ReplicaState(val note: NotebookDocument, val receipt: String?)
/** [content] is the one of [DocumentInspection.content], of the file which was read. */
data class SheetPreview(val page: NotePage, val missingMedia: Set<String>, val content: String)

fun interface ImageProjection {
  fun writePng(image: PageImage, source: File, output: OutputStream)
}

data class NotebookCatalog(
  val notes: List<NoteInfo>,
  val unreadable: Int,
  val recordingDrafts: Set<String> = emptySet(),
  val durations: Map<String, Long> = emptyMap(),
  val transcriptionUnavailable: Boolean = false,
  val revisions: Map<String, Long> = emptyMap(),
  /** NUCLEO §5.1 · Documenti validi nel catalogo che richiedono una versione più recente (tipo o contenitore futuri). */
  val unsupported: Set<String> = emptySet(),
)

/** Lotto DB · The recording has come into the other note, and could not leave its own. Moved again it only leaves: there are never two of them there. */
class RecordingInBoth(cause: Throwable) : IOException(cause)

/** The two notes after the move, and what the recording is called in the second one. */
data class MovedRecording(val source: NotebookDocument, val target: NotebookDocument, val recordingId: String)

/** The same recording moved to the same note is the same one, however many times it is tried. */
fun movedRecordingId(from: String, recording: String, to: String): String =
  UUID.nameUUIDFromBytes("moved-recording/$from/$recording/$to".encodeToByteArray()).toString()

class NotebookStore internal constructor(
  private val directory: File,
  private val afterImportMove: () -> Unit,
  private val transcriptions: NotebookTranscriptions? = null,
) {
  constructor(directory: File) : this(directory, {})
  constructor(directory: File, transcriptions: NotebookTranscriptions) :
    this(directory, transcriptions, scoped = true)
  /**
   * Lotto F (Q7) · Con `scoped = false` apre la libreria direttamente in [directory] (senza sottocartella
   * `profile-<scope>`), preservando le note già presenti su disco mentre abilita il registro trascrizioni locale.
   */
  constructor(directory: File, transcriptions: NotebookTranscriptions, scoped: Boolean) :
    this(if (scoped) transcriptions.library(directory) else directory, {}, transcriptions)

  // Legacy direct store users can publish repeatedly without constructing an editing session.
  // The direct-write path is permanently retired on the first attempt to start a journaled editor,
  // even when recording is unavailable. A write in flight cannot restore it after clear().
  private val lastBlocks = AtomicReference<Map<String, NotebookArchive.Block>?>(emptyMap())
  internal val inkMemory = InkMemory()

  /** Safe on the UI thread, including while a storage operation is in progress. */
  fun clearInkMemory() {
    lastBlocks.set(null)
    inkMemory.clear()
  }
  /** N5 · Callback facoltativi invocati FUORI da `monitor` dopo il commit su disco. */
  @Volatile var onNoteChanged: ((NotebookDocument) -> Unit)? = null
  @Volatile var onNotePurged: ((String) -> Unit)? = null
  /** Only its card changed, with [updateInfo]: what is written in the note is the same. */
  @Volatile var onInfoChanged: ((info: NoteInfo, revision: Long) -> Unit)? = null
  @Volatile var onBatchPublished: ((Set<String>) -> Unit)? = null

  init {
    require(directory.isDirectory || directory.mkdirs() || directory.isDirectory)
  }

  // The UI can create the next view model while an outgoing editor is publishing under monitor.
  // Sweep private scratch folders only on the first I/O operation, under that same monitor.
  private var swept = false
  private fun sweepScratch() {
    if (swept) return
    directory.listFiles()?.filter { it.isDirectory &&
      (it.name.startsWith(".import-") || it.name.startsWith(".export-") || it.name.startsWith(".move-rec-")) &&
      it.canonicalFile !in activeScratch
    }?.forEach { it.deleteRecursively() }
    swept = true
  }

  @Volatile private var inkRecovery: InkRecovery? = null
  internal var inkRewriteBudget = Runtime.getRuntime().maxMemory() / 12
  private val deferredInk = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
  internal var observeInkPublication: ((PublicationStep) -> Unit)? = null
  internal var observeInkCommit: ((Long) -> Unit)? = null
  @Volatile var onInkUnavailable: (() -> Unit)? = null

  /** Use only with a snapshot opened or published by this library. A copied document has no base. */
  fun editSession(
    initial: NotebookDocument, layout: (NotePage, Boolean) -> NotePage, observeSave: (SaveTiming) -> Unit,
    inkDurations: PerfSeries? = null, opening: EditorOpening? = null, retainInk: Boolean = true,
  ): NotebookSession {
    val recorder = inkRecovery?.let {
      when {
        !retainInk -> inkMemory.clear()
        opening != null -> opening.activate(this, initial)
        else -> inkMemory.bind(initial)
      }
      InkRecorder(this, it, initial, inkDurations)
    }
    return NotebookSession(initial, layout, this, observeSave, recorder)
  }

  internal fun verifyInkIndex(id: String, expected: InkJournal.Index) = synchronized(monitor) {
    resumeImport()
    ZipFile(source(id)).use { zip ->
      var hash: String? = null
      val entry = NotebookArchive.privateIndexEntry(zip, onIdentity = { hash = it })
      if (!entry.supported || entry.info.id != id || entry.revision != expected.revision || hash != expected.sha256) {
        throw StaleRevision()
      }
    }
  }

  internal fun saveInk(
    document: NotebookDocument, assets: Map<String, File>, onPrepared: (Long) -> Unit,
    recovery: InkRecovery, expected: InkJournal.Index?, retry: InkJournal.Index?,
    candidate: (InkJournal.Index) -> Unit,
  ): NotebookDocument {
    var preparedNs: Long? = null
    try {
      return DocumentLocks.hold(directory, listOf(document.info.id)) {
        synchronized(monitor) {
          recovery.checkGeneration()
          saveLocked(document, assets, expected = expected, retry = retry,
            allowed = { recovery.checkGeneration(); true }, candidate = candidate, observe = { step ->
            if (step == PublicationStep.PREPARED) preparedNs = System.nanoTime()
            observeInkPublication?.invoke(step)
          })
        }
      }.also(::notifyChanged)
    } finally {
      preparedNs?.let { runCatching { onPrepared(it) } }
    }
  }

  /**
   * Opt in once on I/O before exposing the library. Already running sessions keep their leases.
   * Permissions come from the current library and PN. No side file can grant access to either.
   */
  fun recoverInk(privateDir: File, allowed: (NoteInfo) -> Boolean): InkRecoveryReport {
    clearInkMemory()
    val (recovery, ids) = try {
      val opened = InkRecovery.open(directory, privateDir)
      opened to opened.candidates()
    } catch (cancelled: java.util.concurrent.CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      return InkRecoveryReport(unavailable = true)
    }
    inkRecovery = recovery
    deferredInk.clear()
    deferredInk.addAll(ids)
    return reconcileInk(recovery, ids, allowed)
  }

  fun waitingForInk(id: String): Boolean = id in deferredInk

  fun retryInk(id: String, allowed: (NoteInfo) -> Boolean): InkRecoveryReport {
    val recovery = inkRecovery ?: return InkRecoveryReport(unavailable = true)
    if (!waitingForInk(id)) return InkRecoveryReport()
    return reconcileInk(recovery, listOf(id), allowed)
  }

  fun separateInk(document: NotebookDocument): SeparateInk? = inkRecovery?.offer(document)

  /** Ink which is only on this device, out of the notes: a backup does not have it. */
  fun notesWithWaitingInk(): Set<String> = inkRecovery?.waiting().orEmpty() + deferredInk

  /** The existing note is read only. The new note contains just the ordered strokes on plain paper. */
  fun keepInk(offer: SeparateInk, title: String, allowed: (NoteInfo) -> Boolean): NotebookDocument {
    val library = inkRecovery?.takeIf { it === offer.library } ?: throw StaleRevision()
    val lease = library.claim(offer.sourceId) ?: throw InkRecoveryPending()
    return lease.use {
      val saved = DocumentLocks.hold(directory, listOf(offer.sourceId, offer.destination)) {
        synchronized(monitor) {
          resumeImport()
          lease.checkOwner()
          val entry = ZipFile(source(offer.sourceId)).use { zip ->
            var hash: String? = null
            val row = NotebookArchive.privateIndexEntry(zip, onIdentity = { hash = it })
            if (!row.supported || row.info.id != offer.sourceId || row.revision != offer.index.revision ||
              hash != offer.index.sha256) throw StaleRevision()
            if (!row.info.allowsInkRecovery() || row.indexRecord?.activePart != null || !allowed(row.info)) {
              throw SecurityException("Ink copy unavailable")
            }
            row
          }
          val snapshot = lease.readSeparate(offer.run) { allowed(entry.info) }
          val copy = offer.copy(snapshot, entry.info.folderId, title)
          if (PurgedNotes.read(directory).any { it.id == copy.info.id }) throw StaleRevision()
          val target = source(offer.destination)
          fun checkCopy(info: NoteInfo): Boolean {
            lease.checkOwner()
            return info.allowsInkRecovery() && allowed(entry.info) && allowed(info)
          }
          if (Files.notExists(target.toPath())) {
            saveLocked(copy, emptyMap(), allowed = ::checkCopy, observe = { step -> observeInkPublication?.invoke(step) })
          } else {
            // The first publication may have succeeded before we could retire the private run.
            // A later pin, move or change of title must not be undone by this acknowledgement.
            val installed = ZipFile(target).use { zip ->
              val prior = NotebookArchive.privateIndexEntry(zip)
              if (!prior.supported || prior.info.id != offer.destination || prior.indexRecord?.received != null ||
                prior.indexRecord?.activePart != null || prior.info.createdAt != copy.info.createdAt) throw StaleRevision()
              if (!checkCopy(prior.info)) throw SecurityException("Ink copy unavailable")
              NotebookArchive.read(zip, NotebookArchive.Profile.PRIVATE, verifyAssets = false).single()
            }
            if (installed.copy(info = copy.info, revision = copy.revision) != copy) throw StaleRevision()
            if (!checkCopy(installed.info)) throw SecurityException("Ink copy unavailable")
            syncDirectory()
            installed
          }
        }
      }
      notifyChanged(saved)
      // The independent copy is durable. A failed cleanup cannot turn it into a failed save.
      runCatching { lease.finishSeparate(offer.run) }.onFailure { runCatching { onInkUnavailable?.invoke() } }
      saved
    }
  }

  private fun reconcileInk(
    recovery: InkRecovery, ids: Collection<String>, allowed: (NoteInfo) -> Boolean,
  ): InkRecoveryReport {
    var restored = 0
    var interrupted = 0
    var aside = 0
    for (id in ids) {
      val lease = recovery.claim(id)
      if (lease == null) {
        interrupted++
        continue
      }
      try {
        lease.use {
          val result = DocumentLocks.hold(directory, listOf(id)) {
            synchronized(monitor) { recoverStrokes(lease, allowed) }
          } ?: return@use
          result.saved?.let(::notifyChanged)
          restored += result.count
          if (result.interrupted) interrupted++
          if (result.aside) aside++
          lease.retire()
          deferredInk.remove(id)
        }
      } catch (cancelled: java.util.concurrent.CancellationException) {
        throw cancelled
      } catch (_: OutOfMemoryError) {
        // Drop the per-note work before moving to the next item. Never retry a large save in this loop.
        interrupted++
      } catch (_: Exception) {
        // An unavailable file stays private for a retry. Other notes are independent.
        interrupted++
      }
    }
    return InkRecoveryReport(restored, interrupted, aside = aside)
  }

  private class ReconciledInk(
    val saved: NotebookDocument? = null, val count: Int = 0, val interrupted: Boolean = false, val aside: Boolean = false,
  )

  private fun recoverStrokes(
    lease: InkRecovery.Lease, allowed: (NoteInfo) -> Boolean,
  ): ReconciledInk? {
    resumeImport()
    val id = lease.scope.noteId
    lease.checkOwner()
    val target = source(id)
    if (Files.notExists(target.toPath())) {
      if (PurgedNotes.read(directory).none { it.id == id }) return null
      lease.purgeAll()
      return ReconciledInk()
    }
    if (!lease.present()) return ReconciledInk()
    val edit = ZipFile(target).use { zip ->
      var hash: String? = null
      val entry = NotebookArchive.privateIndexEntry(zip, onIdentity = { hash = it })
      require(entry.info.id == id)
      if (!entry.supported || !allowed(entry.info)) return null
      if (!entry.info.allowsInkRecovery()) {
        // D54 · Strokes behind a barrier are never put back, not even once the note is unlocked: they cannot wait in the clear.
        val stopped = entry.info.locked && try {
          lease.existing { allowed(entry.info) }.read()?.barrier != null
        } catch (problem: Exception) {
          if (!problem.isDamagedInk()) throw problem
          false
        }
        return if (stopped) ReconciledInk(interrupted = true) else null
      }
      val installed = InkJournal.Index(entry.revision, checkNotNull(hash))
      lease.settle(installed) { allowed(entry.info) }
      val journal = lease.existing { allowed(entry.info) }
      val snapshot = try {
        journal.read() ?: return ReconciledInk()
      } catch (problem: Exception) {
        if (!problem.isDamagedInk()) throw problem
        if (!allowed(entry.info)) throw SecurityException("Ink recovery unavailable")
        lease.damaged()
        return ReconciledInk(interrupted = true)
      }
      lease.checkOwner()
      if (snapshot.barrier != null) return ReconciledInk(interrupted = true)
      val divergent = installed != snapshot.base.index && snapshot.receipts.none { it.candidate == installed }
      val prefix = if (divergent) 0 else snapshot.installedPrefix(installed)
      val count = snapshot.additions.size - prefix
      val edit = snapshot.edit?.takeIf { installed == snapshot.base.index }
      if (count == 0 && (edit == null || edit.separate)) return ReconciledInk()
      fun separate(): ReconciledInk {
        if (!allowed(entry.info)) throw SecurityException("Ink recovery unavailable")
        if (count == 0) return ReconciledInk(interrupted = true)
        lease.setAside(InkRun(snapshot.base.session, prefix))
        return ReconciledInk(interrupted = true, aside = true)
      }
      if (divergent || edit?.separate == true) return separate()
      // Decoding and then serializing a very large text body can require several UTF-8/UTF-16 buffers.
      // Keep the drawings separate on small heaps and leave the installed PN untouched.
      val body = NotebookArchive.blob(checkNotNull(entry.indexRecord).content)
      val bytes = checkNotNull(zip.getEntry(body)).size
      if (bytes > inkRewriteBudget) return separate()
      val note = NotebookArchive.read(zip, NotebookArchive.Profile.PRIVATE, verifyAssets = false) {
        if (!allowed(entry.info)) throw SecurityException("Ink recovery unavailable")
      }.single()
      val replay = try {
        snapshot.replay(note, installed) ?: return ReconciledInk()
      } catch (_: IllegalArgumentException) {
        // Beyond the limit of points, for instance. No later attempt can end otherwise, and waiting would close the note for good.
        return separate()
      }
      val writer = journal.start(snapshot.base)
      val through = snapshot.additions.lastOrNull()?.command ?: snapshot.base.afterCommand
      PendingInk(replay, installed, count) { writer.receipt(through, it, recovery = true) }
    }
    lease.checkOwner()
    val stored = saveLocked(edit.document, emptyMap(), allowed = { info ->
      allowed(info).also { lease.checkOwner() }
    }, expected = edit.index, recoveringInk = true,
      candidate = edit.receipt, observe = { observeInkPublication?.invoke(it) })
    return ReconciledInk(stored, edit.count)
  }

  private class PendingInk(
    val document: NotebookDocument, val index: InkJournal.Index, val count: Int,
    val receipt: (InkJournal.Index) -> Unit,
  )

  fun list(): List<NoteInfo> = catalog().notes

  /** What would stop a full copy, said before anything of the other copies is read: a voice which is not in its note yet, a note which cannot be read. */
  fun checkBackup() { backupRevisions() }

  /** Includes trash. An incomplete inventory must never be published as a full generation. */
  internal fun backupRevisions(): Map<String, Long> = synchronized(monitor) {
    val inventory = catalog()
    inventory.notes.firstOrNull { it.id in inventory.recordingDrafts }?.let { throw RecordingToRecover(it) }
    require(inventory.unreadable == 0)
    if (inventory.unsupported.isNotEmpty()) {
      val first = inspect(inventory.unsupported.first())
      throw UnsupportedDocument(first.info, first.containerVersion)
    }
    require(inventory.notes.size <= BackupManifest.MAX_NOTES)
    val files = requireNotNull(directory.listFiles()).filter { it.extension == "pn" }
    require(files.size == inventory.notes.size && files.all { it.isFile && !Files.isSymbolicLink(it.toPath()) })
    inventory.notes.associate { it.id to inventory.revisions.getValue(it.id) }.also { require(it.size == files.size) }
  }

  internal fun confirmBackup(expected: Map<String, Long>, guard: () -> Unit, publish: () -> Unit) = synchronized(monitor) {
    guard()
    if (backupRevisions() != expected) throw StaleRevision()
    publish()
  }

  fun catalog(): NotebookCatalog = catalog {}

  internal fun catalog(checkCancelled: () -> Unit): NotebookCatalog = synchronized(monitor) {
    checkCancelled()
    checkClock()
    val transcriptionReady = resumePublications()
    val recordings = mutableSetOf<String>()
    val durations = mutableMapOf<String, Long>()
    val revisions = mutableMapOf<String, Long>()
    val unsupported = mutableSetOf<String>()
    var errors = 0
    val entries = requireNotNull(directory.listFiles())
    val present = entries.mapTo(hashSetOf()) { it.name }
    val seen = hashSetOf<String>()
    val candidates = entries.asSequence().filter { it.isFile }.mapNotNull { item ->
      val name = item.name.removeSuffix(".pending").removeSuffix(".next")
      val id = name.removeSuffix(".pn")
      if (!name.endsWith(".pn") || !NotebookDocument.validId(id)) return@mapNotNull null
      File(directory, name)
    }.distinct()
    val notes = candidates.mapNotNull { file ->
      checkCancelled()
      try {
        // Without its leftovers there is nothing to put right, and asking for each of them costs as much as the rest.
        val leftovers = LEFTOVERS.any { file.name + it in present }
        if (leftovers) recoverDocument(file)
        if (!file.exists()) {
          // The first writing of a note by a newer version: ready, and only that one can finish it. Without this error a
          // backup would call itself complete.
          if (leftovers && File(file.path + ".pending").exists()) errors++
          return@mapNotNull null
        }
        val card = card(file, checkCancelled)
        seen += file.name
        val id = card.entry.info.id
        if (card.durationMs > 0L) durations[id] = card.durationMs
        if (card.recording) recordings += id
        revisions[id] = card.entry.revision
        if (!card.entry.supported || leftovers && waitsForNewer(file)) unsupported += id
        card.entry.info
      } catch (_: IOException) {
        errors++
        null
      } catch (_: IllegalArgumentException) {
        errors++
        null
      } catch (_: IllegalStateException) {
        errors++
        null
      }
    }.sortedWith(compareByDescending<NoteInfo> { it.pinned }.thenByDescending { it.updatedAt }.thenBy { it.id }).toList()
    cards.keys.retainAll(seen)
    val known = notes.mapTo(hashSetOf()) { it.id }
    NotebookCatalog(notes, errors, recordings.intersect(known), durations.filterKeys { it in known },
      transcriptionUnavailable = !transcriptionReady, revisions = revisions, unsupported = unsupported.intersect(known))
  }

  /**
   * A file which nobody touched has the same. A copy put in its place can keep the time of the first one, but not the time in
   * which the system has seen it change: where Linux gives it, it counts too.
   */
  private data class FileState(val size: Any?, val modified: FileTime, val key: Any?, val changed: Any?) {
    companion object {
      fun of(file: File): FileState = try {
        Files.readAttributes(file.toPath(), "unix:size,lastModifiedTime,fileKey,ctime").let {
          FileState(it["size"], it["lastModifiedTime"] as FileTime, it["fileKey"], it["ctime"])
        }
      } catch (_: UnsupportedOperationException) {
        plain(file)
      } catch (_: IllegalArgumentException) {
        plain(file)
      }

      private fun plain(file: File) = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
        .let { FileState(it.size(), it.lastModifiedTime(), it.fileKey(), null) }
    }
  }

  /**
   * A newer version of the app was putting a generation in its place when it was interrupted: only that version can finish it.
   * A copy which was still being prepared is not this. Nobody was told that it was saved, and that version too would drop it.
   */
  private fun waitsForNewer(file: File) = listOf(".pending", ".rollback").any { File(file.path + it).exists() }

  /** The note as it can be written: never over a generation which this version does not know. */
  private fun writable(id: String): File = source(id).also { file ->
    if (!waitsForNewer(file)) return@also
    if (!file.exists()) throw IOException("A newer version was writing this note")
    val entry = ZipFile(file).use { NotebookArchive.privateIndexEntry(it) }
    throw UnsupportedDocument(entry.info, entry.containerVersion)
  }

  /** What the library shows of a file, for as long as it is still that file. Only a [settled] one can be shown without asking. */
  private class Card(
    val file: FileState, val entry: NotebookArchive.PrivateEntry, val durationMs: Long, val recording: Boolean,
    val since: Long, val settled: Boolean,
  )
  private val cards = HashMap<String, Card>()
  /** How many files were opened for the catalog, for the tests: the others were still the same. */
  var cardsRead = 0
    private set
  internal var clock: () -> Long = System::currentTimeMillis
  /** Milliseconds which only go forward. */
  internal var ticks: () -> Long = { System.nanoTime() / 1_000_000L }
  internal var settleMs = SETTLED_MS
  private var clockAhead = Long.MIN_VALUE

  /** With the clock put back, a change can have the time of one of before: what was known has to be asked again. */
  private fun checkClock() {
    val ahead = clock() - ticks()
    if (clockAhead != Long.MIN_VALUE && ahead < clockAhead - 1_000L) cards.clear()
    clockAhead = ahead
  }

  /** Opening a thousand files takes seconds, and asking whether they are still the same does not. */
  private fun card(file: File, checkCancelled: () -> Unit): Card {
    val now = clock()
    val tick = ticks()
    val state = FileState.of(file)
    val known = cards.remove(file.name)?.takeIf { it.file == state }
    if (known?.settled == true) return known.also { cards[file.name] = it }
    var durationMs = 0L
    var recording = false
    cardsRead++
    val entry = ZipFile(file).use { zip ->
      NotebookArchive.privateIndexEntry(zip, { _, ms -> durationMs = ms }, onDraft = { recording = true }, checkCancelled = checkCancelled)
    }
    require(entry.info.id == file.nameWithoutExtension)
    // Two writes in the same instant leave the same times: a file which has just changed is read again the next time. The
    // first time can be any, a copy brings its own, and where the second is not known nothing can be trusted. A file from a
    // day when the clock was wrong is the same one if it was already so a while ago.
    val since = known?.since ?: tick
    val settled = state.changed is FileTime && (tick - since > settleMs ||
      listOf(state.modified, state.changed).all { it.toMillis() < now - settleMs })
    return Card(state, entry.copy(indexRecord = null), durationMs, recording, since, settled).also { cards[file.name] = it }
  }

  /**
   * Changes only what the library knows of a note: its folder, its star, its tags, the trash. The body is not decoded and
   * stays byte for byte, so that it takes the same for a line as for three hundred pages. [change] sees what the file says
   * now, and gives null to leave it. Returns whether something was written.
   *
   * A damaged page is not found here, as it is not when the trash is emptied: a note which does not open any more can still
   * be put away. With [revision], nothing is written over another one.
   */
  fun updateInfo(id: String, revision: Long? = null, change: (NoteInfo) -> NoteInfo?): Boolean {
    var written: DocumentInspection? = null
    var rewritten: NotebookDocument? = null
    DocumentLocks.hold(directory, listOf(id)) {
      synchronized(monitor) {
        val transcriptionReady = resumePublications()
        val target = writable(id)
        var tooLong: NoteInfo? = null
        val plan = ZipFile(target).use change@{ zip ->
          val entry = NotebookArchive.privateIndexEntry(zip)
          if (!entry.supported) throw UnsupportedDocument(entry.info, entry.containerVersion)
          require(entry.info.id == id)
          if (!transcriptionReady && entry.indexRecord?.publication != null) throw IOException("Unconfirmed transcription order")
          if (revision != null && entry.revision != revision) return@change null
          val next = change(entry.info) ?: return@change null
          require(next.id == id && next.locked == entry.info.locked && next.kind == entry.info.kind)
          if (entry.indexRecord?.activePart != null) throw RecordingToRecover(entry.info)
          if (next == entry.info) return@change null
          if (entry.info.allowsInkRecovery() && waitingForInk(id)) throw InkRecoveryPending()
          try {
            NotebookArchive.InfoChange(zip, entry, next)
          } catch (_: NotebookArchive.MetadataCapacity) {
            tooLong = next
            null
          }
        }
        if (plan == null) {
          // The card has no more room next to its body. Written whole, the ink is packed again and can leave some.
          tooLong?.let { rewritten = saveLocked(load(id).copy(info = it), emptyMap()) }
          return@synchronized
        }
        DocumentLocks.changing(directory, id)
        PrivateZip(target).publish(plan.keep, verify = { published ->
          ZipFile(published).use { zip ->
            val entry = NotebookArchive.privateIndexEntry(zip)
            require(entry.info == plan.info && entry.revision == plan.revision && entry.indexRecord == plan.index)
          }
        }, write = plan::write)
        // The strokes in memory were those of the generation before.
        InkMemory.revoke(id)
        written = DocumentInspection(plan.info, plan.revision, true, NotebookArchive.VERSION, plan.index.content)
      }
    }
    written?.let { runCatching { onInfoChanged?.invoke(it.info, it.revision) } }
    rewritten?.let(::notifyChanged)
    return written != null || rewritten != null
  }

  /** NUCLEO §5.1 · Legge solo intestazione e indice di [id] senza decodificare il corpo né toccare i byte su disco. */
  fun inspect(id: String): DocumentInspection = synchronized(monitor) {
    resumeImport()
    ZipFile(source(id)).use { zip ->
      val entry = NotebookArchive.privateIndexEntry(zip)
      require(entry.info.id == id)
      DocumentInspection(entry.info, entry.revision, entry.supported && !waitsForNewer(File(directory, "$id.pn")), entry.containerVersion,
        entry.indexRecord?.content)
    }
  }

  /** The voice which the note is waiting for, from its label only. */
  fun waitingPart(id: String): String? = synchronized(monitor) {
    ZipFile(source(id)).use { NotebookArchive.privateIndexEntry(it).indexRecord?.activePart }
  }

  fun duplicate(id: String, title: String): NotebookDocument =
    synchronized(monitor) {
      // What it is waiting for, its copy waits for too.
      saveLocalCopyLocked(load(id), emptyMap(), title)
    }.also { stored -> notifyChanged(stored) }

  fun saveLocalCopy(document: NotebookDocument, files: Map<String, File>, title: String): NotebookDocument =
    synchronized(monitor) {
      saveLocalCopyLocked(document, files, title)
    }.also { stored -> notifyChanged(stored) }

  private fun saveLocalCopyLocked(document: NotebookDocument, files: Map<String, File>, title: String): NotebookDocument {
    val original = source(document.info.id)
    return original.takeIf { it.isFile }?.let(::ZipFile).use { zip ->
      // Il conflitto può dipendere proprio dal blocco della nota da parte di un altro scrittore.
      val locked = document.info.locked || (zip != null && NotebookArchive.privateIndexEntry(zip).info.locked)
      val copy = document.copy(info = document.info.copy(locked = locked)).duplicateContent(title)
      val missing = copy.assets().filter {
        it.sha256 !in files && zip?.getEntry(NotebookArchive.blob(it.sha256)) == null
      }.mapTo(mutableSetOf()) { it.sha256 }
      val prepared = copy.copy(missingMedia = missing)
      importCopiesLocked(listOf(prepared), copy.info.folderId) { asset ->
        files[asset.sha256]?.inputStream() ?: requireNotNull(zip).run {
          getInputStream(requireNotNull(getEntry(NotebookArchive.blob(asset.sha256))))
        }
      }.single()
    }
  }

  fun search(query: String, checkCancelled: () -> Unit = {}): Set<String> =
    search(query, false, { true }, checkCancelled)

  fun searchAccessible(query: String, allowed: (NoteInfo) -> Boolean, checkCancelled: () -> Unit = {}): Set<String> =
    search(query, false, allowed, checkCancelled)

  fun searchWritten(query: String, allowed: (NoteInfo) -> Boolean, checkCancelled: () -> Unit = {}): Set<String> =
    search(query, true, allowed, checkCancelled)

  fun writtenContext(selection: NoteSelection, limit: Int, allowed: (NoteInfo) -> Boolean): TypedContext =
    synchronized(monitor) {
      resumeImport()
      ZipFile(source(selection.note.id)).use { zip -> NotebookArchive.writtenContext(zip, selection, limit, allowed) }
    }

  /** Q10 · Legge una finestra di trascrizione solo su richiesta esplicita dell'utente (mai nelle chiamate ordinarie). */
  fun transcriptContext(window: TranscriptWindow, limit: Int, allowed: (NoteInfo) -> Boolean): TranscriptContext =
    synchronized(monitor) {
      resumeImport()
      ZipFile(source(window.note.id)).use { zip -> NotebookArchive.transcriptContext(zip, window, limit, allowed) }
    }

  /** Q10 · Restituisce solo finestre temporali candidate (senza testo parlato) per l'opt-in trascrizione in Aria. */
  fun transcriptCandidates(
    note: NoteRevision,
    pageId: String? = null,
    selection: TextRange? = null,
    objects: Set<String> = emptySet(),
    allowed: (NoteInfo) -> Boolean,
  ): List<TranscriptCandidate> = synchronized(monitor) {
    resumeImport()
    ZipFile(source(note.id)).use { zip ->
      NotebookArchive.transcriptCandidates(zip, note, pageId, selection, objects, allowed)
    }
  }

  fun visualPage(region: LightRegion, allowed: (NoteInfo) -> Boolean): NotePage = synchronized(monitor) {
    resumeImport()
    ZipFile(source(region.note.id)).use { zip ->
      NotebookArchive.visual(zip, region.note, setOf(region.pageId), NotebookArchive.ReadBudget(), allowed = allowed)
        .pages.single { it.id == region.pageId }.onlyObjects(region.objects)
    }
  }

  fun visualContext(
    selections: List<NoteSelection>,
    limit: ContextBudget,
    allowed: (NoteInfo) -> Boolean,
  ): ReviewedChat {
    require(selections.size in 1..NotebookArchive.MAX_NOTES)
    val budget = NotebookArchive.ReadBudget()
    val documents = selections.groupBy { it.note }.map { (ref, targets) ->
      val pageIds = targets.mapNotNullTo(mutableSetOf()) { it.pageId }
      val textOnly = pageIds.filterTo(mutableSetOf()) { page ->
        targets.filter { it.pageId == page }.all { it.text != null && it.area == null }
      }
      synchronized(monitor) {
        resumeImport()
        ZipFile(source(ref.id)).use { NotebookArchive.visual(it, ref, pageIds, budget, textOnly, allowed) }
      }
    }.associateBy { it.info.id }
    val context = AriaContext.chat(documents, selections, limit) { allowed(documents.getValue(it.id).info) }
    if (revisions(documents.keys.toList()) != documents.mapValues { it.value.revision }) throw StaleRevision()
    return ReviewedChat(context, context.images.associateWith { region ->
      documents.getValue(region.note.id).pages.indexOfFirst { it.id == region.pageId } + 1
    })
  }

  private fun search(query: String, writtenOnly: Boolean, allowed: (NoteInfo) -> Boolean, checkCancelled: () -> Unit): Set<String> {
    val term = query.trim().take(512).searchTerm()
    if (term.isEmpty()) return emptySet()
    val result = linkedSetOf<String>()
    checkCancelled()
    val catalog = catalog()
    var incomplete = catalog.unreadable > 0
    for (info in catalog.notes) {
      checkCancelled()
      if (info.id in catalog.unsupported || !DocumentKind.isSupported(info.kind) ||
        info.trashedAt != null || info.locked || !allowed(info)
      ) continue
      try {
        val matched = synchronized(monitor) { ZipFile(source(info.id)) }.use { zip ->
          NotebookArchive.matches(zip, info.id, writtenOnly, allowed) { text ->
            checkCancelled()
            term in text.searchTerm()
          }
        }
        if (matched) result.add(info.id)
      } catch (_: IOException) {
        incomplete = true
      } catch (_: IllegalArgumentException) {
        incomplete = true
      }
    }
    if (incomplete) throw IncompleteSearch(result)
    return result
  }

  /**
   * N5 · Carica la sola vista indicizzabile di una nota (titolo, tag, testo digitato, riferimenti PDF e trascrizioni
   * correnti) senza decodificare blocchi di inchiostro né leggere allegati binari. Restituisce null se nel cestino,
   * bloccata (D54) o non autorizzata.
   */
  fun loadSearchable(
    id: String,
    allowed: (NoteInfo) -> Boolean = { true },
    checkCancelled: () -> Unit = {},
  ): NotebookDocument? = synchronized(monitor) {
    checkCancelled()
    resumeImport()
    val file = source(id)
    if (!file.isFile) return@synchronized null
    ZipFile(file).use { zip -> NotebookArchive.searchableDocument(zip, id, allowed, checkCancelled) }
  }

  fun load(id: String): NotebookDocument = loadSelection(listOf(id)).single()

  /** A verified load that might still be abandoned if switching or closing the previous editor fails. */
  class EditorOpening internal constructor(
    private val owner: NotebookStore, val document: NotebookDocument, private val read: InkMemory.Read?,
  ) {
    internal fun activate(store: NotebookStore, initial: NotebookDocument) {
      require(owner === store && initial === document)
      read?.finish(initial)
    }
  }

  /** Used when the caller can commit to the new editor as soon as the read completes. */
  fun loadForEditing(
    id: String, allowed: (NoteInfo) -> Boolean,
    retain: () -> Boolean = { true }, checkCancelled: () -> Unit = {},
  ): NotebookDocument {
    val opening = prepareForEditing(id, allowed, retain, checkCancelled)
    return opening.document.also { opening.activate(this, it) }
  }

  /** Read the entire authorized editor snapshot. Every hit is reverified in the current ZIP. */
  fun prepareForEditing(
    id: String, allowed: (NoteInfo) -> Boolean,
    retain: () -> Boolean = { true }, checkCancelled: () -> Unit = {},
  ): EditorOpening {
    val request = if (retain()) inkMemory.Read(id) else null
    try {
      checkCancelled()
      val owner = inkRecovery
      val note = synchronized(monitor) {
        resumeImport()
        owner?.checkGeneration()
        // Not an editor which could never save.
        ZipFile(writable(id)).use { zip ->
          val entry = NotebookArchive.privateIndexEntry(zip, checkCancelled = checkCancelled)
          require(entry.info.id == id)
          if (!entry.supported) throw UnsupportedDocument(entry.info, entry.containerVersion)
          if (!allowed(entry.info)) throw SecurityException("Notebook unavailable")
          val budget = NotebookArchive.ReadBudget()
          if (owner != null && entry.info.allowsInkRecovery()) budget.editor = request
          NotebookArchive.read(zip, NotebookArchive.Profile.PRIVATE, false, budget, checkCancelled).single()
        }
      }
      checkCancelled()
      require(note.info.id == id)
      if (!allowed(note.info)) throw SecurityException("Notebook unavailable")
      owner?.checkGeneration()
      val reader = if (owner != null && owner === inkRecovery && retain()) request else null
      return EditorOpening(this, note, reader)
    } catch (failure: Throwable) {
      request?.cancel()
      throw failure
    }
  }

  /** Read the confirmation and the document from one generation, even during crash recovery. */
  internal fun replicaState(id: String, allowed: (NoteInfo) -> Boolean): ReplicaState? = synchronized(monitor) {
    resumeImport()
    // What another device sends waits, as long as a newer version has its own work to finish here.
    val file = writable(id)
    if (Files.notExists(file.toPath())) return@synchronized null
    ZipFile(file).use { zip ->
      var receipt: String? = null
      val (info, _) = NotebookArchive.privateIndex(zip, onReceipt = { receipt = it })
      if (info.id != id || !allowed(info)) throw SecurityException("Replica unavailable")
      val note = NotebookArchive.read(zip, NotebookArchive.Profile.PRIVATE, verifyAssets = false).single()
      if (!allowed(note.info)) throw SecurityException("Replica unavailable")
      ReplicaState(note, receipt)
    }
  }

  /**
   * First sheet without audio links. Images and PDF backgrounds remain references.
   * The caller controls folder access and visibility. A changed catalog item or a write
   * during the read invalidates the result. Legacy inline recordings share the body read.
   */
  fun preview(expected: NoteInfo, checkCancelled: () -> Unit = {}): NotePage =
    previewWithMedia(expected, checkCancelled).page

  fun previewWithMedia(expected: NoteInfo, checkCancelled: () -> Unit = {}): SheetPreview {
    checkCancelled()
    if (expected.trashedAt != null || expected.locked) throw SecurityException()
    if (!DocumentKind.isSupported(expected.kind)) throw UnsupportedDocument(expected)
    val file = File(directory, "${expected.id}.pn")
    return DocumentLocks.pin(directory, expected.id) {
      synchronized(monitor) {
        resumeImport()
        // Leave interrupted writes to catalog/load. Recovery can require a full document verification.
        if (File(file.path + ".pending").exists() || File(file.path + ".rollback").exists()) throw StaleRevision()
      }
    }.use { pin ->
      val snapshot = synchronized(monitor) { ZipFile(file) }
      val page = snapshot.use { NotebookArchive.previewWithMedia(it, expected, checkCancelled) }
      checkCancelled()
      pin.deliver {}
      page
    }
  }

  /** The document lock precedes the publication lock just as for editor writes.
   * A decoder is never called from inside either lock. */
  internal fun <T> onTranscription(
    key: String, owner: TranscriptionOwner, deferred: T, cancelled: T, full: Boolean,
    scheduling: Boolean = false, pcRevoked: Boolean = false,
    block: (TranscriptionWork) -> T,
  ): T {
    val work = transcriptions ?: return deferred
    if (owner != work.ledger.owner) return deferred
    val id = synchronized(monitor) {
      if (!resumePublications()) return deferred
      work.ledger.read().jobs[key]?.pending?.noteId ?: return cancelled
    }
    return DocumentLocks.hold(directory, listOf(id)) {
      var savedByTranscription: NotebookDocument? = null
      val outcome = synchronized(monitor) {
        if (!resumePublications()) return@synchronized deferred
        val queue = if (pcRevoked) work.ledger.update { it.revokeUnsentPc(key) } else work.ledger.read()
        val job = queue.jobs[key] ?: return@synchronized cancelled
        if (job.pending.noteId != id) return@synchronized deferred
        fun revoke(): T {
          work.ledger.update { it.cancel(setOf(key)) }
          return cancelled
        }
        val file = source(id)
        if (Files.notExists(file.toPath())) return@synchronized revoke()
        var capturing = false
        val note = ZipFile(file).use { zip ->
          val entry = NotebookArchive.privateIndexEntry(zip, onDraft = { capturing = true })
          if (!entry.supported) return@synchronized deferred
          val info = entry.info
          if (info.id != id || !work.permits(info)) return@synchronized revoke()
          if (capturing && !scheduling) return@synchronized deferred
          if (full) NotebookArchive.read(zip, NotebookArchive.Profile.PRIVATE, verifyAssets = false).single()
          else NotebookArchive.orderSummary(zip, id, scheduling, work::permits)
        }
        val recording = note.recordings.singleOrNull { it.id == job.pending.recordingId }
          ?: return@synchronized revoke()
        val input = work.source(note, recording)
        if (!job.finished && !job.matches(input)) return@synchronized revoke()
        block(TranscriptionWork(job, input, work, queue, capturing) { candidate, marker, check ->
          try {
            saveLocked(candidate, emptyMap(), allowed = check, result = marker).also { savedByTranscription = it }
          } catch (uncertain: UnconfirmedPublication) {
            work.rememberResult(id)
            throw uncertain
          }
        })
      }
      savedByTranscription?.let(::notifyChanged)
      outcome
    }
  }

  fun reportTranscription(ticket: Ticket, outcome: Outcome) = synchronized(monitor) {
    val work = transcriptions ?: return@synchronized
    if (ticket.owner != work.ledger.owner) return@synchronized
    check(resumePublications()) { "Transcription queue could not be recovered" }
    work.ledger.update { it.report(ticket, outcome) }
    Unit
  }

  fun requestTranscription(ids: List<String>): ConfirmedBatch = synchronized(monitor) {
    val work = checkNotNull(transcriptions) { "No authorized transcription service" }
    check(resumePublications()) { "Transcription queue could not be recovered" }
    work.requestAll(loadSelection(ids))
  }

  fun reviewTranscription(
    ids: List<String>, checkCancelled: () -> Unit = {}, allowed: (NoteInfo) -> Boolean,
  ): TranscriptionReview {
    val work = checkNotNull(transcriptions)
    val summaries = orderSummaries(ids, checkCancelled, allowed)
    checkCancelled()
    return work.review(summaries, allowed)
  }

  fun applyTranscription(
    review: TranscriptionReview, action: BatchAction, allowed: (NoteInfo) -> Boolean,
  ): TranscriptionReview {
    val work = checkNotNull(transcriptions)
    val ids = review.revisions.keys.toList()
    val summaries = orderSummaries(ids, {}, allowed)
    return DocumentLocks.hold(directory, ids) {
      if (revisions(ids, allowed) != review.revisions) throw ChangedTranscriptionReview()
      work.applyReview(review, action, summaries, allowed)
    }
  }

  private fun orderSummaries(
    ids: List<String>, checkCancelled: () -> Unit, allowed: (NoteInfo) -> Boolean,
  ): List<NotebookDocument> {
    require(ids.size in 1..NotebookArchive.MAX_NOTES && ids.distinct().size == ids.size)
    synchronized(monitor) { check(resumePublications()) }
    var recordings = 0L
    var parts = 0L
    var versions = 0L
    return ids.map { id ->
      checkCancelled()
      val snapshot = synchronized(monitor) { ZipFile(source(id)) }
      val note = snapshot.use { NotebookArchive.orderSummary(it, id, allowed = allowed) }
      recordings += note.recordings.size
      parts += note.recordings.sumOf { it.parts.size.toLong() }
      versions += note.recordings.sumOf { it.versions.size.toLong() }
      require(recordings <= 10_000 && parts <= 65_536 && versions <= 65_536)
      note
    }
  }

  fun loadSelection(ids: List<String>): List<NotebookDocument> {
    require(ids.size in 1..NotebookArchive.MAX_NOTES && ids.distinct().size == ids.size)
    val budget = NotebookArchive.ReadBudget()
    return ids.map { id ->
      synchronized(monitor) {
        resumeImport()
        ZipFile(source(id)).use { zip ->
          val note = NotebookArchive.read(zip, NotebookArchive.Profile.PRIVATE, verifyAssets = false, budget).single()
          require(note.info.id == id)
          note
        }
      }
    }
  }

  fun copyAsset(id: String, asset: Asset, output: OutputStream, check: () -> Unit = {}) =
    readAsset(id, asset, output, check)

  fun verifyAsset(id: String, asset: Asset, check: () -> Unit = {}) = readAsset(id, asset, null, check)

  internal fun <T> readTranscriptionPart(input: TranscriptionPart, consume: (InputStream) -> T): T =
    pinRevision(input.id, input.revision).use { pin ->
      fun check() = pin.deliver { input.check() }
      check()
      val snapshot = synchronized(monitor) { ZipFile(source(input.id)) }
      snapshot.use { zip ->
        // Verify before the first byte can leave the private note. The second pass
        // uses the same open ZIP. No second large audio file is staged on disk.
        NotebookArchive.copyAsset(zip, input.asset, null, ::check)
        check()
        val entry = requireNotNull(zip.getEntry(NotebookArchive.blob(input.asset.sha256)))
        zip.getInputStream(entry).use { stream ->
          GuardedAudio(stream, ::check).use(consume)
        }
      }
    }

  /** One open ZIP pins the old bytes through both append and atomic replacement. */
  internal fun copyLinkedAsset(
    id: String,
    revision: Long,
    digest: String,
    bytes: Long,
    output: OutputStream,
    checkAccess: () -> Unit,
  ) {
    val snapshot = synchronized(monitor) {
      resumeImport()
      ZipFile(source(id))
    }
    snapshot.use { zip ->
      val note = NotebookArchive.read(zip, NotebookArchive.Profile.PRIVATE, verifyAssets = false).single()
      require(note.info.id == id && note.revision == revision && note.info.trashedAt == null && note.draft == null)
      require(digest !in note.missingMedia)
      val asset = note.copy(originals = emptyList()).assets().single { it.sha256 == digest && it.bytes == bytes }
      checkAccess()
      NotebookArchive.copyAsset(zip, asset, output)
    }
  }

  private fun readAsset(id: String, asset: Asset, output: OutputStream?, check: () -> Unit = {}) {
    val snapshot = synchronized(monitor) {
      resumeImport()
      ZipFile(source(id))
    }
    snapshot.use { zip -> NotebookArchive.copyAsset(zip, asset, output, check) }
  }

  /** A file the note was waiting for. */
  fun attachReplicaMedia(id: String, asset: Asset, file: File): NotebookDocument {
    var saved: NotebookDocument? = null
    val result = DocumentLocks.hold(directory, listOf(id)) {
      val current = load(id)
      require(current.info.trashedAt == null && current.draft == null && asset in current.assets())
      if (asset.sha256 !in current.missingMedia) return@hold current
      synchronized(monitor) {
        saveLocked(current.copy(missingMedia = current.missingMedia - asset.sha256), mapOf(asset.sha256 to file))
      }.also { saved = it }
    }
    saved?.let(::notifyChanged)
    return result
  }

  fun revisions(ids: List<String>): Map<String, Long> = revisions(ids) { true }

  fun revisions(ids: List<String>, allowed: (NoteInfo) -> Boolean): Map<String, Long> = synchronized(monitor) {
    require(ids.size in 1..NotebookArchive.MAX_NOTES && ids.distinct().size == ids.size)
    resumeImport()
    ids.associateWith { id ->
      ZipFile(source(id)).use { zip ->
        val entry = NotebookArchive.privateIndexEntry(zip)
        require(entry.info.id == id && entry.info.trashedAt == null)
        if (!allowed(entry.info)) throw SecurityException("Folder not available")
        if (!entry.supported) throw UnsupportedDocument(entry.info, entry.containerVersion)
        entry.revision
      }
    }
  }

  /** The same means that nobody has written there since, and it is asked of the system without opening the file. Null when it cannot tell. */
  fun stamp(id: String): Any? = File(directory, "$id.pn").let { file ->
    // A change which was interrupted is still beside it.
    if (PrivateZip(file).interrupted) null else try { FileState.of(file).takeIf { it.changed is FileTime } } catch (_: IOException) { null }
  }

  fun deliver(expected: Map<String, Long>, allowed: (NoteInfo) -> Boolean = { true }, write: () -> Unit) {
    DocumentLocks.hold(directory, expected.keys) {
      if (revisions(expected.keys.toList(), allowed) != expected) throw StaleRevision()
      write()
    }
  }

  internal fun pinRevision(id: String, revision: Long) = DocumentLocks.pin(directory, id) {
    if (revisions(listOf(id))[id] != revision) throw StaleRevision()
  }

  /** The replica can propagate a move to trash. Export and media pins must still reject it. */
  internal fun pinReplica(id: String, revision: Long, allowed: (NoteInfo) -> Boolean) =
    DocumentLocks.pin(directory, id) {
      synchronized(monitor) {
        resumeImport()
        ZipFile(source(id)).use { zip ->
          val entry = NotebookArchive.privateIndexEntry(zip)
          if (entry.info.id != id || entry.revision != revision) throw StaleRevision()
          if (!allowed(entry.info)) throw SecurityException("Replica unavailable")
          if (!entry.supported) throw UnsupportedDocument(entry.info, entry.containerVersion)
        }
      }
    }

  /**
   * D52 · Toglie per sempre una nota che sta già nel cestino, con i suoi allegati: lo spazio torna libero. Una nota
   * fuori dal cestino, cambiata dopo [revision], con una registrazione aperta o fuori da [allowed] non si tocca.
   * Una nota che non c'è più è già tolta.
   */
  fun purge(
    id: String,
    revision: Long,
    purgedAt: Long = System.currentTimeMillis(),
    allowed: (NoteInfo) -> Boolean = { true },
  ) =
    DocumentLocks.hold(directory, listOf(id)) {
      synchronized(monitor) {
        val transcriptionReady = resumePublications()
        val target = writable(id)
        if (!target.exists()) return@synchronized
        var recording = false
        val entry = ZipFile(target).use { zip ->
          if (!transcriptionReady && NotebookArchive.publicationMarker(zip) != null) {
            throw IOException("Unconfirmed transcription order")
          }
          NotebookArchive.privateIndexEntry(zip, onDraft = { recording = true })
        }
        val info = entry.info
        val actual = entry.revision
        if (info.id != id || actual != revision) throw StaleRevision()
        require(info.trashedAt != null && !recording) { "Only an idle note in the trash can be purged" }
        if (!allowed(info)) throw SecurityException("Note unavailable")
        if (!entry.supported) throw UnsupportedDocument(entry.info, entry.containerVersion)
        // L5 · Prima la lapide, durevole, poi il file: una replica futura saprà che questa revisione è stata tolta
        // apposta e non la farà rinascere da un altro dispositivo.
        PurgedNotes.append(directory, PurgedNote(id, revision, purgedAt))
        DocumentLocks.changing(directory, id)
        Files.delete(target.toPath())
        syncDirectory()
      }
      notifyPurged(id)
    }

  /** L5 · Le note tolte per sempre da questo dispositivo, nell'ordine in cui se ne sono andate. */
  fun purged(): List<PurgedNote> = synchronized(monitor) { PurgedNotes.read(directory) }

  /** Q9c · Compatta atomicamente il registro `purged.jsonl` restituendo il numero di lapidi conservate. */
  fun compactPurged(dropOlderThan: Long? = null): Int =
    synchronized(monitor) { PurgedNotes.compact(directory, dropOlderThan).size }

  /** Q9c · Applica una lapide di eliminazione definitiva ricevuta via replica (registra la lapide prima di eliminare il `.pn`). */
  internal fun applyRemotePurge(
    id: String,
    expectedRevision: Long?,
    purged: PurgedNote,
    allowed: (NoteInfo) -> Boolean,
  ) = DocumentLocks.hold(directory, listOf(id)) {
    synchronized(monitor) {
      val transcriptionReady = resumePublications()
      val target = writable(id)
      if (target.exists()) {
        var recording = false
        val entry = ZipFile(target).use { zip ->
          if (!transcriptionReady && NotebookArchive.publicationMarker(zip) != null) {
            throw IOException("Unconfirmed transcription order")
          }
          NotebookArchive.privateIndexEntry(zip, onDraft = { recording = true })
        }
        if (entry.info.id != id || (expectedRevision != null && entry.revision != expectedRevision)) throw StaleRevision()
        if (recording) throw StaleRevision()
        if (!allowed(entry.info)) throw SecurityException("Note unavailable")
        if (!entry.supported) throw UnsupportedDocument(entry.info, entry.containerVersion)
        PurgedNotes.append(directory, purged.copy(id = id, revision = maxOf(purged.revision, entry.revision)))
        DocumentLocks.changing(directory, id)
        Files.delete(target.toPath())
        syncDirectory()
      } else {
        PurgedNotes.append(directory, purged.copy(id = id))
        syncDirectory()
      }
    }
    notifyPurged(id)
  }

  private fun notifyPurged(id: String) {
    InkMemory.revoke(id)
    lastBlocks.get()?.let { lastBlocks.compareAndSet(it, emptyMap()) }
    deferredInk.remove(id)
    // At this point the tombstone and deletion are durable. A side file cannot undo that fact.
    runCatching { inkRecovery?.purge(id) }.onFailure { runCatching { onInkUnavailable?.invoke() } }
    runCatching { onNotePurged?.invoke(id) }
  }

  /**
   * D51 · Fra [ids], le note con registrazioni e niente di scritto: la sezione Registrazioni. Una nota illeggibile,
   * nel cestino o fuori da [allowed] non c'è.
   */
  fun recordingsOnly(
    ids: Collection<String>,
    allowed: (NoteInfo) -> Boolean = { true },
    checkCancelled: () -> Unit = {},
  ): Set<String> = buildSet {
    for (id in ids.distinct()) {
      checkCancelled()
      if (!NotebookDocument.validId(id)) continue
      try {
        synchronized(monitor) {
          val file = source(id)
          if (!file.exists()) return@synchronized
          ZipFile(file).use { zip ->
            var audio = false
            val entry = NotebookArchive.privateIndexEntry(zip, { _, ms -> audio = ms > 0 })
            // M2 / NUCLEO §5.1 · Note bloccate (D54) e documenti di tipi/versioni futuri non entrano mai in Registrazioni.
            if (entry.supported && entry.info.id == id && !entry.info.locked && audio && allowed(entry.info) &&
              NotebookArchive.nothingWritten(zip)
            ) add(id)
          }
        }
      } catch (_: IOException) {
      } catch (_: IllegalArgumentException) {
      } catch (_: IllegalStateException) {
      }
    }
  }

  fun save(document: NotebookDocument, assets: Map<String, File> = emptyMap()): NotebookDocument =
    saveTracking(document, assets) {}

  /**
   * A new note, which can still be given up while its files are being copied: [checkCancelled] is asked for the last time when
   * all of it is on the disk and nothing of it is in the library yet.
   */
  fun saveNew(document: NotebookDocument, assets: Map<String, File>, checkCancelled: () -> Unit): NotebookDocument {
    require(document.revision == 0L)
    return saveTracking(document, assets) { step -> if (step == PublicationStep.STAGED) checkCancelled() }
  }

  /** PREPARED è misurato sotto il monitor. La notifica avviene solo dopo il rilascio di entrambi i lock,
   * anche se la conferma successiva è fallita. Un salvataggio già riconciliato non ha un nuovo PREPARED. */
  fun saveObserved(document: NotebookDocument, assets: Map<String, File>, onPrepared: (Long) -> Unit): NotebookDocument {
    var preparedNs: Long? = null
    try {
      return saveTracking(document, assets) { step ->
        if (step == PublicationStep.PREPARED) preparedNs = System.nanoTime()
      }
    } finally {
      preparedNs?.let { runCatching { onPrepared(it) } }
    }
  }

  /** Aggancio sincrono per le prove di interruzione sotto lock: nessuna chiamata allo store. */
  internal fun saveTracking(
    document: NotebookDocument, assets: Map<String, File>, observe: (PublicationStep) -> Unit,
  ): NotebookDocument =
    DocumentLocks.hold(directory, listOf(document.info.id)) {
      synchronized(monitor) { saveLocked(document, assets, observe = observe) }
    }.also(::notifyChanged)

  /**
   * Q7 (`LEZIONE.md` §1) · Sposta una registrazione completa (parti audio, segnalibri e versioni trascrizione)
   * da [sourceId] a [targetId] in modo atomico e sicuro per D54:
   * - Blocca entrambe le note in ordine canonico (`DocumentLocks.hold`).
   * - Vieta spostamenti da nota D54 bloccata a nota non bloccata (mai declassare D54 in silenzio).
   * - Copia i blob audio disponibili, propaga eventuali `missingMedia` e rimuove dalla sorgente le sole
   *   ancore audio delle parti spostate (mai inventa timestamp sulla destinazione).
   * - Salva prima la destinazione e solo poi rimuove dalla sorgente così un guasto I/O non perde mai l'audio.
   */
  fun moveRecording(
    sourceId: String,
    targetId: String,
    recordingId: String,
    allowed: (NoteInfo) -> Boolean = { true },
  ): MovedRecording {
    require(sourceId != targetId && NotebookDocument.validId(sourceId) && NotebookDocument.validId(targetId))
    var savedTarget: NotebookDocument? = null
    var savedSource: NotebookDocument? = null
    var arrivedAs = ""
    DocumentLocks.hold(directory, listOf(sourceId, targetId)) {
      val (srcZip, dstZip, scratch) = synchronized(monitor) {
        resumeImport()
        // Both, before either is written: the recording would stay in one and in the other.
        val srcFile = writable(sourceId)
        val dstFile = writable(targetId)
        require(srcFile.isFile && dstFile.isFile) { "Nota sorgente o destinazione assente" }
        val sZip = ZipFile(srcFile)
        val dZip = try {
          ZipFile(dstFile)
        } catch (error: Throwable) {
          sZip.close()
          throw error
        }
        val tmpDir = try {
          Files.createTempDirectory(directory.toPath(), ".move-rec-").toFile().canonicalFile.also {
            activeScratch.add(it)
          }
        } catch (error: Throwable) {
          dZip.close()
          sZip.close()
          throw error
        }
        Triple(sZip, dZip, tmpDir)
      }
      val extracted = linkedMapOf<String, File>()
      try {
        // H3 · Lettura documenti ed estrazione audio avvengono FUORI da `monitor` (sotto `DocumentLocks` sui due ID).
        val srcNote: NotebookDocument
        val dstNote: NotebookDocument
        val recording: Recording
        val missingForMoved = hashSetOf<String>()
        val there: Recording?
        val arrived: Boolean
        srcZip.use { sZip ->
          dstZip.use { dZip ->
            srcNote = NotebookArchive.read(sZip, NotebookArchive.Profile.PRIVATE, verifyAssets = false).single()
            dstNote = NotebookArchive.read(dZip, NotebookArchive.Profile.PRIVATE, verifyAssets = false).single()
            require(srcNote.info.id == sourceId && dstNote.info.id == targetId) { "Identità archivio incoerente" }
            if (srcNote.info.trashedAt != null || dstNote.info.trashedAt != null) {
              throw IllegalStateException("Impossibile spostare registrazioni da o verso il cestino")
            }
            if (srcNote.draft != null || dstNote.draft != null) {
              throw IllegalStateException("Registrazione in corso")
            }
            if (!allowed(srcNote.info) || !allowed(dstNote.info)) {
              throw SecurityException("Nota non accessibile")
            }
            if (srcNote.info.locked && !dstNote.info.locked) {
              throw SecurityException("Impossibile spostare una registrazione da una nota bloccata a una non protetta")
            }
            recording = srcNote.recordings.firstOrNull { it.id == recordingId }
              ?: throw NoSuchElementException("Registrazione non trovata")
            if (recording.deferred.isNotEmpty()) {
              throw IllegalStateException("Trascrizione in corso sulla registrazione")
            }
            there = dstNote.recordings.firstOrNull { it.id == movedRecordingId(sourceId, recordingId, targetId) }
            // Another try has brought it there already: it only has to leave from here.
            arrived = there != null && there.parts.map { it.asset } == recording.parts.map { it.asset } && recording.parts.all { part ->
              val sha = part.asset.sha256
              sha in srcNote.missingMedia || sha !in dstNote.missingMedia && dZip.getEntry(NotebookArchive.blob(sha)) != null
            }
            for (part in recording.parts) {
              if (arrived) break
              val sha = part.asset.sha256
              if (sha in srcNote.missingMedia) {
                missingForMoved += sha
                continue
              }
              if (sha in extracted) continue
              val tmp = File(scratch, "$sha.bin")
              // H3 / L5 · Estrazione single-pass con verifica lunghezza + CRC + SHA-256; mai mascherare corruzione sorgente.
              tmp.outputStream().use { out -> NotebookArchive.copyAsset(sZip, part.asset, out) }
              extracted[sha] = tmp
            }
          }
        }

        // Rimappa gli ID di registrazione/parti/segnalibri/versioni per evitare qualsiasi collisione nella destinazione.
        val oldPartIds = recording.parts.mapTo(hashSetOf()) { it.id }
        val movedAudioDigests = recording.parts.mapTo(hashSetOf()) { it.asset.sha256 }
        val partIdMap = recording.parts.associate { it.id to newId() }
        val newParts = recording.parts.map { it.copy(id = partIdMap.getValue(it.id)) }
        val newBookmarks = recording.bookmarks.map { bm ->
          bm.copy(
            id = newId(),
            audio = bm.audio.copy(partId = partIdMap.getValue(bm.audio.partId)),
          )
        }
        val versionIdMap = recording.versions.associate { it.id to newId() }
        val newVersions = recording.versions.map { ver ->
          ver.copy(
            id = versionIdMap.getValue(ver.id),
            anchors = ver.anchors.map { a ->
              a.copy(audio = a.audio.copy(partId = partIdMap.getValue(a.audio.partId)))
            },
            voices = ver.voices.map { v ->
              v.copy(partId = partIdMap.getValue(v.partId))
            },
          )
        }
        val movedRecording = recording.copy(
          id = if (there == null) movedRecordingId(sourceId, recordingId, targetId) else newId(),
          parts = newParts,
          bookmarks = newBookmarks,
          versions = newVersions,
          currentVersion = recording.currentVersion?.let(versionIdMap::get),
        )

        val now = System.currentTimeMillis()
        val targetPresentBefore = dstNote.assets().mapTo(hashSetOf()) { it.sha256 } - dstNote.missingMedia
        val stillMissingOnTarget = missingForMoved - targetPresentBefore
        // H1 · Sottrae `extracted.keys` da `dstNote.missingMedia` così l'audio presente localmente viene sempre scritto.
        val updatedTarget = dstNote.copy(
          info = dstNote.info.copy(updatedAt = now),
          recordings = dstNote.recordings + movedRecording,
          missingMedia = (dstNote.missingMedia - extracted.keys) + stillMissingOnTarget,
        )
        updatedTarget.validate()

        val remainingRecordings = srcNote.recordings.filterNot { it.id == recordingId }
        val remainingAudioDigests = remainingRecordings.flatMap { it.parts }.mapTo(hashSetOf()) { it.asset.sha256 }
        val cleanedSourcePages = srcNote.pages.map { page ->
          val cleanedAnchors = page.text.anchors.filterNot { it.audio.partId in oldPartIds }
          val cleanedStrokes = page.strokes.map { s ->
            if (s.audio?.partId in oldPartIds) s.copy(audio = null) else s
          }
          page.copy(text = page.text.copy(anchors = cleanedAnchors), strokes = cleanedStrokes)
        }
        // L4 · Rimuove da `srcNote.originals` eventuali asset audio del solo recording spostato non più referenziati.
        val cleanedOriginals = srcNote.originals.filterNot { orig ->
          orig.mime.startsWith("audio/") && orig.sha256 in movedAudioDigests && orig.sha256 !in remainingAudioDigests
        }
        val rawUpdatedSource = srcNote.copy(
          info = srcNote.info.copy(updatedAt = now),
          recordings = remainingRecordings,
          pages = cleanedSourcePages,
          originals = cleanedOriginals,
        )
        val remainingDigests = rawUpdatedSource.assets().mapTo(hashSetOf()) { it.sha256 }
        val updatedSource = rawUpdatedSource.copy(
          missingMedia = rawUpdatedSource.missingMedia.intersect(remainingDigests),
        )
        updatedSource.validate()

        // Riacquisisce `monitor` solo per il commit atomico (destinazione prima, poi sorgente).
        synchronized(monitor) {
          writable(sourceId)
          if (arrived) {
            check(allowed(dstNote.info)) { "Nota non accessibile" }
          } else {
            savedTarget = saveLocked(updatedTarget, extracted, allowed = allowed)
            // They are in the note now: on a disk which is nearly full the other one needs their room to be written.
            extracted.values.forEach { it.delete() }
          }
          try {
            savedSource = saveLocked(updatedSource, emptyMap(), allowed = allowed)
          } catch (failure: Exception) {
            throw RecordingInBoth(failure)
          }
          if (arrived) savedTarget = dstNote
          arrivedAs = if (arrived) there!!.id else movedRecording.id
        }
      } finally {
        scratch.deleteRecursively()
        synchronized(monitor) { activeScratch.remove(scratch) }
        // Notifica fuori da `monitor` anche in caso di commit parziale della sola destinazione.
        savedTarget?.let(::notifyChanged)
        savedSource?.let(::notifyChanged)
      }
    }
    return MovedRecording(requireNotNull(savedSource), requireNotNull(savedTarget), arrivedAs)
  }

  /**
   * The pages [pageIds] of a note as it is on the disk, copied in their order at the end of [targetId], or into a new note with the
   * card [fresh]. The source is not touched, and it has to be still at [revision], the one which was seen. [voices]: the recordings to
   * which these pages lead go with them. Without, what was written while listening loses its link: the voice stays where it is.
   */
  fun copyPages(
    sourceId: String, revision: Long, pageIds: Set<String>, targetId: String, fresh: NoteInfo? = null,
    voices: Boolean = false, allowed: (NoteInfo) -> Boolean = { true },
  ): NotebookDocument {
    require(sourceId != targetId && NotebookDocument.validId(sourceId) && NotebookDocument.validId(targetId))
    require(pageIds.isNotEmpty() && (fresh == null || fresh.id == targetId))
    return DocumentLocks.hold(directory, listOf(sourceId, targetId)) {
      val opened = mutableListOf<ZipFile>()
      val scratch = synchronized(monitor) {
        resumeImport()
        val from = source(sourceId)
        val to = writable(targetId)
        require(from.isFile && to.isFile == (fresh == null)) { "The note is not there" }
        try {
          opened += ZipFile(from)
          if (fresh == null) opened += ZipFile(to)
          Files.createTempDirectory(directory.toPath(), ".move-rec-").toFile().canonicalFile.also { activeScratch.add(it) }
        } catch (error: Throwable) {
          opened.forEach { it.close() }
          throw error
        }
      }
      try {
        val extracted = linkedMapOf<String, File>()
        val updated = try {
          val zip = opened.first()
          val from = NotebookArchive.read(zip, NotebookArchive.Profile.PRIVATE, verifyAssets = false).single()
          val to = opened.getOrNull(1)?.let { NotebookArchive.read(it, NotebookArchive.Profile.PRIVATE, verifyAssets = false).single() }
          val card = to?.info ?: fresh!!
          require(from.info.id == sourceId && card.id == targetId)
          if (from.revision != revision) throw StaleRevision()
          check(from.info.trashedAt == null && card.trashedAt == null)
          if (to?.draft != null) throw RecordingToRecover(card)
          if (!allowed(from.info) || !allowed(card) || from.info.locked && !card.locked) throw SecurityException("Note not available")
          val chosen = from.pages.filter { it.id in pageIds }
          val along = if (voices) from.voicesOf(chosen, to?.recordings.orEmpty()) else null
          val pages = chosen.duplicated(among = from.pages, along?.names.orEmpty())
          require(pages.size == pageIds.size) { "A page is not there any more" }
          if ((to?.pages?.size ?: 0) + pages.size > NotebookDocument.MAX_PAGES) throw TooManyPages()
          val present = to?.let { note -> note.assets().mapTo(hashSetOf()) { it.sha256 } - note.missingMedia }.orEmpty()
          val waiting = hashSetOf<String>()
          val media = (pages.media() + along?.files.orEmpty()).distinctBy { it.sha256 }
          val (there, needed) = media.partition { it.sha256 in present }
          // They are used as they are: spoilt over there, they would spoil the page which arrives.
          for (asset in there) NotebookArchive.copyAsset(opened[1], asset, nowhere())
          for (asset in needed) extractMedia(zip, from, asset, scratch, extracted, waiting)
          val now = System.currentTimeMillis()
          (to?.copy(info = card.copy(updatedAt = now), paginated = true, pages = to.pages + pages,
            recordings = along?.recordings ?: to.recordings, missingMedia = to.missingMedia - extracted.keys + waiting)
            ?: NotebookDocument(info = card, paginated = true, pages = pages, recordings = along?.recordings.orEmpty(), missingMedia = waiting)).also { it.validate() }
        } finally { opened.forEach { it.close() } }
        synchronized(monitor) { saveLocked(updated, extracted, allowed = allowed) }
      } finally {
        scratch.deleteRecursively()
        synchronized(monitor) { activeScratch.remove(scratch) }
      }
    }.also(::notifyChanged)
  }

  /**
   * A new note with all the pages of [sources], one after the other, each still at the revision which was seen. They stay as they are,
   * with their voices.
   */
  fun joinNotes(
    sources: List<Pair<String, Long>>, fresh: NoteInfo, allowed: (NoteInfo) -> Boolean = { true },
  ): NotebookDocument {
    val ids = sources.map { it.first }
    require(ids.size >= 2 && ids.distinct().size == ids.size && fresh.id !in ids)
    require((ids + fresh.id).all(NotebookDocument::validId))
    return DocumentLocks.hold(directory, ids + fresh.id) {
      val scratch = synchronized(monitor) {
        resumeImport()
        require(!writable(fresh.id).exists())
        Files.createTempDirectory(directory.toPath(), ".move-rec-").toFile().canonicalFile.also { activeScratch.add(it) }
      }
      try {
        val extracted = linkedMapOf<String, File>()
        val waiting = hashSetOf<String>()
        val pages = mutableListOf<NotePage>()
        // Their pages are in memory together, and together they have to stay under the limits of one note. What is only read, as
        // the history of a transcription, has the limit of its own note.
        val budget = NotebookArchive.ReadBudget()
        var words = 0L
        // Where something is, also if no page shows it any more: another note can be waiting for it.
        val kept = hashMapOf<String, Pair<String, Asset>>()
        for ((id, revision) in sources) synchronized(monitor) { ZipFile(source(id)) }.use { zip ->
          val from = NotebookArchive.read(zip, NotebookArchive.Profile.PRIVATE, verifyAssets = false, budget).single()
          require(from.info.id == id)
          if (from.revision != revision) throw StaleRevision()
          check(from.info.trashedAt == null)
          if (!allowed(from.info) || from.info.locked && !fresh.locked) throw SecurityException("Note not available")
          if (pages.size + from.pages.size > NotebookDocument.MAX_PAGES) throw TooManyPages()
          budget.metadata = 0L
          words += from.pages.sumOf { page -> page.text.value.length + page.text.tables.sumOf { table -> table.rows.sumOf { row -> row.sumOf { it.length } } } }
          require(words <= NotebookArchive.MAX_METADATA) { "Notebook metadata limit" }
          for (asset in from.pages.media()) extractMedia(zip, from, asset, scratch, extracted, waiting)
          for (asset in from.assets()) if (asset.sha256 !in from.missingMedia) kept.putIfAbsent(asset.sha256, id to asset)
          pages += from.pages.duplicated()
        }
        for (sha in waiting - extracted.keys) kept[sha]?.let { (id, asset) ->
          val copy = File(scratch, "$sha.bin")
          synchronized(monitor) { ZipFile(source(id)) }.use { zip -> copy.outputStream().use { NotebookArchive.copyAsset(zip, asset, it) } }
          extracted[sha] = copy
        }
        if (!allowed(fresh)) throw SecurityException("Note not available")
        val joined = NotebookDocument(info = fresh, paginated = true, pages = pages, missingMedia = waiting - extracted.keys)
        joined.validate()
        synchronized(monitor) { saveLocked(joined, extracted, allowed = allowed) }
      } finally {
        scratch.deleteRecursively()
        synchronized(monitor) { activeScratch.remove(scratch) }
      }
    }.also(::notifyChanged)
  }

  private fun List<NotePage>.media(): List<Asset> =
    flatMap { page -> page.images.map { it.asset } + listOfNotNull(page.pdf?.asset) }.distinctBy { it.sha256 }

  /** Into [extracted] what the file has, into [waiting] what the note knows that it does not have. */
  private fun extractMedia(
    zip: ZipFile, from: NotebookDocument, asset: Asset, scratch: File, extracted: MutableMap<String, File>, waiting: MutableSet<String>,
  ) {
    val sha = asset.sha256
    if (sha in extracted) return
    if (sha in from.missingMedia) { waiting += sha; return }
    extracted[sha] = File(scratch, "$sha.bin").also { copy -> copy.outputStream().use { NotebookArchive.copyAsset(zip, asset, it) } }
  }

  /** To read all of something, and only know that it is sound. */
  private fun nowhere() = object : OutputStream() {
    override fun write(b: Int) = Unit
    override fun write(b: ByteArray, off: Int, len: Int) = Unit
  }

  /** Q6 · Estrae un asset originale privato (es. `.sdocx` per «Riprova conversione») in [targetFile] verificandone il digest. */
  fun extractOriginalAsset(
    noteId: String,
    asset: Asset,
    targetFile: File,
    allowed: (NoteInfo) -> Boolean = { true },
  ) {
    require(NotebookDocument.validId(noteId))
    require(asset.sha256.length == 64 && asset.sha256.all { it in '0'..'9' || it in 'a'..'f' })
    require(!Files.isSymbolicLink(targetFile.toPath()))
    val storeCanonical = directory.canonicalFile.toPath()
    val targetCanonical = targetFile.canonicalFile.toPath()
    require(!targetCanonical.startsWith(storeCanonical)) { "Destinazione non valida dentro la directory dello store" }

    DocumentLocks.hold(directory, listOf(noteId)) {
      val zip = synchronized(monitor) {
        resumeImport()
        val file = source(noteId)
        require(file.isFile)
        ZipFile(file)
      }
      zip.use { archive ->
        val entry = NotebookArchive.privateIndexEntry(archive)
        if (!entry.supported) throw UnsupportedDocument(entry.info, entry.containerVersion)
        require(entry.info.id == noteId) { "Identità archivio incoerente" }
        if (entry.info.trashedAt != null || !allowed(entry.info)) throw SecurityException("Note unavailable")
        val note = NotebookArchive.read(archive, NotebookArchive.Profile.PRIVATE, verifyAssets = false).single()
        require(asset in note.originals && asset.sha256 !in note.missingMedia) {
          "Asset originale non appartenente alla nota o non disponibile"
        }
        try {
          targetFile.outputStream().use { out -> NotebookArchive.copyAsset(archive, asset, out) }
        } catch (error: Throwable) {
          targetFile.delete()
          throw error
        }
      }
    }
  }

  /** The incoming operation becomes durable with its PN. Later local edits preserve the
   * receipt, including edits made before the replica journal can acknowledge the operation. */
  internal fun receiveRevision(
    document: NotebookDocument,
    receipt: String,
    allowed: (NoteInfo) -> Boolean,
  ): NotebookDocument = DocumentLocks.hold(directory, listOf(document.info.id)) {
    require(document.draft == null)
    synchronized(monitor) { saveLocked(document, emptyMap(), receipt, allowed) }
  }.also(::notifyChanged)

  private fun notifyChanged(stored: NotebookDocument) {
    runCatching { onNoteChanged?.invoke(stored) }
  }

  private fun saveLocked(
    document: NotebookDocument, assets: Map<String, File>, arrival: String? = null,
    allowed: (NoteInfo) -> Boolean = { true }, result: String? = null,
    observe: (PublicationStep) -> Unit = {},
    expected: InkJournal.Index? = null, retry: InkJournal.Index? = null,
    candidate: ((InkJournal.Index) -> Unit)? = null, recoveringInk: Boolean = false,
  ): NotebookDocument {
      val transcriptionReady = resumePublications()
      val target = writable(document.info.id)
      var hadDraft = false
      var lastReceipt: String? = null
      var identity: String? = null
      val current = if (target.exists()) ZipFile(target).use { zip ->
        if (!transcriptionReady && NotebookArchive.publicationMarker(zip) != null) {
          throw IOException("Unconfirmed transcription order")
        }
        val entry = NotebookArchive.privateIndexEntry(zip, onReceipt = { lastReceipt = it },
          onDraft = { hadDraft = true }, onIdentity = if (candidate == null) null else { hash -> identity = hash })
        // NUCLEO §5.1 · Non sovrascrivere MAI un documento di tipo o versione più nuovi di questa app.
        if (!entry.supported) throw UnsupportedDocument(entry.info, entry.containerVersion)
        if (expected != null && entry.revision == expected.revision && identity != expected.sha256) throw StaleRevision()
        entry.info to entry.revision
      } else null
      if (current != null && current.first.id != document.info.id) throw StaleRevision()
      // A voice waits too: entering first would leave the ink without the generation it was written on.
      if (!recoveringInk && current != null && current.first.allowsInkRecovery() &&
        waitingForInk(document.info.id)) throw InkRecoveryPending()
      if (arrival != null && hadDraft) throw StaleRevision()
      if (result != null) require(transcriptionReady && !hadDraft && document.draft == null && current != null)
      fun checkAccess() {
        if (!allowed(document.info) || current != null && !allowed(current.first))
          throw SecurityException("Replica unavailable")
      }
      checkAccess()
      val next = document.copy(revision = Math.addExact(document.revision, 1L))
      if (next.info.locked || current?.first?.locked == true) InkMemory.revoke(next.info.id)
      if (document.revision != (current?.second ?: 0L)) {
        if (next.revision == current?.second && (arrival == null || lastReceipt == arrival)) {
          if (candidate != null && (retry?.revision != next.revision || retry.sha256 != identity)) throw StaleRevision()
          val installed = load(next.info.id)
          if (installed == next) {
            syncDirectory()
            return installed
          }
        }
        throw StaleRevision()
      }
      val marker = result ?: if (transcriptions != null && hadDraft && next.draft == null) {
        check(transcriptionReady) { "Transcription queue unavailable" }
        load(document.info.id).draft?.let { transcriptions.completedRecording(next, it) }
      } else null
      fun planWith(boundaries: Map<String, NotebookArchive.Block>) =
        NotebookArchive.Plan(listOf(next), NotebookArchive.Profile.PRIVATE, boundaries, marker,
          received = arrival ?: lastReceipt)
      val reuse = if (!recoveringInk && expected != null && next.canJournalInk()) {
        inkMemory.Write(next.info.id, expected)
      } else null
      val direct = lastBlocks.get()
      val prior = reuse?.blocks ?: direct.orEmpty()
      val plan = try {
        planWith(prior)
      } catch (limit: NotebookArchive.MetadataCapacity) {
        // Old ink boundaries can require more digests than a fresh plan, for
        // instance after retaining only one stroke per block. Repack once.
        if (prior.isEmpty()) throw limit
        planWith(emptyMap())
      }
      val keep = if (current == null) emptySet() else ZipFile(target).use(plan::retained)
      checkAccess()
      if (candidate != null) candidate(InkJournal.Index(next.revision, plan.privateIndexIdentity()))
      checkAccess()
      DocumentLocks.changing(directory, next.info.id)
      val incoming = assets.filterKeys { NotebookArchive.blob(it) !in keep }.values.sumOf { it.length() }
      publish(target, next, plan, keep, ::checkAccess, observe, incoming) { asset ->
        requireNotNull(assets[asset.sha256]).inputStream()
      }
      if (direct != null) {
        val hints = if (next.canJournalInk()) inkMemory.writeHints(plan.blocks.values) else emptyMap()
        lastBlocks.compareAndSet(direct, hints)
      } else if (reuse != null) reuse.finish(next, plan.blocks)
      else InkMemory.revoke(next.info.id)
      if (marker != null && result == null) transcriptions!!.confirm(marker, listOf(next))
      return next
    }

  fun export(
    ids: List<String>,
    target: File,
    audio: AudioProjection? = null,
    pdf: PdfProjection? = null,
    allowed: (NoteInfo) -> Boolean = { true },
    images: ImageProjection? = null,
  ) {
    require(ids.size in 1..NotebookArchive.MAX_NOTES && ids.distinct().size == ids.size)
    require(!target.canonicalFile.toPath().startsWith(directory.canonicalFile.toPath()))
    val scratch = synchronized(monitor) {
      resumeImport()
      Files.createTempDirectory(directory.toPath(), ".export-").toFile().canonicalFile.also { activeScratch.add(it) }
    }
    try {
      val projection = CurrentCopy(scratch, audio, pdf, images) { id, asset, out -> copyAsset(id, asset, out) }
      val revisions = mutableMapOf<String, Long>()
      val budget = NotebookArchive.ReadBudget()
      val projected = ids.map { id ->
        val note = synchronized(monitor) { ZipFile(source(id)) }.use {
          NotebookArchive.read(it, NotebookArchive.Profile.PRIVATE, verifyAssets = false, budget).single()
        }
        require(note.info.id == id)
        if (!allowed(note.info)) throw SecurityException("Export unavailable")
        revisions[id] = note.revision
        projection.prepare(note)
      }
      val plan = NotebookArchive.Plan(projected, NotebookArchive.Profile.CURRENT)
      val prepared = File.createTempFile("pn-export-", ".partial", target.absoluteFile.parentFile)
      try {
        FileOutputStream(prepared).use { output ->
          ZipOutputStream(output.buffered(65536)).use { zip ->
            plan.write(zip, emptySet(), projection::open)
            zip.finish()
            zip.flush()
            output.fd.sync()
          }
        }
        NotebookArchive.readCurrent(prepared)
        synchronized(monitor) {
          for ((id, revision) in revisions) {
            val (info, currentRev) = ZipFile(source(id)).use { NotebookArchive.privateIndex(it) }
            if (!allowed(info)) throw SecurityException("Export unavailable")
            if (currentRev != revision) throw StaleRevision()
          }
          Files.move(prepared.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        }
      } finally {
        prepared.delete()
      }
    } finally {
      scratch.deleteRecursively()
      synchronized(monitor) { activeScratch.remove(scratch) }
    }
  }

  fun importCurrent(source: File, folderId: String = NoteInfo.ROOT): List<NotebookDocument> =
    PreparedCurrent.read(source).commit(this, folderId)

  /** Private conversion sources only. A cleaned PN has no source and never suppresses a real import. */
  fun samsungSources(candidates: Set<String>? = null): Set<String> = samsungSources(candidates) {}

  private fun samsungSources(candidates: Set<String>?, checkCancelled: () -> Unit): Set<String> = synchronized(monitor) {
    val catalog = catalog(checkCancelled)
    var uncertain = catalog.unreadable > 0
    val found = buildSet {
      for (info in catalog.notes) {
        checkCancelled()
        if (info.conversion == null || info.id in catalog.unsupported || !DocumentKind.isSupported(info.kind)) continue
        try {
          ZipFile(source(info.id)).use { zip ->
            for (original in NotebookArchive.samsungSources(zip, info.id, checkCancelled)) {
              if (original.sha256 in this || candidates != null && original.sha256 !in candidates) continue
              if (candidates != null) NotebookArchive.copyAsset(zip, original, null, checkCancelled)
              add(original.sha256)
            }
          }
        } catch (_: IOException) {
          uncertain = true
        } catch (_: IllegalArgumentException) {
          uncertain = true
        }
        if (candidates != null && size == candidates.size) break
      }
    }
    if (uncertain && (candidates == null || found.isEmpty())) throw SamsungCheckUnavailable()
    found
  }

  fun importSamsung(
    note: NotebookDocument,
    folderId: String,
    transcribe: Boolean = false,
    consentPath: TranscriptionPreferences? = null,
    allowUnverifiedCopy: Boolean = false,
    open: (Asset) -> InputStream,
  ): NotebookDocument = synchronized(monitor) {
    require(note.info.conversion != null)
    val original = note.originals.single { it.mime == "application/sdocx" }
    require(original.sha256 !in note.missingMedia)
    try {
      if (samsungSources(setOf(original.sha256)).isNotEmpty()) throw SamsungAlreadyImported()
    } catch (unknown: SamsungCheckUnavailable) {
      if (!allowUnverifiedCopy) throw unknown
    }
    importCopiesLocked(listOf(note), folderId, transcribe, consentPath, open = open).single()
  }.also(::notifyChanged)

  /** The returned handle pins the same ZIP bytes even if an atomic replacement follows. */
  internal fun samsungSnapshot(info: NoteInfo, revision: Long, allowed: (NoteInfo) -> Boolean): ZipFile =
    synchronized(monitor) {
      resumeImport()
      val zip = ZipFile(source(info.id))
      try {
        val entry = NotebookArchive.privateIndexEntry(zip)
        val current = entry.info
        val actual = entry.revision
        if (revision != actual || current != info) throw StaleRevision()
        // H5 · Una nota bloccata (D54) non può mai essere confrontata o aggiornata da un .sdocx senza sblocco.
        if (current.trashedAt != null || current.locked || !allowed(current)) throw SecurityException()
        if (!entry.supported) throw UnsupportedDocument(entry.info, entry.containerVersion)
        zip
      } catch (failure: Throwable) {
        zip.close()
        throw failure
      }
    }

  internal fun stageSamsungUpdate(
    batch: NotebookBatch, note: NotebookDocument, check: () -> Unit, open: (Asset) -> InputStream,
  ) {
    val plan = NotebookArchive.Plan(listOf(note), NotebookArchive.Profile.PRIVATE)
    val target = File(batch.location, "${note.info.id}.pn")
    require(!target.exists() && batch.location.parentFile == directory.canonicalFile)
    publish(target, note, plan, emptySet(), check, open = open)
  }

  internal fun publishSamsungUpdate(
    batch: NotebookBatch, note: NotebookDocument, checkCancelled: () -> Unit, beforeCommit: () -> Unit,
  ) = publishBatch(batch.location, mapOf(note.info.id to note.revision), false, null, checkCancelled, beforeCommit)

  fun beginBatch(): NotebookBatch = synchronized(monitor) {
    val temp = Files.createTempDirectory(directory.toPath(), ".import-").toFile().canonicalFile
    activeScratch.add(temp)
    NotebookBatch(temp, { expected, transcribe, consentPath, checkCancelled ->
      publishBatch(temp, expected, transcribe, consentPath, checkCancelled)
    }, {
      try {
        temp.deleteRecursively()
      } finally {
        synchronized(monitor) { activeScratch.remove(temp) }
      }
    })
  }

  private fun publishBatch(
    staging: File,
    expected: Map<String, Long>,
    transcribe: Boolean,
    consentPath: TranscriptionPreferences?,
    checkCancelled: () -> Unit,
    beforeCommit: () -> Unit = {},
  ) {
    require(expected.size in 1..NotebookArchive.MAX_NOTES && expected.keys.all(NotebookDocument::validId))
    val files = expected.keys.associateWith { File(staging, "$it.pn") }
    val verify = {
      require(requireNotNull(staging.listFiles()).toSet() == files.values.toSet())
      for ((id, file) in files) {
        require(file.isFile && !Files.isSymbolicLink(file.toPath()))
        if (ZipFile(file).use { NotebookArchive.privateIndex(it).second } != expected[id]) throw StaleRevision()
      }
    }
    synchronized(monitor) {
      check(staging in activeScratch)
      verify()
    }
    // Load only one sheet at a time. The review holds identities and counts, never all the ink.
    val speech = mutableListOf<NotebookDocument>()
    val samsung = mutableSetOf<String>()
    val rewrite = mutableSetOf<String>()
    val revisions = mutableMapOf<String, Long>()
    for ((id, file) in files) {
      checkCancelled()
      val note = ZipFile(file).use { zip ->
        if (NotebookArchive.publicationMarker(zip) != null) rewrite.add(id)
        NotebookArchive.read(zip, NotebookArchive.Profile.PRIVATE, verifyAssets = true, checkCancelled = checkCancelled).single()
      }
      require(note.info.id == id && note.info.trashedAt == null && note.draft == null && note.missingMedia.isEmpty())
      if (note.info.conversion != null) {
        val source = note.originals.singleOrNull { it.mime == "application/sdocx" }
        if (source != null && !samsung.add(source.sha256)) throw SamsungAlreadyImported()
      }
      revisions[id] = note.revision
      if (transcribe && note.recordings.isNotEmpty()) {
        speech.add(note.orderReferences())
      }
    }
    if (revisions != expected) throw StaleRevision()
    synchronized(monitor) {
      val ready = resumePublications()
      verify()
      if (samsung.isNotEmpty() && samsungSources(samsung, checkCancelled).isNotEmpty()) throw SamsungAlreadyImported()
      require(files.keys.none { File(directory, "$it.pn").exists() || File(directory, "$it.pn.pending").exists() })
      checkCancelled()
      val marker = if (transcribe) {
        check(ready)
        checkNotNull(transcriptions).imported(speech, consentPath)
      } else null
      if (marker != null) speech.mapTo(rewrite) { it.info.id }
      for (id in rewrite) {
        checkCancelled()
        val file = files.getValue(id)
        val note = ZipFile(file).use { NotebookArchive.read(it, NotebookArchive.Profile.PRIVATE, false).single() }
        val plan = NotebookArchive.Plan(listOf(note), NotebookArchive.Profile.PRIVATE, publication = marker)
        val keep = ZipFile(file).use(plan::retained)
        publish(file, note, plan, keep) { error("Unstaged import asset") }
      }
      checkCancelled()
      if (transcribe) transcriptions!!.checkRoute(consentPath)
      beforeCommit()
      publishGroup(staging, expected)
      confirmImportOrder(marker, speech)
    }
    runCatching { onBatchPublished?.invoke(expected.keys.toSet()) }
  }

  fun importCopies(
    notes: List<NotebookDocument>,
    folderId: String,
    transcribe: Boolean = false,
    consentPath: TranscriptionPreferences? = null,
    checkCancelled: () -> Unit = {},
    open: (Asset) -> InputStream,
  ): List<NotebookDocument> = synchronized(monitor) {
    importCopiesLocked(notes, folderId, transcribe, consentPath, checkCancelled, open)
  }.also { list -> list.forEach(::notifyChanged) }

  private fun importCopiesLocked(
    notes: List<NotebookDocument>,
    folderId: String,
    transcribe: Boolean = false,
    consentPath: TranscriptionPreferences? = null,
    checkCancelled: () -> Unit = {},
    open: (Asset) -> InputStream,
  ): List<NotebookDocument> {
    val transcriptionReady = resumePublications()
    check(!transcribe || transcriptionReady)
    require(notes.size in 1..NotebookArchive.MAX_NOTES)
    require(notes.none { it.draft != null }) { "A microphone reservation cannot be imported" }
    require(NotebookDocument.validId(folderId))
    val staging = Files.createTempDirectory(directory.toPath(), ".import-").toFile()
    try {
      val imported = notes.map { note ->
        // A new document must never claim a transcription intended for another copy.
        note.copy(info = note.info.copy(id = newId(), folderId = folderId), revision = 1,
          recordings = note.recordings.map { it.copy(id = newId()) })
      }
      val marker = if (transcribe) checkNotNull(transcriptions).imported(imported, consentPath) else null
      for (copy in imported) {
        checkCancelled()
        val plan = NotebookArchive.Plan(listOf(copy), NotebookArchive.Profile.PRIVATE, publication = marker)
        publish(File(staging, "${copy.info.id}.pn"), copy, plan, emptySet(), open = open)
      }
      if (transcribe) transcriptions!!.checkRoute(consentPath)
      // All of them are written, and none is in the library yet.
      checkCancelled()
      publishGroup(staging, imported.associate { it.info.id to it.revision })
      confirmImportOrder(marker, imported)
      return imported
    } finally {
      staging.deleteRecursively()
    }
  }

  private fun confirmImportOrder(marker: String?, notes: List<NotebookDocument>) {
    if (marker == null) return
    try {
      transcriptions!!.confirm(marker, notes)
    } catch (failure: UnconfirmedPublication) {
      val recovered = try {
        resumePublications()
      } catch (second: Exception) {
        failure.addSuppressed(second)
        false
      }
      if (!recovered) throw ImportAwaitingConfirmation(failure)
    }
  }

  private fun publishGroup(staging: File, expected: Map<String, Long>) {
    Files.move(staging.toPath(), pendingImport.toPath(), ATOMIC_MOVE)
    try {
      afterImportMove()
      syncDirectory()
      resumeImport()
    } catch (error: Exception) {
      // The entire group is already prepared. Reconcile those identities first.
      try {
        syncDirectory()
        resumeImport()
        require(revisions(expected.keys.toList()) == expected)
      } catch (recheck: Exception) {
        error.addSuppressed(recheck)
        throw ImportAwaitingConfirmation(error)
      }
    }
  }

  private fun publish(
    file: File,
    note: NotebookDocument,
    plan: NotebookArchive.Plan,
    keep: Set<String>,
    checkAccess: () -> Unit = {},
    observe: (PublicationStep) -> Unit = {},
    incoming: Long = 0L,
    open: (Asset) -> InputStream,
  ) {
    PrivateZip(file) { step ->
      observe(step)
      if (step == PublicationStep.STAGED) checkAccess()
    }.publish(keep, incoming = incoming, verify = { published ->
      ZipFile(published).use { zip ->
        val (info, revision) = NotebookArchive.privateIndex(zip, onReceipt = { require(it == plan.received) })
        require(info == note.info && revision == note.revision)
        require(NotebookArchive.publicationMarker(zip) == plan.publication)
        checkAccess()
      }
    }) { zip -> plan.write(zip, keep, open) }
    note.privateIndexSha256 = plan.privateIndexIdentity()
  }

  private val pendingImport get() = File(directory, ".ready")

  private fun resumePublications(): Boolean {
    resumeImport()
    val work = transcriptions ?: return true
    try {
      work.recover { id ->
        val snapshot = source(id)
        if (!snapshot.exists()) return@recover null
        ZipFile(snapshot).use { zip ->
          val entry = NotebookArchive.privateIndexEntry(zip)
          if (!entry.supported) return@recover null
          val info = entry.info
          require(info.id == id)
          if (!work.permits(info)) return@recover null
          val marker = NotebookArchive.publicationMarker(zip)
          // Only a result marker needs the actual text for the one-way comparison.
          val checked = if (marker?.startsWith(RESULT_PREFIX) == true) {
            val note = NotebookArchive.read(zip, NotebookArchive.Profile.PRIVATE, verifyAssets = false).single()
            note.copy(pages = listOf(NotePage()), originals = emptyList())
          } else NotebookArchive.orderSummary(zip, id, includeWhileRecording = true, work::permits)
          checked to marker
        }
      }
      return true
    } catch (_: IOException) {
      return false
    } catch (_: IllegalArgumentException) {
      return false
    } catch (_: ConcurrentModificationException) {
      return false
    } catch (_: SecurityException) {
      return false
    }
  }

  /** Lotto E · Restituisce la dimensione attuale in byte del file `.pn` su disco (0 se assente). */
  fun fileSize(id: String): Long = synchronized(monitor) {
    resumeImport()
    source(id).takeIf { it.isFile }?.length() ?: 0L
  }

  /**
   * Lotto BH · Restituisce true se per [id] c'è qualcosa su disco, anche vuoto o danneggiato. Non tenta la ripresa: i resti
   * di un salvataggio interrotto (`.pending`, `.rollback`) che non tornano con la nota la fanno fallire, e occupano il nome.
   */
  fun hasStoredFile(id: String): Boolean = synchronized(monitor) {
    require(NotebookDocument.validId(id))
    resumeImport()
    listOf("", ".pending", ".rollback").any { File(directory, "$id.pn$it").exists() }
  }

  /**
   * Lotto E (`ESPERIENZA.md` §1) · Ispeziona peso e contatori di una nota.
   * Per D54, se `!allowed(info)` (sempre bloccante) oppure `info.locked == true && !includeProtectedContent`,
   * NON legge il corpo del documento e restituisce i soli metadati sicuri azzerando contatori e tag.
   */
  fun inspectDetails(
    id: String,
    includeProtectedContent: Boolean = false,
    allowed: (NoteInfo) -> Boolean = { true },
  ): NoteDetailsSummary? {
    if (!NotebookDocument.validId(id)) return null
    val pinned = synchronized(monitor) {
      resumeImport()
      val file = source(id)
      if (!file.isFile) return null
      val bytes = file.length()
      ZipFile(file) to bytes
    }
    val (zip, bytes) = pinned
    return zip.use { archive ->
      val entry = NotebookArchive.privateIndexEntry(archive)
      if (!entry.supported) return@use null
      if (!allowed(entry.info) || (entry.info.locked && !includeProtectedContent)) {
        return@use NoteDetailsSummary(
          info = entry.info.copy(tags = emptySet()),
          fileBytes = bytes,
          paginated = false,
          pageCount = 0,
          wordCount = 0,
          strokeCount = 0,
          tapeCount = 0,
          imageCount = 0,
          recordingCount = 0,
          recordingDurationMs = 0L,
          hasPdf = false,
          missingMediaCount = 0,
          contentProtected = true,
        )
      }
      val note = NotebookArchive.read(archive, NotebookArchive.Profile.PRIVATE, verifyAssets = false).single()
      var words = 0
      var strokes = 0
      var tapes = 0
      var images = 0
      var hasPdf = false
      for (page in note.pages) {
        words += countWords(page.text.value)
        strokes += page.strokes.size
        tapes += page.strokes.count { it.brush == Brush.TAPE }
        images += page.images.size
        if (page.pdf != null) hasPdf = true
      }
      val totalVoiceMs = note.recordings.sumOf { rec -> rec.parts.sumOf { it.effectiveDurationMs } }
      NoteDetailsSummary(
        info = note.info,
        fileBytes = bytes,
        paginated = note.paginated,
        pageCount = note.pages.size,
        wordCount = words,
        strokeCount = strokes,
        tapeCount = tapes,
        imageCount = images,
        recordingCount = note.recordings.size,
        recordingDurationMs = totalVoiceMs,
        hasPdf = hasPdf,
        missingMediaCount = note.missingMedia.size,
        contentProtected = false,
      )
    }
  }

  /**
   * Lotto E · Aggiunge e/o rimuove tag in lotto su più note non bloccate, consentite da [allowed] e fuori dal cestino (D54-safe).
   * Restituisce il numero di note effettivamente aggiornate.
   */
  fun batchUpdateTags(
    ids: Collection<String>,
    add: Collection<String> = emptyList(),
    remove: Collection<String> = emptyList(),
    failed: MutableCollection<String>? = null,
    allowed: (NoteInfo) -> Boolean = { true },
  ): Int {
    val cleanAdd = add.mapNotNull(::normalizeTagCandidate)
    val cleanRemove = remove.map { Normalizer.normalize(it.trim(), Normalizer.Form.NFC) }
      .filter { it.isNotEmpty() }
    if (ids.isEmpty() || (cleanAdd.isEmpty() && cleanRemove.isEmpty())) return 0
    val targetIds = ids.distinct().filter(NotebookDocument::validId)
    return targetIds.count { id ->
      retag(id, allowed, failed) { tags ->
        val next = tags.toMutableSet()
        next.removeAll { existing -> cleanRemove.any { sameTag(existing, it) } }
        for (candidate in cleanAdd) {
          if (next.size >= 256) break
          if (next.none { sameTag(it, candidate) }) next += candidate
        }
        next
      }
    }
  }

  private fun sameTag(existing: String, normalized: String) =
    Normalizer.normalize(existing.trim(), Normalizer.Form.NFC).equals(normalized, ignoreCase = true)

  /** One note at a time, and only its card: a course has hundreds of notes, and none of them has to be in memory. */
  private fun retag(
    id: String, allowed: (NoteInfo) -> Boolean,
    /** Takes the notes which could not be written: they are not the ones where there was nothing to change. */
    failed: MutableCollection<String>?, change: (Set<String>) -> Set<String>,
  ): Boolean = runCatching {
    updateInfo(id) { info ->
      if (info.locked || info.trashedAt != null || !allowed(info)) return@updateInfo null
      val tags = change(info.tags)
      if (tags == info.tags) null else info.copy(tags = tags, updatedAt = System.currentTimeMillis())
    }
  }.getOrElse {
    failed?.add(id)
    false
  }

  /**
   * Lotto E · Rinomina un tag su tutte le note attive non bloccate e consentite da [allowed] (D54-safe),
   * unificando duplicati case-insensitive.
   */
  fun renameTagGlobally(
    from: String,
    to: String,
    failed: MutableCollection<String>? = null,
    allowed: (NoteInfo) -> Boolean = { true },
  ): Int {
    val targetFrom = Normalizer.normalize(from.trim(), Normalizer.Form.NFC)
    val targetTo = normalizeTagCandidate(to) ?: return 0
    if (targetFrom.isEmpty() || targetFrom == targetTo) return 0
    val active = catalog().notes.filter { note ->
      !note.locked && note.trashedAt == null && allowed(note) && note.tags.any {
        Normalizer.normalize(it.trim(), Normalizer.Form.NFC).equals(targetFrom, ignoreCase = true)
      }
    }
    return active.count { info ->
      retag(info.id, allowed, failed) { tags ->
        val (matched, others) = tags.partition { sameTag(it, targetFrom) }
        val next = others.toCollection(LinkedHashSet())
        if (matched.isNotEmpty() && next.none { sameTag(it, targetTo) } && next.size < 256) next += targetTo
        next
      }
    }
  }

  /** Lotto E · Rimuove un tag da tutte le note attive non bloccate e consentite da [allowed] (D54-safe). */
  fun deleteTagGlobally(
    tag: String,
    failed: MutableCollection<String>? = null,
    allowed: (NoteInfo) -> Boolean = { true },
  ): Int {
    val norm = Normalizer.normalize(tag.trim(), Normalizer.Form.NFC)
    if (norm.isEmpty()) return 0
    val activeIds = catalog().notes.filter { note ->
      !note.locked && note.trashedAt == null && allowed(note) && note.tags.any {
        Normalizer.normalize(it.trim(), Normalizer.Form.NFC).equals(norm, ignoreCase = true)
      }
    }.map { it.id }
    return batchUpdateTags(activeIds, remove = listOf(norm), failed = failed, allowed = allowed)
  }

  /**
   * Lotto F · Ispeziona in sola lettura le statistiche su disco di una nota in conflitto (D54 fail-closed).
   * Pinna `ZipFile` sotto `monitor` e decodifica fuori da `monitor`; se `!allowed(info)` oppure bloccata senza sblocco,
   * NON legge il corpo del documento e azzera i conteggi sensibili.
   */
  fun inspectConflictDisk(
    id: String,
    includeProtectedContent: Boolean = false,
    allowed: (NoteInfo) -> Boolean = { true },
  ): ConflictSideStats? {
    if (!NotebookDocument.validId(id)) return null
    val pinned = synchronized(monitor) {
      resumeImport()
      val file = source(id)
      if (!file.isFile) return null
      ZipFile(file)
    }
    return pinned.use { archive ->
      val entry = NotebookArchive.privateIndexEntry(archive)
      if (!entry.supported) return@use null
      if (!allowed(entry.info) || (entry.info.locked && !includeProtectedContent)) {
        return@use ConflictSideStats(
          revision = entry.revision,
          paginated = false,
          pageCount = 0,
          wordCount = 0,
          strokeCount = 0,
          recordingCount = 0,
          updatedAt = entry.info.updatedAt,
          locked = entry.info.locked,
        )
      }
      val note = NotebookArchive.read(archive, NotebookArchive.Profile.PRIVATE, verifyAssets = false).single()
      note.toConflictSideStats()
    }
  }

  private fun normalizeTagCandidate(raw: String): String? {
    if (raw.any { it in "\r\n\u000B\u000C\u0085\u2028\u2029" }) return null
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || trimmed.length > 256 || !trimmed.isValidUtf16()) return null
    val normalized = Normalizer.normalize(trimmed, Normalizer.Form.NFC)
    return normalized.takeIf { it.isNotEmpty() && it.length <= 256 }
  }

  private fun countWords(text: String): Int {
    var words = 0
    var inWord = false
    for (ch in text) {
      if (ch == '\uFFFC') {
        inWord = false
      } else if (ch.isLetterOrDigit()) {
        if (!inWord) {
          words++
          inWord = true
        }
      } else {
        inWord = false
      }
    }
    return words
  }

  private fun resumeImport() {
    sweepScratch()
    val ready = pendingImport
    if (!ready.exists()) return
    for (staged in requireNotNull(ready.listFiles())) {
      require(staged.extension == "pn" && NotebookDocument.validId(staged.nameWithoutExtension))
      val target = File(directory, staged.name)
      require(!target.exists())
      Files.move(staged.toPath(), target.toPath(), ATOMIC_MOVE)
    }
    syncDirectory()
    Files.delete(ready.toPath())
    syncDirectory()
  }

  private fun syncDirectory() {
    FileChannel.open(directory.toPath(), READ).use { it.force(true) }
  }

  private fun source(id: String): File {
    require(NotebookDocument.validId(id))
    return File(directory, "$id.pn").also(::recoverDocument)
  }

  private fun isUnsupportedArchive(candidate: File): Boolean {
    if (!candidate.isFile) return false
    return runCatching {
      ZipFile(candidate).use { zip -> !NotebookArchive.privateIndexEntry(zip).supported }
    }.getOrDefault(false)
  }

  private fun recoverDocument(file: File) {
    val pending = File(file.path + ".pending")
    val rollback = File(file.path + ".rollback")
    val staging = File(file.path + ".next")
    val zipHandle = PrivateZip(file)
    // BLOCKER #2 · Se un file di tipo o versione più nuovi ha file di ripresa/rollback/delta di una versione più recente,
    // non mutare né troncare né appendere alcun byte su disco: lascia la ripresa intatta alla versione più nuova.
    if ((pending.exists() || rollback.exists() || staging.exists()) &&
      (isUnsupportedArchive(file) || isUnsupportedArchive(staging) || zipHandle.hasUnsupportedState())
    ) {
      return
    }
    zipHandle.recover { recovered ->
      ZipFile(recovered).use { zip ->
        val note = NotebookArchive.read(zip, NotebookArchive.Profile.PRIVATE, verifyAssets = false).single()
        require(note.info.id == file.nameWithoutExtension)
      }
    }
  }

  companion object {
    /** What an interrupted write can leave next to a note. */
    private val LEFTOVERS = listOf(".pending", ".rollback", ".next", ".next.full", ".rollback.new", ".pending.new")
    private const val SETTLED_MS = 2_000L
    private val monitor = Any()
    private val activeScratch = mutableSetOf<File>()

    /** Discard every pending reader and the matching editor window, across Activities. */
    fun revokeInkMemory(id: String? = null) = InkMemory.revoke(id)
  }
}
