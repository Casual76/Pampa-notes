@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.archives.ArchiveLimits
import dev.pampa.pampanotes.core.quaderno.aria.AriaContext
import dev.pampa.pampanotes.core.quaderno.aria.NoteRevision
import dev.pampa.pampanotes.core.quaderno.aria.NoteSelection
import dev.pampa.pampanotes.core.quaderno.aria.TypedContext
import dev.pampa.pampanotes.core.importing.PampaBundleArchive
import dev.pampa.pampanotes.core.importing.PampaNoteContainer
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToStream
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.intOrNull

object NotebookArchive {
  private const val VERSION = 2
  internal const val MAX_NOTES = 1000
  internal const val MAX_METADATA = 16 * 1024 * 1024
  private const val WRITTEN_PROBE_BYTES = 64L * 1024
  private val json = Json { encodeDefaults = true }
  private val textReader = Json { ignoreUnknownKeys = true }
  private val headerName = PampaNoteContainer.HEADER

  @Serializable
  private data class Header(val format: String, val version: Int, val profile: Profile, val notes: Int, val blobs: Int)

  internal enum class Profile { PRIVATE, CURRENT }

  @Serializable
  private data class Index(
    val info: NoteInfo,
    val revision: Long,
    val content: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val activePart: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val durationMs: Long = 0L,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val publication: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val received: String? = null,
  )

