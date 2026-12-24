package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.archives.ArchiveLimits
import dev.pampa.pampanotes.core.importing.PampaBundleArchive
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import java.io.File
import java.util.zip.ZipFile

/** The approval dialog owns a private file and the exact documents the user reviewed. */
class PreparedCurrent private constructor(
  private val file: File,
  val documents: List<NotebookDocument>,
  private val checkedAudio: Boolean = false,
) {
  fun reviewAudio(
    scratch: File,
    checkCancelled: () -> Unit = {},
    inspect: (Asset, File) -> LongRange?,
  ): PreparedCurrent {
    val parts = documents.asSequence().flatMap { it.recordings }.flatMap { it.parts }
    val audio = parts.map { it.asset }.toSet()
    if (audio.isEmpty()) return this
    ArchiveLimits.check(file)
    val times = ZipFile(file).use { zip ->
      audio.associateWith { asset ->
        checkCancelled()
        val copy = File.createTempFile("validate-", ".audio", scratch)
        try {
          val entry = requireNotNull(zip.getEntry(NotebookArchive.blob(asset.sha256)))
          zip.getInputStream(entry).use { input ->
            copy.outputStream().use { out ->
              PampaBundleArchive.verify(input, asset.bytes, asset.sha256, checkCancelled, out, entry.crc)
            }
          }
          inspect(asset, copy)
        } finally {
          copy.delete()
        }
      }
    }
    return PreparedCurrent(file, documents.map { note ->
      note.copy(recordings = note.recordings.map { recording ->
        recording.copy(parts = recording.parts.map { part ->
          val range = times[part.asset]
          if (range == null || part.durationMs !in range) part.copy(needsReview = true) else part
        })
      })
    }, checkedAudio = true)
  }

  fun commit(
    store: NotebookStore,
    folderId: String,
    transcribe: Boolean = false,
    consentPath: TranscriptionPreferences? = null,
    checkCancelled: () -> Unit = {},
  ): List<NotebookDocument> {
    require(!transcribe || checkedAudio && documents.any { it.recordings.any { voice -> voice.canTranscribe } })
    ArchiveLimits.check(file)
    return ZipFile(file).use { zip ->
      // Publication rechecks every requested byte count and hash against the approved graph.
      store.importCopies(documents, folderId, transcribe, consentPath, checkCancelled) { asset ->
        zip.getInputStream(requireNotNull(zip.getEntry(NotebookArchive.blob(asset.sha256))))
      }
    }
  }

  companion object {
    fun read(source: File) = PreparedCurrent(source, NotebookArchive.readCurrent(source))
  }
}
