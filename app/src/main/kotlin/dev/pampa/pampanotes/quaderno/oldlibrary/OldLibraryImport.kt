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
  /** Each note, with its voices and without them. */
  private val whole: List<Item>, private val wordsOnly: List<Item>, private val free: Long,
) {
  enum class Kind { NEW, CHANGED, BESIDE, VOICES, HERE, GONE }
  class Item(val kind: Kind, val bytes: Long, val missingAudio: Int, val missingFiles: Int)
  class Counts(val fresh: Int, val changed: Int, val beside: Int, val here: Int, val missingAudio: Int, val missingFiles: Int, val shortOf: Long) {
    val coming get() = fresh + changed + beside
  }

  /** The ones which were thrown away here for good. They come back only when it is asked. */
  val gone = whole.count { it.kind == Kind.GONE }

  fun counts(audio: Boolean, gone: Boolean = false): Counts {
    val items = if (audio) whole else wordsOnly
    val coming = items.filter { it.kind != Kind.HERE && (gone || it.kind != Kind.GONE) }
    fun of(vararg kinds: Kind) = coming.count { it.kind in kinds }
    // Each file is taken out of the backup and then put in the note: for a moment it is there twice.
    val needed = coming.sumOf { it.bytes } + (coming.maxOfOrNull { it.bytes } ?: 0L) * 2 + OldLibraryImport.LEAST_SPACE
    return Counts(of(Kind.NEW, Kind.GONE), of(Kind.CHANGED, Kind.VOICES), of(Kind.BESIDE), items.count { it.kind == Kind.HERE }, coming.sumOf { it.missingAudio }, coming.sumOf { it.missingFiles },
      (needed - free).coerceAtLeast(0L))
  }
}

internal class OldLibraryResult(val fresh: Int, val changed: Int, val beside: Int, val missingAudio: Int, val missingFiles: Int, val unreadable: Int,
  val failures: List<ImportFailure>)

/**
 * What was brought here from the other app, to know the next time what has changed there and what here. It is of this device. The words, the name and the
 * folder are the ones with which it came in; [sources] and [audio] are the files of the other app which have come with it.
 */
@Serializable
internal data class OldArrival(
  val print: String, val note: String, val revision: Long, val content: String, val title: String, val folder: String, val pinned: Boolean, val tags: Set<String>,
  val sources: Set<String>, val audio: Set<String>,
  /** The ones which came beside it. */
  val copies: Set<String> = emptySet(),
)

internal class OldArrivals(file: File) {
  private val file = AtomicFile(file)
  private val all: MutableMap<String, OldArrival> = runCatching { Json.decodeFromString<Map<String, OldArrival>>(this.file.readFully().decodeToString()) }.getOrDefault(emptyMap()).toMutableMap()
  operator fun get(id: String) = all[id]
  operator fun set(id: String, arrival: OldArrival) {
    all[id] = arrival
    val out = file.startWrite()
    try {
      out.write(Json.encodeToString(all.toMap()).encodeToByteArray())
      file.finishWrite(out)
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
  private val arrivals = OldArrivals(File(context.filesDir, "quaderno-old-library.json"))

  /** [notes]: the ones which it is about. */
  private class Step(val kind: Kind, val notes: List<String> = emptyList())

  private class Local(val content: String, val here: Map<String, Asset>, val missing: Set<String>)

  private class Library(private val store: NotebookStore) {
    private val catalog = store.catalog()
    private val purged = store.purged().mapTo(hashSetOf()) { it.id }
    private val read = HashMap<String, Local>()
    val notes = catalog.notes.associateBy { it.id }
    val revisions = catalog.revisions
    fun gone(id: String) = id in purged
    fun free(id: String) = notes[id]?.trashedAt == null && id in notes && id !in catalog.recordingDrafts && id !in catalog.unsupported
    /** Only of the few for which it matters: the whole note has to be read. */
    fun local(id: String) = read.getOrPut(id) { local(store.load(id)) }
  }

  private fun step(old: OldNote, here: Library, audio: Boolean): Step {
    val before = arrivals[old.id]
    val id = before?.note ?: old.newId
    if (id !in here.notes) return Step(if (store.hasStoredFile(id)) Kind.HERE else if (before != null || here.gone(id)) Kind.GONE else Kind.NEW)
    if (!here.free(id)) return Step(Kind.HERE)
    if (before != null && (before.print != old.print || !before.sources.containsAll(old.files))) {
      if ((before.revision == here.revisions[id] || before.content == here.local(id).content) && !lost(old, before, here.local(id))) return Step(Kind.CHANGED, listOf(id))
      if (oldCopyId(old) !in before.copies) return Step(Kind.BESIDE, listOf(id))
    }
    // Without the voices now, after they had come: they are not taken away.
    if (!audio || old.sounds.isEmpty() || before != null && before.audio.containsAll(old.sounds)) return Step(Kind.HERE)
    val voices = library.voices(old)
    val waiting = (listOf(id) + before?.copies.orEmpty()).filter { here.free(it) && here.local(it).missing.any(voices::contains) }
    return if (waiting.isEmpty()) Step(Kind.HERE) else Step(Kind.VOICES, waiting)
  }

  /** Whether something came with the note which this backup knows of, and does not have: it would take away more than it brings. */
  private fun lost(old: OldNote, before: OldArrival, local: Local) = before.sources.any { it in old.missingFiles } ||
    before.audio.any { part -> old.missingSounds[part]?.let { it !in local.here } == true }

  fun review(): OldLibraryReview {
    val here = Library(store)
    fun items(audio: Boolean) = library.notes.map { old ->
      val kind = step(old, here, audio).kind
      OldLibraryReview.Item(kind, if (kind == Kind.VOICES) old.audioBytes else old.bytes(audio), if (audio) old.missingSounds.size else 0, if (kind == Kind.VOICES) 0 else old.missingFiles.size)
    }
    return OldLibraryReview(library.manifest.createdAt, library.folders.size, library.notes.sumOf { it.recordings }, library.notes.sumOf { it.recordedMs },
      library.notes.sumOf { it.audioBytes }, items(true), items(false), work.usableSpace)
  }

  /** One note at a time. When it stops in the middle, what has come in is here, and the rest comes the next time. [gone]: also the ones thrown away here. */
  suspend fun bring(audio: Boolean, gone: Boolean = false, progress: suspend (Int, Int) -> Unit): OldLibraryResult {
    val task = currentCoroutineContext()
    val check = { task.ensureActive() }
    val here = Library(store)
    val places = context.notebookFolders().planOldFolders(library.folders, context.getString(R.string.qlottocu_personal))
    val todo = library.notes.map { it to step(it, here, audio) }.filter { (_, step) -> step.kind != Kind.HERE && (gone || step.kind != Kind.GONE) }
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
        if (work.usableSpace < old.bytes(audio) * 2 + LEAST_SPACE) throw NoImportSpace()
        if (step.kind == Kind.VOICES) {
          voices(old, step.notes, room, check)
          arrivals[old.id]?.let { arrivals[old.id] = it.copy(audio = it.audio + old.sounds) }
        } else {
          unreadable += when (step.kind) {
            Kind.CHANGED -> replace(old, step.notes.single(), audio, places, room, check)
            Kind.BESIDE -> beside(old, step.notes.single(), audio, places, room, check)
            else -> enter(old, if (step.kind == Kind.GONE) newId() else old.newId, audio, places, room, check)
          }
          missingFiles += old.missingFiles.size
        }
        when (step.kind) { Kind.NEW, Kind.GONE -> fresh++; Kind.BESIDE -> beside++; else -> changed++ }
        if (audio) missingAudio += old.missingSounds.size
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
      }
    }
    // The empty ones too: it is the same library.
    context.libraryPreferences.updateData { it.withFolders(places.plan, places.plan.created.keys) }
    return OldLibraryResult(fresh, changed, beside, missingAudio, missingFiles, unreadable, failures)
  }

