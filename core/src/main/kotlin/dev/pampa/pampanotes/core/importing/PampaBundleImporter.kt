package dev.pampa.pampanotes.core.importing

import androidx.room.withTransaction
import dev.pampa.pampanotes.core.db.*
import dev.pampa.pampanotes.core.files.AppFiles
import dev.pampa.pampanotes.core.repo.PersonalScope
import dev.pampa.pampanotes.core.transcription.VoiceNames
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*

@Singleton
class PampaBundleImporter @Inject constructor(
  private val db: PampaDatabase,
  private val files: AppFiles,
  private val audioProbe: PampaBundleAudioProbe = PampaBundleAudioProbe(),
) {
  suspend fun inspect(file: File): PampaBundlePreview = withContext(Dispatchers.IO) {
    val ctx = currentCoroutineContext()
    val read = PampaBundleArchive.read(file, verifyAttachments = false) { ctx.ensureActive() }
    if (read.data.notes.isEmpty()) throw ImportFailureException(ImportFailure.EMPTY)
    PampaBundlePreview(read.data.notes.size,
      read.data.notes.count { db.notes().get(originId(it.note.id)) != null },
      read.data.notes.sumOf { n -> n.attachments.count { it.audio && it.path != null } },
      read.data.notes.sumOf { n -> n.sources.count { s -> s.kind == SourceKind.IMAGE && n.attachments.any { it.id == s.id && !it.audio && it.path != null } } },
      read.data.notes.map { it.note.title }, read.precise, read.warnings, read.data.folders.mapTo(HashSet()) { it.id })
  }

  suspend fun import(
    file: File,
    updateExisting: Boolean = true,
    intoFolderId: String? = null,
    forbidPersonal: suspend () -> Boolean = { false },
    onProgress: (Float, PampaBundleProgress) -> Unit = { _, _ -> },
  ): PampaBundleImportResult = withContext(Dispatchers.IO) {
    val ctx = currentCoroutineContext()
    val checkpoint = { ctx.ensureActive() }
    onProgress(0f, PampaBundleProgress(PampaBundlePhase.VALIDATING))
    // Metadata/reference validation here; each included byte is hashed while it is staged below.
    val read = PampaBundleArchive.read(file, verifyAttachments = false, checkpoint = checkpoint)
    if (read.data.notes.isEmpty()) throw ImportFailureException(ImportFailure.EMPTY)
    onProgress(0.1f, PampaBundleProgress(PampaBundlePhase.VALIDATING))
    val namespace = if (updateExisting) "origin" else UUID.randomUUID().toString()
    val data = remap(read.data, namespace)
    val staging = PampaBundleStaging(files.audio, files.sources)
    var committed = false
    try {
      val stored = staging.stage(file, read.root, data.notes.flatMap { it.attachments }, checkpoint) { progress ->
        onProgress(0.1f + 0.6f * progress, PampaBundleProgress(PampaBundlePhase.STAGING_ATTACHMENTS))
      }
      checkpoint()
      val measured = completeAudioMetadata(data, stored, checkpoint)
      // Keep the commit result and cleanup decision in one cancellation-safe boundary.
      withContext(NonCancellable) {
        val result = db.withTransaction {
          staging.requireProtected()
          persist(
            data = measured,
            intoFolderId = intoFolderId,
            stored = stored,
            checkpoint = checkpoint,
            publicLegacy = PampaBundleWarning.LEGACY_FORMAT in read.warnings,
            forbidPersonal = forbidPersonal,
          ) { p, title -> onProgress(0.7f + 0.29f * p, title) }
        }
        committed = true
        // Reconciliation can reuse an existing canonical file instead of a newly staged legacy copy.
        runCatching {
          val usedAudio = db.audioParts().all().mapTo(HashSet()) { it.fileName }
          val usedSources = db.sources().all().mapNotNullTo(HashSet()) { it.storedFileName }
          staging.files.filter { if (it.parentFile == files.audio) it.name !in usedAudio else it.name !in usedSources }.forEach { it.delete() }
        }.onFailure { android.util.Log.w("PampaNotes", "Unused bundle staging cleanup", it) }
        onProgress(1f, PampaBundleProgress(PampaBundlePhase.IMPORTING_NOTES))
        result.copy(warnings = read.warnings)
      }
    } finally {
      withContext(NonCancellable) {
        if (!committed) staging.cleanup() else staging.release()
      }
    }
  }

  /** Legacy files have no duration metadata. Probe only verified, included files, before Room
   * writes. Keep known native durations so exact exported timing is never replaced by a rounded
   * container estimate. PampaBundleMerge rebases segments against the completed part sequence. */
  internal fun completeAudioMetadata(
    data: PampaBundleData,
    stored: Map<Pair<Boolean, String>, String>,
    checkpoint: () -> Unit = {},
  ): PampaBundleData = data.copy(notes = data.notes.map { note ->
    note.copy(parts = note.parts.map { part ->
      checkpoint()
      val name = stored[true to part.id]
      if (name == null || part.durationMs > 0) part else {
        val info = audioProbe.probe(files.audioFile(name))
        checkpoint()
        require(info.durationMs > 0) { "Cannot determine included audio duration: ${part.id}" }
        part.copy(durationMs = info.durationMs, mime = info.mime?.takeIf { it.startsWith("audio/") || it == "application/ogg" } ?: "application/octet-stream")
      }
    })
  })

  internal suspend fun persist(
    data: PampaBundleData, intoFolderId: String?, stored: Map<Pair<Boolean, String>, String>,
    checkpoint: () -> Unit = {}, publicLegacy: Boolean? = null,
    forbidPersonal: suspend () -> Boolean = { false },
    onProgress: (Float, PampaBundleProgress) -> Unit = { _, _ -> },
  ): PampaBundleImportResult {
    // New entities also need this check: merge/retained-file checks alone cannot catch a
    // staged file that disappeared before its first DB row. The import still holds every
    // staged path here and until the outer transaction and post-commit cleanup finish.
    verifyIncludedFiles(data, stored, checkpoint)
    require(intoFolderId == null || db.folders().get(intoFolderId) != null) { "Destination folder missing" }
    val importedFolders = data.folders.mapTo(HashSet()) { it.id }
    val ancestors = mutableSetOf<String>()
    var ancestor = intoFolderId
    while (ancestor != null) {
      require(ancestor !in importedFolders && ancestors.add(ancestor)) { "Destination cannot be inside the imported hierarchy" }
      ancestor = db.folders().get(ancestor)?.parentId
    }
    val oldFolders = db.folders().all().associateBy { it.id }
    val plannedFolders = PampaBundleFolderPlan.build(oldFolders.values.toList(), data.folders, intoFolderId, publicLegacy)
    if (forbidPersonal()) {
      val existingPersonal = PersonalScope.folderIds(oldFolders.values.toList())
      val mergedFolders = oldFolders.toMutableMap().apply { plannedFolders.forEach { put(it.id, it) } }.values.toList()
      val resultingPersonal = PersonalScope.folderIds(mergedFolders)
      if (intoFolderId != null && (intoFolderId in existingPersonal || intoFolderId in resultingPersonal)) {
        throw SecurityException("La sezione Registrazioni è bloccata.")
      }
      if (plannedFolders.any { it.id in existingPersonal || it.id in resultingPersonal }) {
        throw SecurityException("La sezione Registrazioni è bloccata.")
      }
      val touchesPersonalNote = data.notes.any { n ->
        val oldFolder = db.notes().get(n.note.id)?.folderId
        (oldFolder != null && oldFolder in existingPersonal) || n.note.folderId in resultingPersonal
      }
      if (touchesPersonalNote) {
        throw SecurityException("La sezione Registrazioni è bloccata.")
      }
    }
    plannedFolders.forEach { next ->
      checkpoint()
      if (next != oldFolders[next.id]) db.folders().upsert(next)
    }
    val cleanupFolders = data.folders.filter { PampaBundleLegacyReconcile.isFolder(it.id) }.mapTo(HashSet()) { it.id }
    // Canonical File keys also detect case aliases on Windows and symlink aliases on disk.
    val audioOwners = db.audioParts().all().groupBy { files.audioFile(it.fileName).canonicalFile }.mapValues { (_, rows) -> rows.map { it.id }.toSet() }
    val sourceOwners = db.sources().all().filter { it.storedFileName != null }.groupBy { files.sourceFile(it.storedFileName!!).canonicalFile }
      .mapValues { (_, rows) -> rows.map { it.id }.toSet() }
    for (audio in listOf(true, false)) {
      val names = stored.filterKeys { it.first == audio }.values
      val owners = if (audio) audioOwners else sourceOwners
      val directory = if (audio) files.audio else files.sources
      val paths = names.map { File(directory, it).canonicalFile }
      require(paths.distinct().size == paths.size) { "Staged attachments must have independent filenames" }
      require(paths.none { it in owners }) { "Staged attachment already has an owner" }
    }
    var imported = 0; var updated = 0
    data.notes.forEachIndexed { index, n ->
      checkpoint()
      val oldNote = db.notes().get(n.note.id)
      if (oldNote == null) imported++ else updated++
      var previousFolder = oldNote?.folderId?.let { db.folders().get(it) }
      while (previousFolder != null && PampaBundleLegacyReconcile.isFolder(previousFolder.id)) {
        cleanupFolders += previousFolder.id
        previousFolder = previousFolder.parentId?.let { db.folders().get(it) }
      }
      val oldSessions = db.sessions().plainByNote(n.note.id)
      val oldParts = oldSessions.flatMap { db.audioParts().bySession(it.id) }
      val oldTranscripts = oldSessions.flatMap { db.transcripts().bySession(it.id) }
      val originalLocal = oldNote?.let { PampaBundleNote(it, db.tags().tags(it.id), oldSessions, oldParts,
        oldTranscripts, oldTranscripts.flatMap { t -> db.segments().byTranscript(t.id) }, db.sources().byNote(it.id)) }
      val reconciliation = PampaBundleLegacyReconcile.plan(originalLocal, PampaBundleCloudSources.remap(n, n), publicLegacy)
      val local = reconciliation.local?.let { changed ->
        PampaBundleCloudSources.remap(requireNotNull(originalLocal), changed, reconciliation.parts, transfer = false)
      }
      val incoming = reconciliation.incoming
      val originalPartIds = reconciliation.parts.entries.associate { it.value to it.key }
      val originalSourceIds = reconciliation.sources.entries.associate { it.value to it.key }
      val rekeyedPartSessions = originalLocal?.parts.orEmpty().filter { it.id in reconciliation.parts }.map { it.sessionId }
      (reconciliation.sessions.keys + rekeyedPartSessions + if (reconciliation.legacyUpdate) incoming.sessions.map { it.id } else emptyList()).forEach { oldId ->
        require(db.jobs().activeForSession(oldId) == null) { "Finish the active legacy session job before upgrading" }
      }
      suspend fun sameNote(sessionId: String): Boolean = db.sessions().get(sessionId)?.noteId == n.note.id
      incoming.sessions.forEach { s -> require(db.sessions().get(s.id)?.noteId.let { it == null || it == n.note.id }) { "Session belongs to another note" } }
      val incomingParts = incoming.parts.map { part ->
        val persisted = db.audioParts().get(part.id)
        require(persisted == null || sameNote(persisted.sessionId)) { "Audio belongs to another note" }
        // The rekeyed snapshot owns the content at a destination ID during swaps. The DB still
        // contains the *previous* occupant until all final graph rows have been written.
        val old = if (part.id in reconciliation.parts.values) local?.parts?.firstOrNull { it.id == part.id } ?: persisted
          else persisted ?: local?.parts?.firstOrNull { it.id == part.id }
        val name = stored[true to (reconciliation.incomingPartKeys[part.id] ?: part.id)]
        fun retainedFile(): String {
          requireNotNull(old)
          val owner = originalPartIds[old.id] ?: old.id
          return PampaBundleFileIntegrity.select(files.audio, old.fileName,
            if (part.sha256.isBlank()) old.sizeBytes else part.sizeBytes, part.sha256.ifBlank { old.sha256 },
            audioOwners[files.audioFile(old.fileName).canonicalFile] == setOf(owner), name, checkpoint)
            ?: PampaBundleOmissions.expectedFileName(part.id)
        }
        if (old != null && PampaBundleLegacyReconcile.isSynthetic(part.id)) {
          require(part.sha256.isNotBlank() && old.sha256.isNotBlank() && part.sha256.equals(old.sha256, true)) { "Marked audio identity conflicts with retained content" }
        }
        val sameAudio = old != null && part.sha256.isNotBlank() && part.sha256.equals(old.sha256, true)
        if (reconciliation.legacyUpdate && old != null && PampaBundleLegacyReconcile.isSynthetic(part.id)) {
          old.copy(sessionId = part.sessionId, position = part.position,
            fileName = retainedFile(), sizeBytes = part.sizeBytes,
            durationMs = old.durationMs.takeIf { it > 0 } ?: part.durationMs)
        } else if (sameAudio) {
          // Keep local identity/archive metadata even when recovering an evicted blob from staging.
          // Native duration/timing metadata takes precedence over an old MMR rounding estimate.
          PampaBundleRecordingOrigin.retain(old, part).copy(fileName = retainedFile(),
            archivedAt = old.archivedAt, originalName = old.originalName,
            createdAt = old.createdAt,
            durationMs = part.durationMs.takeIf { it > 0 } ?: old.durationMs, sizeBytes = part.sizeBytes)
        } else if (name == null && old != null) {
          require(part.sha256.isBlank() || old.sha256.isBlank() || part.sha256.equals(old.sha256, true)) { "Omitted audio conflicts with local content" }
          old.copy(sessionId = part.sessionId, position = part.position, fileName = retainedFile())
        } else part.copy(fileName = name ?: PampaBundleOmissions.expectedFileName(part.id), archivedAt = 0)
      }
      val sourceDeclarations = incoming.attachments.filterNot { it.audio }.associateBy { it.id }
      fun expectedSourceReference(source: SourceEntity): String? {
        val declaration = sourceDeclarations[source.id]
        if (declaration?.fileless == true) return null
        // An actual shared/clipboard attachment can be explicitly omitted. Keep that expectation
        // after Room persistence, without inventing an original for intrinsically fileless text.
        if (declaration != null && source.kind in setOf(SourceKind.CLIPBOARD, SourceKind.SHARE)) {
          return PampaBundleOmissions.expectedFileName(source.id)
        }
        return PampaBundleOmissions.expectedSourceName(source)
      }
      val incomingSources = incoming.sources.map { source ->
        val persisted = db.sources().get(source.id)
        require(persisted == null || persisted.noteId == n.note.id) { "Source belongs to another note" }
        val old = if (source.id in reconciliation.sources.values) local?.sources?.firstOrNull { it.id == source.id } ?: persisted
          else persisted ?: local?.sources?.firstOrNull { it.id == source.id }
        val name = stored[false to (reconciliation.incomingSourceKeys[source.id] ?: source.id)]
        if (old != null && PampaBundleLegacyReconcile.isSynthetic(source.id)) {
          val placeholder = source.id.startsWith("pampa-legacy-placeholder-") && old.kind == SourceKind.OTHER && source.kind == SourceKind.OTHER &&
            old.sizeBytes == 0L && source.sizeBytes == 0L && old.sha256.isBlank() && source.sha256.isBlank() && old.storedFileName == null
          require(placeholder || old.kind == source.kind && old.sha256.isNotBlank() && source.sha256.isNotBlank() && old.sha256.equals(source.sha256, true)) { "Marked source identity conflicts with retained content" }
        }
        val sameSource = old != null && source.sha256.isNotBlank() && source.sha256.equals(old.sha256, true)
        if (old != null && (name == null || sameSource || reconciliation.legacyUpdate && PampaBundleLegacyReconcile.isSynthetic(source.id))) {
          require(old.kind == source.kind) { "Omitted source kind conflicts with local content" }
          val sameHash = old.sha256.isNotBlank() && source.sha256.isNotBlank() && old.sha256.equals(source.sha256, true)
          require(old.sha256.isBlank() || source.sha256.isBlank() || sameHash) { "Omitted source conflicts with local content" }
          source.sdocxCreatedAtMillis?.let { created ->
            require(source.kind == SourceKind.SDOCX && created > 0) { "Invalid Samsung identity evidence" }
            require(old.sdocxCreatedAtMillis == null || old.sdocxCreatedAtMillis == created) { "Conflicting Samsung identity evidence" }
            require(old.sdocxCreatedAtMillis != null || sameHash) { "Cannot identify omitted Samsung original" }
          }
          old.copy(derivedFromId = if (reconciliation.legacyUpdate && old.derivedFromId != null) old.derivedFromId else source.derivedFromId,
            storedFileName = PampaBundleFileIntegrity.select(files.sources, old.storedFileName,
              if (source.sha256.isBlank()) old.sizeBytes else source.sizeBytes, source.sha256.ifBlank { old.sha256 },
              old.storedFileName == null || sourceOwners[files.sourceFile(old.storedFileName).canonicalFile] == setOf(originalSourceIds[old.id] ?: old.id), name, checkpoint)
              ?: expectedSourceReference(old),
            sizeBytes = if (source.sha256.isBlank()) old.sizeBytes else source.sizeBytes,
            sdocxCreatedAtMillis = old.sdocxCreatedAtMillis ?: source.sdocxCreatedAtMillis)
        } else source.copy(storedFileName = name ?: expectedSourceReference(source), archivedAt = 0)
      }
      val merged = PampaBundleCloudSources.merge(local, incoming.copy(parts = incomingParts, sources = incomingSources), reconciliation.preserveLocalNote)
      // Includes fresh identities for retained omitted content as well as incoming children.
      // A deterministic rekey must not overwrite a row belonging to another note.
      merged.sessions.forEach { s -> require(db.sessions().get(s.id)?.noteId.let { it == null || it == n.note.id }) { "Reconciled session belongs to another note" } }
      merged.parts.forEach { part -> require(db.audioParts().get(part.id)?.let { sameNote(it.sessionId) } != false) { "Reconciled audio belongs to another note" } }
      merged.sources.forEach { source -> require(db.sources().get(source.id)?.noteId.let { it == null || it == n.note.id }) { "Reconciled source belongs to another note" } }
      // Includes synthesized RAW histories; reject any global ID collision before graph writes.
      merged.transcripts.forEach { t ->
        val old = db.transcripts().get(t.id)
        require(old == null || sameNote(old.sessionId)) { "Transcript belongs to another note" }
        require(old == null || old.kind == t.kind) { "Transcript kind identity conflict" }
      }
      db.notes().upsert(merged.note.copy(updatedAt = maxOf(merged.note.updatedAt, oldNote?.updatedAt ?: 0)))
      db.tags().insertAll(merged.tags.map { NoteTagEntity(n.note.id, it) })
      merged.sessions.forEach { db.sessions().upsert(it) }
      merged.parts.forEach { db.audioParts().upsert(it) }
      merged.sources.forEach { db.sources().upsert(it) }
      merged.transcripts.forEach { t ->
        checkpoint()
        db.transcripts().upsert(t)
        db.segments().deleteByTranscript(t.id)
        db.segments().insertAll(merged.segments.filter { it.transcriptId == t.id }.map { it.copy(id = 0) })
      }
      // Snapshot references by row ID: sequential sessionId UPDATEs would feed a swapped
      // destination back into the next alias and move both sessions' statistics to one side.
      if (reconciliation.sessions.isNotEmpty()) {
        val jobs = db.jobs().all().filter { it.sessionId in reconciliation.sessions }
        val runs = mutableListOf<Pair<String, String>>()
        db.openHelper.writableDatabase.query("SELECT id, sessionId FROM transcription_runs").use { cursor ->
          while (cursor.moveToNext()) reconciliation.sessions[cursor.getString(1)]?.let { runs += cursor.getString(0) to it }
        }
        jobs.forEach { job -> db.jobs().upsert(job.copy(sessionId = reconciliation.sessions.getValue(job.sessionId))) }
        runs.forEach { (runId, sessionId) ->
          db.openHelper.writableDatabase.execSQL("UPDATE transcription_runs SET sessionId = ? WHERE id = ?", arrayOf(sessionId, runId))
        }
      }
      // An alias key may also be a live destination in a swap/cycle. Retire only absent keys,
      // after children, terminal jobs and statistics have all adopted the simultaneous map.
      val finalParts = merged.parts.mapTo(HashSet()) { it.id }
      val finalSources = merged.sources.mapTo(HashSet()) { it.id }
      val finalSessions = merged.sessions.mapTo(HashSet()) { it.id }
      reconciliation.parts.keys.filterNot { it in finalParts }.forEach { db.audioParts().delete(it) }
      reconciliation.sources.keys.filterNot { it in finalSources }.forEach { db.sources().delete(it) }
      reconciliation.sessions.keys.filterNot { it in finalSessions }.forEach { oldId ->
        require(db.audioParts().bySession(oldId).isEmpty() && db.transcripts().bySession(oldId).isEmpty()) { "Legacy children were not fully adopted" }
        db.sessions().delete(oldId)
      }
      onProgress((index + 1f) / data.notes.size.coerceAtLeast(1), PampaBundleProgress(PampaBundlePhase.IMPORTING_NOTES, n.note.title))
    }
    removeEmptyLegacyFolders(ancestors, cleanupFolders)
    checkpoint()
    return PampaBundleImportResult(data.notes.map { it.note.id }, imported, updated, data.notes.sumOf { n -> n.attachments.count { it.audio && it.path != null } })
  }

  internal fun verifyIncludedFiles(data: PampaBundleData, stored: Map<Pair<Boolean, String>, String>, checkpoint: () -> Unit = {}) {
    val metadata = mutableMapOf<Pair<Boolean, String>, Pair<Long, String?>>()
    data.notes.forEach { note ->
      // Internal host callers may supply entity metadata without archive declarations.
      note.parts.forEach { metadata[true to it.id] = it.sizeBytes to it.sha256 }
      note.sources.forEach { metadata[false to it.id] = it.sizeBytes to it.sha256 }
      note.attachments.filter { it.path != null }.forEach { attachment ->
        val key = attachment.audio to attachment.id
        require(key in stored) { "Included attachment was not staged" }
        metadata[key] = attachment.bytes to attachment.sha256
      }
    }
    stored.forEach { (key, name) ->
      checkpoint()
      val (bytes, sha) = requireNotNull(metadata[key]) { "Unknown staged attachment" }
      require(PampaBundleFileIntegrity.verified(if (key.first) files.audio else files.sources,
        name, bytes, sha.orEmpty(), exclusivelyOwned = true, checkpoint = checkpoint)) { "Included attachment integrity unavailable" }
    }
  }

  /** Reserved, unedited synthetic folders only; never cascade through notes or children. */
  private suspend fun removeEmptyLegacyFolders(protected: Set<String>, candidates: Set<String>) {
    if (candidates.isEmpty()) return
    do {
      var removed = false
      val folders = db.folders().all().associateBy { it.id }
      folders.values.filter { it.id in candidates && PampaBundleLegacyReconcile.isFolder(it.id) && it.id !in protected &&
        it.tone == null && it.icon == null && it.sortOrder == 0 && it.kind == FolderEntity.KIND_SCHOOL }.forEach { folder ->
        val names = mutableListOf<String>()
        var current: FolderEntity? = folder
        while (current != null && PampaBundleLegacyReconcile.isFolder(current.id)) {
          names += current.name; current = current.parentId?.let { folders[it] }
        }
        val expected = PampaBundleLegacyReconcile.id("folder", "legacy-folder:/" + names.reversed().joinToString("/"))
        if (expected == folder.id && db.notes().byFolder(folder.id).isEmpty() && db.folders().children(folder.id).isEmpty()) {
          db.folders().delete(folder.id); removed = true
        }
      }
    } while (removed)
  }

  companion object {
    internal fun originId(id: String): String = id
    private fun mapped(namespace: String, kind: String, id: String): String = UUID.nameUUIDFromBytes("pampa-bundle:$namespace:$kind:$id".toByteArray(Charsets.UTF_8)).toString()

    internal fun remap(data: PampaBundleData, namespace: String): PampaBundleData {
      fun id(kind: String, value: String) = if (namespace == "origin") value else mapped(namespace, kind, value)
      return data.copy(folders = data.folders.map { it.copy(id = id("folder", it.id), parentId = it.parentId?.let { p -> id("folder", p) }) }, notes = data.notes.map { n ->
        val moved = n.copy(note = n.note.copy(id = id("note", n.note.id), folderId = id("folder", n.note.folderId), bundleBodyBase = null, bundleNativeAdopted = null),
          sessions = n.sessions.map { s -> s.copy(id = id("session", s.id), noteId = id("note", s.noteId), activeTranscriptId = s.activeTranscriptId?.let { id("transcript", it) }, transcribingOn = null, transcribingSince = null,
            voiceNames = VoiceNames.remap(s.voiceNames) { id("part", it) }) },
          parts = n.parts.map { it.copy(id = id("part", it.id), sessionId = id("session", it.sessionId), fileName = "", archivedAt = 0) },
          transcripts = n.transcripts.map { it.copy(id = id("transcript", it.id), sessionId = id("session", it.sessionId), parentId = it.parentId?.let { p -> id("transcript", p) }) },
          segments = n.segments.map { it.copy(id = 0, transcriptId = id("transcript", it.transcriptId), partId = id("part", it.partId)) },
          sources = n.sources.map { it.copy(id = id("source", it.id), noteId = id("note", it.noteId), storedFileName = null, archivedAt = 0, derivedFromId = it.derivedFromId?.let { p -> id("source", p) }) },
          attachments = n.attachments.map { it.copy(id = id(if (it.audio) "part" else "source", it.id)) })
        PampaBundleCloudSources.remap(n, moved, n.parts.associate { it.id to id("part", it.id) }, n.transcripts.associate { it.id to id("transcript", it.id) })
      })
    }
  }
}
