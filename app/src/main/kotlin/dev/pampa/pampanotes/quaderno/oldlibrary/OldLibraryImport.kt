package dev.pampa.pampanotes.quaderno.oldlibrary

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.AtomicFile
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.importing.PdfTextExtractor
import dev.pampa.pampanotes.core.quaderno.archives.SeekableZip
import dev.pampa.pampanotes.core.quaderno.legacy.OldLibrary
import dev.pampa.pampanotes.core.quaderno.legacy.OldNote
import dev.pampa.pampanotes.core.quaderno.legacy.OldSurfaces
import dev.pampa.pampanotes.core.quaderno.legacy.contentPrint
import dev.pampa.pampanotes.core.quaderno.legacy.oldCopyId
import dev.pampa.pampanotes.core.quaderno.library.OldFolders
import dev.pampa.pampanotes.core.quaderno.library.planOldFolders
import dev.pampa.pampanotes.core.quaderno.library.withFolders
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.importing.FluidPdfTextBackend
import dev.pampa.pampanotes.quaderno.ImportFailure
import dev.pampa.pampanotes.quaderno.NoImportSpace
import dev.pampa.pampanotes.quaderno.isNoSpace
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import dev.pampa.pampanotes.quaderno.media.NotebookImages
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.notebookFolders
import dev.pampa.pampanotes.quaderno.oldlibrary.OldLibraryReview.Kind
import dev.pampa.pampanotes.quaderno.text.withFlowingText
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.concurrent.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** What there is in the backup, and what of it would come in now. */
internal class OldLibraryReview(
  val madeAt: Long, val folders: Int, val recordings: Int, val recordedMs: Long, val audioBytes: Long,
  /** Each note, with the voices or without them, and with the ones which were thrown away here for good or without them. */
  private val items: (audio: Boolean, gone: Boolean) -> List<Item>, private val free: Long,
) {
  enum class Kind { NEW, CHANGED, BESIDE, VOICES, HERE, GONE }
  class Item(val kind: Kind, val bytes: Long, val missingAudio: Int, val missingFiles: Int)
  class Counts(val fresh: Int, val changed: Int, val beside: Int, val voices: Int, val here: Int, val missingAudio: Int, val missingFiles: Int, val shortOf: Long) {
    val coming get() = fresh + changed + beside + voices
  }

  /** The ones which were thrown away here for good. They come back only when it is asked. */
  val gone = items(true, true).count { it.kind == Kind.GONE }

  fun counts(audio: Boolean, gone: Boolean = false): Counts {
    val items = items(audio, gone)
    val coming = items.filter { it.kind != Kind.HERE && (gone || it.kind != Kind.GONE) }
    fun of(vararg kinds: Kind) = coming.count { it.kind in kinds }
    // Each file is taken out of the backup and then put in the note: for a moment it is there twice.
    val needed = coming.sumOf { it.bytes } + (coming.maxOfOrNull { it.bytes } ?: 0L) * 2 + OldLibraryImport.LEAST_SPACE
    return Counts(of(Kind.NEW, Kind.GONE), of(Kind.CHANGED), of(Kind.BESIDE), of(Kind.VOICES), items.count { it.kind == Kind.HERE }, coming.sumOf { it.missingAudio }, coming.sumOf { it.missingFiles },
      (needed - free).coerceAtLeast(0L))
  }
}

internal class OldLibraryResult(val fresh: Int, val changed: Int, val beside: Int, val missingAudio: Int, val missingFiles: Int, val unreadable: Int,
  val failures: List<ImportFailure>)

/**
 * A note of the other app which was brought here, to know the next time what has changed there and what here. All of it is about [note], as it came in the
 * last time that what was written there took its place; the ones which came beside it are only [copies]. It is of this device.
 */
@Serializable
internal data class OldArrival(
  val note: String, val print: String = "", val changedAt: Long = 0, val madeAt: Long = 0, val revision: Long = 0, val content: String = "",
  val title: String = "", val folder: String = "", val pinned: Boolean = false, val tags: Set<String> = emptySet(),
  /** The files of the other app which are its pages. */
  val sources: Set<String> = emptySet(),
  val copies: Set<String> = emptySet(),
)

internal class OldArrivals(file: File, done: (Going) -> Boolean) {
  /** A note which is being written: if the app ends in the middle, the next time it is seen whether it had come in. */
  @Serializable
  class Going(val id: String, val note: String, val revision: Long, val content: String, val arrival: OldArrival, /** It was not here before. */ val fresh: Boolean = false)
  @Serializable
  private class Book(val notes: Map<String, OldArrival> = emptyMap(), val going: Going? = null, /** They are not waiting for any voice. */ val whole: Set<String> = emptySet())

