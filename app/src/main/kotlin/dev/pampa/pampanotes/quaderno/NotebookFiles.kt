package dev.pampa.pampanotes.quaderno

import dev.pampa.pampanotes.core.quaderno.archives.ArchiveLimits
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.backup.BackupFailure
import dev.pampa.pampanotes.core.export.PampaNoteFormat
import dev.pampa.pampanotes.core.importing.MimeSniffer
import dev.pampa.pampanotes.core.importing.PlainTextExtractor
import dev.pampa.pampanotes.core.quaderno.legacy.IncompleteLegacyAudio
import dev.pampa.pampanotes.core.quaderno.legacy.IncompleteLegacyTranscript
import dev.pampa.pampanotes.core.quaderno.output.NotebookMarkdown
import dev.pampa.pampanotes.core.quaderno.samsung.SdocxFailure
import dev.pampa.pampanotes.core.quaderno.samsung.SdocxReadException
import dev.pampa.pampanotes.core.quaderno.text.HtmlText
import dev.pampa.pampanotes.core.quaderno.word.NotebookWord
import dev.pampa.pampanotes.quaderno.ink.InkLayer
import dev.pampa.pampanotes.quaderno.media.LockedPdf
import dev.pampa.pampanotes.quaderno.oldlibrary.OldLibraryImport
import dev.pampa.pampanotes.quaderno.output.AssistantExport
import dev.pampa.pampanotes.quaderno.output.NotebookPrint
import dev.pampa.pampanotes.quaderno.output.OversizedPolicy
import dev.pampa.pampanotes.quaderno.text.withFlowingText
import dev.pampa.pampanotes.quaderno.voiceexport.CurrentAudio
import dev.pampa.pampanotes.quaderno.voiceexport.PreparedVoice
import dev.pampa.pampanotes.quaderno.voiceexport.VoiceConvert
import dev.pampa.pampanotes.quaderno.voiceexport.VoiceImport
import dev.pampa.pampanotes.core.quaderno.conversion.SamsungImport
import dev.pampa.pampanotes.core.quaderno.conversion.PreparedSamsung
import dev.pampa.pampanotes.core.quaderno.legacy.LegacyNotebookImport
import dev.pampa.pampanotes.core.quaderno.legacy.LegacyWarning
import dev.pampa.pampanotes.core.quaderno.legacy.OldLibraryDamaged
import dev.pampa.pampanotes.core.quaderno.legacy.MarkdownImportWarning
import dev.pampa.pampanotes.core.quaderno.legacy.NotebookMarkdownImport
import dev.pampa.pampanotes.core.quaderno.legacy.WordHtml
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.AudioProjection
import dev.pampa.pampanotes.core.quaderno.storage.MissingMedia
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.storage.PreparedCurrent
import dev.pampa.pampanotes.core.quaderno.storage.SamsungAlreadyImported
import dev.pampa.pampanotes.core.quaderno.storage.SamsungCheckUnavailable
import dev.pampa.pampanotes.core.quaderno.storage.TranscriptionPreferences
import dev.pampa.pampanotes.core.quaderno.storage.StaleRevision
import dev.pampa.pampanotes.core.quaderno.storage.UnsupportedDocument
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.voiceexport.WaveformCache
import dev.pampa.pampanotes.quaderno.voiceexport.audioDigests
import java.io.File
import java.io.IOException
import java.nio.charset.Charset
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import android.system.ErrnoException
import android.system.OsConstants

internal enum class IncomingKind { PUBLISHED, SAMSUNG, LEGACY, PORTABLE, VOICE }

internal data class ImportPreview(
  val directory: File,
  val folder: String,
  val documents: List<NotebookDocument>,
  val files: Map<String, File>,
  val kind: IncomingKind,
  val legacyWarnings: Set<LegacyWarning> = emptySet(),
  val portable: PreparedCurrent? = null,
  val samsungCheckFailed: Boolean = false,
  val samsung: PreparedSamsung? = null,
  val allowRetryDuplicate: Boolean = false,
) {
  val published get() = kind == IncomingKind.PUBLISHED
  val unverifiedRecordings get() = documents.sumOf { it.recordings.count { voice -> voice.parts.any { part -> part.needsReview } } }
}