  @Serializable
  private data class Body(
    val paginated: Boolean,
    val pages: List<PageRecord>,
    val recordings: List<Recording>,
    val originals: List<Asset>,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val draft: CaptureDraft? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val missingMedia: Set<String> = emptySet(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val voiceBlock: String? = null,
  )

  @Serializable
  internal data class PageRecord(
    val id: String,
    val width: Float,
    val height: Float,
    val paper: Paper,
    val text: PageText,
    val ink: List<String>,
    val images: List<PageImage>,
    val pdf: PdfBackground?,
    /** N2a · Gli attributi della pagina (PN v2): non scritti quando non ci sono, conservati anche se sconosciuti. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val attributes: Map<String, String> = emptyMap(),
  )

  internal data class Block(val digest: String, val size: Int, val strokes: List<PenStroke>)
  internal open class MetadataCapacity : IllegalArgumentException("Notebook metadata limit")
  internal class ReplicaCapacity : MetadataCapacity()

  /** Count UTF-8 bytes before ever materializing a large string of repeated
   * speaker names. Leave room for an existing private receipt and the next
   * revision even though neither is part of the editable document. */
  internal fun checkCorrection(note: NotebookDocument, publication: String? = null) {
    val budget = object : OutputStream() {
      var left = MAX_METADATA
      override fun write(b: Int) { require(--left >= 0) }
      override fun write(b: ByteArray, off: Int, len: Int) {
        require(len <= left)
        left -= len
      }
    }
    json.encodeToStream(note.recordings, budget)
    val next = note.copy(revision = Math.addExact(note.revision, 1L), info = note.info.copy(updatedAt = Long.MAX_VALUE))
    Plan(listOf(next), Profile.PRIVATE, publication = publication, received = "0".repeat(64))
  }

  internal class Plan(
    notes: List<NotebookDocument>,
    private val profile: Profile,
    previousBlocks: Map<String, Block> = emptyMap(),
    val publication: String? = null,
    private val replica: Boolean = false,
    isolateLong: Boolean = false,
    maxMetadata: Int = MAX_METADATA,
    val received: String? = null,
  ) {
    private val records = mutableListOf<ByteArray>()
    private val payloads = linkedMapOf<String, Pair<Long, () -> InputStream>>()
    private val media = linkedMapOf<String, Asset>()
    private val absent = hashSetOf<String>()
    val blocks = mutableMapOf<String, Block>()
    private var replicaBody: ByteArray? = null
    internal val replicaInk by lazy { check(replica); blocks.values.associateBy { it.digest } }
    internal fun replicaContent() = checkNotNull(replicaBody)
    internal val replicaMetadataBytes get() = records.single().size + replicaContent().size
    fun retained(zip: ZipFile): Set<String> = buildSet {
      fun carry(digest: String, size: Long, verify: Boolean) {
        val name = blob(digest)
        val entry = zip.getEntry(name) ?: return
        require(entry.size == size) { "Changed size of retained blob" }
        if (verify) zip.getInputStream(entry).use {
          PampaBundleArchive.verify(it, size, digest, {}, expectedCrc = entry.crc)
        }
        add(name)
      }
      require(absent.none { zip.getEntry(blob(it)) != null }) { "A missing remote resource cannot remove local data" }
      payloads.forEach { (digest, content) -> carry(digest, content.first, verify = true) }
      media.forEach { (digest, asset) -> carry(digest, asset.bytes, verify = false) }
    }

    init {
      require(maxMetadata in 1..MAX_METADATA)
      require(replica || !isolateLong && maxMetadata == MAX_METADATA)
      require(notes.size in 1..MAX_NOTES && notes.distinctBy { it.info.id }.size == notes.size)
      require(profile == Profile.CURRENT || notes.size == 1)
      require(publication == null || profile == Profile.PRIVATE && NotebookDocument.validId(publication))
      require(received == null || profile == Profile.PRIVATE && !replica && received.matches(PampaNoteContainer.hashPattern))
      var metadata = 0L
      val budget = inkBudget()
      val previousEnds = if (replica) previousBlocks.values.mapTo(hashSetOf()) { it.strokes.last().id } else emptySet()
      for (note in notes) {
        note.validate()
        if (profile == Profile.CURRENT) checkCurrent(note)
        absent.addAll(note.missingMedia)
        for (asset in note.assets()) {
          if (asset.sha256 in absent) continue
          val existing = media.putIfAbsent(asset.sha256, asset)
          require(existing == null || existing.bytes == asset.bytes)
        }
        val pages = note.pages.map { page ->
          val ink = InkBlocks.split(page.strokes, previousBlocks.keys, previousEnds, isolateLong).map { group ->
            budget.strokes -= group.size
            budget.points -= group.sumOf { it.points.size }
            require(budget.strokes >= 0 && budget.points >= 0) { "Notebook ink limit" }
            val key = group.first().id
            val previous = previousBlocks[key]
            val block = if (previous != null && previous.strokes.size == group.size &&
              group.indices.all { previous.strokes[it] === group[it] || replica && previous.strokes[it] == group[it] }) previous else {
              val bytes = InkBlocks.encode(group)
              Block(hash(bytes), bytes.size, group)
            }
            if (profile == Profile.PRIVATE) blocks[key] = block
            payloads[block.digest] = block.size.toLong() to { InkBlocks.encode(group).inputStream() }
            block.digest
          }
          PageRecord(page.id, page.width, page.height, page.paper, page.text, ink, page.images, page.pdf, page.attributes)
        }
        // Keep private voice history out of the sheet payload read by search and Aria.
        val voice = if (profile == Profile.PRIVATE && !replica && note.recordings.isNotEmpty()) {
          val encoded = PampaNoteContainer.utf8(json.encodeToString(note.recordings))
          metadata += encoded.size
          if (received != null && metadata > MAX_METADATA) throw ReplicaCapacity()
          require(metadata <= MAX_METADATA) { "Notebook metadata limit" }
          hash(encoded).also { key -> payloads[key] = encoded.size.toLong() to { encoded.inputStream() } }
        } else null
        val body = Body(note.paginated, pages, if (voice == null) note.recordings else emptyList(),
          note.originals, note.draft, note.missingMedia, voice)
        val content = PampaNoteContainer.utf8(json.encodeToString(body))
        if (replica) replicaBody = content
        val digest = hash(content)
        payloads[digest] = content.size.toLong() to { content.inputStream() }
        val duration = if (profile == Profile.CURRENT) 0L else note.recordings.fold(0L) { total, session ->
          session.parts.fold(total) { elapsed, part -> Math.addExact(elapsed, part.durationMs) }
        }
        val index = Index(note.info, note.revision, digest, note.draft?.partId, duration, publication, received)
        val record = PampaNoteContainer.utf8(json.encodeToString(index) + "\n")
        require(record.size <= PampaNoteContainer.CHUNK_BYTES)
        records.add(record)
        metadata += content.size + record.size
        if (replica && metadata > maxMetadata) throw ReplicaCapacity()
        if (received != null && metadata > MAX_METADATA) throw ReplicaCapacity()
        if (metadata > MAX_METADATA) throw MetadataCapacity()
      }
      require(payloads.keys.none { it in media || it in absent })
      if ((replica || received != null) && records.size + payloads.size + media.size + 1 > PampaNoteContainer.MAX_ENTRIES)
        throw ReplicaCapacity()
      require(records.size + payloads.size + media.size + 1 <= PampaNoteContainer.MAX_ENTRIES)
    }

    internal fun replicaIdentity(): ByteArray {
      require(replica)
      return MessageDigest.getInstance("SHA-256").digest(records.single())
    }

    internal fun writeReplica(previous: Plan?, record: (ByteArray, ByteArray?) -> Unit) {
      require(replica && profile == Profile.PRIVATE && media.isEmpty() && records.size == 1 && publication == null)
      record(records.single(), null)
      val body = payloads.values.last()
      record(replicaContent(), previous?.replicaContent())
      for ((key, block) in payloads) {
        if (block !== body && previous?.replicaInk?.containsKey(key) != true) {
          record(block.second().use { it.readBytes() }, null)
        }
      }
    }

    private fun headerBytes(): ByteArray {
      val header = Header(PampaNoteContainer.MAGIC, VERSION, profile, records.size, media.size + payloads.size)
      return PampaNoteContainer.utf8(json.encodeToString(header))
    }

    internal fun backupPayloads(send: (String, ByteArray) -> Unit) {
      require(!replica && profile == Profile.PRIVATE && publication == null && received == null && absent.isEmpty())
      send(PampaNoteContainer.chunk(0), records.single())
      for ((key, payload) in payloads) {
        val raw = payload.second().use { it.readBytes() }
        require(raw.size.toLong() == payload.first && hash(raw) == key)
        send(blob(key), raw)
      }
      send(headerName, headerBytes())
    }

    fun write(zip: ZipOutputStream, keep: Set<String>, open: (Asset) -> InputStream) {
      records.forEachIndexed { index, encoded -> zip.entry(PampaNoteContainer.chunk(index)) { write(encoded) } }
      fun writeBlob(digest: String, size: Long, source: () -> InputStream) {
        val name = blob(digest)
        if (name !in keep) zip.entry(name) {
          source().use { input -> PampaBundleArchive.verify(input, size, digest, {}, this) }
        }
      }
      payloads.forEach { (digest, content) -> writeBlob(digest, content.first, content.second) }
      media.forEach { (digest, asset) -> writeBlob(digest, asset.bytes) { open(asset) } }
      zip.entry(headerName) { write(headerBytes()) }
    }

    private fun ZipOutputStream.entry(name: String, writeContents: ZipOutputStream.() -> Unit) {
      putNextEntry(ZipEntry(name))
      writeContents()
      closeEntry()
    }
  }

  fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { stream ->
      val buffer = ByteArray(65536)
      while (true) {
        val count = stream.read(buffer)
        if (count < 0) break
        digest.update(buffer, 0, count)
      }
    }
    return digest.digest().toHexString()
  }

  private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
  internal fun blob(digest: String) = "blobs/$digest"

  private fun checkCurrent(note: NotebookDocument) {
    require(note.revision == 0L && note.originals.isEmpty() && note.draft == null && note.info.trashedAt == null)
    require(note.missingMedia.isEmpty())
    require(note.pages.all { page -> page.images.all { it.crop == Crop() } })
    require(note.recordings.all { it.versions.size <= 1 && it.deferred.isEmpty() })
  }

  private fun inkBudget() = InkBlocks.Budget(NotebookDocument.editableStrokes, NotebookDocument.editablePoints)

  internal fun readReplica(previous: Plan?, readRecord: (Int, ByteArray?) -> ByteArray): NotebookDocument {
    val indexBytes = readRecord(PampaNoteContainer.CHUNK_BYTES, null)
    val index = json.decodeFromString<Index>(PampaNoteContainer.utf8(indexBytes))
    require(index.revision > 0 && index.activePart == null && index.publication == null && index.received == null)
    val data = readRecord(MAX_METADATA - indexBytes.size, previous?.replicaContent())
    require(hash(data) == index.content)
    val body = json.decodeFromString<Body>(PampaNoteContainer.utf8(data))
    require(body.draft == null && body.voiceBlock == null && body.pages.size in 1..NotebookDocument.MAX_PAGES)
    require(body.recordings.all { it.versions.size <= 1 && (!it.manuallySelected || it.currentVersion != null) })
    val budget = inkBudget()
    val pages = body.pages.map { page ->
      val strokes = page.ink.flatMap { digest ->
        val known = previous?.replicaInk?.get(digest)
        if (known == null) {
          val bytes = readRecord(InkBlocks.MAX_BYTES, null)
          require(hash(bytes) == digest)
          InkBlocks.decode(bytes, budget)
        } else {
          budget.strokes -= known.strokes.size
          budget.points -= known.strokes.sumOf { it.points.size }
          require(budget.strokes >= 0 && budget.points >= 0)
          known.strokes
        }
      }
      NotePage(page.id, page.width, page.height, page.paper, page.text, strokes, page.images, page.pdf, page.attributes)
    }
    val note = NotebookDocument(index.info, index.revision, pages, body.paginated, body.recordings,
      body.originals, missingMedia = body.missingMedia)
    note.validate()
    require(note.assets().all { it.sha256 in note.missingMedia })
    return note
  }

  private fun received(file: File): ZipFile {
    ArchiveLimits.check(file)
    return ZipFile(file)
  }

  fun readCurrent(file: File): List<NotebookDocument> =
    received(file).use { read(it, Profile.CURRENT, verifyAssets = true) }

  fun isVersionTwo(file: File): Boolean = received(file).use { zip ->
    if (!PampaNoteContainer.isNative(zip)) return@use false
    val raw = PampaNoteContainer.readEntry(zip, headerName, PampaNoteContainer.CHUNK_BYTES.toLong(), {})
    val tree = json.parseToJsonElement(PampaNoteContainer.utf8(raw)).jsonObject
    tree["format"]?.jsonPrimitive?.content == PampaNoteContainer.MAGIC &&
      tree["version"]?.jsonPrimitive?.intOrNull == VERSION
  }

  internal fun publicationMarker(zip: ZipFile): String? {
    header(zip, Profile.PRIVATE)
    return index(zip, 0).publication
  }

  internal fun privateIndex(
    zip: ZipFile,
    onDuration: (String, Long) -> Unit = { _, _ -> },
    onReceipt: (String?) -> Unit = {},
    onDraft: (String) -> Unit = {},
  ): Pair<NoteInfo, Long> {
    header(zip, Profile.PRIVATE)
    val record = index(zip, 0)
    onReceipt(record.received)
    record.activePart?.let { onDraft(record.info.id) }
    if (record.info.trashedAt == null && record.durationMs > 0) onDuration(record.info.id, record.durationMs)
    return record.info to record.revision
  }

  @Serializable private class WrittenBody(val paginated: Boolean, val pages: List<WrittenPage>)
  @Serializable private class OriginalSources(val originals: List<Asset>, val missingMedia: Set<String> = emptySet())
  @Serializable private class WrittenPage(val id: String, val text: WrittenText)
  @Serializable private class WrittenText(val value: String, val tables: List<TextTable> = emptyList())
  @Serializable private class VersionRef(val id: String)
  @Serializable private class VoiceRef(
    val id: String, val parts: List<RecordingPart>, val versions: List<VersionRef> = emptyList(),
    val currentVersion: String? = null, val manuallySelected: Boolean = false,
  )
  @Serializable private class VoiceRefs(
    val recordings: List<VoiceRef> = emptyList(), val voiceBlock: String? = null,
    val missingMedia: Set<String> = emptySet(),
  )
  @Serializable internal class VisibleBody(
    val paginated: Boolean,
    val pages: List<PageRecord>,
    val missingMedia: Set<String> = emptySet(),
  )

  internal fun preview(zip: ZipFile, expected: NoteInfo, checkCancelled: () -> Unit): NotePage =
    previewWithMedia(zip, expected, checkCancelled).page

  internal fun previewWithMedia(zip: ZipFile, expected: NoteInfo, checkCancelled: () -> Unit): SheetPreview {
    header(zip, Profile.PRIVATE, checkCancelled)
    val record = index(zip, 0, checkCancelled)
    if (record.info != expected) throw StaleRevision()
    if (record.info.trashedAt != null || record.info.locked) throw SecurityException()
    val budget = ReadBudget()
    val body = textReader.decodeFromString(NotebookPreview(checkCancelled),
      sheetMetadata(zip, record, budget, checkCancelled))
    checkCancelled()
    val page = body.pages.single().visualPage(zip, budget, checkCancelled)
    val document = NotebookDocument(record.info, record.revision, listOf(page), body.paginated)
    checkCancelled()
    document.validate()
    val waiting = linkedSetOf<String>()
    for (asset in document.assets()) {
      checkCancelled()
      if (asset.sha256 in body.missingMedia) waiting.add(asset.sha256)
      else require(zip.getEntry(blob(asset.sha256))?.size == asset.bytes)
    }
    return SheetPreview(page, waiting)
  }

  private fun sheetMetadata(zip: ZipFile, record: Index, budget: ReadBudget, checkCancelled: () -> Unit): String {
    budget.metadata += zip.getEntry(PampaNoteContainer.chunk(0)).size
    require(budget.metadata < MAX_METADATA)
    val payload = verified(zip, record.content, MAX_METADATA - budget.metadata, checkCancelled)
    budget.metadata += payload.size
    checkCancelled()
    return PampaNoteContainer.utf8(payload)
  }

  private fun verified(zip: ZipFile, digest: String, limit: Long, checkCancelled: () -> Unit): ByteArray {
    require(digest.matches(PampaNoteContainer.hashPattern))
    val raw = PampaNoteContainer.readEntry(zip, blob(digest), limit, checkCancelled)
    require(hash(raw) == digest) { "Notebook block integrity mismatch" }
    return raw
  }

  private fun PageRecord.visualPage(zip: ZipFile, budget: ReadBudget, checkCancelled: () -> Unit): NotePage {
    val strokes = ink.flatMap { digest ->
      val data = verified(zip, digest, InkBlocks.MAX_BYTES.toLong(), checkCancelled)
      checkCancelled()
      InkBlocks.decode(data, budget.ink).map { if (it.audio == null) it else it.copy(audio = null) }
    }
    return NotePage(id, width, height, paper, text.copy(anchors = emptyList()), strokes, images, pdf, attributes)
  }

  /** Read just the current sheet content. The voice graph and originals have no fields in this decoder. */
  internal fun visual(
    zip: ZipFile,
    reference: NoteRevision,
    pageIds: Set<String>,
    budget: ReadBudget,
    textOnly: Set<String> = emptySet(),
    allowed: (NoteInfo) -> Boolean,
  ): NotebookDocument {
    header(zip, Profile.PRIVATE)
    val record = index(zip, 0)
    if (record.info.id != reference.id || record.revision != reference.revision) throw StaleRevision()
    if (record.info.trashedAt != null || record.info.locked || record.activePart != null || !allowed(record.info)) {
      throw SecurityException()
    }
    val body = textReader.decodeFromString<VisibleBody>(sheetMetadata(zip, record, budget) {})
    require(body.pages.size in 1..NotebookDocument.MAX_PAGES)
    val missing = mutableSetOf<String>()
    val pages = body.pages.map { page ->
      if (pageIds.isNotEmpty() && page.id !in pageIds) return@map NotePage(id = page.id)
      if (page.id in textOnly) return@map NotePage(id = page.id, text = PageText(page.text.value))
      fun checkMedia(asset: Asset) {
        if (asset.sha256 in body.missingMedia || zip.getEntry(blob(asset.sha256))?.size != asset.bytes) {
          missing.add(asset.sha256)
        }
      }
      page.images.forEach { checkMedia(it.asset) }
      page.pdf?.let { checkMedia(it.asset) }
      page.visualPage(zip, budget) {}
    }
    return NotebookDocument(record.info, record.revision, pages, body.paginated, missingMedia = missing)
      .also { it.validate() }
  }

  /** D51 · Vero se nessuna pagina porta qualcosa di scritto: testo, tratti, foto o PDF. Legge solo il corpo, mai
   * l'inchiostro né l'audio; un corpo più grande di [limit] ha per forza qualcosa sulle pagine. */
  internal fun nothingWritten(zip: ZipFile, limit: Long = WRITTEN_PROBE_BYTES): Boolean {
    header(zip, Profile.PRIVATE)
    val record = index(zip, 0)
    val entry = zip.getEntry(blob(record.content)) ?: return false
    if (entry.size !in 0..limit) return false
    val body = textReader.decodeFromString<VisibleBody>(PampaNoteContainer.utf8(verified(zip, record.content, limit) {}))
    return body.pages.all {
      it.ink.isEmpty() && it.images.isEmpty() && it.pdf == null && it.text.value.isBlank() && it.text.tables.isEmpty()
    }
  }

  private fun writtenBody(zip: ZipFile, index: Index): WrittenBody {
    return textReader.decodeFromString<WrittenBody>(metadataBody(zip, index))
  }

  /** One note at a time. Never load ink blocks, audio bytes, or the text of earlier
   * transcripts into the review. The JSON blob containing them must still be verified. */
  internal fun orderSummary(
    zip: ZipFile, id: String, includeWhileRecording: Boolean = false, allowed: (NoteInfo) -> Boolean,
  ): NotebookDocument {
    header(zip, Profile.PRIVATE)
    val record = index(zip, 0)
    // H6 · Le note bloccate (D54) non espongono riepiloghi né ordini di trascrizione.
    // Valuta prima `allowed` (che può segnalare `LockedNoteActionBlocked` in UI) ma rifiuta comunque sempre `locked`.
    if (record.info.id != id || record.info.trashedAt != null) throw SecurityException()
    if (!allowed(record.info)) throw SecurityException()
    if (record.info.locked) throw SecurityException()
    if (record.activePart != null && !includeWhileRecording) throw ChangedTranscriptionReview()
    val payload = verified(zip, record.content, MAX_METADATA.toLong()) {}
    val refs = textReader.decodeFromString<VoiceRefs>(PampaNoteContainer.utf8(payload))
    val entries = refs.voiceBlock?.let { digest ->
      require(refs.recordings.isEmpty())
      val bytes = verified(zip, digest, MAX_METADATA.toLong() - payload.size) {}
      textReader.decodeFromString<List<VoiceRef>>(PampaNoteContainer.utf8(bytes))
    } ?: refs.recordings
    val waiting = hashSetOf<String>()
    val voices = entries.map { voice ->
      for (part in voice.parts) {
        val asset = part.asset
        if (asset.sha256 in refs.missingMedia) waiting.add(asset.sha256)
        else require(zip.getEntry(blob(asset.sha256))?.size == asset.bytes)
      }
      Recording(id = voice.id, parts = voice.parts, currentVersion = voice.currentVersion,
        versions = voice.versions.map { RecordingVersion(it.id, "", "") }, manuallySelected = voice.manuallySelected)
    }
    return NotebookDocument(info = record.info, revision = record.revision, recordings = voices, missingMedia = waiting)
      .also { it.validate() }
  }

  internal fun samsungSource(zip: ZipFile, id: String, checkCancelled: () -> Unit = {}): Asset? {
    header(zip, Profile.PRIVATE, checkCancelled)
    val index = index(zip, 0, checkCancelled)
    if (index.info.id != id || index.info.conversion == null) return null
    val body = textReader.decodeFromString<OriginalSources>(metadataBody(zip, index, checkCancelled))
    val sources = body.originals.filter { it.mime == "application/sdocx" }
    if (sources.isEmpty()) return null
    val source = sources.single()
    require(source.sha256.matches(PampaNoteContainer.hashPattern) && source.sha256 !in body.missingMedia &&
      source.bytes in 1..NotebookDocument.MAX_ASSET && zip.getEntry(blob(source.sha256))?.size == source.bytes)
    return source
  }

  private fun metadataBody(zip: ZipFile, index: Index, checkCancelled: () -> Unit = {}): String {
    require(index.content.matches(PampaNoteContainer.hashPattern))
    val raw = PampaNoteContainer.readEntry(zip, blob(index.content), MAX_METADATA.toLong(), checkCancelled)
    require(hash(raw) == index.content)
    return PampaNoteContainer.utf8(raw)
  }

  internal fun writtenContext(
    zip: ZipFile,
    selection: NoteSelection,
    limit: Int,
    allowed: (NoteInfo) -> Boolean,
  ): TypedContext {
    header(zip, Profile.PRIVATE)
    val index = index(zip, 0)
    if (index.info.id != selection.note.id || selection.note.revision != index.revision) throw StaleRevision()
    if (index.info.trashedAt != null || index.info.locked || index.activePart != null || !allowed(index.info)) {
      throw SecurityException()
    }
    val body = writtenBody(zip, index)
    val document = NotebookDocument(index.info, index.revision,
      body.pages.map { NotePage(id = it.id, text = PageText(it.text.value)) }, body.paginated)
    return AriaContext.shortcut(document, selection, limit) { allowed(index.info) }
  }

  internal fun matches(
    zip: ZipFile,
    id: String,
    writtenOnly: Boolean = false,
    allowed: (NoteInfo) -> Boolean = { true },
    match: (String) -> Boolean,
  ): Boolean {
    header(zip, Profile.PRIVATE)
    val index = index(zip, 0)
    require(index.info.id == id)
    if (index.info.trashedAt != null || index.info.locked || writtenOnly && index.activePart != null || !allowed(index.info)) {
      return false
    }
    if (match(index.info.title) || index.info.tags.any(match)) return true
    if (writtenOnly) return writtenBody(zip, index).pages.any { page ->
      match(page.text.value) || page.text.tables.any { tbl -> tbl.rows.any { row -> row.any(match) } }
    }
    require(index.content.matches(PampaNoteContainer.hashPattern))
    val raw = PampaNoteContainer.readEntry(zip, blob(index.content), MAX_METADATA.toLong(), {})
    require(hash(raw) == index.content)
    val body = json.decodeFromString<Body>(PampaNoteContainer.utf8(raw))
    if (body.pages.any { page ->
      match(page.text.value) || page.text.tables.any { tbl -> tbl.rows.any { row -> row.any(match) } }
    }) return true
    val recordings = recordings(body) { key ->
      val data = PampaNoteContainer.readEntry(zip, blob(key), MAX_METADATA.toLong() - raw.size, {})
      require(hash(data) == key)
      data
    }
    return recordings.any { recording ->
      match(recording.title) || recording.bookmarks.any { match(it.label) } ||
        recording.versions.any { it.id == recording.currentVersion && match(it.text) }
    }
  }

  /**
   * N5 · Legge solo i metadati, il testo digitato, i riferimenti PDF e le trascrizioni correnti di una nota
   * indicizzabile (mai blocchi di inchiostro né blob media, mai cestino né note bloccate D54).
   */
  internal fun searchableDocument(
    zip: ZipFile,
    id: String,
    allowed: (NoteInfo) -> Boolean = { true },
    checkCancelled: () -> Unit = {},
  ): NotebookDocument? {
    header(zip, Profile.PRIVATE, checkCancelled)
    val index = index(zip, 0, checkCancelled)
    require(index.info.id == id)
    if (index.info.trashedAt != null || index.info.locked || !allowed(index.info)) return null
    require(index.content.matches(PampaNoteContainer.hashPattern))
    val raw = PampaNoteContainer.readEntry(zip, blob(index.content), MAX_METADATA.toLong(), checkCancelled)
    require(hash(raw) == index.content)
    val body = json.decodeFromString<Body>(PampaNoteContainer.utf8(raw))
    val recordings = recordings(body) { key ->
      val data = PampaNoteContainer.readEntry(zip, blob(key), MAX_METADATA.toLong() - raw.size, checkCancelled)
      require(hash(data) == key)
      data
    }
    val pages = body.pages.map { page ->
      NotePage(
        id = page.id,
        width = page.width,
        height = page.height,
        paper = page.paper,
        text = PageText(page.text.value, tables = page.text.tables),
        pdf = page.pdf,
        attributes = page.attributes,
      )
    }
    return NotebookDocument(
      info = index.info,
      revision = index.revision,
      pages = pages,
      paginated = body.paginated,
      recordings = recordings,
      missingMedia = body.missingMedia,
    )
  }

  internal class ReadBudget {
    val ink = inkBudget()
    var metadata = 0L
  }

  private fun recordings(body: Body, read: (String) -> ByteArray): List<Recording> {
    val key = body.voiceBlock ?: return body.recordings
    require(body.recordings.isEmpty() && key.matches(PampaNoteContainer.hashPattern))
    return json.decodeFromString<List<Recording>>(PampaNoteContainer.utf8(read(key))).also { require(it.isNotEmpty()) }
  }

  private fun decodeDocument(
    record: Index,
    profile: Profile,
    budget: ReadBudget,
    bytes: (String, Int) -> ByteArray,
  ): NotebookDocument {
    val payload = bytes(record.content, MAX_METADATA - budget.metadata.toInt())
    budget.metadata += payload.size
    val body = json.decodeFromString<Body>(PampaNoteContainer.utf8(payload))
    require(profile == Profile.PRIVATE || body.voiceBlock == null)
    val voices = recordings(body) { key ->
      bytes(key, MAX_METADATA - budget.metadata.toInt()).also { budget.metadata += it.size }
    }
    require(body.pages.size in 1..NotebookDocument.MAX_PAGES)
    val pages = body.pages.map { page ->
      val strokes = page.ink.flatMap { digest -> InkBlocks.decode(bytes(digest, InkBlocks.MAX_BYTES), budget.ink) }
      NotePage(page.id, page.width, page.height, page.paper, page.text, strokes, page.images, page.pdf, page.attributes)
    }
    require(record.activePart == body.draft?.partId)
    val document = NotebookDocument(record.info, record.revision, pages, body.paginated, voices,
      body.originals, body.draft, body.missingMedia)
    document.validate()
    if (profile == Profile.CURRENT) checkCurrent(document)
    return document
  }

  /** Verify the logical private document without producing a plaintext copy on the backup host. */
  internal fun readBackup(entries: Map<String, Long>, read: (String) -> ByteArray): NotebookDocument {
    fun small(name: String, limit: Int): ByteArray {
      val size = entries.getValue(name)
      require(size in 1..limit.toLong())
      return read(name).also { require(it.size.toLong() == size) }
    }
    val row = PampaNoteContainer.chunk(0)
    val expected = mutableSetOf(headerName, row)
    val header = small(headerName, PampaNoteContainer.CHUNK_BYTES)
    decodeHeader(header, Profile.PRIVATE, entries.size)
    val raw = small(row, PampaNoteContainer.CHUNK_BYTES)
    val record = decodeIndex(raw)
    require(record.publication == null && record.received == null && record.activePart == null)
    val budget = ReadBudget().apply { metadata = raw.size.toLong() }
    val document = decodeDocument(record, Profile.PRIVATE, budget) { digest, limit ->
      require(digest.matches(PampaNoteContainer.hashPattern))
      val name = blob(digest)
      expected += name
      small(name, limit).also { require(hash(it) == digest) }
    }
    for (asset in document.assets()) {
      val name = blob(asset.sha256)
      require(entries[name] == asset.bytes)
      expected += name
    }
    require(expected == entries.keys)
    var total = 0L
    entries.values.forEach { require(it in 1..(PampaNoteContainer.MAX_TOTAL_BYTES - total)); total += it }
    return document
  }

  internal fun read(
    zip: ZipFile,
    profile: Profile,
    verifyAssets: Boolean,
    budget: ReadBudget = ReadBudget(),
    checkCancelled: () -> Unit = {},
  ): List<NotebookDocument> {
    val header = header(zip, profile, checkCancelled)
    val expected = mutableSetOf(headerName)
    val media = mutableSetOf<String>()
    val ids = mutableSetOf<String>()

    fun bytes(digest: String, limit: Int): ByteArray {
      val data = verified(zip, digest, limit.toLong(), checkCancelled)
      expected += blob(digest)
      return data
    }

    val documents = List(header.notes) { position ->
      val name = PampaNoteContainer.chunk(position)
      expected += name
      val record = index(zip, position, checkCancelled)
      require(profile == Profile.PRIVATE || record.publication == null && record.received == null)
      require(ids.add(record.info.id))
      budget.metadata += zip.getEntry(name).size
      require(budget.metadata <= MAX_METADATA)
      val document = decodeDocument(record, profile, budget, ::bytes)
      for (asset in document.assets()) {
        checkCancelled()
        if (asset.sha256 in document.missingMedia) continue
        val path = blob(asset.sha256)
        val entry = requireNotNull(zip.getEntry(path))
        require(entry.size == asset.bytes)
        expected += path
        if (verifyAssets && media.add(path)) copyAsset(zip, asset, null, checkCancelled)
      }
      document
    }
    require(expected.size == zip.size() && expected.all { zip.getEntry(it) != null }) { "Unexpected notebook entries" }
    return documents
  }

  internal fun copyAsset(zip: ZipFile, asset: Asset, output: OutputStream?, check: () -> Unit = {}) {
    val entry = requireNotNull(zip.getEntry(blob(asset.sha256)))
    zip.getInputStream(entry).use { stream ->
      PampaBundleArchive.verify(stream, asset.bytes, asset.sha256, check, output, entry.crc)
    }
  }

  private fun index(zip: ZipFile, position: Int, checkCancelled: () -> Unit = {}): Index {
    val raw = PampaNoteContainer.readEntry(zip, PampaNoteContainer.chunk(position),
      PampaNoteContainer.CHUNK_BYTES.toLong(), checkCancelled)
    return decodeIndex(raw)
  }

  private fun decodeIndex(raw: ByteArray): Index {
    require(raw.isNotEmpty() && raw.last() == '\n'.code.toByte())
    val record = json.decodeFromString<Index>(PampaNoteContainer.utf8(raw))
    require(NotebookDocument.validId(record.info.id) && record.revision >= 0)
    require(record.publication == null || NotebookDocument.validId(record.publication))
    require(record.received == null || record.received.matches(PampaNoteContainer.hashPattern))
    return record
  }

  private fun decodeHeader(raw: ByteArray, profile: Profile, count: Int): Header {
    val header = json.decodeFromString<Header>(PampaNoteContainer.utf8(raw))
    require(header.format == PampaNoteContainer.MAGIC && header.version == VERSION && header.profile == profile)
    require(header.notes in 1..MAX_NOTES && header.blobs in 1..PampaNoteContainer.MAX_ENTRIES)
    require(profile == Profile.CURRENT || header.notes == 1)
    require(count == header.notes + header.blobs + 1)
    return header
  }

  private fun header(zip: ZipFile, profile: Profile, checkCancelled: () -> Unit = {}): Header {
    require(zip.size() in 1..PampaNoteContainer.MAX_ENTRIES)
    val raw = PampaNoteContainer.readEntry(zip, headerName, PampaNoteContainer.CHUNK_BYTES.toLong(), checkCancelled)
    val header = decodeHeader(raw, profile, zip.size())
    var total = 0L
    val paths = hashSetOf<String>()
    for (entry in zip.entries()) {
      checkCancelled()
      PampaBundleArchive.safePath(entry.name)
      require(paths.add(entry.name) && !entry.isDirectory)
      require(entry.size in 0..(PampaNoteContainer.MAX_TOTAL_BYTES - total) && entry.crc in 0..0xffffffffL)
      require(entry.method == ZipEntry.STORED || entry.method == ZipEntry.DEFLATED)
      total += entry.size
    }
    return header
  }
}
