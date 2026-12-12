package dev.pampa.pampanotes.core.quaderno.legacy

import dev.pampa.pampanotes.core.quaderno.archives.ArchiveLimits
import dev.pampa.pampanotes.core.db.FolderEntity
import dev.pampa.pampanotes.core.db.SourceKind
import dev.pampa.pampanotes.core.export.ExportManifest
import dev.pampa.pampanotes.core.export.ManifestNote
import dev.pampa.pampanotes.core.importing.PampaBundleArchive
import dev.pampa.pampanotes.core.importing.PampaBundleNote
import dev.pampa.pampanotes.core.importing.PampaNoteContainer
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.repo.RawTranscripts
import dev.pampa.pampanotes.core.transcription.VoiceNames
import java.io.File
import java.io.InterruptedIOException
import java.nio.file.Files
import java.util.zip.ZipFile

class PreparedLegacy internal constructor(
  val documents: List<NotebookDocument>,
  val assets: Map<String, File>,
  val warnings: Set<LegacyWarning>,
)

enum class LegacyWarning {
  MARKDOWN_AS_PLAIN_TEXT, SECTION_UNKNOWN, METADATA_PRIVATE_ONLY,
  SOURCES_PRIVATE_ONLY, SOURCES_MISSING, EMPTY_SOURCES_METADATA_ONLY, SURFACES_NOT_EDITABLE,
  AUDIO_DURATION_UNKNOWN, AUDIO_FORMAT_UNVERIFIED, IMPLICIT_RAW_SELECTION,
  TIMINGS_PRIVATE_ONLY, UNSELECTED_VERSIONS_PRIVATE_ONLY,
}

class IncompleteLegacyAudio : IllegalArgumentException("Incomplete legacy audio")
class IncompleteLegacyTranscript : IllegalArgumentException("Missing native legacy transcript")

object LegacyNotebookImport {
  fun prepare(
    source: File,
    scratch: File,
    folderId: String,
    checkCancelled: () -> Unit = {},
  ): PreparedLegacy {
    fun checkpoint() {
      if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Legacy import interrupted")
      checkCancelled()
    }
    checkpoint()
    require(NotebookDocument.validId(folderId) && source.isFile)
    require(!Files.isSymbolicLink(scratch.toPath()) && scratch.list()?.isEmpty() == true) {
      "Legacy import requires an empty private directory"
    }
    val files = LegacyFiles(scratch, ::checkpoint)
    try {
      val snapshot = files.copySource(source)
      ArchiveLimits.check(snapshot)
      val read = PampaBundleArchive.read(snapshot, verifyAttachments = false, checkpoint = ::checkpoint)
      if (read.data.folders.any { it.kind != FolderEntity.KIND_SCHOOL }) {
        throw SecurityException("Legacy recording section requires protected storage")
      }
      require(read.data.notes.size in 1..NotebookArchive.MAX_NOTES) { "Unsupported legacy notebook count" }
      val warnings = linkedSetOf<LegacyWarning>()
      val folders = read.data.folders.associateBy { it.id }
      val documents = ZipFile(snapshot).use { zip ->
        val manifest = readManifest(zip, read, ::checkpoint)
        if (manifest != null && manifest.schema < 3) warnings.add(LegacyWarning.SECTION_UNKNOWN)
        val rows = manifest?.notes.orEmpty().associateBy { it.id }
        read.data.notes.forEach { graph ->
          checkpoint()
          val row = manifest?.let { rows.getValue(graph.note.id) }
          checkAudio(graph, row)
          if (manifest?.schema == 3 && row != null) {
            val sessions = graph.sessions.sortedBy { it.position }
            val transcripts = graph.transcripts.mapTo(hashSetOf()) { it.sessionId }
            for (file in row.files) {
              if (file.kind != "transcript") continue
              val session = file.session?.let { sessions.getOrNull(it - 1) }
              if (session?.id !in transcripts) throw IncompleteLegacyTranscript()
            }
          }
        }
        files.extract(zip, read, rows)
        read.data.notes.map { graph ->
          checkpoint()
          val ancestors = generateSequence(folders.getValue(graph.note.folderId)) { folder ->
            checkpoint()
            folder.parentId?.let(folders::getValue)
          }.toList().asReversed()
          val row = rows[graph.note.id]?.takeIf { manifest?.schema != 3 }
          convert(graph, ancestors, row, folderId, files, warnings, ::checkpoint)
        }
      }
      Files.delete(snapshot.toPath())
      checkpoint()
      return PreparedLegacy(documents, files.assets, warnings)
    } catch (failure: Throwable) {
      files.discard()
      throw failure
    }
  }