internal enum class NotebookFormat(val extension: String, val mime: String, val label: Int, val description: Int) {
  PN("pn", PampaNoteFormat.MIME_TYPE, R.string.qn_format_pn, R.string.qn_delivery_pn),
  PDF("pdf", "application/pdf", R.string.qn_format_pdf, R.string.qn_delivery_pdf),
  WORD("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    R.string.qn_format_word, R.string.qn_delivery_word),
  MARKDOWN("md", "text/markdown", R.string.qn_format_markdown, R.string.qn_delivery_markdown),
  ASSISTANT("zip", "application/zip", R.string.qlottocv_format, R.string.qlottocv_delivery);

  /** Only some of them can hold more notes or be one for each, as it is [wanted]. What is for an assistant is always one, with its index. */
  val choosesSeparate get() = this == PN || this == PDF
  fun separate(notes: Int, wanted: Boolean): Boolean = notes > 1 && this != ASSISTANT && (!choosesSeparate || wanted)
}

internal data class ExportRequest(
  val ids: List<String>,
  val separate: Boolean,
  val format: NotebookFormat,
  val pageBreaks: Map<String, List<Float>> = emptyMap(),
  val oversizedPolicy: OversizedPolicy = OversizedPolicy.SPLIT,
) {
  init {
    require(ids.size in 1..1000 && ids.distinct().size == ids.size && ids.all { NotebookDocument.validId(it) })
    require(separate == format.separate(ids.size, separate) || separate && ids.size == 1)
  }

  val groups: List<List<String>> get() = if (separate) ids.map { listOf(it) } else listOf(ids)
}

internal data class Delivery(val completed: Int, val failures: Map<String, Int>)

internal class NoImportSpace : IOException()
/** One selection cannot bring more notes than this: what goes beyond is left out by itself, with its name. */
internal class ImportTooMany : IOException()
internal const val MAX_IMPORTED = 1000

/**
 * The disk filled up while something was being written, whoever was writing it. Android says it with a number. Without it
 * only the end of the message counts, which is the reason: before it there is the name of a file, and it can say anything.
 */
internal fun Throwable.isNoSpace(): Boolean {
  val causes = generateSequence(this) { it.cause }.take(8).toList()
  if (causes.any { it is NoImportSpace }) return true
  causes.firstNotNullOfOrNull { it as? ErrnoException }?.let { return it.errno == OsConstants.ENOSPC }
  return causes.any { it is IOException && NO_SPACE.containsMatchIn(it.message.orEmpty()) }
}
/** Alone, after a colon, or in brackets which a space keeps away from what comes before: never the end of a path. */
private val NO_SPACE = Regex("(^|: ?)No space left on device$|(^| )(ENOSPC )?\\(No space left on device\\)$")

/** What to say of a file which did not come in, when there is something better than «it cannot be read». */
internal fun importProblem(error: Throwable): Int? = when (error) {
  is UnsupportedVoice -> R.string.qn_voice_unsupported
  is ImportTextTooLong -> R.string.qlottobl_text_too_long
  is ImportTooMany -> R.string.qlottobt_batch_full
  is LockedPdf -> R.string.qlottobq_pdf_password
  is OldLibraryAlone -> R.string.qlottocu_alone
  is OldLibraryDamaged -> R.string.qlottocu_damaged
  is BackupFailure -> if (error.reason == BackupFailure.Reason.NEWER) R.string.qlottocu_newer else R.string.qlottocu_damaged
  is IncompleteLegacyAudio -> R.string.qn_import_incomplete
  is IncompleteLegacyTranscript -> R.string.qn_legacy_missing_transcript
  is SdocxReadException -> when (error.reason) {
    SdocxFailure.UNSUPPORTED_VERSION -> R.string.qlottobt_samsung_version
    SdocxFailure.UNSUPPORTED_LAYOUT -> R.string.qlottobt_samsung_layout
    SdocxFailure.LIMIT -> R.string.qlottobt_samsung_limit
    SdocxFailure.INTEGRITY -> R.string.qlottobt_samsung_broken
    SdocxFailure.FORMAT -> R.string.qlottobt_samsung_format
  }
  else -> null
}
/** The whole library of the app which came before, among other files. */
internal class OldLibraryAlone : IOException()
/** More text than a note takes. It is refused as a whole: a note which stops in the middle would look like all of it. */
internal class ImportTextTooLong : IOException()
private const val MAX_TEXT_BYTES = 8L shl 20
private const val MAX_TEXT_CHARS = 512_000
private const val HEAD_BYTES = 8192
internal class UnavailableAudio(cause: Throwable) : IOException(cause)
internal class UnsupportedVoice(cause: Throwable) : IOException(cause)

internal class NotebookFiles(
  private val context: Context,
  private val store: NotebookStore,
  private val media: NotebookMedia,
  /** Who draws the pages of a note, when it is not the printer of Android. */
  private val pages: (suspend (NotebookDocument, File) -> Unit)? = null,
) {
  private val resolver = context.contentResolver
  private val printer = NotebookPrint(context, media)
  /** Lotto CV · The same notes, for an assistant. */
  val assistant by lazy {
    AssistantExport(context, store) { note, file ->
      val whole = note.pages.withIndex().associate { it.value.id to it.index + 1 }
      if (pages != null) { pages.invoke(note, file); whole to note.pages.size } else {
        var sheets = whole to note.pages.size
        file.outputStream().buffered().use { printer.writePdf(listOf(note), it, searchable = true, asTheyAre = true) { first, count -> sheets = first to count } }
        sheets
      }
    }
  }

  suspend fun receive(uri: Uri, target: File, max: Long) {
    val task = currentCoroutineContext()
    val input = try {
      resolver.openInputStream(uri)
    } catch (denied: SecurityException) {
      // The other app has taken its permission back. It says nothing about protected recordings.
      throw IOException(denied)
    } ?: throw IOException("Unreadable document")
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
            if (available < (32L shl 20)) throw NoImportSpace()
            checkAt = count + (8L shl 20)
          }
          require(count <= max) { "Document too large" }
          output.write(buffer, 0, read)
        }
        // The last answer can take a long time too.
        task.ensureActive()
        require(count > 0)
      }
    }
  }

  private fun displayName(uri: Uri): String = if (uri.scheme == "file") uri.lastPathSegment.orEmpty() else runCatching {
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
      if (cursor.moveToFirst()) cursor.getString(0) else null
    }
  }.getOrNull().orEmpty()

  /** Not only by the size it declares: some places say zero of a file they have not fetched yet. */
  private fun isEmpty(uri: Uri): Boolean = runCatching {
    val size = resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
      if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
    }
    size == 0L && resolver.openInputStream(uri)?.use { it.read() } == -1
  }.getOrDefault(false)

  internal fun title(uri: Uri): String {
    return displayName(uri).substringBeforeLast('.').filterNot(Char::isISOControl).trim().take(200)
      .trimEnd { it.isHighSurrogate() }
  }

  private fun mime(uri: Uri): String? =
    runCatching { resolver.getType(uri) }.getOrNull()?.substringBefore(';')?.trim()?.lowercase()

  private fun looksMarkdown(uri: Uri): Boolean {
    val name = displayName(uri).lowercase()
    val mime = mime(uri)
    return name.endsWith(".md") || name.endsWith(".markdown") || mime == "text/markdown" || mime == "text/x-markdown"
  }

  internal fun looksText(uri: Uri): Boolean = displayName(uri).endsWith(".txt", ignoreCase = true) || mime(uri) == "text/plain"

  /**
   * Whether [prepare] knows a file which is neither a photo nor a PDF: an archive, a recording, Markdown. Only the first
   * bytes and the name count, because the type declared by another app can be wrong. [head] is a scratch file.
   */
  internal suspend fun importable(uri: Uri, head: File): Boolean {
    if (looksMarkdown(uri)) return true
    try {
      (resolver.openInputStream(uri) ?: return false).use { input ->
        head.outputStream().use { output ->
          val buffer = ByteArray(HEAD_BYTES)
          var left = HEAD_BYTES
          while (left > 0) {
            currentCoroutineContext().ensureActive()
            val read = input.read(buffer, 0, left)
            if (read < 0) break
            output.write(buffer, 0, read)
            left -= read
          }
        }
      }
      return head.readBytes().let { MimeSniffer.isZip(it) || VoiceConvert.recognizes(it) }
    } finally {
      head.delete()
    }
  }

  /** A file which says to be a text, in the encoding it was saved in. Null when it is something else, whatever its name. */
  private fun textOf(uri: Uri, source: File): Pair<String, ByteArray>? {
    if (!looksMarkdown(uri) && !looksText(uri)) return null
    if (source.length() > MAX_TEXT_BYTES) throw ImportTextTooLong()
    val bytes = source.readBytes()
    // What is neither UTF-8 nor UTF-16 comes from an older Windows, whose quotation marks Latin-1 does not have.
    val charset = PlainTextExtractor.detectCharset(bytes).let { if (it == Charsets.ISO_8859_1) Charset.forName("windows-1252") else it }
    val text = String(bytes, charset).removePrefix("\uFEFF")
    return if ('\u0000' in text) null else text to bytes
  }

  private fun plainNote(text: String, title: String, folder: String): NotebookDocument {
    val words = try {
      SharedText.read(PlainTextExtractor.normalizeNewlines(text), MAX_TEXT_CHARS)
    } catch (_: SharedTextTooLong) {
      throw ImportTextTooLong()
    }
    return NotebookDocument(info = NoteInfo(title = title, folderId = folder), pages = listOf(NotePage(text = words ?: PageText())))
  }

  /** A recording as it is, when it is of the kind the app writes. Otherwise it is written again, without touching the one which was chosen. */
  private fun voice(source: File, scratch: File, title: String, folder: String, checkCancelled: () -> Unit): PreparedVoice {
    if (VoiceImport.recognizes(source)) try {
      return VoiceImport.prepare(source, scratch, title, folder, checkCancelled)
    } catch (cancelled: java.util.concurrent.CancellationException) {
      throw cancelled
    } catch (failure: Exception) {
      // An M4A of another app, with its silence at the beginning or another profile, or one which says less than it should.
      if (failure.isNoSpace()) throw NoImportSpace()
    }
    val own = File(scratch, "converted.m4a")
    try {
      if (scratch.usableSpace < (64L shl 20)) throw NoImportSpace()
      VoiceConvert.convert(source, own, checkCancelled)
      return VoiceImport.prepare(own, scratch, title, folder, checkCancelled)
    } catch (cancelled: java.util.concurrent.CancellationException) {
      throw cancelled
    } catch (failure: Exception) {
      if (failure.isNoSpace() || scratch.usableSpace < (32L shl 20)) throw NoImportSpace()
      throw UnsupportedVoice(failure)
    } finally {
      own.delete()
    }
  }

  /** The words of a Word file, with its titles, lists and tables. The file itself stays in the note, as it is. */
  private fun wordNote(source: File, original: Asset, title: String, folder: String, checkCancelled: () -> Unit): NotebookDocument {
    val words = try { HtmlText.readAll(WordHtml.read(source, checkCancelled), MAX_TEXT_CHARS) } catch (_: HtmlText.TooLong) { throw ImportTextTooLong() }
    return NotebookDocument(info = NoteInfo(title = title, folderId = folder), pages = listOf(NotePage(text = words)), originals = listOf(original))
  }

  suspend fun prepare(
    uri: Uri,
    folder: String,
    reviewVoice: Boolean = false,
    knownSamsung: ((String) -> Boolean)? = null,
  ): ImportPreview {
    val task = currentCoroutineContext()
    val temp = Files.createTempDirectory(context.cacheDir.toPath(), "quaderno-import-").toFile()
    /** «Annulla» still counts while the note is being written: until it is in the library. */
    fun publish(note: NotebookDocument, assets: Map<String, File> = emptyMap()): ImportPreview {
      task.ensureActive()
      return ImportPreview(temp, folder, listOf(store.saveNew(note, assets) { task.ensureActive() }), emptyMap(), IncomingKind.PUBLISHED)
    }
    try {
      // It can be as large as the whole device: it is not copied only to say no.
      if (OldLibraryImport.recognizes(context, uri)) throw OldLibraryAlone()
      val source = File(temp, "selected")
      receive(uri, source, 256L shl 30)
      val prefix = source.inputStream().use { input ->
        val head = ByteArray(12)
        head.copyOf(input.read(head).coerceAtLeast(0))
      }
      if (MimeSniffer.isZip(prefix)) {
        val scratch = File(temp, "staging").also { check(it.mkdir()) }
        ArchiveLimits.check(source, allowSamsungTrailer = true)
        val samsung = ZipFile(source).use { it.getEntry("note.note") != null }
        if (samsung) {
          val converted = SamsungImport.prepare(source, scratch) { task.ensureActive() }
          val original = converted.document.originals.single { it.mime == "application/sdocx" }
          val uncertain = try {
            val known = knownSamsung?.invoke(original.sha256) ?: store.samsungSources(setOf(original.sha256)).isNotEmpty()
            if (known) throw SamsungAlreadyImported()
            false
          } catch (unknown: SamsungCheckUnavailable) {
            if (knownSamsung != null) throw unknown
            true
          }
          return ImportPreview(temp, folder, listOf(converted.document.withFlowingText(context, imported = true)), converted.assets, IncomingKind.SAMSUNG,
            samsungCheckFailed = uncertain, samsung = if (knownSamsung == null) converted else null)
        }
        if (NotebookArchive.isNativeVersionTwoOrNewer(source)) {
          val prepared = PreparedCurrent.read(source).reviewAudio(scratch, { task.ensureActive() }) { asset, file ->
            VoiceImport.acceptableTimes(asset, file, scratch) { task.ensureActive() }
          }
          task.ensureActive()
          val review = ImportPreview(temp, folder, prepared.documents, emptyMap(), IncomingKind.PORTABLE, portable = prepared)
          if (review.unverifiedRecordings > 0 ||
            reviewVoice && prepared.documents.any { it.recordings.any { voice -> voice.canTranscribe } }) return review
          val stored = try {
            prepared.commit(store, folder) { task.ensureActive() }
          } finally {
            for (note in prepared.documents) if (note.info.locked) WaveformCache.forget(note.audioDigests())
          }
          return ImportPreview(temp, folder, stored, emptyMap(), IncomingKind.PUBLISHED)
        }
        if (WordHtml.isWord(source)) {
          val original = Asset(NotebookArchive.sha256(source), source.length(), NotebookFormat.WORD.mime)
          return publish(wordNote(source, original, title(uri), folder) { task.ensureActive() }, mapOf(original.sha256 to source))
        }
        val legacy = LegacyNotebookImport.prepare(source, scratch, folder) { task.ensureActive() }
        return ImportPreview(temp, folder, legacy.documents, legacy.assets, IncomingKind.LEGACY, legacy.warnings)
      }
      if (VoiceConvert.recognizes(prefix)) {
        val scratch = File(temp, "staging").also { check(it.mkdir()) }
        val voice = voice(source, scratch, title(uri), folder) { task.ensureActive() }
        // What is waiting to be confirmed is its copy: not two of them.
        if (voice.files.values.none { it == source }) source.delete()
        return ImportPreview(temp, folder, listOf(voice.document), voice.files, IncomingKind.VOICE)
      }
      val pdf = prefix.take(5).toByteArray().contentEquals("%PDF-".toByteArray())
      val words = if (pdf) null else textOf(uri, source)
      if (words != null && !looksMarkdown(uri)) {
        return publish(plainNote(words.first, title(uri), folder))
      }
      if (words != null) {
        val (markdownText, rawBytes) = words
        val prepared = NotebookMarkdownImport.parse(
          markdown = markdownText,
          title = title(uri).ifBlank { null },
          folderId = folder,
          preserveOriginal = true,
          rawOriginalBytes = rawBytes,
        )
        if (MarkdownImportWarning.TRUNCATED_LARGE_INPUT in prepared.warnings) throw ImportTextTooLong()
        val origAsset = prepared.originalAsset
        val origBytes = prepared.originalBytes
        val assets = if (origAsset != null && origBytes != null) {
          val rawFile = File(temp, "original.md").apply { writeBytes(origBytes) }
          mapOf(origAsset.sha256 to rawFile)
        } else emptyMap()
        return publish(prepared.document, assets)
      }
      if (!pdf && mime(uri)?.startsWith("audio/") == true) throw UnsupportedVoice(IOException("Not a sound which is known"))
      val page = if (pdf) {
        media.pdfNote(source, title(uri), folder)
      } else {
        media.imageNote(source, title(uri), folder)
      }
      val asset = page.assets().single()
      return publish(page, mapOf(asset.sha256 to source))
    } catch (failure: Throwable) {
      temp.deleteRecursively()
      throw failure
    }
  }

  fun confirm(
    preview: ImportPreview,
    transcribe: Boolean = false,
    route: TranscriptionPreferences? = null,
    staging: Boolean = false,
  ): List<NotebookDocument> {
    check(!preview.published && (!staging || !transcribe))
    preview.portable?.let { return it.commit(store, preview.folder, transcribe, route) }
    val open = { asset: Asset -> preview.files.getValue(asset.sha256).inputStream() }
    if (preview.kind == IncomingKind.SAMSUNG && !staging && !preview.allowRetryDuplicate) {
      return listOf(store.importSamsung(preview.documents.single(), preview.folder, transcribe, route,
        preview.samsungCheckFailed, open))
    }
    return store.importCopies(preview.documents, preview.folder, transcribe, route, open = open)
  }

  fun fileName(info: NoteInfo?, format: NotebookFormat): String {
    val base = info?.title?.takeIf { it.isNotBlank() } ?: context.getString(
      if (info == null) R.string.qn_collection else R.string.note_untitled)
    return base.map { if (it.isISOControl() || it in "/\\:*?\"<>|") '_' else it }.joinToString("").trim()
      .take(64).trimEnd { it.isHighSurrogate() || it == '.' }.ifEmpty { context.getString(R.string.note_untitled) } + "." + format.extension
  }

  suspend fun printFile(note: NotebookDocument, file: File) {
    if (note.info.locked) throw LockedNoteActionBlocked()
    require(note.draft == null && note.info.trashedAt == null)
    val expected = mapOf(note.info.id to note.revision)
    file.outputStream().buffered().use { printer.writePdf(listOf(note), it) }
    if (store.revisions(expected.keys.toList()) { if (it.locked) throw LockedNoteActionBlocked(); true } != expected) throw StaleRevision()
    check(file.length() > 0L)
  }

  private suspend fun prepareCopy(
    ids: List<String>,
    format: NotebookFormat,
    prepared: File,
    pageBreaks: Map<String, List<Float>> = emptyMap(),
    oversizedPolicy: OversizedPolicy = OversizedPolicy.SPLIT,
  ) {
    val task = currentCoroutineContext()
    val job = requireNotNull(task[Job])
    task.ensureActive()
    val unlockedOnly: (NoteInfo) -> Boolean = { info ->
      if (info.locked) throw LockedNoteActionBlocked()
      true
    }
    when (format) {
      NotebookFormat.PN -> store.export(ids, prepared, images = media, pdf = { source, indices, destination ->
        runBlocking(job) { media.writeBackgrounds(source, indices, destination) }
      }, audio = object : AudioProjection {
        override fun project(part: RecordingPart, source: File, target: File): String {
          task.ensureActive()
          return readable { CurrentAudio.project(part, source, target) }
        }
        override fun lasting(written: File) = readable { CurrentAudio.lasting(written) }
        private fun <T> readable(read: () -> T): T = try {
          read()
        } catch (error: Exception) {
          task.ensureActive()
          throw UnavailableAudio(error)
        }
      }, allowed = unlockedOnly)
      NotebookFormat.PDF -> {
        require(ids.size <= 512)
        val notes = store.loadSelection(ids)
        if (notes.any { it.info.locked }) throw LockedNoteActionBlocked()
        prepared.outputStream().buffered().use { printer.writePdf(notes, it, pageBreaks, oversizedPolicy, searchable = true) }
      }
      NotebookFormat.WORD -> {
        val note = store.load(ids.single())
        if (note.info.locked) throw LockedNoteActionBlocked()
        media.pdfPages().use { backgrounds ->
          val graphics = printer.WordGraphics(note, backgrounds)
          prepared.outputStream().use { stream ->
            NotebookWord.writeLayers(
              note = note,
              output = stream,
              avoidSplits = true,
              render = { page, top, height, output ->
                runBlocking(job) { graphics.render(page, top, height, output, InkLayer.BEHIND_TEXT) }
              },
              renderTape = { page, top, height, output ->
                runBlocking(job) { graphics.render(page, top, height, output, InkLayer.TAPE) }
              },
            )
          }
        }
      }
      NotebookFormat.ASSISTANT -> assistant.write(ids, prepared)
      NotebookFormat.MARKDOWN -> {
        val note = store.load(ids.single())
        if (note.info.locked) throw LockedNoteActionBlocked()
        prepared.bufferedWriter(Charsets.UTF_8).use { writer ->
          NotebookMarkdown.write(note, writer, labels = markdownLabels(context))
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
    // The system has already made the file which was asked for. If nothing goes into it, it must not stay behind.
    val empty = directory == null && isEmpty(uri)
    val unlockedOnly: (NoteInfo) -> Boolean = { info ->
      if (info.locked) throw LockedNoteActionBlocked()
      true
    }
    for (ids in request.groups) {
      task.ensureActive()
      val prepared = File.createTempFile("quaderno-", "." + format.extension, context.cacheDir)
      var created: DocumentFile? = null
      try {
        val selected = context.noteRevisions(store, ids, unlockedOnly)
        prepareCopy(ids, format, prepared, request.pageBreaks, request.oversizedPolicy)
        if (context.noteRevisions(store, ids, unlockedOnly) != selected) throw StaleRevision()
        if (directory != null) {
          val info = store.inspect(ids.single()).info
          if (info.locked) throw LockedNoteActionBlocked()
          val title = fileName(info, format).substringBeforeLast('.')
          var name = "$title.${format.extension}"
          var suffix = 2
          while (directory.findFile(name) != null) {
            task.ensureActive()
            name = "$title (${suffix++}).${format.extension}"
          }
          created = directory.createFile(format.mime, name) ?: throw IOException("No file created")
        }
        if (context.noteRevisions(store, ids, unlockedOnly) != selected) throw StaleRevision()
        store.deliver(selected, allowed = unlockedOnly) {
          // Only now: opening a file which was there before already empties it.
          val stream = resolver.openOutputStream(created?.uri ?: uri, "wt") ?: throw IOException("Cannot save")
          stream.use { output ->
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
        if (empty) runCatching { DocumentsContract.deleteDocument(resolver, uri) }
        task.ensureActive()
        if (error is UnclassifiedFolder || error is LockedNoteActionBlocked) throw error
        if (directory == null) throw error
        failures[ids.single()] = when (error) {
          is dev.pampa.pampanotes.core.quaderno.word.FigureOutsidePage -> R.string.qn_photo_overflow
          is UnsupportedDocument -> R.string.qmulti_unsupported_action
          is StaleRevision -> R.string.qn_export_changed
          is UnavailableAudio -> R.string.qn_export_voice
          is MissingMedia -> R.string.qlottocu_share_missing
          else -> R.string.qn_export_destination
        }
      } finally {
        prepared.delete()
      }
    }
    return Delivery(completed, failures)
  }
}

internal fun markdownLabels(context: Context) = context.resources.let { words ->
  NotebookMarkdown.Labels(
    recordings = words.getString(R.string.qlottobl_md_recordings),
    recording = { words.getString(R.string.qn_record_name, it) },
    audioMissing = words.getString(R.string.qlottobl_md_audio_missing),
    pdf = { words.getString(R.string.qlottobl_md_pdf, it) },
    image = words.getString(R.string.qlottobl_md_image),
    images = { words.getQuantityString(R.plurals.qlottobl_md_images, it, it) },
    missing = words.getString(R.string.qlottobl_md_missing),
    missingImages = { words.getQuantityString(R.plurals.qlottobl_md_missing_images, it, it) },
    ink = { words.getQuantityString(R.plurals.qlottobl_md_ink, it, it) },
    tape = { words.getQuantityString(R.plurals.qlottobl_md_tape, it, it) },
  )
}
