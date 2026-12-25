package dev.pampa.pampanotes.quaderno.oldlibrary

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.AtomicFile
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.legacy.OldLibrary
import dev.pampa.pampanotes.core.quaderno.legacy.OldNote
import dev.pampa.pampanotes.core.quaderno.legacy.OldSurfaces
import dev.pampa.pampanotes.core.quaderno.legacy.oldCopyId
import dev.pampa.pampanotes.core.quaderno.library.OldFolders
import dev.pampa.pampanotes.core.quaderno.library.planOldFolders
import dev.pampa.pampanotes.core.quaderno.library.withFolders
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.ImportFailure
import dev.pampa.pampanotes.quaderno.NoImportSpace
import dev.pampa.pampanotes.quaderno.isNoSpace
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import dev.pampa.pampanotes.quaderno.media.NotebookImages
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.notebookFolders
import dev.pampa.pampanotes.quaderno.text.withFlowingText
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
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
  /** With the voices, and without them. */
  val whole: Counts, val wordsOnly: Counts,
) {
  class Counts(val fresh: Int, val changed: Int, val beside: Int, val here: Int, val missingAudio: Int, val missingFiles: Int, val shortOf: Long) {
    val coming get() = fresh + changed + beside
  }
  fun counts(audio: Boolean) = if (audio) whole else wordsOnly
}

internal class OldLibraryResult(val fresh: Int, val changed: Int, val beside: Int, val missingAudio: Int, val missingFiles: Int, val unreadable: Int,
  val failures: List<ImportFailure>)

/** What was brought here from the other app, to know the next time what has changed there and what here. It is of this device. */
@Serializable
internal data class OldArrival(val print: String, val files: String, val note: String, val revision: Long)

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
 * and not here it takes the place of the one of before. When it has changed on both sides nothing of what was written is lost: it comes beside it.
 */