  private fun readManifest(
    zip: ZipFile,
    read: PampaBundleArchive.Read,
    checkpoint: () -> Unit,
  ): ExportManifest? {
    if (PampaNoteContainer.isNative(zip)) return null
    val bytes = PampaNoteContainer.readEntry(zip, read.root + "manifest.json", PampaNoteContainer.MAX_TEXT_BYTES, checkpoint)
    val manifest = PampaBundleArchive.json.decodeFromString(ExportManifest.serializer(), PampaNoteContainer.utf8(bytes))
    val notes = read.data.notes
    require(manifest.stats.notes == notes.size && manifest.notes.size == notes.size &&
      manifest.notes.map { it.id }.toSet() == notes.map { it.note.id }.toSet()) { "Inconsistent legacy notes" }
    if (manifest.stats.recordings != notes.sumOf { it.parts.size } ||
      manifest.stats.sessions != notes.sumOf { it.sessions.size }) throw IncompleteLegacyAudio()
    return manifest
  }

  private fun checkAudio(graph: PampaBundleNote, row: ManifestNote?) {
    val sessions = graph.parts.groupBy { it.sessionId }
    val audio = graph.attachments.filter { it.audio }.associateBy { it.id }
    val transcripts = graph.transcripts.mapTo(hashSetOf()) { it.sessionId }
    if (graph.sessions.any { it.id !in sessions && it.id !in transcripts } || audio.values.any { it.path == null || it.bytes == 0L }) {
      throw IncompleteLegacyAudio()
    }
    val sources = graph.sources.associateBy { it.id }
    for (attachment in graph.attachments) {
      if (attachment.audio || (attachment.path != null && attachment.bytes > 0L)) continue
      val source = sources.getValue(attachment.id)
      if (source.kind == SourceKind.AUDIO || source.mime.startsWith("audio/", true)) throw IncompleteLegacyAudio()
    }
    if (row == null) return
    val sequences = graph.sessions.sortedBy { it.position }.map { session ->
      sessions[session.id].orEmpty().sortedBy { it.position }.map { requireNotNull(audio.getValue(it.id).path) }
    }
    if (row.sessions.any { it.parts != it.audio.size } || row.sessions.map { it.audio } != sequences) {
      throw IncompleteLegacyAudio()
    }
  }

