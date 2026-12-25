package dev.pampa.pampanotes.core.quaderno.legacy

import dev.pampa.pampanotes.core.backup.BackupArchive
import dev.pampa.pampanotes.core.backup.BackupEntries
import dev.pampa.pampanotes.core.backup.BackupFailure
import dev.pampa.pampanotes.core.backup.BackupManifest
import dev.pampa.pampanotes.core.backup.BackupTrailer
import dev.pampa.pampanotes.core.db.*
import dev.pampa.pampanotes.core.importing.PampaBundleAttachment
import dev.pampa.pampanotes.core.importing.PampaBundleNote
import dev.pampa.pampanotes.core.quaderno.archives.SeekableZip
import dev.pampa.pampanotes.core.quaderno.conversion.PreparedSamsung
import dev.pampa.pampanotes.core.quaderno.conversion.SamsungImport
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.text.textJoint
import dev.pampa.pampanotes.core.quaderno.text.withSourcePage
import dev.pampa.pampanotes.core.repo.RawTranscripts
import dev.pampa.pampanotes.core.transcription.TranscriptParagraphs
import dev.pampa.pampanotes.core.transcription.VoiceNames
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.CancellationException
import kotlinx.serialization.json.Json

/** What the converter cannot do by itself: opening a PDF or a photo, and knowing how much room a text takes. */
interface OldSurfaces {
  /** Null when it cannot be opened, because it has a password or it is broken. */
  suspend fun pdf(file: File, asset: Asset): List<NotePage>?
  /** Its size, as it is seen. Null when it is not a photo which can be shown. */
  suspend fun photo(file: File): Triple<String, Int, Int>?
  /** Each text on as many pages as it needs. [whole]: the pages are the ones of the file it comes from. */
  suspend fun flow(note: NotebookDocument, whole: Boolean): NotebookDocument
  fun voice(number: Int): String
  fun day(date: LocalDate): String
}

/** One note as it is in the backup, before anybody reads it. */
class OldNote internal constructor(
  val id: String, val folderId: String, val title: String, val recordings: Int, val recordedMs: Long,
  /** The weight of what comes with it, and how many of its files are not in the backup: they were only on the computer, or left out. */
  val audioBytes: Long, val otherBytes: Long, val missingAudio: Int, val missingFiles: Int,
  /** It changes when something of the note does. */
  val print: String, private val sounds: String, private val files: String,
) {
  /** It changes when the backup holds a file which another one did not. */
  fun files(withAudio: Boolean): String = files + if (withAudio) sounds else ""
  fun bytes(withAudio: Boolean): Long = otherBytes + if (withAudio) audioBytes else 0
  /** Always the same one for the same note, however many times it comes. */
  val newId: String = oldId("note", id)
}

/** [unreadable]: files which are kept as they are, because nobody could open them to show their pages. */
class OldConversion(val document: NotebookDocument, val assets: Map<String, File>, val unreadable: Int)

/**
 * The library of the app which came before, out of one of its backups. The file is only read, and where it is: what is taken out of it is the
 * database, once, and then the files of one note at a time.
 */
class OldLibrary private constructor(private val zip: SeekableZip, val manifest: BackupManifest, private val database: OldDatabase) : Closeable {
  val folders: List<FolderEntity> = database.folders()
  val notes: List<OldNote>
  private val rows = database.notes().associateBy { it.id }
  private val tags = database.tags().groupBy({ it.noteId }, { it.tag })
  private val sessions = database.sessions().groupBy { it.noteId }
  private val parts = database.parts().groupBy { it.sessionId }
  private val transcripts = database.transcripts().groupBy { it.sessionId }
  private val sources = database.sources().groupBy { it.noteId }

  init {
    if (manifest.counts.notes != rows.size) throw OldLibraryDamaged()
    val folderOrder = folders.withIndex().associate { it.value.id to it.index }
    notes = rows.values.sortedWith(compareBy({ folderOrder[it.folderId] }, { it.createdAt }, { it.id })).map { note ->
      val voices = sessions[note.id].orEmpty()
      val sounds = voices.flatMap { parts[it.id].orEmpty() }
      val files = sources[note.id].orEmpty().filter { it.storedFileName != null }
      val seen = buildString {
        append(note.updatedAt).append('|').append(note.folderId).append('|').append(note.title)
        for (it in voices) append("|s").append(it.id).append(it.position).append(it.updatedAt).append(it.activeTranscriptId)
        for (it in sounds) append("|a").append(it.id).append(it.position)
        for (it in voices) for (text in transcripts[it.id].orEmpty()) append("|t").append(text.id)
        for (it in sources[note.id].orEmpty()) append("|f").append(it.id)
      }
      OldNote(note.id, note.folderId, note.title, voices.size, sounds.sumOf { it.durationMs }, sounds.sumOf { entry(it)?.size ?: 0L }, files.sumOf { entry(it)?.size ?: 0L },
        sounds.count { entry(it) == null }, files.count { entry(it) == null }, digest(seen),
        digest(sounds.filter { entry(it) != null }.joinToString("|") { it.id }).take(16), digest(files.filter { entry(it) != null }.joinToString("|") { it.id }).take(16))
    }
  }