internal class OldLibraryImport private constructor(
  private val context: Context, private val store: NotebookStore, private val media: NotebookMedia, private val work: File, private val source: Closeable, private val library: OldLibrary,
) : Closeable {
  private val arrivals = OldArrivals(File(context.filesDir, "quaderno-old-library.json"))

  private sealed interface Step {
    data object Here : Step
    data object New : Step
    class Changed(val note: NoteInfo, val revision: Long) : Step
    class Beside(val note: NoteInfo) : Step
    /** Only the voices it was waiting for. */
    class Voices(val note: NoteInfo) : Step
  }

  private class Library(store: NotebookStore) {
    private val catalog = store.catalog()
    val notes = catalog.notes.associateBy { it.id }
    val revisions = catalog.revisions
  }

  private fun step(old: OldNote, here: Library, audio: Boolean): Step {
    val note = here.notes[old.newId]
    val before = arrivals[old.id]
    if (note == null) return if (store.hasStoredFile(old.newId)) Step.Here else Step.New
    if (before == null || note.trashedAt != null) return Step.Here
    val files = old.files(audio)
    if (before.print == old.print && before.files == files) return Step.Here
    // Without the voices now, after they had come: they are not taken away.
    if (before.print == old.print && !audio && old.files(true) == before.files) return Step.Here
    if (before.note == note.id && before.revision == here.revisions[note.id]) return Step.Changed(note, before.revision)
    if (before.print == old.print) return if (audio) Step.Voices(note) else Step.Here
    return if (oldCopyId(old) in here.notes) Step.Here else Step.Beside(note)
  }

  fun review(): OldLibraryReview {
    val here = Library(store)
    fun counts(audio: Boolean): OldLibraryReview.Counts {
      val steps = library.notes.map { it to step(it, here, audio) }
      val coming = steps.filter { it.second != Step.Here }.map { it.first }
      // Each file is taken out of the backup and then put in the note: for a moment it is there twice.
      val needed = coming.sumOf { it.bytes(audio) } + (coming.maxOfOrNull { it.bytes(audio) } ?: 0L) * 2 + LEAST_SPACE
      return OldLibraryReview.Counts(steps.count { it.second == Step.New }, steps.count { it.second is Step.Changed || it.second is Step.Voices }, steps.count { it.second is Step.Beside },
        steps.count { it.second == Step.Here }, coming.sumOf { it.missingAudio }, coming.sumOf { it.missingFiles }, (needed - work.usableSpace).coerceAtLeast(0L))
    }
    return OldLibraryReview(library.manifest.createdAt, library.folders.size, library.notes.sumOf { it.recordings }, library.notes.sumOf { it.recordedMs },
      library.notes.sumOf { it.audioBytes }, counts(true), counts(false))
  }

  /** One note at a time. When it stops in the middle, what has come in is here, and the rest comes the next time. */
  suspend fun bring(audio: Boolean, progress: suspend (Int, Int) -> Unit): OldLibraryResult {
    val task = currentCoroutineContext()
    val check = { task.ensureActive() }
    val here = Library(store)
    val places = context.notebookFolders().planOldFolders(library.folders, context.getString(R.string.qlottocu_personal))
    val todo = library.notes.map { it to step(it, here, audio) }.filter { it.second != Step.Here }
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
        if (step is Step.Voices) {
          val note = store.load(step.note.id)
          val voices = library.audio(old, note.missingMedia, room, check)
          for (asset in note.assets()) voices[asset.sha256]?.let { store.attachReplicaMedia(note.info.id, asset, it) }
          arrivals[old.id] = requireNotNull(arrivals[old.id]).copy(files = old.files(true))
        } else {
          val folder = if (step is Step.Changed) step.note.folderId else place(places, old)
          val id = if (step is Step.Beside) oldCopyId(old) else old.newId
          val read = library.convert(old, id, folder, audio, room, surfaces, check)
          unreadable += read.unreadable
          val saved = when (step) {
            is Step.Changed -> store.save(read.document.copy(info = read.document.info.copy(locked = step.note.locked), revision = step.revision), read.assets)
            is Step.Beside -> store.saveNew(read.document.copy(info = read.document.info.copy(locked = step.note.locked)), read.assets, check)
            else -> store.saveNew(read.document, read.assets, check)
          }
          arrivals[old.id] = if (step is Step.Beside) requireNotNull(arrivals[old.id]).copy(print = old.print, files = old.files(audio), note = step.note.id, revision = -1)
            else OldArrival(old.print, old.files(audio), id, saved.revision)
        }
        when (step) { is Step.New -> fresh++; is Step.Beside -> beside++; else -> changed++ }
        missingAudio += old.missingAudio
        missingFiles += old.missingFiles
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Exception) {
        check()
        // The next ones would not come in either.
        if (error.isNoSpace()) throw NoImportSpace()
        failures += ImportFailure(old.title.ifBlank { context.getString(R.string.note_untitled) }, R.string.qlottocu_note_failed)
      } finally {
        room.deleteRecursively()
      }
    }
    // The empty ones too: it is the same library.
    context.libraryPreferences.updateData { it.withFolders(places.plan, places.plan.created.keys) }
    return OldLibraryResult(fresh, changed, beside, missingAudio, missingFiles, unreadable, failures)
  }

  private suspend fun place(places: OldFolders, old: OldNote): String {
    val folder = places.place(old.folderId)
    context.libraryPreferences.updateData { it.withFolders(places.plan, setOf(folder)) }
    return folder
  }

  private val surfaces = object : OldSurfaces {
    override suspend fun pdf(file: File, asset: Asset): List<NotePage>? = readable { media.pdfNote(file, "", NoteInfo.ROOT, asset) { }.pages }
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
    private const val LEAST_SPACE = 64L shl 20

    fun recognizes(context: Context, uri: Uri): Boolean = context.contentResolver.openInputStream(uri)?.use(OldLibrary::recognizes) == true

    /** The backup is read where it is. When the app which lends it cannot jump inside of it, as the ones which are far away, [copy] brings it here first. */
    suspend fun open(context: Context, store: NotebookStore, media: NotebookMedia, uri: Uri, copy: suspend (File) -> Unit): OldLibraryImport {
      val task = currentCoroutineContext()
      val work = Files.createTempDirectory(context.cacheDir.toPath(), "quaderno-import-").toFile()
      var stream: FileInputStream? = null
      try {
        stream = seekable(context, uri) ?: File(work, "backup.zip").let { copy(it); FileInputStream(it) }
        val channel: FileChannel = stream.channel
        return OldLibraryImport(context, store, media, work, stream, OldLibrary.open(channel, work) { task.ensureActive() })
      } catch (failure: Throwable) {
        stream?.close()
        work.deleteRecursively()
        throw failure
      }
    }

    private fun seekable(context: Context, uri: Uri): FileInputStream? {
      val descriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
      val stream = ParcelFileDescriptor.AutoCloseInputStream(descriptor)
      val jumps = runCatching { descriptor.statSize > 0 && stream.channel.size() == descriptor.statSize && stream.channel.position(1).position() == 1L }.getOrDefault(false)
      if (jumps) return stream
      stream.close()
      return null
    }
  }
}
