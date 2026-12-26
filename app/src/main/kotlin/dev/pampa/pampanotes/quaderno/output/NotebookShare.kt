package dev.pampa.pampanotes.quaderno.output

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.RectF
import androidx.core.content.FileProvider
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.voice.TranscriptExportFormat
import dev.pampa.pampanotes.core.quaderno.voice.TranscriptFormatter
import dev.pampa.pampanotes.quaderno.QuadernoActivity
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.voiceexport.CurrentAudio
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class PreparedShare(
  val file: File,
  val mime: String,
  val title: String,
  /** With more notes, one file each. */
  val more: List<File> = emptyList(),
) {
  fun delete() = (more + file).forEach { it.delete() }
}

/**
 * N6 · Prepara file temporanei in chiaro (PDF della nota, PNG della pagina o PNG della selezione) dentro
 * `cacheDir/quaderno-share/` e li espone tramite `FileProvider` per `ACTION_SEND` verso le altre app.
 * Rifiuta sempre le note bloccate (D54).
 */
internal class NotebookShare(
  private val context: Context,
  private val media: NotebookMedia,
  private val printer: NotebookPrint = NotebookPrint(context, media),
  private val pdfWriter: (suspend (NotebookDocument, File) -> Unit)? = null,
  private val store: NotebookStore? = null,
) {
  private val app = context.applicationContext ?: context

  suspend fun preparePdf(note: NotebookDocument, title: String): PreparedShare {
    // Written, it can still be lost on the way back, when the window has gone in the meantime.
    var written: File? = null
    try {
      return withContext(Dispatchers.IO) { writePdf(note, title) { written = it } }
    } catch (cancelled: CancellationException) {
      withContext(NonCancellable + Dispatchers.IO) { written?.delete() }
      throw cancelled
    }
  }

  private suspend fun writePdf(note: NotebookDocument, title: String, about: (File) -> Unit): PreparedShare {
    require(!note.info.locked && note.info.trashedAt == null)
    val dir = shareDir(app).apply { mkdirs() }
    pruneOldFiles(dir)
    val file = File(dir, "${safeStem(title)}-${shortId()}.pdf").also(about)
    try {
      val custom = pdfWriter
      if (custom != null) {
        custom(note, file)
      } else {
        file.outputStream().buffered().use { out ->
          // NotebookPrint.writePdf dipinge sempre carta bianca (Color.WHITE) e PrintText in chiaro anche dalla vista scura.
          printer.writePdf(listOf(note), out, searchable = true)
        }
      }
      return PreparedShare(file, "application/pdf", title)
    } catch (error: Throwable) {
      file.delete()
      throw error
    }
  }

  /** Lotto CV · A package made by [write], in the place of the files which are lent to another app. */
  suspend fun prepareAssistant(title: String, write: suspend (File) -> Unit): PreparedShare {
    var written: File? = null
    try {
      return withContext(Dispatchers.IO) {
        val dir = shareDir(app).apply { mkdirs() }
        pruneOldFiles(dir)
        val file = File(dir, "${safeStem(title)}-${shortId()}.zip").also { written = it }
        write(file)
        PreparedShare(file, "application/zip", title)
      }
    } catch (error: Throwable) {
      // Also when it was finished, and nobody waits for it any more.
      withContext(NonCancellable + Dispatchers.IO) { written?.delete() }
      throw error
    }
  }

  suspend fun preparePageImage(
    note: NotebookDocument,
    pageIndex: Int,
    title: String,
    seen: RectF? = null,
  ): PreparedShare =
    withContext(Dispatchers.IO) {
      require(!note.info.locked && note.info.trashedAt == null)
      require(pageIndex in note.pages.indices)
      val dir = shareDir(app).apply { mkdirs() }
      pruneOldFiles(dir)
      val file = File(dir, "${safeStem(title)}-p${pageIndex + 1}-${shortId()}.png")
      try {
        file.outputStream().buffered().use { out ->
          printer.writePageImage(note, pageIndex, out, seen)
        }
        PreparedShare(file, "image/png", title)
      } catch (error: Throwable) {
        file.delete()
        throw error
      }
    }

  suspend fun prepareSelectionImage(
    note: NotebookDocument,
    title: String,
    render: () -> Bitmap?,
  ): PreparedShare =
    withContext(Dispatchers.IO) {
      // L5 · Guardia D54 anche a livello di NotebookShare (come preparePdf e preparePageImage).
      require(!note.info.locked && note.info.trashedAt == null)
      val dir = shareDir(app).apply { mkdirs() }
      pruneOldFiles(dir)
      val file = File(dir, "${safeStem(title)}-sel-${shortId()}.png")
      val bitmap = render() ?: throw IOException("Selezione vuota")
      try {
        file.outputStream().buffered().use { out ->
          if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) throw IOException("Scrittura PNG non riuscita")
        }
        PreparedShare(file, "image/png", title)
      } catch (error: Throwable) {
        file.delete()
        throw error
      } finally {
        bitmap.recycle()
      }
    }

  /**
   * Lotto F (Q7 / T24) · Prepara un file audio pulito (`WAV` o `M4A`, rispettando eventuali ritagli non distruttivi)
   * dentro `cacheDir/quaderno-share/` per `ACTION_SEND`. D54 fail-closed: rifiuta sempre note bloccate o nel cestino.
   */
  suspend fun prepareAudio(
    note: NotebookDocument,
    recordingId: String,
    partId: String,
    title: String,
  ): PreparedShare = withContext(Dispatchers.IO) {
    require(!note.info.locked && note.info.trashedAt == null && note.draft == null)
    val assetStore = requireNotNull(store) { "NotebookStore richiesto per esportare audio" }
    val recording = note.recordings.firstOrNull { it.id == recordingId }
      ?: throw IOException("Registrazione non trovata")
    val part = recording.parts.firstOrNull { it.id == partId }
      ?: throw IOException("Parte audio non trovata")
    require(!part.needsReview && part.asset.sha256 !in note.missingMedia) { "Audio non disponibile" }
    val dir = shareDir(app).apply { mkdirs() }
    pruneOldFiles(dir)
    val tempSource = File(dir, "src-${shortId()}.tmp")
    val tempTarget = File(dir, "out-${shortId()}.tmp")
    var finalFile: File? = null
    try {
      tempSource.outputStream().buffered().use { out ->
        assetStore.copyAsset(note.info.id, part.asset, out)
      }
      val mime = CurrentAudio.project(part, tempSource, tempTarget)
      val ext = when (mime) {
        "audio/wav" -> "wav"
        "audio/mp4" -> "m4a"
        else -> "bin"
      }
      val resolved = File(dir, "${safeStem(title)}-${shortId()}.$ext")
      if (!tempTarget.renameTo(resolved)) {
        tempTarget.copyTo(resolved, overwrite = true)
        tempTarget.delete()
      }
      finalFile = resolved
      PreparedShare(resolved, mime, title)
    } catch (error: Throwable) {
      finalFile?.delete()
      tempTarget.delete()
      throw error
    } finally {
      tempSource.delete()
    }
  }

  /**
   * Lotto F (Q7) · Prepara la trascrizione corrente come `.txt` o `.md` in UTF-8 dentro `cacheDir/quaderno-share/`.
   * D54 fail-closed: rifiuta sempre note bloccate o nel cestino.
   */
  suspend fun prepareTranscript(
    note: NotebookDocument,
    recordingId: String,
    versionId: String?,
    format: TranscriptExportFormat,
    title: String,
  ): PreparedShare = withContext(Dispatchers.IO) {
    require(!note.info.locked && note.info.trashedAt == null)
    val recording = note.recordings.firstOrNull { it.id == recordingId }
      ?: throw IOException("Registrazione non trovata")
    val targetVersionId = versionId ?: recording.currentVersion
    val version = recording.versions.firstOrNull { it.id == targetVersionId }
      ?: throw IOException("Trascrizione non trovata")
    require(version.text.isNotBlank()) { "Trascrizione vuota" }
    val dir = shareDir(app).apply { mkdirs() }
    pruneOldFiles(dir)
    val file = File(dir, "${safeStem(title)}-${shortId()}.${format.ext}")
    try {
      val content = TranscriptFormatter.format(recording, version, format, fallbackTitle = title)
      file.writeText(content, Charsets.UTF_8)
      PreparedShare(file, format.mime, title)
    } catch (error: Throwable) {
      file.delete()
      throw error
    }
  }

  companion object {
    private const val DIRECTORY = "quaderno-share"
    private const val MAX_KEPT_FILES = 12
    private const val OLD_MS = 60 * 60_000L
    private val swept = AtomicBoolean(false)

    fun shareDir(context: Context): File = File(context.cacheDir, DIRECTORY)

    fun sweepOnce(context: Context) {
      if (!swept.compareAndSet(false, true)) return
      clearAll(context)
    }

    /** H1 · Rimuove tutti i file temporanei condivisi in chiaro da `cacheDir/quaderno-share/`. */
    fun clearAll(context: Context) {
      val dir = shareDir(context.applicationContext ?: context)
      dir.listFiles()?.forEach { it.delete() }
    }

    /** Lotto CX · What was lent to another app some time ago: whoever took it has read it by now. */
    fun clearOld(context: Context, keep: PreparedShare? = null, olderThanMs: Long = OLD_MS) {
      val before = System.currentTimeMillis() - olderThanMs
      val leaving = keep?.let { it.more + it.file }.orEmpty()
      shareDir(context.applicationContext ?: context).listFiles()?.forEach { if (it.lastModified() in 1 until before && it !in leaving) it.delete() }
    }

    fun clearAllAsync(context: Context) {
      val app = context.applicationContext ?: context
      CoroutineScope(Dispatchers.IO).launch { clearAll(app) }
    }

    fun buildChooserIntent(context: Context, share: PreparedShare, chooserTitle: String): Intent {
      val uris = (listOf(share.file) + share.more).map { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it) }
      val send = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
        type = share.mime
        if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris.single())
        else putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        putExtra(Intent.EXTRA_SUBJECT, share.title)
        clipData = ClipData.newRawUri(share.title, uris.first()).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
      return Intent.createChooser(send, chooserTitle).apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // It would offer itself, and then refuse a file of its own.
        putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(context, QuadernoActivity::class.java)))
      }
    }

    private fun pruneOldFiles(dir: File) {
      val files = dir.listFiles()?.sortedByDescending { it.lastModified() }.orEmpty()
      if (files.size >= MAX_KEPT_FILES) {
        files.drop(MAX_KEPT_FILES - 1).forEach { it.delete() }
      }
    }

    private fun safeStem(raw: String): String {
      val cleaned = raw.trim().replace(Regex("[^\\p{L}\\p{N}._-]+"), "_").trim('_').take(48).trimEnd { it.isHighSurrogate() }
      return cleaned.ifEmpty { "nota" }
    }

    private fun shortId(): String = UUID.randomUUID().toString().substring(0, 8)
  }
}
