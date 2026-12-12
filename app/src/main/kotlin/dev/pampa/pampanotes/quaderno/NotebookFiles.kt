package dev.pampa.pampanotes.quaderno

import dev.pampa.pampanotes.core.quaderno.archives.ArchiveLimits
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.export.PampaNoteFormat
import dev.pampa.pampanotes.core.importing.MimeSniffer
import dev.pampa.pampanotes.core.quaderno.word.NotebookWord
import dev.pampa.pampanotes.quaderno.output.NotebookPrint
import dev.pampa.pampanotes.quaderno.voiceexport.CurrentAudio
import dev.pampa.pampanotes.core.quaderno.conversion.SamsungImport
import dev.pampa.pampanotes.core.quaderno.legacy.LegacyNotebookImport
import dev.pampa.pampanotes.core.quaderno.legacy.LegacyWarning
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.storage.TranscriptionPreferences
import dev.pampa.pampanotes.core.quaderno.storage.StaleRevision
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class ImportPreview(
  val directory: File,
  val folder: String,
  val documents: List<NotebookDocument>,
  val files: Map<String, File>,
  val samsung: Boolean,
  val legacyWarnings: Set<LegacyWarning> = emptySet(),
  val published: Boolean = false,
)

internal enum class NotebookFormat(val extension: String, val mime: String, val label: Int, val description: Int) {
  PN("pn", PampaNoteFormat.MIME_TYPE, R.string.qn_format_pn, R.string.qn_delivery_pn),
  PDF("pdf", "application/pdf", R.string.qn_format_pdf, R.string.qn_delivery_pdf),
  WORD("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    R.string.qn_format_word, R.string.qn_delivery_word),
}

internal data class ExportRequest(val ids: List<String>, val separate: Boolean, val format: NotebookFormat) {
  init {
    require(ids.size in 1..1000 && ids.distinct().size == ids.size && ids.all { NotebookDocument.validId(it) })
    require(separate || ids.size == 1 || format != NotebookFormat.WORD)
  }

  val groups: List<List<String>> get() = if (separate) ids.map { listOf(it) } else listOf(ids)
}

internal data class Delivery(val completed: Int, val failures: Map<String, Int>)

internal class NoImportSpace : IOException()
internal class UnavailableAudio(cause: Throwable) : IOException(cause)

internal class NotebookFiles(
  private val context: Context,
  private val store: NotebookStore,
  private val media: NotebookMedia,
) {
  private val resolver = context.contentResolver
  private val printer = NotebookPrint(context, media)

  suspend fun receive(uri: Uri, target: File, max: Long) {
    val task = currentCoroutineContext()
    val input = resolver.openInputStream(uri) ?: throw IOException("Unreadable document")
    input.use {
      target.outputStream().use { output ->
        val buffer = ByteArray(65536)
        var count = 0L
        var checkAt = 0L
        while (true) {
          task.ensureActive()
          val read = input.read(buffer)
          if (read < 0) break
          count += read
          if (count >= checkAt) {
            val available = target.usableSpace
            if (available in 1 until (32L shl 20)) throw NoImportSpace()
            checkAt = count + (8L shl 20)
          }
          require(count <= max) { "Document too large" }
          output.write(buffer, 0, read)
        }
        require(count > 0)
      }
    }
  }

  internal fun title(uri: Uri): String {
    val label = if (uri.scheme == "file") uri.lastPathSegment.orEmpty() else
      resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
      if (cursor.moveToFirst()) cursor.getString(0) else null
    }.orEmpty()
    return label.substringBeforeLast('.').filterNot(Char::isISOControl).trim().take(200)
      .trimEnd { it.isHighSurrogate() }
  }

  suspend fun prepare(uri: Uri, folder: String): ImportPreview {
    val task = currentCoroutineContext()
    val temp = Files.createTempDirectory(context.cacheDir.toPath(), "quaderno-import-").toFile()
    try {
      val source = File(temp, "selected")
      receive(uri, source, 256L shl 30)
      val prefix = source.inputStream().use { input ->
        val head = ByteArray(8)
        head.copyOf(input.read(head).coerceAtLeast(0))
      }
      if (MimeSniffer.isZip(prefix)) {
        val scratch = File(temp, "staging").also { check(it.mkdir()) }
        ArchiveLimits.check(source, allowSamsungTrailer = true)
        val samsung = ZipFile(source).use { it.getEntry("note.note") != null }
        if (samsung) {
          val converted = SamsungImport.prepare(source, scratch) { task.ensureActive() }
          return ImportPreview(temp, folder, listOf(converted.document), converted.assets, true)
        }
        if (NotebookArchive.isVersionTwo(source)) {
          return ImportPreview(temp, folder, store.importCurrent(source, folder), emptyMap(), false, published = true)
        }
        val legacy = LegacyNotebookImport.prepare(source, scratch, folder) { task.ensureActive() }
        return ImportPreview(temp, folder, legacy.documents, legacy.assets, false, legacy.warnings)
      }
      val page = if (prefix.take(5).toByteArray().contentEquals("%PDF-".toByteArray())) {
        media.pdfNote(source, title(uri), folder)
      } else {
        media.imageNote(source, title(uri), folder)
      }
      val asset = page.assets().single()
      val imported = store.save(page, mapOf(asset.sha256 to source))
      return ImportPreview(temp, folder, listOf(imported), emptyMap(), false, published = true)
    } catch (failure: Throwable) {
      temp.deleteRecursively()
      throw failure
    }
  }

