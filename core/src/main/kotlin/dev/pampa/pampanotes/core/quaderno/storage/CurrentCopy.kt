package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.output.RasterPdf
import java.io.File
import java.io.OutputStream

fun interface AudioProjection {
  fun project(part: RecordingPart, source: File, target: File): String
}

fun interface PdfProjection {
  fun writePages(source: File, indices: List<Int>, writer: RasterPdf)
}

internal class CurrentCopy(
  private val scratch: File,
  private val audio: AudioProjection?,
  private val pdf: PdfProjection?,
  private val images: ImageProjection?,
  private val copy: (String, Asset, OutputStream) -> Unit,
) {
  private val assets = mutableMapOf<String, File>()

  fun open(asset: Asset) = assets.getValue(asset.sha256).inputStream()

  fun prepare(note: NotebookDocument): NotebookDocument {
    require(note.info.trashedAt == null)
    require(note.draft == null) { "Finish the recording before exporting this note" }
    require(note.recordings.none { it.parts.any { part -> part.needsReview } }) { "Unverified recording" }
    require(note.copy(originals = emptyList()).assets().none { it.sha256 in note.missingMedia }) { "Current media unavailable" }
    val id = note.info.id
    val backgrounds = note.pages.mapNotNull { it.pdf }.distinct().groupBy { it.asset }
    val pages = mutableMapOf<PdfBackground, PdfBackground>()
    for ((asset, refs) in backgrounds) {
      val renderer = requireNotNull(pdf) { "A PDF background requires a clean page projection" }
      val prepared = File.createTempFile("pages", ".pdf", scratch)
      original(id, asset) { source ->
        prepared.outputStream().buffered().use { output ->
          val writer = RasterPdf(output, refs.size)
          renderer.writePages(source, refs.map { it.index }, writer)
          writer.finish()
        }
      }
      prepared.requireSignature("%PDF-".encodeToByteArray())
      val clean = include(prepared, "application/pdf")
      refs.forEachIndexed { index, ref -> pages[ref] = PdfBackground(clean, index) }
    }
    val trimmedParts = note.recordings.flatMap { it.parts }.filter { it.isTrimmed }.associateBy { it.id }
    return note.copy(
      info = note.info.copy(folderId = NoteInfo.ROOT, locked = false),
      revision = 0,
      originals = emptyList(),
      missingMedia = emptySet(),
      recordings = note.recordings.map { recording ->
        val cleanedParts = recording.parts.map { cleanAudio(id, it) }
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

  private fun remapAnchor(anchor: AudioAnchor, trimmedParts: Map<String, RecordingPart>): AudioAnchor? {
    val part = trimmedParts[anchor.partId] ?: return anchor
    val start = part.effectiveStartMs
    val end = part.effectiveEndMs
    val duration = part.effectiveDurationMs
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
    val clean = include(target, mime)
    require(!part.isTrimmed || clean.sha256 != part.asset.sha256) { "Unapplied audio trim" }
    return part.copy(
      asset = clean,
      durationMs = if (part.isTrimmed) part.effectiveDurationMs else part.durationMs,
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
