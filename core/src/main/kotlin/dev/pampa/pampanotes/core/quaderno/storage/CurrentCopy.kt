package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.output.RasterPdf
import dev.pampa.pampanotes.core.quaderno.output.RasterPdfFull
import java.io.File
import java.io.OutputStream

fun interface AudioProjection {
  fun project(part: RecordingPart, source: File, target: File): String

  /** How long the written file really is, when only the file can say. The note must not promise more than it holds. */
  fun lasting(written: File): Long? = null
}

fun interface PdfProjection {
  fun writePages(source: File, indices: List<Int>, writer: RasterPdf)
}

/** Something of the note is not on this device: a copy for somebody else would not be all of it. */
class MissingMedia : IllegalArgumentException("Current media unavailable")

internal class CurrentCopy(
  private val scratch: File,
  private val audio: AudioProjection?,
  private val pdf: PdfProjection?,
  private val images: ImageProjection?,
  private val drawnBytes: Long = RasterPdf.MAX_BYTES,
  private val copy: (String, Asset, OutputStream) -> Unit,
) {
  private val assets = mutableMapOf<String, File>()

  fun open(asset: Asset) = assets.getValue(asset.sha256).inputStream()

  fun prepare(note: NotebookDocument): NotebookDocument {
    require(note.info.trashedAt == null)
    require(note.draft == null) { "Finish the recording before exporting this note" }
    require(note.recordings.none { it.parts.any { part -> part.needsReview } }) { "Unverified recording" }
    if (note.copy(originals = emptyList()).assets().any { it.sha256 in note.missingMedia }) throw MissingMedia()
    val id = note.info.id
    val backgrounds = note.pages.mapNotNull { it.pdf }.distinct().groupBy { it.asset }
    val pages = mutableMapOf<PdfBackground, PdfBackground>()
    for ((asset, refs) in backgrounds) {
      val renderer = requireNotNull(pdf) { "A PDF background requires a clean page projection" }
      original(id, asset) { source ->
        // A whole book does not fit in one file of drawn pages: the copy holds as many as it takes.
        val parts = ArrayDeque(refs.chunked(PAGES_IN_A_FILE))
        while (parts.isNotEmpty()) {
          val part = parts.removeFirst()
          val prepared = File.createTempFile("pages", ".pdf", scratch)
          try {
            prepared.outputStream().buffered().use { output ->
              val writer = RasterPdf(output, part.size, drawnBytes)
              renderer.writePages(source, part.map { it.index }, writer)
              writer.finish()
            }
          } catch (full: RasterPdfFull) {
            // Scans full of detail weigh more than words: the pages which did not fit go in the next file.
            prepared.delete()
            if (part.size == 1) throw full
            val fitted = full.pages.coerceIn(1, part.size - 1)
            parts.addFirst(part.drop(fitted))
            parts.addFirst(part.take(fitted))
            continue
          }
          prepared.requireSignature("%PDF-".encodeToByteArray())
          val clean = include(prepared, "application/pdf")
          part.forEachIndexed { index, ref -> pages[ref] = PdfBackground(clean, index) }
        }
      }
    }
    val cleaned = note.recordings.flatMap { it.parts }.associate { it.id to cleanAudio(id, it) }
    val trimmedParts = note.recordings.flatMap { it.parts }.filter { it.isTrimmed }
      .associate { it.id to Kept(it, cleaned.getValue(it.id).durationMs) }
    return note.copy(
      info = note.info.copy(folderId = NoteInfo.ROOT, locked = false),
      revision = 0,
      originals = emptyList(),
      missingMedia = emptySet(),
      recordings = note.recordings.map { recording ->
        val cleanedParts = recording.parts.map { cleaned.getValue(it.id) }
        val keptVersions = recording.versions
          .filter { it.id == recording.currentVersion }
          .map { version ->
            if (trimmedParts.isEmpty()) version
            else version.copy(
              anchors = version.anchors.mapNotNull { anchor ->
                remapAnchor(anchor.audio, trimmedParts)?.let { anchor.copy(audio = it) }
              },
            )
          }
        val keptBookmarks = if (trimmedParts.isEmpty()) recording.bookmarks else {
          recording.bookmarks.mapNotNull { bm ->
            remapAnchor(bm.audio, trimmedParts)?.let { bm.copy(audio = it) }
          }
        }
        recording.copy(
          parts = cleanedParts,
          bookmarks = keptBookmarks,
          manuallySelected = false,
          deferred = emptyList(),
          versions = keptVersions,
        )
      },
      pages = note.pages.map { page ->
        val nextText = if (trimmedParts.isEmpty()) page.text else {
          page.text.copy(
            anchors = page.text.anchors.mapNotNull { anchor ->
              remapAnchor(anchor.audio, trimmedParts)?.let { anchor.copy(audio = it) }
            },
          )
        }
        val nextStrokes = if (trimmedParts.isEmpty()) page.strokes else {
          page.strokes.map { stroke ->
            val audio = stroke.audio ?: return@map stroke
            if (audio.partId !in trimmedParts) stroke
            else stroke.copy(audio = remapAnchor(audio, trimmedParts))
          }
        }
        page.copy(
          text = nextText,
          strokes = nextStrokes,
          pdf = page.pdf?.let { pages.getValue(it) },
          images = page.images.map { cleanImage(id, it) },
        )
      },
    )
  }

  private companion object {
    const val PAGES_IN_A_FILE = 256
  }

  /** A part before the cut, and how long what is kept of it lasts in the new file. */
  private class Kept(val part: RecordingPart, val durationMs: Long)

  private fun remapAnchor(anchor: AudioAnchor, trimmedParts: Map<String, Kept>): AudioAnchor? {
    val kept = trimmedParts[anchor.partId] ?: return anchor
    val start = kept.part.effectiveStartMs
    val end = kept.part.effectiveEndMs
    val duration = kept.durationMs
    if (anchor.endMs < start || anchor.startMs > end) return null
    val nextStart = (anchor.startMs - start).coerceIn(0L, duration)
    val nextEnd = (anchor.endMs - start).coerceIn(nextStart, duration)
    return anchor.copy(startMs = nextStart, endMs = nextEnd)
  }

  private fun cleanImage(id: String, image: PageImage): PageImage {
    val renderer = requireNotNull(images) { "An image requires a clean projection" }
    val target = File.createTempFile("image", ".png", scratch)
    original(id, image.asset) { source ->
      target.outputStream().use { renderer.writePng(image, source, it) }
    }
    target.requireSignature(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
    val clean = include(target, "image/png")
    require(image.crop == Crop() || clean.sha256 != image.asset.sha256) { "Unapplied crop" }
    return image.copy(asset = clean, crop = Crop())
  }

  private fun cleanAudio(id: String, part: RecordingPart): RecordingPart {
    val projector = requireNotNull(audio) { "A recording requires a clean projection" }
    val target = File.createTempFile("voice", ".audio", scratch)
    val mime = original(id, part.asset) { source -> projector.project(part, source, target) }
    require(mime.startsWith("audio/"))
    val lasting = if (part.isTrimmed) projector.lasting(target) ?: part.effectiveDurationMs else part.durationMs
    val clean = include(target, mime)
    require(!part.isTrimmed || clean.sha256 != part.asset.sha256) { "Unapplied audio trim" }
    return part.copy(
      asset = clean,
      durationMs = lasting,
      trimStartMs = 0L,
      trimEndMs = null,
    )
  }

  private fun File.requireSignature(bytes: ByteArray) {
    inputStream().use { input -> require(bytes.all { input.read() == (it.toInt() and 255) }) }
  }

  private fun include(file: File, mime: String): Asset {
    require(file.length() in 1..NotebookDocument.MAX_ASSET)
    val asset = Asset(NotebookArchive.sha256(file), file.length(), mime)
    if (assets.putIfAbsent(asset.sha256, file) != null) file.delete()
    return asset
  }

  private fun <T> original(id: String, asset: Asset, project: (File) -> T): T {
    val source = File.createTempFile("original", ".tmp", scratch)
    try {
      source.outputStream().use { copy(id, asset, it) }
      return project(source)
    } finally {
      source.delete()
    }
  }
}
