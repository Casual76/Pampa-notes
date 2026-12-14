package dev.pampa.pampanotes.quaderno.migration

import android.content.Context
import dev.pampa.pampanotes.core.db.SourceEntity
import dev.pampa.pampanotes.core.db.SourceKind
import dev.pampa.pampanotes.core.db.SourceStatus
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.media.NotebookImages
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal enum class LegacyInkState {
  EDITABLE, INCOMPLETE, DAMAGED, BASE_UNAVAILABLE, MISMATCH, ORIENTATION, CHECK_LAYERS, CHECK_STYLE, CHECK_PDF,
}

internal class LegacyInkReview(
  /** The safe default, using the existing rendering if an association is uncertain. */
  val document: NotebookDocument,
  /** A separate comparison, never stacked on a baked image or installed implicitly. */
  val alternative: NotebookDocument?,
  val state: LegacyInkState,
  private val files: LegacySurfaceFiles,
  private val checkpoint: () -> Unit,
) {
  // Only what one of the two documents uses. A rejected base stays staged until the end, never reachable from here.
  private val reachable by lazy { (document.assets() + alternative?.assets().orEmpty()).toHashSet() }

  fun open(asset: Asset): InputStream {
    require(asset in reachable) { "Not part of this review" }
    return object : FilterInputStream(files.file(asset).inputStream()) {
      override fun read(): Int {
        checkpoint()
        return super.read()
      }
      override fun read(bytes: ByteArray, off: Int, len: Int): Int {
        checkpoint()
        return super.read(bytes, off, len)
      }
    }
  }
}

/** T09 adapter for one attachment from a private, frozen copy. It does not open Room or publish notes. */
internal class LegacyInkImport(context: Context, private val media: NotebookMedia) {
  private val app = context.applicationContext ?: context

  suspend fun <T> withSurface(
    source: LegacySurfaceSource,
    id: String,
    scratch: File,
    folderId: String,
    permitted: () -> Boolean,
    checkCancelled: () -> Unit = {},
    inspect: (LegacyInkReview) -> T,
  ): T = withContext(Dispatchers.IO) {
    val task = currentCoroutineContext()
    fun checkpoint() {
      task.ensureActive()
      checkCancelled()
      if (!permitted()) throw SecurityException("Access to the snapshot ended")
    }
    checkpoint()
    source.validate()
    require(NotebookDocument.validId(folderId))
    val request = source.find(id) ?: throw SecurityException("Unclassified attachment")
    require(request.originalName.length <= 2048)
    require(source.directory.isDirectory && !Files.isSymbolicLink(source.directory.toPath()))
    require(scratch.isDirectory && !Files.isSymbolicLink(scratch.toPath()))
    val root = source.directory.canonicalFile
    require(!scratch.canonicalFile.toPath().startsWith(root.toPath()))
    val owned = Files.createTempDirectory(scratch.toPath(), "surface-").toFile()
    val ownedKey = owned.canonicalFile
    activeSurfaces.add(ownedKey)
    var inFlight: Throwable? = null
    try {
      val files = LegacySurfaceFiles(root, owned, ::checkpoint)
      val current = files.attachment(request)
      val info = NoteInfo(title = request.originalName, folderId = folderId,
        createdAt = request.importedAt, updatedAt = request.importedAt)
      // An unusable rendering is one outcome, whatever the decoder or the label got wrong: there is nothing to show.
      val flat = try {
        uneditable(current, info, ::checkpoint)
      } catch (failure: IllegalArgumentException) {
        throw IOException("Unusable legacy rendering", failure)
      }
      checkpoint()
      // A sidecar that is present but can't be staged (empty, oversized, the same bytes as the other one, rewritten
      // while copying) only costs the conversion. The rendering and the other sidecar stay staged and kept.
      var damaged = false
      fun sidecar(stage: () -> LegacyBlob?): LegacyBlob? = try {
        stage()
      } catch (_: IOException) {
        damaged = true
        null
      }
      val drawing = sidecar { files.drawing(id) }
      val marker = sidecar { files.marker(id) }
      val review = when {
        damaged -> review(files, flat, LegacyInkState.DAMAGED, ::checkpoint)
        drawing == null || marker == null -> review(files, flat, LegacyInkState.INCOMPLETE, ::checkpoint)
        else -> compare(source, files, id, flat, current, marker, drawing, ::checkpoint)
      }
      checkpoint()
      inspect(review)
    } catch (failure: Throwable) {
      inFlight = failure
      throw failure
    } finally {
      // Never replace the cancellation, revocation or failure that ended the visit, and never fail a visit that
      // already succeeded: the caller may have published its result, and a retry would import it twice. The
      // leftover keeps its "surface-" name in [scratch] for the caller to sweep.
      try {
        if (!owned.deleteRecursively()) {
          inFlight?.addSuppressed(IllegalStateException("Cannot release the annotation snapshot"))
        }
      } finally {
        activeSurfaces.remove(ownedKey)
      }
    }
  }