  private fun convert(
    graph: PampaBundleNote,
    ancestors: List<FolderEntity>,
    publicRow: ManifestNote?,
    folderId: String,
    files: LegacyFiles,
    warnings: MutableSet<LegacyWarning>,
    checkpoint: () -> Unit,
  ): NotebookDocument {
    val note = graph.note
    val info = NoteInfo(title = note.title, folderId = folderId, createdAt = note.createdAt,
      updatedAt = note.updatedAt, pinned = note.pinned, tags = graph.tags.toSet())
    if (note.body.isNotEmpty()) warnings.add(LegacyWarning.MARKDOWN_AS_PLAIN_TEXT)
    if (publicRow != null) {
      require(publicRow.files.all { it.kind != "transcript" || it.session in 1..publicRow.sessions.size }) {
        "Unassociated legacy transcript"
      }
      if (publicRow.files.any { it.startMs != null || it.endMs != null }) warnings.add(LegacyWarning.TIMINGS_PRIVATE_ONLY)
    }
    val audio = graph.attachments.filter { it.audio }.associateBy { it.id }
    val sources = graph.attachments.filterNot { it.audio }.associateBy { it.id }
    val originals = graph.sources.mapNotNull { source ->
      checkpoint()
      val attachment = sources.getValue(source.id)
      if (source.kind in surfaces || source.mime.startsWith("image/", true) || source.mime == "application/pdf") {
        warnings.add(LegacyWarning.SURFACES_NOT_EDITABLE)
      }
      if (attachment.path == null) {
        if (!attachment.fileless) warnings.add(LegacyWarning.SOURCES_MISSING)
        return@mapNotNull null
      }
      if (attachment.bytes == 0L) {
        warnings.add(LegacyWarning.EMPTY_SOURCES_METADATA_ONLY)
        return@mapNotNull null
      }
      warnings.add(LegacyWarning.SOURCES_PRIVATE_ONLY)
      val mime = source.mime.takeIf { it.length in 1..160 } ?: "application/octet-stream"
      Asset(requireNotNull(attachment.sha256).lowercase(), attachment.bytes, mime)
    }
    val parts = graph.parts.groupBy { it.sessionId }
    val versions = graph.transcripts.groupBy { it.sessionId }
    val segments = graph.segments.groupBy { it.transcriptId }
    val sessionIds = graph.sessions.associate { it.id to newId() }
    val partIds = graph.parts.associate { it.id to newId() }
    val versionIds = graph.transcripts.associate { it.id to newId() }
    val recordings = graph.sessions.sortedBy { it.position }.map { session ->
      checkpoint()
      val ordered = parts[session.id].orEmpty().sortedBy { it.position }
      val media = ordered.associate { part ->
        checkpoint()
        val attachment = audio.getValue(part.id)
        if (part.durationMs == 0L) warnings.add(LegacyWarning.AUDIO_DURATION_UNKNOWN)
        val mime = part.mime.takeIf { publicRow == null && it.startsWith("audio/") && it.length in 7..160 }
          ?: "audio/unknown".also { warnings.add(LegacyWarning.AUDIO_FORMAT_UNVERIFIED) }
        val asset = Asset(requireNotNull(attachment.sha256).lowercase(), attachment.bytes, mime)
        part.id to RecordingPart(partIds.getValue(part.id), asset, part.durationMs)
      }
      val history = versions[session.id].orEmpty()
      val selected = session.activeTranscriptId ?: RawTranscripts.newest(history)?.id?.also {
        warnings.add(LegacyWarning.IMPLICIT_RAW_SELECTION)
      }
      if (selected == null && media.isEmpty()) throw IncompleteLegacyTranscript()
      if (selected == null && history.isNotEmpty()) warnings.add(LegacyWarning.UNSELECTED_VERSIONS_PRIVATE_ONLY)
      val names = VoiceNames.decode(session.voiceNames)
      val visible = if (selected == null) emptyList() else history.map { version ->
        checkpoint()
        val voices = mutableListOf<VoiceSpan>()
        val anchors = legacyAnchors(version.text, segments[version.id].orEmpty(), media, names, voices, warnings, checkpoint)
        RecordingVersion(versionIds.getValue(version.id), version.text, version.model, anchors, voices)
      }
      Recording(sessionIds.getValue(session.id), session.title, media.values.toList(), visible, selected?.let(versionIds::getValue))
    }
    warnings.add(LegacyWarning.METADATA_PRIVATE_ONLY)
    val metadata = files.metadata(LegacyMetadata(ancestors, graph, publicRow, sessionIds, partIds, versionIds))
    val document = NotebookDocument(info, pages = listOf(NotePage(text = PageText(note.body))),
      recordings = recordings, originals = originals + metadata)
    checkpoint()
    NotebookArchive.Plan(listOf(document), NotebookArchive.Profile.PRIVATE)
    return document
  }

  private val surfaces = setOf(SourceKind.IMAGE, SourceKind.PDF, SourceKind.SDOCX, SourceKind.DOCX)
}