  private fun entry(part: AudioPartEntity) = zip.entries[BackupEntries.AUDIO_DIR + part.fileName]?.takeIf { it.size > 0 }
  private fun entry(source: SourceEntity) = source.storedFileName?.let { zip.entries[BackupEntries.SOURCES_DIR + it] }?.takeIf { it.size > 0 }

  override fun close() = database.close()

  /** All of a note as it is in the database, with the words of what was said and their times. */
  private fun graph(id: String): PampaBundleNote {
    val note = rows.getValue(id)
    val voices = sessions[id].orEmpty()
    val texts = voices.flatMap { transcripts[it.id].orEmpty() }.map { it.copy(text = database.words(it.id), cloudSourceJson = database.cloudSource(it.id)) }
    val sounds = voices.flatMap { parts[it.id].orEmpty() }
    val files = sources[id].orEmpty()
    return PampaBundleNote(note.copy(body = database.body(id)), tags[id].orEmpty(), voices, sounds, texts, texts.flatMap { database.segments(it.id) }, files,
      sounds.map { PampaBundleAttachment(it.id, audio = true, path = entry(it)?.name, bytes = it.sizeBytes, sha256 = it.sha256) } +
        files.map { PampaBundleAttachment(it.id, audio = false, path = entry(it)?.name, bytes = it.sizeBytes, sha256 = it.sha256, fileless = it.storedFileName == null) })
  }