  private suspend fun compare(
    source: LegacySurfaceSource, files: LegacySurfaceFiles, id: String, flat: NotebookDocument,
    current: LegacyBlob, marker: LegacyBlob, drawing: LegacyBlob, checkpoint: () -> Unit,
  ): LegacyInkReview {
    fun keep(state: LegacyInkState) = review(files, flat, state, checkpoint)
    val raw = readLegacyInk(drawing.file, checkCancelled = checkpoint) ?: return keep(LegacyInkState.DAMAGED)
    val origin = marker.file.readText()
    val base = when {
      origin == "BLANK" -> null
      origin.startsWith("BASE:") -> {
        val expected = source.find(origin.removePrefix("BASE:")) ?: return keep(LegacyInkState.BASE_UNAVAILABLE)
        // The base must be another file: the same bytes are the annotated rendering, and the strokes would be
        // drawn twice. Its category, its type and the rendering's family must also agree.
        if (expected.id == id || expected.status != SourceStatus.OK || !expected.isBaseFor(current.asset.mime) ||
          expected.sha256.lowercase() == current.asset.sha256) {
          return keep(LegacyInkState.BASE_UNAVAILABLE)
        }
        // Provisional until R36 reproduces the saved pixels from it.
        try {
          files.attachment(expected, provisional = true)
        } catch (_: IOException) {
          return keep(LegacyInkState.BASE_UNAVAILABLE)
        }
      }
      // Neither marker the old engine wrote: the sidecar is damaged, not the base missing.
      else -> return keep(LegacyInkState.DAMAGED)
    }
    checkpoint()
    val foundation = try {
      when {
        base == null -> {
          val baked = flat.pages.singleOrNull()
          if (baked == null || baked.pdf != null || baked.width != 1190f || baked.height != 1684f) {
            return keep(LegacyInkState.MISMATCH)
          }
          flat.copy(pages = listOf(NotePage(width = 595f, height = 842f)))
        }
        else -> {
          if (base.asset.mime.startsWith("image/") && !base.file.unrotatedLegacyPhoto()) {
            return keep(LegacyInkState.ORIENTATION)
          }
          val original = uneditable(base, flat.info, checkpoint)
          if (original.pages.size != flat.pages.size || original.pages.indices.any {
            original.pages[it].width != flat.pages[it].width || original.pages[it].height != flat.pages[it].height
          }) return keep(LegacyInkState.MISMATCH)
          original
        }
      }
    } catch (_: IOException) {
      return keep(LegacyInkState.BASE_UNAVAILABLE)
    } catch (_: IllegalArgumentException) {
      return keep(LegacyInkState.BASE_UNAVAILABLE)
    }
    val pages = legacyInkPages(foundation.pages, raw, checkpoint) ?: return keep(LegacyInkState.MISMATCH)
    val proposed = foundation.copy(pages = pages)
    checkpoint()
    if (current.asset.mime == LEGACY_PDF) {
      // The old engine rasterized its PDF background. Matching pages and offsets are
      // necessary, but don't establish that this sidecar belongs to that rendering.
      return review(files, flat, LegacyInkState.CHECK_PDF, checkpoint, proposed)
    }
    val same = try {
      matchesLegacySurface(app, current.asset, pages.single(), base, raw, checkpoint)
    } catch (_: IOException) { false }
    if (!same) return keep(LegacyInkState.MISMATCH)
    // R36 rebuilt the saved pixels from this base and these strokes: from here on it's the note's own original.
    base?.let(files::attribute)
    if (mayReorderHighlight(raw, checkpoint)) {
      return review(files, flat, LegacyInkState.CHECK_LAYERS, checkpoint, proposed)
    }
    // The association holds, but Quaderno must also paint these tools like R36 did. A probe that fails is a review.
    if (!legacyStylesMatch(raw, checkpoint)) {
      return review(files, flat, LegacyInkState.CHECK_STYLE, checkpoint, proposed)
    }
    return review(files, proposed, LegacyInkState.EDITABLE, checkpoint)
  }

