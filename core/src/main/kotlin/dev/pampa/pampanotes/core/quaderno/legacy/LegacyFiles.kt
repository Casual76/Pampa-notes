package dev.pampa.pampanotes.core.quaderno.legacy

import dev.pampa.pampanotes.core.db.FolderEntity
import dev.pampa.pampanotes.core.export.ManifestNote
import dev.pampa.pampanotes.core.importing.PampaBundleArchive
import dev.pampa.pampanotes.core.importing.PampaBundleNote
import dev.pampa.pampanotes.core.importing.PampaNoteContainer
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.encodeToStream

@Serializable
internal data class LegacyMetadata(
  val ancestors: List<FolderEntity>,
  val graph: PampaBundleNote,
  val publicRow: ManifestNote?,
  val sessionIds: Map<String, String>,
  val partIds: Map<String, String>,
  val versionIds: Map<String, String>,
  val version: Int = 1,
)

internal class LegacyFiles(
  private val scratch: File,
  private val checkpoint: () -> Unit,
) {
  private val created = mutableListOf<File>()
  val assets = linkedMapOf<String, File>()

  private fun temporary(): File = File.createTempFile("legacy-", null, scratch).also { created.add(it) }

  fun discard() = created.forEach { it.delete() }

  fun copySource(source: File): File {
    val size = source.length()
    require(size in 1..PampaNoteContainer.MAX_TOTAL_BYTES) { "Invalid legacy archive size" }
    val snapshot = temporary()
    source.inputStream().use { input ->
      snapshot.outputStream().use { output ->
        val buffer = ByteArray(65536)
        var left = size
        while (true) {
          checkpoint()
          val n = input.read(buffer)
          if (n < 0) break
          require(n <= left) { "Legacy archive changed" }
          output.write(buffer, 0, n)
          left -= n
        }
        require(left == 0L) { "Legacy archive changed" }
      }
    }
    return snapshot
  }

  fun extract(zip: ZipFile, read: PampaBundleArchive.Read, rows: Map<String, ManifestNote>) {
    val verified = hashMapOf<String, Pair<Long, String>>()
    fun stage(path: String, bytes: Long, digest: String) {
      checkpoint()
      val previous = verified.putIfAbsent(path, bytes to digest)
      if (previous != null) {
        require(previous.first == bytes && previous.second == digest) { "Conflicting legacy attachment" }
        return
      }
      require(bytes in 0..NotebookDocument.MAX_ASSET) { "Unsupported legacy attachment size" }
      val entry = requireNotNull(zip.getEntry(read.root + path))
      val existing = assets[digest]
      require(existing == null || existing.length() == bytes) { "Conflicting legacy attachment sizes" }
      val target = if (existing == null && bytes > 0) temporary() else null
      zip.getInputStream(entry).use { input ->
        target?.outputStream().use { output ->
          PampaBundleArchive.verify(input, bytes, digest, checkpoint, output, entry.crc)
        }
      }
      if (target != null) assets[digest] = target
    }
    for (note in read.data.notes) {
      for (attachment in note.attachments) {
        val path = attachment.path ?: continue
        stage(path, attachment.bytes, requireNotNull(attachment.sha256).lowercase())
      }
      val row = rows[note.note.id] ?: continue
      val sources = note.attachments.filter { !it.audio && it.path != null }.associateBy { it.id }
      val paths = sources.values.mapTo(hashSetOf()) { it.path }
      require(row.files.all { it.kind != "handwriting" || it.path in paths }) { "Unassociated legacy page" }
      val identities = note.sources.mapNotNullTo(hashSetOf()) { source ->
        sources[source.id]?.let { Triple(source.originalName, it.bytes, it.sha256?.lowercase()) }
      }
      for (source in row.sources) {
        val path = source.file ?: continue
        if (path in paths) continue
        val digest = source.sha256.lowercase()
        require(Triple(source.name, source.bytes, digest) in identities) { "Unassociated legacy source" }
        stage(path, source.bytes, digest)
      }
    }
  }

  @OptIn(ExperimentalSerializationApi::class)
  fun metadata(value: LegacyMetadata): Asset {
    val graph = value.graph
    val portable = graph.copy(
      note = graph.note.copy(bundleBodyBase = null, bundleNativeAdopted = null),
      sessions = graph.sessions.map { it.copy(transcribingOn = null, transcribingSince = null) },
      parts = graph.parts.map { it.copy(fileName = "", archivedAt = 0) },
      sources = graph.sources.map { it.copy(storedFileName = null, archivedAt = 0) },
    )
    val file = temporary()
    val digest = MessageDigest.getInstance("SHA-256")
    DigestOutputStream(file.outputStream(), digest).use { output ->
      val sink = object : OutputStream() {
        override fun write(b: Int) = output.write(b)
        override fun write(buffer: ByteArray, offset: Int, length: Int) {
          checkpoint()
          output.write(buffer, offset, length)
        }
      }
      PampaBundleArchive.json.encodeToStream(LegacyMetadata.serializer(), value.copy(graph = portable), sink)
    }
    val asset = Asset(digest.digest().toHexString(), file.length(), "application/vnd.pampa.legacy-note+json")
    if (assets.putIfAbsent(asset.sha256, file) != null) Files.delete(file.toPath())
    return asset
  }
}