  private val file = AtomicFile(file)
  private val json = Json { ignoreUnknownKeys = true }
  private val all: MutableMap<String, OldArrival>
  private val whole: MutableSet<String>
  init {
    val book = read(file)
    all = book.notes.toMutableMap()
    whole = book.whole.toHashSet()
    book.going?.let {
      if (done(it)) all[it.id] = it.arrival
      // Whether it is waiting for a voice is looked for again.
      whole -= it.note
      write(null)
    }
  }

  /**
   * Empty only when there is none. If it cannot be read now nothing is brought: what came before would come a second time, and this one would be written
   * over it. One which is there and says nothing will never be read: it is put aside, and what is in the library is still known by its own name.
   */
  private fun read(at: File): Book {
    val bytes = try { file.readFully() } catch (missing: FileNotFoundException) {
      if (at.exists() || File("$at.bak").exists()) throw missing
      return Book()
    }
    return try { json.decodeFromString<Book>(bytes.decodeToString()) } catch (_: IllegalArgumentException) {
      File("$at.unread").writeBytes(bytes)
      Book()
    }
  }

  operator fun get(id: String) = all[id]
  fun isWhole(note: String) = note in whole

  /** [save] writes the note, and from then on it is known where it came from. */
  fun arrive(going: Going, save: () -> NotebookDocument): NotebookDocument {
    write(going)
    val saved = save()
    all[going.id] = going.arrival
    // It can have one more recording than before.
    if (saved.missingMedia.isEmpty()) whole += going.note else whole -= going.note
    write(null)
    return saved
  }

  /** Until [flush] it is only known here: there can be a thousand of them, one after the other. */
  fun hasAll(note: String) { unwritten = whole.add(note) || unwritten }
  fun flush() { if (unwritten) write(null) }
  private var unwritten = false

  private fun write(going: Going?) {
    val out = file.startWrite()
    try {
      out.write(json.encodeToString(Book(all.toMap(), going, whole.toSet())).encodeToByteArray())
      file.finishWrite(out)
      unwritten = false
    } catch (failure: Throwable) { file.failWrite(out); throw failure }
  }
}

/**
 * A backup of Pampa Notes as it was before, open to be brought here. A note comes once: the next time it is not made again, and when it has changed there
 * and not here it takes the place of the one of before. When it has changed on both sides, or this backup has less than what came with another one,
 * nothing is lost: it comes beside it.
 */