  private suspend fun uneditable(blob: LegacyBlob, info: NoteInfo, checkpoint: () -> Unit): NotebookDocument {
    val page = when (blob.asset.mime) {
      // The staged digest is already verified: don't hash it again, and stop between pages on revocation.
      LEGACY_PDF -> return media.pdfNote(blob.file, info.title, info.folderId, blob.asset, checkpoint).copy(info = info)
      in LEGACY_PHOTOS -> {
        val h = NotebookImages.inspect(blob.file)
        require(h.mime == blob.asset.mime)
        val image = PageImage(asset = blob.asset, left = 0f, top = 0f,
          width = h.width.toFloat(), height = h.height.toFloat(), locked = true)
        NotePage(width = image.width, height = image.height, images = listOf(image))
      }
      else -> throw IOException("Unsupported legacy rendering")
    }
    return NotebookDocument(info = info, pages = listOf(page), paginated = true)
  }

  private fun review(
    files: LegacySurfaceFiles, display: NotebookDocument, state: LegacyInkState, checkpoint: () -> Unit,
    candidate: NotebookDocument? = null,
  ): LegacyInkReview {
    fun preserve(note: NotebookDocument): NotebookDocument {
      val active = note.assets().mapTo(hashSetOf()) { it.sha256 }
      return note.copy(originals = files.originals.filterNot { it.sha256 in active }).also { it.validate() }
    }
    return LegacyInkReview(preserve(display), candidate?.let(::preserve), state, files, checkpoint)
  }

  internal companion object {
    private val activeSurfaces = ConcurrentHashMap.newKeySet<File>()

    /**
     * T09 / STATO · Rimuove all'avvio eventuali cartelle temporanee `surface-*` abbandonate da una pulizia
     * fallita in [scratch], senza mai seguire collegamenti simbolici né toccare superfici attive o altre voci.
     */
    fun cleanAbandonedSurfaces(scratch: File) {
      if (!scratch.isDirectory || Files.isSymbolicLink(scratch.toPath())) return
      for (entry in scratch.listFiles().orEmpty()) {
        val path = entry.toPath()
        if (entry.name.startsWith("surface-") && !Files.isSymbolicLink(path) && entry.isDirectory) {
          val canonical = runCatching { entry.canonicalFile }.getOrNull() ?: continue
          if (canonical in activeSurfaces) continue
          deleteTreeNoFollow(entry, maxDepth = 8)
        }
      }
    }

    private fun deleteTreeNoFollow(target: File, maxDepth: Int) {
      val path = target.toPath()
      if (Files.isSymbolicLink(path)) {
        target.delete()
        return
      }
      if (target.isDirectory && maxDepth > 0) {
        for (child in target.listFiles().orEmpty()) {
          deleteTreeNoFollow(child, maxDepth - 1)
        }
      }
      target.delete()
    }

    /** A base PDF only for a PDF rendering, a photo only for a photo, and filed as what it declares to be. */
    private fun SourceEntity.isBaseFor(rendering: String): Boolean {
      val type = mime.lowercase()
      return when (kind) {
        SourceKind.PDF -> rendering == LEGACY_PDF && type == LEGACY_PDF
        SourceKind.IMAGE -> rendering in LEGACY_PHOTOS && type in LEGACY_PHOTOS
        else -> false
      }
    }
  }
}