  fun confirm(preview: ImportPreview, transcribe: Boolean = false, route: TranscriptionPreferences? = null) =
    store.importCopies(preview.documents, preview.folder, transcribe, route) {
      preview.files.getValue(it.sha256).inputStream()
    }

  fun fileName(info: NoteInfo?, format: NotebookFormat): String {
    val base = info?.title?.takeIf { it.isNotBlank() } ?: context.getString(
      if (info == null) R.string.qn_collection else R.string.note_untitled)
    return base.map { if (it.isISOControl() || it in "/\\:*?\"<>|") '_' else it }.joinToString("").trim()
      .take(64).trimEnd { it.isHighSurrogate() || it == '.' }.ifEmpty { context.getString(R.string.note_untitled) } + "." + format.extension
  }

  suspend fun printFile(note: NotebookDocument, file: File) {
    require(note.draft == null && note.info.trashedAt == null)
    val expected = mapOf(note.info.id to note.revision)
    file.outputStream().buffered().use { printer.writePdf(listOf(note), it) }
    if (store.revisions(expected.keys.toList()) != expected) throw StaleRevision()
    check(file.length() > 0L)
  }

  private suspend fun prepareCopy(ids: List<String>, format: NotebookFormat, prepared: File) {
    val task = currentCoroutineContext()
    val job = requireNotNull(task[Job])
    task.ensureActive()
    when (format) {
      NotebookFormat.PN -> store.export(ids, prepared, images = media, pdf = { source, indices, destination ->
        runBlocking(job) { media.writeBackgrounds(source, indices, destination) }
      }, audio = { part, source, destination ->
        task.ensureActive()
        try {
          CurrentAudio.project(part, source, destination)
        } catch (error: Exception) {
          task.ensureActive()
          throw UnavailableAudio(error)
        }
      })
      NotebookFormat.PDF -> {
        require(ids.size <= 512)
        val notes = store.loadSelection(ids)
        prepared.outputStream().buffered().use { printer.writePdf(notes, it) }
      }
      NotebookFormat.WORD -> {
        val note = store.load(ids.single())
        media.pdfPages().use { backgrounds ->
          val graphics = printer.WordGraphics(note, backgrounds)
          prepared.outputStream().use { stream ->
            NotebookWord.write(note, stream) { page, top, height, output ->
              runBlocking(job) { graphics.render(page, top, height, output) }
            }
          }
        }
      }
    }
    task.ensureActive()
    check(prepared.length() > 0)
  }

  suspend fun export(request: ExportRequest, uri: Uri): Delivery {
    val task = currentCoroutineContext()
    val directory = if (request.separate) requireNotNull(DocumentFile.fromTreeUri(context, uri)) else null
    val format = request.format
    val failures = linkedMapOf<String, Int>()
    var completed = 0
    for (ids in request.groups) {
      task.ensureActive()
      val prepared = File.createTempFile("quaderno-", "." + format.extension, context.cacheDir)
      var created: DocumentFile? = null
      try {
        val selected = store.revisions(ids)
        prepareCopy(ids, format, prepared)
        if (directory != null) {
          val title = fileName(store.load(ids.single()).info, format).substringBeforeLast('.')
          var name = "$title.${format.extension}"
          var suffix = 2
          while (directory.findFile(name) != null) {
            task.ensureActive()
            name = "$title (${suffix++}).${format.extension}"
          }
          created = directory.createFile(format.mime, name) ?: throw IOException("No file created")
        }
        if (store.revisions(ids) != selected) throw StaleRevision()
        val stream = resolver.openOutputStream(created?.uri ?: uri, "wt") ?: throw IOException("Cannot save")
        stream.use { output ->
          store.deliver(selected) {
            prepared.inputStream().use { input ->
              val buffer = ByteArray(65536)
              while (true) {
                task.ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                output.write(buffer, 0, read)
              }
              output.flush()
            }
          }
        }
        completed++
      } catch (error: Exception) {
        runCatching { created?.delete() }
        task.ensureActive()
        if (directory == null) throw error
        failures[ids.single()] = when (error) {
          is StaleRevision -> R.string.qn_export_changed
          is UnavailableAudio -> R.string.qn_export_voice
          else -> R.string.qn_export_destination
        }
      } finally {
        prepared.delete()
      }
    }
    return Delivery(completed, failures)
  }
}