internal class OldLibraryImport private constructor(
  private val context: Context, private val store: NotebookStore, private val media: NotebookMedia, private val work: File, private val source: Closeable, private val library: OldLibrary,
  private val printed: suspend (File) -> String?,
) : Closeable {
  private val arrivals = OldArrivals(File(context.filesDir, "quaderno-old-library.json")) { going ->
    // One which was not here before has come in, whatever has become of it since. One which took the place of another has if it says the same: if it was
    // written on in the meantime nobody knows, and at worst that version comes once more, beside it.
    if (going.fresh) store.hasStoredFile(going.note) || store.purged().any { it.id == going.note }
    else runCatching { store.load(going.note).let { it.revision >= going.revision && print(it) == going.content } }.getOrDefault(false)
  }

  /** [notes]: the ones which it is about. */
  private class Step(val kind: Kind, val notes: List<String> = emptyList())

  private class Local(val here: Map<String, Asset>, val missing: Set<String>)

  private class Library(private val store: NotebookStore) {
    private val catalog = store.catalog()
    private val purged = store.purged().mapTo(hashSetOf()) { it.id }
    private val read = HashMap<String, Local>()
    private val contents = HashMap<String, String>()
    val notes = catalog.notes.associateBy { it.id }
    val revisions = catalog.revisions
    fun gone(id: String) = id in purged
    fun free(id: String) = notes[id]?.trashedAt == null && id in notes && id !in catalog.recordingDrafts && id !in catalog.unsupported
    /** Only of the few for which it matters: the whole note has to be read. */
    fun local(id: String) = read.getOrPut(id) { runCatching { local(store.load(id)) }.getOrElse { Local(emptyMap(), emptySet()) } }
    fun content(id: String) = contents.getOrPut(id) { print(store.load(id)).ifEmpty { "?" } }
  }

  private fun step(old: OldNote, here: Library, audio: Boolean, gone: Boolean): Step {
    val before = arrivals[old.id]
    val id = before?.note ?: old.newId
    val kind = when {
      id !in here.notes -> if (store.hasStoredFile(id)) Kind.HERE else if (before != null || here.gone(id)) Kind.GONE else return Step(Kind.NEW)
      !here.free(id) || before == null -> Kind.HERE
      else -> compared(old, before, here)
    }
    if (kind == Kind.CHANGED || kind == Kind.BESIDE || kind == Kind.GONE && gone || !audio || old.sounds.isEmpty()) return Step(kind, listOf(id))
    // Whatever has become of the first one, the voices are of whoever is still waiting for them.
    val voices = library.voices(old)
    val waiting = (listOf(id) + before?.copies.orEmpty()).filter { here.free(it) && !arrivals.isWhole(it) && here.local(it).missing.any(voices::contains) }
    return if (waiting.isEmpty()) Step(kind, listOf(id)) else Step(Kind.VOICES, waiting)
  }

  private fun compared(old: OldNote, before: OldArrival, here: Library): Kind {
    val more = old.files.any { it !in before.sources }
    if (before.print == old.print && !more) return Kind.HERE
    val copy = oldCopyId(old)
    // It has already come beside it, also when it was thrown away since.
    if (copy in before.copies || copy in here.notes || here.gone(copy) || store.hasStoredFile(copy)) return Kind.HERE
    // What is here was written later. In an old backup there is nothing to look for; in a new one it is of another phone.
    if (old.changedAt < before.changedAt) return if (more || library.manifest.createdAt <= 0 || library.manifest.createdAt > before.madeAt) Kind.BESIDE else Kind.HERE
    // This backup knows of a file which came with it, and does not have it: it would take away more than it brings. A voice is found again by its digest.
    if (before.sources.any { it in old.missingFiles } || old.missingSounds.values.any { it.length != 64 }) return Kind.BESIDE
    return if (before.revision == here.revisions[before.note] || before.content == here.content(before.note)) Kind.CHANGED else Kind.BESIDE
  }

  /** The voices which will still be waited for: the ones which are here already stay. */
  private fun missing(old: OldNote, step: Step, here: Library, audio: Boolean): Int {
    if (!audio || old.missingSounds.isEmpty() || step.kind == Kind.HERE) return 0
    val kept = if (step.kind == Kind.CHANGED || step.kind == Kind.VOICES) here.local(step.notes.first()).here.keys else emptySet()
    return old.missingSounds.values.count { it !in kept }
  }

  private fun weight(old: OldNote, step: Step, audio: Boolean) = if (step.kind == Kind.VOICES) old.audioBytes else old.bytes(audio)

  fun review(check: () -> Unit = {}): OldLibraryReview {
    val here = Library(store)
    val items = listOf(true, false).flatMap { audio -> listOf(true, false).map { gone -> (audio to gone) to library.notes.map { old ->
      check()
      val step = step(old, here, audio, gone)
      OldLibraryReview.Item(step.kind, weight(old, step, audio), missing(old, step, here, audio), if (step.kind == Kind.VOICES) 0 else old.missingFiles.size)
    } } }.toMap()
    return OldLibraryReview(library.manifest.createdAt, library.folders.size, library.notes.sumOf { it.recordings }, library.notes.sumOf { it.recordedMs },
      library.notes.sumOf { it.audioBytes }, { audio, gone -> items.getValue(audio to gone) }, work.usableSpace)
  }

  /** One note at a time. When it stops in the middle, what has come in is here, and the rest comes the next time. [gone]: also the ones thrown away here. */
  suspend fun bring(audio: Boolean, gone: Boolean = false, progress: suspend (Int, Int) -> Unit): OldLibraryResult {
    val task = currentCoroutineContext()
    val check = { task.ensureActive() }
    val here = Library(store)
    val places = context.notebookFolders().planOldFolders(library.folders, context.getString(R.string.qlottocu_personal))
    val todo = library.notes.map { check(); it to step(it, here, audio, gone) }.filter { (_, step) -> step.kind != Kind.HERE && (gone || step.kind != Kind.GONE) }
    val failures = ArrayList<ImportFailure>()
    var fresh = 0
    var changed = 0
    var beside = 0
    var missingAudio = 0
    var missingFiles = 0
    var unreadable = 0
    for ((index, one) in todo.withIndex()) {
      check()
      progress(index + 1, todo.size)
      val (old, step) = one
      val room = Files.createTempDirectory(work.toPath(), "note-").toFile()
      try {
        if (work.usableSpace < weight(old, step, audio) * 2 + LEAST_SPACE) throw NoImportSpace()
        val waiting = missing(old, step, here, audio)
        when (step.kind) {
          Kind.VOICES -> {}
          Kind.CHANGED -> unreadable += replace(old, audio, places, room, check)
          Kind.BESIDE -> unreadable += beside(old, audio, places, room, check)
          else -> unreadable += enter(old, if (step.kind == Kind.GONE) newId() else old.newId, audio, places, room, check)
        }
        // The voices are all that comes. For the others they are of who came from it before, and if it stops here the next time they still wait.
        if (step.kind == Kind.VOICES) voices(old, step.notes, room, check)
        when (step.kind) { Kind.NEW, Kind.GONE -> fresh++; Kind.BESIDE -> beside++; else -> changed++ }
        if (step.kind != Kind.VOICES) missingFiles += old.missingFiles.size
        missingAudio += waiting
        if (audio && step.kind != Kind.VOICES) voices(old, arrivals[old.id]?.run { copies + note }.orEmpty().filter { here.free(it) }, room, check)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Exception) {
        check()
        // The next ones would not come in either.
        if (error.isNoSpace()) throw NoImportSpace()
        if (generateSequence<Throwable>(error) { it.cause }.take(8).any { it is SeekableZip.Lost }) throw error
        failures += ImportFailure(old.title.ifBlank { context.getString(R.string.note_untitled) }, R.string.qlottocu_note_failed)
      } finally {
        room.deleteRecursively()
        if (step.kind != Kind.VOICES || index % 50 == 49 || index == todo.lastIndex) arrivals.flush()
      }
    }
    // The empty ones too: it is the same library.
    context.libraryPreferences.updateData { it.withFolders(places.plan, places.plan.created.keys) }
    return OldLibraryResult(fresh, changed, beside, missingAudio, missingFiles, unreadable, failures)
  }

  private suspend fun enter(old: OldNote, id: String, audio: Boolean, places: OldFolders, room: File, check: () -> Unit): Int {
    val read = library.convert(old, id, place(places, old), audio, room, surfaces, check)
    val arrival = came(old, read.document, read.document.info, arrivals[old.id]?.copies.orEmpty())
    arrivals.arrive(OldArrivals.Going(old.id, id, 1, arrival.content, arrival, fresh = true)) { store.saveNew(read.document, read.assets, check) }
    return read.unreadable
  }

  /** What was written there takes the place of what came from there. The name, the folder and the rest stay as they were chosen here. */
  private suspend fun replace(old: OldNote, audio: Boolean, places: OldFolders, room: File, check: () -> Unit): Int {
    val before = requireNotNull(arrivals[old.id])
    val mine = store.load(before.note)
    val local = local(mine)
    require(before.revision == mine.revision || before.content == print(mine))
    val moved = mine.info.folderId != before.folder
    val read = library.convert(old, before.note, if (moved) mine.info.folderId else place(places, old), audio, room, surfaces, check, local.here)
    val there = read.document.info
    val info = there.copy(title = if (mine.info.title == before.title) there.title else mine.info.title, tags = if (mine.info.tags == before.tags) there.tags else mine.info.tags,
      pinned = if (mine.info.pinned == before.pinned) there.pinned else mine.info.pinned, cover = mine.info.cover, locked = mine.info.locked)
    val next = read.document.copy(info = info, revision = mine.revision)
    // Whoever moved it here has moved it for good, however many times it changes there.
    val arrival = came(old, next, if (moved) there.copy(folderId = before.folder) else there, before.copies)
    arrivals.arrive(OldArrivals.Going(old.id, before.note, arrival.revision, arrival.content, arrival)) { store.save(next, read.assets) }
    return read.unreadable
  }

  private suspend fun beside(old: OldNote, audio: Boolean, places: OldFolders, room: File, check: () -> Unit): Int {
    val before = requireNotNull(arrivals[old.id])
    val mine = store.inspect(before.note).info
    val copy = oldCopyId(old)
    val read = library.convert(old, copy, if (mine.folderId == before.folder) place(places, old) else mine.folderId, audio, room, surfaces, check)
    val next = read.document.copy(info = read.document.info.copy(locked = mine.locked))
    // The one which was here is as it was, and so is what is known of it.
    arrivals.arrive(OldArrivals.Going(old.id, copy, 1, print(next), before.copy(copies = before.copies + copy), fresh = true)) { store.saveNew(next, read.assets, check) }
    return read.unreadable
  }

  /** [there]: how it is called and where it is in the other app. */
  private fun came(old: OldNote, note: NotebookDocument, there: NoteInfo, copies: Set<String>) = OldArrival(note.info.id, old.print, old.changedAt, library.manifest.createdAt, note.revision + 1, print(note),
    there.title, there.folderId, there.pinned, there.tags, old.files, copies)

  /** Only the voices which these notes are waiting for. */
  private fun voices(old: OldNote, ids: Collection<String>, room: File, check: () -> Unit) {
    if (old.sounds.isEmpty()) return
    for (id in ids) {
      // It can have been thrown away while the others came in.
      if (arrivals.isWhole(id) || !store.hasStoredFile(id)) continue
      var note = store.load(id)
      if (note.info.trashedAt != null || note.draft != null) continue
      if (note.missingMedia.isNotEmpty()) {
        val voices = library.audio(old, note.missingMedia, room, check)
        for (asset in note.assets()) voices[asset.sha256]?.let { note = store.attachReplicaMedia(id, asset, it) }
      }
      if (note.missingMedia.isEmpty()) arrivals.hasAll(id)
    }
  }

  private suspend fun place(places: OldFolders, old: OldNote): String {
    val folder = places.place(old.folderId)
    context.libraryPreferences.updateData { it.withFolders(places.plan, setOf(folder)) }
    return folder
  }

  private val surfaces = object : OldSurfaces {
    override suspend fun pdf(file: File, asset: Asset): List<NotePage>? = readable { media.pdfNote(file, "", NoteInfo.ROOT, asset) { }.pages }
    override suspend fun words(file: File) = printed(file)
    override suspend fun photo(file: File) = readable { NotebookImages.inspect(file).let { Triple(it.mime, it.width, it.height) } }
    override suspend fun flow(note: NotebookDocument, whole: Boolean) = note.withFlowingText(context, imported = whole)
    override fun voice(number: Int): String = context.getString(R.string.qlottocr_voice, number)
    override fun day(date: LocalDate): String = date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(context.resources.configuration.locales[0]))
  }

  private suspend fun <T : Any> readable(read: suspend () -> T): T? = try {
    read()
  } catch (cancelled: CancellationException) {
    throw cancelled
  } catch (error: Exception) {
    if (error.isNoSpace()) throw error
    null
  }

  override fun close() {
    runCatching { library.close() }
    runCatching { source.close() }
    work.deleteRecursively()
  }

  companion object {
    internal const val LEAST_SPACE = 64L shl 20

    /** Too much for the comparison: then it counts as written on. */
    private fun print(note: NotebookDocument): String = try { note.contentPrint() } catch (_: IllegalArgumentException) { "" }
    private fun local(note: NotebookDocument) = Local(note.assets().filter { it.sha256 !in note.missingMedia }.associateBy { it.sha256 }, note.missingMedia)

    /** What cannot be read is not one: whoever opens it next says why. */
    fun recognizes(context: Context, uri: Uri): Boolean = try {
      context.contentResolver.openInputStream(uri)?.use(OldLibrary::recognizes) == true
    } catch (_: IOException) { false } catch (_: SecurityException) { false }

    /** The backup is read where it is. When the app which lends it cannot jump inside of it, as the ones which are far away, [copy] brings it here first. */
    suspend fun open(
      context: Context, store: NotebookStore, media: NotebookMedia, uri: Uri,
      /** The words of a PDF, taken out as the old app did. */
      printed: suspend (File) -> String? = { FluidPdfTextBackend(context).extract(it, PdfTextExtractor.MAX_PAGES).text.takeIf(String::isNotBlank) },
      copy: suspend (File) -> Unit,
    ): OldLibraryImport {
      val task = currentCoroutineContext()
      val work = Files.createTempDirectory(context.cacheDir.toPath(), "quaderno-import-").toFile()
      var stream: FileInputStream? = null
      try {
        stream = seekable(context, uri) ?: File(work, "backup.zip").let { copy(it); FileInputStream(it) }
        val channel: FileChannel = stream.channel
        val library = OldLibrary.open(channel, work) { task.ensureActive() }
        return try { OldLibraryImport(context, store, media, work, stream, library, printed) } catch (failure: Throwable) {
          library.close()
          throw failure
        }
      } catch (failure: Throwable) {
        stream?.close()
        work.deleteRecursively()
        throw failure
      }
    }

    private fun seekable(context: Context, uri: Uri): FileInputStream? {
      // Some apps only lend it from the beginning to the end.
      val descriptor = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull() ?: return null
      val stream = ParcelFileDescriptor.AutoCloseInputStream(descriptor)
      val jumps = runCatching { descriptor.statSize > 0 && stream.channel.size() == descriptor.statSize && stream.channel.position(1).position() == 1L }.getOrDefault(false)
      if (jumps) return stream
      stream.close()
      return null
    }
  }
}