  /**
   * The note as it is here. Its files are in [scratch], an empty directory, until they have been copied in the library. Without [audio] the voices
   * are waited for, as the ones which are not in the backup: the words are there, and when they were said.
   */
  suspend fun convert(old: OldNote, id: String, folderId: String, audio: Boolean, scratch: File, surfaces: OldSurfaces, check: () -> Unit): OldConversion {
    require(scratch.list()?.isEmpty() == true)
    val graph = graph(old.id)
    val assets = LinkedHashMap<String, File>()
    fun take(entry: SeekableZip.Entry, mime: String): Asset {
      check()
      val file = File.createTempFile("old-", null, scratch)
      val digest = MessageDigest.getInstance("SHA-256")
      zip.open(entry).use { input ->
        DigestOutputStream(file.outputStream(), digest).use { output ->
          val buffer = ByteArray(1 shl 16)
          while (true) {
            check()
            val n = input.read(buffer)
            if (n < 0) break
            output.write(buffer, 0, n)
          }
        }
      }
      val asset = Asset(hex(digest), file.length(), mime)
      if (assets.putIfAbsent(asset.sha256, file) != null) file.delete()
      return asset
    }

    // ── The pages ────────────────────────────────────────────────────────────────────────────────────────

    var body = graph.note.body
    var unreadable = 0
    val pages = ArrayList<NotePage>()
    val originals = LinkedHashMap<String, Asset>()
    val drawn = hashSetOf<String>()
    val samsungAudio = HashMap<String, String>()
    var notice: ConversionNotice? = null
    val files = graph.sources.sortedWith(compareBy({ it.derivedFromId != null }, { it.importedAt }, { it.id }))
    for (source in files) {
      // A page drawn out of a Samsung note is only a picture of the one which is already here.
      if (source.kind == SourceKind.IMAGE && source.derivedFromId in drawn) continue
      val entry = entry(source) ?: continue
      check()
      val bytes = take(entry, source.mime.takeIf { it.length in 1..160 } ?: "application/octet-stream")
      val file = assets.getValue(bytes.sha256)
      when (source.kind) {
        SourceKind.SDOCX -> {
          val asset = bytes.copy(mime = "application/sdocx")
          if (originals.put(asset.sha256, asset) != null) continue
          val read = samsung(file, File(scratch, "samsung-${originals.size}").apply { mkdirs() }, check)
          if (read == null) { unreadable++; continue }
          for ((sha, own) in read.assets) if (assets.putIfAbsent(sha, own) != null) own.delete()
          for (voice in read.document.recordings) for (part in voice.parts) samsungAudio[part.id] = part.asset.sha256
          val here = surfaces.flow(read.document, whole = true)
          val first = pages.count { it.textJoint?.own != true }
          pages += here.pages.map { page -> page.attributes[SOURCE_PAGE]?.toIntOrNull()?.let { page.copy(attributes = page.attributes - SOURCE_PAGE).withSourcePage(first + it) } ?: page }
          notice = read.document.info.conversion?.let { (notice ?: ConversionNotice()).and(it, first) } ?: notice
          drawn += source.id
          // The text of the file is on its pages, unless somebody has corrected it since.
          body = body.without(source, page = here.pages.joinToString("\n") { it.text.value })
        }
        SourceKind.PDF -> {
          val asset = bytes.copy(mime = "application/pdf")
          val read = surfaces.pdf(file, asset)
          if (read == null) { unreadable++; originals[asset.sha256] = asset } else {
            pages += read
            body = body.without(source, page = null)
          }
        }
        SourceKind.IMAGE -> {
          val photo = surfaces.photo(file)
          if (photo == null) { unreadable++; originals[bytes.sha256] = bytes } else pages += photoPage(bytes.copy(mime = photo.first), photo.second, photo.third, whole = source.derivedFromId != null)
        }
        SourceKind.AUDIO -> if (graph.parts.none { entry(it) != null && it.sha256.equals(bytes.sha256, true) }) originals[bytes.sha256] = bytes
        else -> originals[bytes.sha256] = bytes
      }
    }
    val shown = pages.joinToString("\n") { it.text.value }
    if (body.isNotBlank() && !(pages.isNotEmpty() && squash(shown).contains(squash(body)))) {
      val text = NotePage(text = markdown(body, graph.note.title))
      if (pages.isEmpty()) pages += text else pages.addAll(0, surfaces.flow(NotebookDocument(pages = listOf(text), paginated = true), whole = false).pages)
    }
    if (pages.isEmpty()) pages += NotePage()

    // ── The recordings ───────────────────────────────────────────────────────────────────────────────────

    val missing = hashSetOf<String>()
    val media = HashMap<String, RecordingPart>()
    for (part in graph.parts) {
      val mime = part.mime.takeIf { it.startsWith("audio/") && it.length in 7..160 } ?: "audio/mp4"
      val known = part.sha256.lowercase().takeIf { it.matches(HASH) }
      val entry = entry(part)?.takeIf { audio }
      val asset = when {
        entry != null -> take(entry, mime)
        // The file of Samsung Notes has it inside.
        known != null && known in assets -> Asset(known, assets.getValue(known).length(), mime)
        else -> Asset(known ?: digest("missing|${part.id}"), part.sizeBytes.coerceIn(1, NotebookDocument.MAX_ASSET), mime).also { missing += it.sha256 }
      }
      media[part.id] = RecordingPart(oldId("part", part.id), asset, part.durationMs.coerceAtLeast(0))
    }
    val placed = media.values.associateBy { it.asset.sha256 }
    fun moved(anchor: AudioAnchor): AudioAnchor? {
      val part = placed[samsungAudio[anchor.partId]] ?: return null
      return AudioAnchor(part.id, anchor.startMs, anchor.endMs).takeIf { it.endMs <= part.durationMs }
    }
    val told = pages.map { page ->
      if (page.strokes.none { it.audio != null } && page.text.anchors.isEmpty()) page else page.copy(
        strokes = page.strokes.map { stroke -> stroke.audio?.let { stroke.copy(audio = moved(it)) } ?: stroke },
        text = page.text.copy(anchors = page.text.anchors.mapNotNull { anchor -> moved(anchor.audio)?.let { anchor.copy(audio = it) } }),
      )
    }
    val warnings = hashSetOf<LegacyWarning>()
    val info = NoteInfo(id = id, title = cut(graph.note.title, 2048), folderId = folderId, createdAt = graph.note.createdAt.coerceAtLeast(0),
      updatedAt = graph.note.updatedAt.coerceAtLeast(0), pinned = graph.note.pinned, tags = graph.tags.map { cut(it, 256) }.filter { it.isNotBlank() }.take(256).toSet(),
      conversion = notice)

    val scraps = LegacyFiles(scratch, check)
    fun document(detail: Detail): NotebookDocument {
      warnings.clear()
      val recordings = graph.sessions.mapNotNull { recording(it, graph, media, detail, surfaces, warnings, check) }
      // What has no place here is kept as it was: how it was made, the versions which were left aside, the times which are not of a word.
      val rest = if (detail == Detail.WORDS && warnings.isEmpty()) graph.copy(segments = emptyList()) else graph
      val metadata = scraps.metadata(LegacyMetadata(ancestors(graph.note.folderId), rest, null, graph.sessions.associate { it.id to oldId("session", it.id) },
        graph.parts.associate { it.id to oldId("part", it.id) }, graph.transcripts.associate { it.id to oldId("version", it.id) }))
      val note = NotebookDocument(info, pages = told, paginated = told.size > 1 || told.any { it.pdf != null }, recordings = recordings,
        originals = originals.values.toList() + metadata, missingMedia = missing.toSet())
      check()
      note.validate()
      NotebookArchive.Plan(listOf(note), NotebookArchive.Profile.PRIVATE)
      return note
    }
    // Twenty hours of words, each with its own minute, can be more than a note holds. Then the sentences have it, and after them only the version in use.
    val note = Detail.entries.firstNotNullOfOrNull { detail ->
      try { document(detail) } catch (tooLong: NotebookArchive.MetadataCapacity) { if (detail == Detail.entries.last()) throw tooLong else null }
    }!!
    assets += scraps.assets
    val used = note.assets().mapTo(hashSetOf()) { it.sha256 }
    for ((sha, file) in assets) if (sha !in used) file.delete()
    // A version which names a part twice, or the same recording in two places: what is here is not missing.
    val here = assets.filterKeys { it in used }
    return OldConversion(note.copy(missingMedia = note.missingMedia - here.keys), here, unreadable)
  }