  private suspend fun enter(old: OldNote, id: String, audio: Boolean, places: OldFolders, room: File, check: () -> Unit): Int {
    val read = library.convert(old, id, place(places, old), audio, room, surfaces, check)
    arrived(old, read.document.info, store.saveNew(read.document, read.assets, check), if (audio) old.sounds else emptySet())
    return read.unreadable
  }

  /** What was written there takes the place of what was written there. The name, the folder and the rest stay as they were chosen here. */
  private suspend fun replace(old: OldNote, id: String, audio: Boolean, places: OldFolders, room: File, check: () -> Unit): Int {
    val before = requireNotNull(arrivals[old.id])
    val mine = store.load(id)
    val local = local(mine)
    require((before.revision == mine.revision || before.content == local.content) && !lost(old, before, local))
    val read = library.convert(old, id, if (mine.info.folderId == before.folder) place(places, old) else mine.info.folderId, audio, room, surfaces, check, local.here)
    val there = read.document.info
    val info = there.copy(title = if (mine.info.title == before.title) there.title else mine.info.title, tags = if (mine.info.tags == before.tags) there.tags else mine.info.tags,
      pinned = if (mine.info.pinned == before.pinned) there.pinned else mine.info.pinned, cover = mine.info.cover, locked = mine.info.locked)
    arrived(old, there, store.save(read.document.copy(info = info, revision = mine.revision), read.assets), before.audio + if (audio) old.sounds else emptySet())
    if (audio) voices(old, before.copies, room, check)
    return read.unreadable
  }

  private suspend fun beside(old: OldNote, id: String, audio: Boolean, places: OldFolders, room: File, check: () -> Unit): Int {
    val before = requireNotNull(arrivals[old.id])
    val mine = store.load(id).info
    val copy = oldCopyId(old)
    val read = library.convert(old, copy, if (mine.folderId == before.folder) place(places, old) else mine.folderId, audio, room, surfaces, check)
    store.saveNew(read.document.copy(info = read.document.info.copy(locked = mine.locked)), read.assets, check)
    // What is written in the one which was here is still compared with what it was when it came.
    arrivals[old.id] = before.copy(print = old.print, sources = old.files, audio = if (audio) old.sounds else emptySet(), copies = before.copies + copy)
    if (audio) voices(old, before.copies + id, room, check)
    return read.unreadable
  }

  private fun arrived(old: OldNote, there: NoteInfo, saved: NotebookDocument, audio: Set<String>) {
    arrivals[old.id] = OldArrival(old.print, saved.info.id, saved.revision, print(saved), there.title, there.folderId, there.pinned, there.tags, old.files, audio, arrivals[old.id]?.copies.orEmpty())
  }

  /** Only the voices which these notes are waiting for. */
  private fun voices(old: OldNote, ids: Collection<String>, room: File, check: () -> Unit) {
    val here = Library(store)
    for (id in ids) {
      if (!here.free(id)) continue
      val note = store.load(id)
      if (note.missingMedia.isEmpty()) continue
      val voices = library.audio(old, note.missingMedia, room, check)
      for (asset in note.assets()) voices[asset.sha256]?.let { store.attachReplicaMedia(id, asset, it) }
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
    private fun local(note: NotebookDocument) = Local(print(note).ifEmpty { "?" }, note.assets().filter { it.sha256 !in note.missingMedia }.associateBy { it.sha256 }, note.missingMedia)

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
        return OldLibraryImport(context, store, media, work, stream, OldLibrary.open(channel, work) { task.ensureActive() }, printed)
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
