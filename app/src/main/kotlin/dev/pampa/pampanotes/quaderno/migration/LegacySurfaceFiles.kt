package dev.pampa.pampanotes.quaderno.migration

import dev.pampa.pampanotes.core.db.FolderEntity
import dev.pampa.pampanotes.core.db.NoteEntity
import dev.pampa.pampanotes.core.db.SourceEntity
import dev.pampa.pampanotes.core.db.SourceKind
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.READ
import java.security.MessageDigest

/** A single note in an already isolated snapshot. Never discover live app files or use a content URI. */
internal data class LegacySurfaceSource(
  val directory: File,
  val note: NoteEntity,
  val ancestors: List<FolderEntity>,
  val sources: List<SourceEntity>,
) {
  fun validate() {
    val seen = hashSetOf<String>()
    var parent: String? = null
    for (folder in ancestors) {
      if (folder.kind != FolderEntity.KIND_SCHOOL || folder.parentId != parent || !seen.add(folder.id)) {
        throw SecurityException("Incomplete or protected section")
      }
      parent = folder.id
    }
    if (parent != note.folderId) throw SecurityException("Unclassified legacy surface")
  }

  fun find(id: String): SourceEntity? {
    if (!NotebookDocument.validId(id)) return null
    return sources.singleOrNull { it.id == id }?.takeIf { it.noteId == note.id }
  }
}

internal data class LegacyBlob(val asset: Asset, val file: File)

internal class LegacySurfaceFiles(
  private val root: File,
  private val scratch: File,
  private val checkpoint: () -> Unit,
) {
  private val staged = linkedMapOf<String, LegacyBlob>()
  // The attachment and its own sidecars belong to the note. A base stays provisional until R36 rebuilds the saved
  // pixels from it: a different photo with a valid digest is only a comparison and never joins the originals.
  private val attributed = hashSetOf<String>()
  val originals get() = staged.values.filter { it.asset.sha256 in attributed }.map { it.asset }

  fun file(asset: Asset): File {
    checkpoint()
    val blob = staged.getValue(asset.sha256)
    require(blob.asset == asset)
    return blob.file
  }

  fun attachment(source: SourceEntity, provisional: Boolean = false): LegacyBlob {
    val limit = when (source.kind) {
      SourceKind.IMAGE -> 96L shl 20
      SourceKind.PDF -> 512L shl 20
      else -> throw IOException("Unsupported legacy surface")
    }
    val name = source.storedFileName ?: throw IOException("Missing snapshot entry")
    val expected = Asset(source.sha256.lowercase(), source.sizeBytes, source.mime.lowercase())
    if (expected.bytes !in 1..limit || expected.sha256.length != 64) throw IOException("Invalid legacy attachment")
    // The category picks the limit and the reader picks the type: they must name the same thing.
    val labelled = if (source.kind == SourceKind.PDF) expected.mime == LEGACY_PDF else expected.mime in LEGACY_PHOTOS
    if (!labelled) throw IOException("Mislabelled legacy attachment")
    val blob = copy("sources", name, limit, expected.mime, expected) ?: throw IOException("Unavailable attachment")
    return if (provisional) blob else attribute(blob)
  }

  fun attribute(blob: LegacyBlob): LegacyBlob {
    check(staged[blob.asset.sha256] === blob)
    attributed += blob.asset.sha256
    return blob
  }

  /** Null when absent. A present sidecar that can't be kept (empty, beyond its limit) throws [IOException]. */
  fun drawing(id: String) = copy("ink", "$id.ink", 32L shl 20, "application/vnd.pampa.legacy-ink")?.let(::attribute)

  /** A valid marker is a few bytes. A longer one is still kept, up to 64 KiB, so a damaged one isn't lost. */
  fun marker(id: String) = copy("ink", "$id.base", 64L shl 10, "application/vnd.pampa.legacy-base")?.let(::attribute)

  private fun copy(
    subdirectory: String, name: String, max: Long, mime: String, expected: Asset? = null,
  ): LegacyBlob? {
    checkpoint()
    if (name.isBlank() || name == "." || name == ".." || name.any { it == '/' || it == '\\' || it.isISOControl() }) {
      throw SecurityException("Invalid snapshot entry")
    }
    val parent = root.resolve(subdirectory)
    val path = parent.resolve(name).toPath()
    if (Files.isSymbolicLink(parent.toPath()) || Files.isSymbolicLink(path)) throw SecurityException("Linked snapshot entry")
    if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) return null
    val size = Files.size(path)
    if (size !in 1..max || expected != null && size != expected.bytes) throw IOException("Unusable snapshot entry")
    val target = File.createTempFile("part-", null, scratch)
    var keep = false
    try {
      val digest = MessageDigest.getInstance("SHA-256")
      Files.newInputStream(path, READ, NOFOLLOW_LINKS).use { input ->
        target.outputStream().use { output ->
          var remaining = size
          val buffer = ByteArray(64 * 1024)
          while (true) {
            checkpoint()
            val n = input.read(buffer)
            if (n < 0) break
            if (n > remaining) throw IOException("Snapshot changed")
            output.write(buffer, 0, n)
            digest.update(buffer, 0, n)
            remaining -= n
          }
          if (remaining != 0L) throw IOException("Snapshot changed")
        }
      }
      checkpoint()
      val asset = Asset(digest.digest().toHexString(), size, mime)
      if (expected != null && expected != asset) throw IOException("Snapshot digest mismatch")
      staged[asset.sha256]?.let { old ->
        if (old.asset != asset) throw IOException("Conflicting snapshot entries")
        return old
      }
      val blob = LegacyBlob(asset, target)
      staged[asset.sha256] = blob
      keep = true
      return blob
    } finally {
      if (!keep) Files.deleteIfExists(target.toPath())
    }
  }
}

internal const val LEGACY_PDF = "application/pdf"
internal val LEGACY_PHOTOS = setOf("image/png", "image/jpeg", "image/webp", "image/heif", "image/avif")