  /** The voices of a note which has already come in, by their digest: for the ones it is still waiting for. */
  fun audio(old: OldNote, wanted: Set<String>, scratch: File, check: () -> Unit): Map<String, File> = buildMap {
    for (part in sessions[old.id].orEmpty().flatMap { parts[it.id].orEmpty() }) {
      val sha = part.sha256.lowercase()
      val entry = entry(part) ?: continue
      if (sha !in wanted || sha in this) continue
      val file = File.createTempFile("old-", null, scratch)
      val digest = MessageDigest.getInstance("SHA-256")
      zip.open(entry).use { input -> DigestOutputStream(file.outputStream(), digest).use { output ->
        val buffer = ByteArray(1 shl 16)
        while (true) { check(); val n = input.read(buffer); if (n < 0) break; output.write(buffer, 0, n) }
      } }
      if (hex(digest) == sha) put(sha, file) else file.delete()
    }
  }

  private enum class Detail { WORDS, SENTENCES, CURRENT }

  private fun recording(
    session: SessionEntity, graph: PampaBundleNote, media: Map<String, RecordingPart>, detail: Detail, surfaces: OldSurfaces, warnings: MutableSet<LegacyWarning>, check: () -> Unit,
  ): Recording? {
    val sounds = graph.parts.filter { it.sessionId == session.id }
    val own = sounds.associate { it.id to media.getValue(it.id) }
    val history = graph.transcripts.filter { it.sessionId == session.id && it.text.isNotBlank() }
    if (own.isEmpty() && history.isEmpty()) return null
    val current = history.firstOrNull { it.id == session.activeTranscriptId } ?: RawTranscripts.newest(history) ?: history.lastOrNull()
    val names = VoiceNames.decode(session.voiceNames)
    val versions = history.filter { detail != Detail.CURRENT || it === current }.map { version ->
      check()
      val said = graph.segments.filter { it.transcriptId == version.id && it.partId in own }
      val numbers = TranscriptParagraphs.voices(said)
      // Who speaks, by name or by number. In a monologue there is nobody to tell from anybody else.
      val called = said.mapNotNull { TranscriptParagraphs.voiceKey(it) }.distinct().mapNotNull { key -> (names[key] ?: numbers[key]?.let(surfaces::voice))?.let { key to it } }.toMap()
      val segments = said.map { segment ->
        segment.copy(wordsJson = segment.wordsJson.takeIf { detail == Detail.WORDS }, speaker = segment.speaker.takeIf { TranscriptParagraphs.voiceKey(segment) in called })
      }
      val voices = ArrayList<VoiceSpan>()
      val anchors = legacyAnchors(version.text, segments, own, called, voices, warnings, check)
      RecordingVersion(oldId("version", version.id), version.text, version.model, anchors, voices)
    }
    val day = runCatching { LocalDate.parse(session.date) }.getOrNull()
    return Recording(oldId("session", session.id), cut(session.title.ifBlank { day?.let(surfaces::day).orEmpty() }, 2048), own.values.toList(), versions,
      current?.let { oldId("version", it.id) }, startedAt = sounds.firstNotNullOfOrNull(::began))
  }

  /** Only when it is really known: a day is not an hour. */
  private fun began(part: AudioPartEntity): Long? = part.recordedAtEpochMs?.takeIf { it >= 0 } ?: runCatching {
    LocalDateTime.parse(part.recordedAtLocal).atZone(part.recordedAtZoneId?.let(ZoneId::of) ?: ZoneId.systemDefault()).toInstant().toEpochMilli()
  }.getOrNull()?.takeIf { it >= 0 }

  private fun ancestors(folderId: String): List<FolderEntity> {
    val all = folders.associateBy { it.id }
    return generateSequence(all[folderId]) { folder -> folder.parentId?.let(all::get) }.take(64).toList().asReversed()
  }

  private fun samsung(file: File, scratch: File, check: () -> Unit): PreparedSamsung? = try {
    SamsungImport.prepare(file, scratch, check)
  } catch (cancelled: CancellationException) {
    throw cancelled
  } catch (failure: Exception) {
    check()
    // The disk is full: another file would not do any better.
    if (scratch.usableSpace < LEAST_SPACE) throw failure
    scratch.deleteRecursively()
    null
  }

  companion object {
    private const val MAX_DATABASE = 4L shl 30
    private const val LEAST_SPACE = 32L shl 20
    private const val SOURCE_PAGE = "source.page"
    private val HASH = Regex("[0-9a-f]{64}")
    private val json = Json { ignoreUnknownKeys = true }

    /** Whether it begins as a backup of the app which came before. [head] can be only the first part of it. */
    fun recognizes(head: java.io.InputStream): Boolean = try {
      java.util.zip.ZipInputStream(head).use { zip ->
        zip.nextEntry?.name == BackupEntries.MANIFEST && zip.nextEntry?.name == BackupEntries.DATABASE
      }
    } catch (_: IOException) { false }

    /**
     * [work] is where its database goes, in an empty directory. The channel is of whoever calls, and stays open as long as the library.
     * @throws BackupFailure when it is of a newer app. @throws OldLibraryDamaged when a part of it is missing.
     */
    fun open(channel: FileChannel, work: File, check: () -> Unit): OldLibrary {
      val zip = try { SeekableZip(channel) } catch (broken: IOException) { throw OldLibraryDamaged(broken) }
      fun entry(name: String) = zip.entries[name] ?: throw OldLibraryDamaged()
      val manifest = try {
        json.decodeFromString(BackupManifest.serializer(), text(zip, entry(BackupEntries.MANIFEST)))
      } catch (broken: IllegalArgumentException) { throw OldLibraryDamaged(broken) }
      if (manifest.schema > BackupManifest.SCHEMA || manifest.databaseVersion > PAMPA_DATABASE_VERSION) throw BackupFailure(BackupFailure.Reason.NEWER)
      if (manifest.sealed) {
        val end = try { json.decodeFromString(BackupTrailer.serializer(), text(zip, entry(BackupEntries.TRAILER))) } catch (broken: IllegalArgumentException) { throw OldLibraryDamaged(broken) }
        fun inside(directory: String) = zip.entries.values.filter { it.name.startsWith(directory) && BackupArchive.accepts(it.name) }
        val audio = inside(BackupEntries.AUDIO_DIR)
        val sources = inside(BackupEntries.SOURCES_DIR)
        if (end != BackupTrailer(entry(BackupEntries.DATABASE).size, audio.size, audio.sumOf { it.size }, sources.size, sources.sumOf { it.size })) throw OldLibraryDamaged()
      }
      val file = File(work, "old.db")
      val packed = entry(BackupEntries.DATABASE)
      if (packed.size !in 1..MAX_DATABASE) throw OldLibraryDamaged()
      try {
        zip.open(packed).use { input -> file.outputStream().use { output ->
          val buffer = ByteArray(1 shl 16)
          while (true) { check(); val n = input.read(buffer); if (n < 0) break; output.write(buffer, 0, n) }
        } }
        val database = OldDatabase(file)
        try {
          return OldLibrary(zip, manifest, database)
        } catch (failure: Throwable) { database.close(); throw failure }
      } catch (broken: android.database.sqlite.SQLiteException) {
        throw OldLibraryDamaged(broken)
      }
    }

    private fun text(zip: SeekableZip, entry: SeekableZip.Entry): String {
      if (entry.size !in 1..(1L shl 20)) throw OldLibraryDamaged()
      return zip.open(entry).use { it.readBytes() }.decodeToString()
    }
  }
}

/** The same thing has always the same name here, whatever it was called there. */
internal fun oldId(kind: String, id: String): String = UUID.nameUUIDFromBytes("pampa-notes-1/$kind/$id".encodeToByteArray()).toString()

/** The one which has changed there and here, beside the other: the same version of it comes only once. */
fun oldCopyId(note: OldNote): String = oldId("copy", "${note.id}/${note.print}")

private fun hex(digest: MessageDigest): String = digest.digest().toHexString()
private fun digest(text: String): String = hex(MessageDigest.getInstance("SHA-256").apply { update(text.encodeToByteArray()) })
private fun cut(text: String, most: Int): String = text.take(most).trimEnd { it.isHighSurrogate() }

/** Only its words, one after the other: a line which ends somewhere else says the same. */
private fun squash(text: String): String = text.filterNot { it.isWhitespace() || it == '\uFFFC' || it == '\u00A0' }

/**
 * The words which a file brought into the note are taken away when the file itself is shown. The old app put them there under the title of the
 * file, and wrote down how many they were: when they are not as many any more somebody has changed them, and they stay.
 * [page]: what the file says here. When something of them is not in it, they stay too.
 */
internal fun String.without(source: SourceEntity, page: String?): String {
  if (source.extractedChars <= 0) return this
  val headings = Regex("(?m)^## .*\n\n").findAll(this).map { it.range.first to it.range.last + 1 }
  val found = (sequenceOf(0 to 0) + headings).mapNotNull { (from, start) ->
    // The spaces around the text of a PDF were counted, and not written.
    (0..4).firstNotNullOfOrNull { less ->
      val end = start + source.extractedChars - less
      (from until end).takeIf { end > start && (end == length || end < length && startsWith("\n\n", end)) }
    }
  }.toList()
  val named = found.filter { startsWith("## ${source.originalName}\n", it.first) }
  val place = named.singleOrNull() ?: found.singleOrNull() ?: return this
  val text = substring(place).let { if (it.startsWith("## ")) it.substringAfter("\n\n") else it }
  if (page != null && squash(text) !in squash(page)) return this
  return (substring(0, place.first).trimEnd() + "\n\n" + substring(place.last + 1).trimStart()).trim()
}

private fun markdown(body: String, title: String): PageText {
  val read = NotebookMarkdownImport.parse(body, title, preserveOriginal = false)
  // More than it reads: all of it, as it is written, and not only the beginning.
  return if (MarkdownImportWarning.TRUNCATED_LARGE_INPUT in read.warnings) PageText(body) else read.document.pages.single().text
}

/** [whole]: it was a page. Otherwise it is a photo, and around it there is room to write. */
private fun photoPage(asset: Asset, width: Int, height: Int, whole: Boolean): NotePage {
  val page = NotePage()
  if (whole) {
    val tall = (page.width * height / width).coerceIn(1f, 10_000_000f)
    return page.copy(height = tall, images = listOf(PageImage(asset = asset, left = 0f, top = 0f, width = page.width, height = tall.coerceAtMost(100_000f), locked = true)))
  }
  val scale = 0.8f * minOf(page.width / width, page.height / height)
  val w = (width * scale).coerceAtLeast(0.01f)
  val h = (height * scale).coerceAtLeast(0.01f)
  return page.copy(images = listOf(PageImage(asset = asset, left = (page.width - w) / 2, top = (page.height - h) / 2, width = w, height = h)))
}

/** What was said of two files, in one note: [first] is the place of the first page of the second one. */
private fun ConversionNotice.and(other: ConversionNotice, first: Int) = ConversionNotice(missingImages + other.missingImages, skippedObjects + other.skippedObjects,
  uncertainTiming || other.uncertainTiming, (pages + other.pages.map { it.copy(pageIndex = it.pageIndex + first) }).filter { it.pageIndex < NotebookDocument.MAX_PAGES }.take(ConversionNotice.MAX_REPORTED_PAGES))
