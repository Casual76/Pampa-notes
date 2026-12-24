@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.archives.ArchiveLimits
import dev.pampa.pampanotes.core.quaderno.aria.AriaContext
import dev.pampa.pampanotes.core.quaderno.aria.NoteRevision
import dev.pampa.pampanotes.core.quaderno.aria.NoteSelection
import dev.pampa.pampanotes.core.quaderno.aria.TextRange
import dev.pampa.pampanotes.core.quaderno.aria.TranscriptCandidate
import dev.pampa.pampanotes.core.quaderno.aria.TranscriptContext
import dev.pampa.pampanotes.core.quaderno.aria.TranscriptWindow
import dev.pampa.pampanotes.core.quaderno.aria.TypedContext
import dev.pampa.pampanotes.core.importing.PampaBundleArchive
import dev.pampa.pampanotes.core.importing.PampaNoteContainer
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

object NotebookArchive {
  internal const val VERSION = 2
  internal const val MAX_NOTES = 1000
  internal const val MAX_METADATA = 16 * 1024 * 1024
  private const val WRITTEN_PROBE_BYTES = 64L * 1024
  private val json = Json { encodeDefaults = true }
  private val voiceSerializer = ListSerializer(Recording.serializer())
  private val textReader = Json { ignoreUnknownKeys = true }
  private val headerName = PampaNoteContainer.HEADER

  @Serializable
  private data class Header(
    val format: String,
    val version: Int,
    val profile: Profile,
    val notes: Int,
    val blobs: Int,
    /** NUCLEO §5.1 · Tipo di documento nel contenitore (`null` o `"note"` per note v2; `"sheet"`, `"slides"`, ecc. per tipi futuri). */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val kind: String? = null,
  )

  internal data class PrivateEntry(
    val info: NoteInfo,
    val revision: Long,
    val supported: Boolean,
    val containerVersion: Int,
    internal val indexRecord: Index? = null,
  )

  internal enum class Profile { PRIVATE, CURRENT }

  @Serializable
  internal data class Index(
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
    MetadataJson(json, MAX_METADATA) { throw IllegalArgumentException("Notebook metadata limit") }
      .size(voiceSerializer, note.recordings)
    val next = note.copy(revision = Math.addExact(note.revision, 1L), info = note.info.copy(updatedAt = Long.MAX_VALUE))
    Plan(listOf(next), Profile.PRIVATE, publication = publication, received = "0".repeat(64))
  }

  /**
   * Match the private archive's metadata budget for a text change without encoding
   * the ink, allocating the payload or touching the store. A fresh packing is enough:
   * save repacks existing blocks when their extra boundaries exceed this budget.
   * Each digest in the body and index is exactly 64 ASCII characters.
   */
  internal fun checkTextReplacement(note: NotebookDocument) {
    val digest = "0".repeat(64)
    val pages = note.pages.map { page ->
      val ink = InkBlocks.split(page.strokes, emptySet()).map { digest }
      PageRecord(page.id, page.width, page.height, page.paper, page.text, ink, page.images, page.pdf, page.attributes)
    }
    var remaining = MAX_METADATA
    fun <T> count(serializer: SerializationStrategy<T>, value: T) {
      remaining -= MetadataJson(json, remaining) { throw MetadataCapacity() }.size(serializer, value)
    }
    val voice = if (note.recordings.isEmpty()) null else {
      count(voiceSerializer, note.recordings)
      digest
    }
    count(Body.serializer(), Body(note.paginated, pages, emptyList(), note.originals, note.draft, note.missingMedia, voice))
    // As in checkCorrection, reserve the next revision, timestamp and private receipt.
    if (note.revision == Long.MAX_VALUE) throw MetadataCapacity()
    val index = Index(note.info.copy(updatedAt = Long.MAX_VALUE), note.revision + 1, digest,
      note.draft?.partId, note.audioDuration(), received = digest)
    count(Index.serializer(), index)
    if (remaining < 1) throw MetadataCapacity() // final LF in the index
  }

  /**
   * What the library shows: only what is left of a cut. Between two devices the [whole] files are counted, as always: the
   * number is part of an identity which both must reach by themselves, also with different versions of the app.
   */
  private fun NotebookDocument.audioDuration(whole: Boolean = false): Long = recordings.fold(0L) { total, session ->
    session.parts.fold(total) { elapsed, part ->
      Math.addExact(elapsed, if (whole) part.durationMs else part.effectiveDurationMs)
    }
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
    val payloadDigests: Set<String> get() = payloads.keys
    private var replicaBody: ByteArray? = null
    internal val replicaInk by lazy { check(replica); blocks.values.associateBy { it.digest } }
    internal fun replicaContent() = checkNotNull(replicaBody)
    internal val replicaMetadataBytes get() = records.single().size + replicaContent().size
    /** [trusted] were already read whole in this very file: a stroke more does not read again the ink of three hundred pages. */
    fun retained(zip: ZipFile, trusted: Set<String> = emptySet()): Set<String> = buildSet {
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
      payloads.forEach { (digest, content) -> carry(digest, content.first, verify = digest !in trusted) }
      media.forEach { (digest, asset) -> carry(digest, asset.bytes, verify = false) }
    }

    init {
      require(maxMetadata in 1..MAX_METADATA)
      require(replica || !isolateLong && maxMetadata == MAX_METADATA)
      require(notes.size in 1..MAX_NOTES && notes.distinctBy { it.info.id }.size == notes.size)
      require(profile == Profile.CURRENT || notes.size == 1)
      require(publication == null || profile == Profile.PRIVATE && NotebookDocument.validId(publication))
      require(received == null || profile == Profile.PRIVATE && !replica && received.matches(PampaNoteContainer.hashPattern))
      fun metadataLimit(): Nothing {
        if (replica || received != null) throw ReplicaCapacity()
        throw MetadataCapacity()
      }
      var remaining = maxMetadata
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
          val encoded = MetadataJson(json, remaining) {
            if (received != null) throw ReplicaCapacity()
            throw IllegalArgumentException("Notebook metadata limit")
          }.bytes(voiceSerializer, note.recordings)
          remaining -= encoded.size
          hash(encoded).also { key -> payloads[key] = encoded.size.toLong() to { encoded.inputStream() } }
        } else null
        val body = Body(note.paginated, pages, if (voice == null) note.recordings else emptyList(),
          note.originals, note.draft, note.missingMedia, voice)
        val content = MetadataJson(json, remaining, ::metadataLimit).bytes(Body.serializer(), body)
        if (replica) replicaBody = content
        val digest = hash(content)
        payloads[digest] = content.size.toLong() to { content.inputStream() }
        val duration = if (profile == Profile.CURRENT) 0L else note.audioDuration(whole = replica)
        val index = Index(note.info, note.revision, digest, note.draft?.partId, duration, publication, received)
        val record = PampaNoteContainer.utf8(json.encodeToString(index) + "\n")
        require(record.size <= PampaNoteContainer.CHUNK_BYTES)
        records.add(record)
        remaining -= content.size + record.size
        if (remaining < 0) metadataLimit()
      }
      require(payloads.keys.none { it in media || it in absent })
      if ((replica || received != null) && records.size + payloads.size + media.size + 1 > PampaNoteContainer.MAX_ENTRIES)
        throw ReplicaCapacity()
      require(records.size + payloads.size + media.size + 1 <= PampaNoteContainer.MAX_ENTRIES)
    }

    /** Identità esatta del PN in preparazione, comprese le ricevute e il ritorno a capo finale. */
    internal fun privateIndexIdentity(): String {
      require(profile == Profile.PRIVATE && !replica)
      return hash(records.single())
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

  /** Another card over the body which [zip] already has, and which is not decoded. See [NotebookStore.updateInfo]. */
  internal class InfoChange(zip: ZipFile, entry: PrivateEntry, val info: NoteInfo) {
    val revision = Math.addExact(entry.revision, 1L)
    val index = requireNotNull(entry.indexRecord).copy(info = info, revision = revision, publication = null)
    val keep = zip.entries().asSequence().map { it.name }.filterTo(hashSetOf()) { it.startsWith(blob("")) }
    private val record = PampaNoteContainer.utf8(json.encodeToString(index) + "\n")
    private val header = PampaNoteContainer.readEntry(zip, headerName, PampaNoteContainer.CHUNK_BYTES.toLong(), {})

    init {
      require(NotebookDocument.validId(info.folderId) && (info.trashedAt ?: 0L) >= 0L)
      require(info.title.length <= 2048 && info.tags.size <= 256 && info.tags.all { it.length <= 256 })
      require(record.size <= PampaNoteContainer.CHUNK_BYTES && blob(index.content) in keep)
      // A longer card takes room from the body, which has to stay readable: only then its size matters.
      if (record.size > zip.getEntry(PampaNoteContainer.chunk(0)).size) {
        val body = zip.getEntry(blob(index.content)).size
        val voice = decodeMetadata(VoiceBlock.serializer(), verified(zip, index.content, MAX_METADATA.toLong()) {}, textReader).voiceBlock
        val taken = body + (voice?.let { zip.getEntry(blob(it)).size } ?: 0L) + record.size
        if (taken > MAX_METADATA) throw MetadataCapacity()
      }
    }

    fun write(zip: ZipOutputStream) {
      for ((name, bytes) in listOf(PampaNoteContainer.chunk(0) to record, headerName to header)) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(bytes)
        zip.closeEntry()
      }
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
    require(note.recordings.all { it.versions.size <= 1 && it.deferred.isEmpty() && it.parts.all { part -> !part.isTrimmed } })
  }

  private fun inkBudget() = InkBlocks.Budget(NotebookDocument.editableStrokes, NotebookDocument.editablePoints)

  internal fun readReplica(previous: Plan?, readRecord: (Int, ByteArray?) -> ByteArray): NotebookDocument {
    val indexBytes = readRecord(PampaNoteContainer.CHUNK_BYTES, null)
    val probe = decodeForwardIndex(indexBytes, headerKind = null, version = VERSION)
    if (!DocumentRegistry.isSupported(probe.info.kind, VERSION)) {
      throw UnsupportedDocument(probe.info, VERSION)
    }
    val index = json.decodeFromString<Index>(PampaNoteContainer.utf8(indexBytes))
    require(index.revision > 0 && index.activePart == null && index.publication == null && index.received == null)
    val data = readRecord(MAX_METADATA - indexBytes.size, previous?.replicaContent())
    require(hash(data) == index.content)
    val body = decodeMetadata(Body.serializer(), data)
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

  /** Restituisce la versione del contenitore PN nativo (es. 2, 3...) o null se non è un archivio PN nativo. */
  fun containerVersion(file: File): Int? = received(file).use { zip ->
    if (!PampaNoteContainer.isNative(zip)) return@use null
    val raw = PampaNoteContainer.readEntry(zip, headerName, PampaNoteContainer.CHUNK_BYTES.toLong(), {})
    val tree = json.parseToJsonElement(PampaNoteContainer.utf8(raw)).jsonObject
    if (tree["format"]?.jsonPrimitive?.content != PampaNoteContainer.MAGIC) return@use null
    tree["version"]?.jsonPrimitive?.intOrNull
  }

  fun isVersionTwo(file: File): Boolean = containerVersion(file) == VERSION

  /** NUCLEO §5.1 · Vero per archivi PN nativi v2 o superiori (evita il fallback su import legacy per file futuri). */
  fun isNativeVersionTwoOrNewer(file: File): Boolean = (containerVersion(file) ?: 0) >= VERSION

  internal fun publicationMarker(zip: ZipFile): String? {
    val entry = privateIndexEntry(zip)
    if (!entry.supported) return null
    return requireNotNull(entry.indexRecord).publication
  }

  internal fun privateIndexEntry(
    zip: ZipFile,
    onDuration: (String, Long) -> Unit = { _, _ -> },
    onReceipt: (String?) -> Unit = {},
    onDraft: (String) -> Unit = {},
    onIdentity: ((String) -> Unit)? = null,
    checkCancelled: () -> Unit = {},
  ): PrivateEntry {
    val (hdr, headerRaw) = readValidatedHeader(zip, Profile.PRIVATE, checkCancelled)
    val indexRaw = PampaNoteContainer.readEntry(zip, PampaNoteContainer.chunk(0),
      PampaNoteContainer.CHUNK_BYTES.toLong(), checkCancelled)
    val probe = decodeForwardIndex(indexRaw, headerKind = hdr.kind, version = hdr.version)
    val supported = DocumentRegistry.isSupported(probe.info.kind, hdr.version)
    if (!supported) {
      return PrivateEntry(probe.info, probe.revision, supported = false, containerVersion = hdr.version)
    }
    // Ri-verifica rigorosa (su byte già letti, senza rileggere lo ZIP) per le note v2 supportate.
    decodeHeader(headerRaw, Profile.PRIVATE, zip.size(), allowForward = false)
    val strict = decodeIndex(indexRaw, allowForward = false, headerKind = hdr.kind)
    // Il catalogo ordinario non paga il costo dell'impronta. Le versioni future escono prima.
    onIdentity?.invoke(hash(indexRaw))
    onReceipt(strict.received)
    strict.activePart?.let { onDraft(strict.info.id) }
    if (strict.info.trashedAt == null && strict.durationMs > 0) onDuration(strict.info.id, strict.durationMs)
    return PrivateEntry(strict.info, strict.revision, supported = true, containerVersion = hdr.version, indexRecord = strict)
  }

  internal fun privateIndex(
    zip: ZipFile,
    onDuration: (String, Long) -> Unit = { _, _ -> },
    onReceipt: (String?) -> Unit = {},
    onDraft: (String) -> Unit = {},
  ): Pair<NoteInfo, Long> {
    val entry = privateIndexEntry(zip, onDuration, onReceipt, onDraft)
    return entry.info to entry.revision
  }

  @Serializable private class WrittenBody(val paginated: Boolean, val pages: List<WrittenPage>)
  @Serializable private class OriginalSources(val originals: List<Asset>, val missingMedia: Set<String> = emptySet())
  @Serializable private class WrittenPage(val id: String, val text: WrittenText)
  @Serializable private class WrittenText(
    @Serializable(with = NotebookString::class) val value: String, val tables: List<TextTable> = emptyList(),
  )
  @Serializable private class VoiceBlock(val voiceBlock: String? = null)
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
    val entry = privateIndexEntry(zip, checkCancelled = checkCancelled)
    if (entry.info != expected) throw StaleRevision()
    if (entry.info.trashedAt != null || entry.info.locked) throw SecurityException()
    if (!entry.supported) throw UnsupportedDocument(entry.info, entry.containerVersion)
    val record = requireNotNull(entry.indexRecord)
    val budget = ReadBudget()
    val body = decodeMetadata(NotebookPreview(checkCancelled),
      sheetMetadata(zip, record, budget, checkCancelled), textReader)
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

  private fun sheetMetadata(zip: ZipFile, record: Index, budget: ReadBudget, checkCancelled: () -> Unit): ByteArray {
    budget.metadata += zip.getEntry(PampaNoteContainer.chunk(0)).size
    require(budget.metadata < MAX_METADATA)
    val payload = verified(zip, record.content, MAX_METADATA - budget.metadata, checkCancelled)
    budget.metadata += payload.size
    checkCancelled()
    return payload
  }

  private fun verified(zip: ZipFile, digest: String, limit: Long, checkCancelled: () -> Unit): ByteArray =
    checkNotNull(verifiedPayload(zip, digest, limit, checkpoint = checkCancelled))

  private fun PageRecord.visualPage(zip: ZipFile, budget: ReadBudget, checkCancelled: () -> Unit): NotePage {
    val strokes = ink.flatMap { digest ->
      VerifiedInk.read(zip, digest, budget.ink, checkpoint = checkCancelled).strokes.map { if (it.audio == null) it else it.copy(audio = null) }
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
    val entry = privateIndexEntry(zip)
    if (entry.info.id != reference.id || entry.revision != reference.revision) throw StaleRevision()
    if (entry.info.trashedAt != null || entry.info.locked || !allowed(entry.info)) {
      throw SecurityException()
    }
    if (!entry.supported) throw UnsupportedDocument(entry.info, entry.containerVersion)
    val record = requireNotNull(entry.indexRecord)
    if (record.activePart != null) throw SecurityException()
    val body = decodeMetadata(VisibleBody.serializer(), sheetMetadata(zip, record, budget) {}, textReader)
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
    val entry = privateIndexEntry(zip)
    if (!entry.supported) return false
    val record = requireNotNull(entry.indexRecord)
    val bodyEntry = zip.getEntry(blob(record.content)) ?: return false
    if (bodyEntry.size !in 0..limit) return false
    val body = textReader.decodeFromString<VisibleBody>(PampaNoteContainer.utf8(verified(zip, record.content, limit) {}))
    return body.pages.all {
      it.ink.isEmpty() && it.images.isEmpty() && it.pdf == null && it.text.value.isBlank() && it.text.tables.isEmpty()
    }
  }

  private fun writtenBody(zip: ZipFile, index: Index): WrittenBody {
    return decodeMetadata(WrittenBody.serializer(), metadataBody(zip, index), textReader)
  }

  /** One note at a time. Never load ink blocks, audio bytes, or the text of earlier
   * transcripts into the review. The JSON blob containing them must still be verified. */
  internal fun orderSummary(
    zip: ZipFile, id: String, includeWhileRecording: Boolean = false, allowed: (NoteInfo) -> Boolean,
  ): NotebookDocument {
    val entry = privateIndexEntry(zip)
    // H6 · Valuta sempre prima identità, cestino, `allowed` e `locked` (D54), e solo dopo `UnsupportedDocument`.
    if (entry.info.id != id || entry.info.trashedAt != null) throw SecurityException()
    if (!allowed(entry.info)) throw SecurityException()
    if (entry.info.locked) throw SecurityException()
    if (!entry.supported) throw UnsupportedDocument(entry.info, entry.containerVersion)
    val record = requireNotNull(entry.indexRecord)
    if (record.activePart != null && !includeWhileRecording) throw ChangedTranscriptionReview()
    val payload = verified(zip, record.content, MAX_METADATA.toLong()) {}
    val refs = decodeMetadata(VoiceRefs.serializer(), payload, textReader)
    val entries = refs.voiceBlock?.let { digest ->
      require(refs.recordings.isEmpty())
      val bytes = verified(zip, digest, MAX_METADATA.toLong() - payload.size) {}
      decodeMetadata(ListSerializer(VoiceRef.serializer()), bytes, textReader)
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
    val entry = privateIndexEntry(zip, checkCancelled = checkCancelled)
    if (!entry.supported) return null
    val index = requireNotNull(entry.indexRecord)
    if (index.info.id != id || index.info.conversion == null) return null
    val body = decodeMetadata(OriginalSources.serializer(), metadataBody(zip, index, checkCancelled), textReader)
    val sources = body.originals.filter { it.mime == "application/sdocx" }
    if (sources.isEmpty()) return null
    val source = sources.single()
    require(source.sha256.matches(PampaNoteContainer.hashPattern) && source.sha256 !in body.missingMedia &&
      source.bytes in 1..NotebookDocument.MAX_ASSET && zip.getEntry(blob(source.sha256))?.size == source.bytes)
    return source
  }

  private fun metadataBody(zip: ZipFile, index: Index, checkCancelled: () -> Unit = {}): ByteArray {
    return verified(zip, index.content, MAX_METADATA.toLong(), checkCancelled)
  }

  internal fun writtenContext(
    zip: ZipFile,
    selection: NoteSelection,
    limit: Int,
    allowed: (NoteInfo) -> Boolean,
  ): TypedContext {
    val entry = privateIndexEntry(zip)
    if (entry.info.id != selection.note.id || selection.note.revision != entry.revision) throw StaleRevision()
    if (entry.info.trashedAt != null || entry.info.locked || !allowed(entry.info)) {
      throw SecurityException()
    }
    if (!entry.supported) throw UnsupportedDocument(entry.info, entry.containerVersion)
    val index = requireNotNull(entry.indexRecord)
    if (index.activePart != null) throw SecurityException()
    val body = writtenBody(zip, index)
    val document = NotebookDocument(index.info, index.revision,
      body.pages.map { NotePage(id = it.id, text = PageText(it.text.value)) }, body.paginated)
    return AriaContext.shortcut(document, selection, limit) { allowed(index.info) }
  }

  internal fun transcriptContext(
    zip: ZipFile,
    window: TranscriptWindow,
    limit: Int,
    allowed: (NoteInfo) -> Boolean,
  ): TranscriptContext {
    val entry = privateIndexEntry(zip)
    if (entry.info.id != window.note.id || window.note.revision != entry.revision) throw StaleRevision()
    if (entry.info.trashedAt != null || entry.info.locked || !allowed(entry.info)) {
      throw SecurityException()
    }
    if (!entry.supported) throw UnsupportedDocument(entry.info, entry.containerVersion)
    val index = requireNotNull(entry.indexRecord)
    if (index.activePart != null) throw SecurityException()
    val document = read(zip, Profile.PRIVATE, verifyAssets = false).single()
    if (document.info.id != window.note.id || document.revision != window.note.revision) throw StaleRevision()
    return AriaContext.transcript(document, window, limit) { allowed(document.info) }
  }

  /** Q10 · Scopre finestre temporali candidate (senza restituire testo parlato) per l'opt-in on-demand della trascrizione. */
  internal fun transcriptCandidates(
    zip: ZipFile,
    note: NoteRevision,
    pageId: String?,
    selection: TextRange?,
    objects: Set<String>,
    allowed: (NoteInfo) -> Boolean,
  ): List<TranscriptCandidate> {
    val entry = privateIndexEntry(zip)
    if (entry.info.id != note.id || note.revision != entry.revision) throw StaleRevision()
    if (entry.info.trashedAt != null || entry.info.locked || !allowed(entry.info)) {
      throw SecurityException()
    }
    if (!entry.supported) throw UnsupportedDocument(entry.info, entry.containerVersion)
    val index = requireNotNull(entry.indexRecord)
    if (index.activePart != null) throw SecurityException()
    val document = read(zip, Profile.PRIVATE, verifyAssets = false).single()
    if (document.recordings.isEmpty()) return emptyList()
    val partToRecording = mutableMapOf<String, Pair<Recording, RecordingPart>>()
    for (rec in document.recordings) {
      val currentId = rec.currentVersion ?: continue
      if (rec.versions.none { it.id == currentId }) continue
      for (part in rec.parts) {
        if (part.durationMs > 0L) partToRecording[part.id] = rec to part
      }
    }
    if (partToRecording.isEmpty()) return emptyList()
    val anchors = mutableListOf<AudioAnchor>()
    val targetPages = if (pageId != null) document.pages.filter { it.id == pageId } else document.pages
    val checkText = selection != null || objects.isEmpty()
    val checkStrokes = objects.isNotEmpty() || selection == null
    for (page in targetPages) {
      if (checkText) {
        for (ta in page.text.anchors) {
          if (selection == null || (ta.end > selection.start && ta.start < selection.end)) {
            anchors += ta.audio
          }
        }
      }
      if (checkStrokes) {
        for (stroke in page.strokes) {
          if (objects.isEmpty() || stroke.id in objects) {
            stroke.audio?.let { anchors += it }
          }
        }
      }
    }
    val out = mutableListOf<TranscriptCandidate>()
    val seenKeys = hashSetOf<String>()
    for (anchor in anchors) {
      val (rec, part) = partToRecording[anchor.partId] ?: continue
      val versionId = rec.currentVersion ?: continue
      // What was cut away is not read, not even around a word which is still there.
      if (anchor.endMs < part.effectiveStartMs || anchor.startMs > part.effectiveEndMs) continue
      val pad = 10_000L
      val start = (anchor.startMs - pad).coerceAtLeast(part.effectiveStartMs)
      val end = minOf(part.effectiveEndMs, maxOf(anchor.endMs + pad, start + 1_000L), start + AriaContext.MAX_WINDOW_MS)
      if (end <= start) continue
      val key = "${rec.id}:${part.id}:${start / 5_000L}"
      if (seenKeys.add(key)) {
        out += TranscriptCandidate(
          recordingTitle = rec.title,
          window = TranscriptWindow(note, rec.id, versionId, AudioAnchor(part.id, start, end)),
        )
      }
      if (out.size >= 8) break
    }
    if (out.isEmpty()) {
      // Nessuna ancora specifica sulla zona selezionata: offri l'inizio (primi <= 30 s) delle registrazioni trascritte.
      for (rec in document.recordings) {
        val versionId = rec.currentVersion ?: continue
        if (rec.versions.none { it.id == versionId }) continue
        val part = rec.parts.firstOrNull { it.durationMs > 0L } ?: continue
        val end = minOf(part.effectiveEndMs, part.effectiveStartMs + AriaContext.MAX_WINDOW_MS)
        out += TranscriptCandidate(
          recordingTitle = rec.title,
          window = TranscriptWindow(note, rec.id, versionId, AudioAnchor(part.id, part.effectiveStartMs, end)),
        )
        if (out.size >= 4) break
      }
    }
    return out
  }

  internal fun matches(
    zip: ZipFile,
    id: String,
    writtenOnly: Boolean = false,
    allowed: (NoteInfo) -> Boolean = { true },
    match: (String) -> Boolean,
  ): Boolean {
    val entry = privateIndexEntry(zip)
    if (!entry.supported) return false
    val index = requireNotNull(entry.indexRecord)
    require(index.info.id == id)
    if (index.info.trashedAt != null || index.info.locked || writtenOnly && index.activePart != null || !allowed(index.info)) {
      return false
    }
    if (match(index.info.title) || index.info.tags.any(match)) return true
    if (writtenOnly) return writtenBody(zip, index).pages.any { page ->
      match(page.text.value) || page.text.tables.any { tbl -> tbl.rows.any { row -> row.any(match) } }
    }
    val raw = verified(zip, index.content, MAX_METADATA.toLong(), {})
    val body = decodeMetadata(Body.serializer(), raw)
    if (body.pages.any { page ->
      match(page.text.value) || page.text.tables.any { tbl -> tbl.rows.any { row -> row.any(match) } }
    }) return true
    val recordings = recordings(body) { key ->
      verified(zip, key, MAX_METADATA.toLong() - raw.size, {})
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
    val entry = privateIndexEntry(zip, checkCancelled = checkCancelled)
    if (!entry.supported) return null
    val index = requireNotNull(entry.indexRecord)
    require(index.info.id == id)
    if (index.info.trashedAt != null || index.info.locked || !allowed(index.info)) return null
    val raw = verified(zip, index.content, MAX_METADATA.toLong(), checkCancelled)
    val body = decodeMetadata(Body.serializer(), raw)
    val recordings = recordings(body) { key ->
      verified(zip, key, MAX_METADATA.toLong() - raw.size, checkCancelled)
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
    var editor: InkMemory.Read? = null
    val ink = inkBudget()
    var metadata = 0L
  }

  private fun <T> decodeMetadata(
    serializer: DeserializationStrategy<T>, bytes: ByteArray, codec: Json = json,
  ): T {
    if (bytes.size <= PampaNoteContainer.CHUNK_BYTES) return codec.decodeFromString(serializer, PampaNoteContainer.utf8(bytes))
    // With escapes the lexer builds another copy of the value. Avoid retaining the whole
    // JSON string too. The stream decoder replaces malformed UTF-8, so validate it first.
    InputStreamReader(bytes.inputStream(), Charsets.UTF_8.newDecoder()).use { reader ->
      val buffer = CharArray(8192)
      while (reader.read(buffer) != -1) Unit
    }
    return MetadataText.read(codec, serializer, bytes)
  }

  private fun recordings(body: Body, read: (String) -> ByteArray): List<Recording> {
    val key = body.voiceBlock ?: return body.recordings
    require(body.recordings.isEmpty() && key.matches(PampaNoteContainer.hashPattern))
    return decodeMetadata(voiceSerializer, read(key)).also { require(it.isNotEmpty()) }
  }

  private fun decodeDocument(
    record: Index,
    profile: Profile,
    budget: ReadBudget,
    ink: ((String) -> List<PenStroke>)? = null,
    bytes: (String, Int) -> ByteArray,
  ): NotebookDocument {
    val payload = bytes(record.content, MAX_METADATA - budget.metadata.toInt())
    budget.metadata += payload.size
    val body = decodeMetadata(Body.serializer(), payload)
    require(profile == Profile.PRIVATE || body.voiceBlock == null)
    val voices = recordings(body) { key ->
      bytes(key, MAX_METADATA - budget.metadata.toInt()).also { budget.metadata += it.size }
    }
    require(body.pages.size in 1..NotebookDocument.MAX_PAGES)
    val pages = body.pages.map { page ->
      val strokes = page.ink.flatMap { digest ->
        ink?.invoke(digest) ?: InkBlocks.decode(bytes(digest, InkBlocks.MAX_BYTES), budget.ink)
      }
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
    val forwardHdr = decodeHeader(header, Profile.PRIVATE, entries.size, allowForward = true)
    val raw = small(row, PampaNoteContainer.CHUNK_BYTES)
    val probe = decodeForwardIndex(raw, headerKind = forwardHdr.kind, version = forwardHdr.version)
    if (!DocumentRegistry.isSupported(probe.info.kind, forwardHdr.version)) {
      throw UnsupportedDocument(probe.info, forwardHdr.version)
    }
    decodeHeader(header, Profile.PRIVATE, entries.size, allowForward = false)
    val record = decodeIndex(raw, allowForward = false, headerKind = forwardHdr.kind)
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
    val (forwardHeader, headerRaw) = readValidatedHeader(zip, profile, checkCancelled)
    if (forwardHeader.version > VERSION) {
      val info = runCatching {
        val raw = PampaNoteContainer.readEntry(zip, PampaNoteContainer.chunk(0),
          PampaNoteContainer.CHUNK_BYTES.toLong(), checkCancelled)
        decodeForwardIndex(raw, headerKind = forwardHeader.kind, version = forwardHeader.version).info
      }.getOrElse { NoteInfo(kind = forwardHeader.kind ?: DocumentKind.NOTE) }
      throw UnsupportedDocument(info, forwardHeader.version)
    }
    val rawIndices = List(forwardHeader.notes) { position ->
      val raw = PampaNoteContainer.readEntry(zip, PampaNoteContainer.chunk(position),
        PampaNoteContainer.CHUNK_BYTES.toLong(), checkCancelled)
      val probe = decodeForwardIndex(raw, headerKind = forwardHeader.kind, version = forwardHeader.version)
      if (!DocumentRegistry.isSupported(probe.info.kind, forwardHeader.version)) {
        throw UnsupportedDocument(probe.info, forwardHeader.version)
      }
      raw
    }
    val header = decodeHeader(headerRaw, profile, zip.size(), allowForward = false)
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
      val record = decodeIndex(rawIndices[position], allowForward = false, headerKind = header.kind)
      require(profile == Profile.PRIVATE || record.publication == null && record.received == null)
      require(ids.add(record.info.id))
      budget.metadata += zip.getEntry(name).size
      require(budget.metadata <= MAX_METADATA)
      val document = decodeDocument(record, profile, budget, ink = { digest ->
        expected += blob(digest)
        (budget.editor?.block(zip, digest, budget.ink, checkCancelled)
          ?: VerifiedInk.read(zip, digest, budget.ink, checkpoint = checkCancelled)).strokes
      }, bytes = ::bytes)
      if (profile == Profile.PRIVATE && record.revision > 0) document.privateIndexSha256 = hash(rawIndices[position])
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

  internal fun isUnsupportedRaw(headerBytes: ByteArray, indexBytes: ByteArray): Boolean = runCatching {
    val hdr = textReader.decodeFromString<Header>(PampaNoteContainer.utf8(headerBytes))
    if (hdr.format != PampaNoteContainer.MAGIC || hdr.profile != Profile.PRIVATE) return@runCatching false
    if (hdr.version > VERSION) return@runCatching true
    if (hdr.version != VERSION) return@runCatching false
    if (hdr.kind != null && DocumentKind.isValid(hdr.kind) && !DocumentRegistry.isSupported(hdr.kind, hdr.version)) {
      return@runCatching true
    }
    val probe = decodeForwardIndex(indexBytes, headerKind = hdr.kind, version = hdr.version)
    !DocumentRegistry.isSupported(probe.info.kind, hdr.version)
  }.getOrDefault(false)

  private data class ForwardIndex(val info: NoteInfo, val revision: Long)

  /**
   * NUCLEO §5.1 · Decodifica tollerante della sola intestazione `info` + `revision` per rilevare documenti futuri
   * (`kind` nuovi o `version > 2`) anche se introducono valori enum sconosciuti (es. `cover`) o campi rinominati.
   */
  private fun decodeForwardIndex(raw: ByteArray, headerKind: String?, version: Int): ForwardIndex {
    require(raw.isNotEmpty() && raw.last() == '\n'.code.toByte())
    val root = textReader.parseToJsonElement(PampaNoteContainer.utf8(raw)).jsonObject
    val infoObj = requireNotNull(root["info"]?.jsonObject) { "Missing info object" }
    val revision = requireNotNull(root["revision"]?.jsonPrimitive?.longOrNull) { "Missing revision" }
    val id = requireNotNull(infoObj["id"]?.jsonPrimitive?.contentOrNull) { "Missing id" }
    val folderId = infoObj["folderId"]?.jsonPrimitive?.contentOrNull ?: NoteInfo.ROOT
    val explicitKind = infoObj["kind"]?.jsonPrimitive?.contentOrNull
    val kind = when {
      explicitKind != null -> explicitKind
      version > VERSION && headerKind != null -> headerKind
      else -> DocumentKind.NOTE
    }
    require(NotebookDocument.validId(id) && NotebookDocument.validId(folderId) && revision >= 0)
    require(DocumentKind.isValid(kind))
    require(headerKind == null || headerKind == kind)
    val title = infoObj["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val tags = infoObj["tags"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }?.toSet().orEmpty()
    require(title.length <= 2048 && tags.size <= 256 && tags.all { it.length <= 256 })
    val coverRaw = infoObj["cover"]?.jsonPrimitive?.contentOrNull
    val cover = coverRaw?.let { name -> Cover.entries.firstOrNull { it.name == name } }
    val createdAt = infoObj["createdAt"]?.jsonPrimitive?.longOrNull ?: 0L
    val updatedAt = infoObj["updatedAt"]?.jsonPrimitive?.longOrNull ?: createdAt
    val pinned = infoObj["pinned"]?.jsonPrimitive?.booleanOrNull == true
    val trashedAt = infoObj["trashedAt"]?.jsonPrimitive?.longOrNull
    val locked = infoObj["locked"]?.jsonPrimitive?.booleanOrNull == true
    val conversion = infoObj["conversion"]?.takeIf { it is JsonObject }?.let {
      runCatching { textReader.decodeFromString<ConversionNotice>(it.toString()) }.getOrNull()
    }
    return ForwardIndex(
      info = NoteInfo(
        id = id,
        title = title,
        folderId = folderId,
        createdAt = createdAt,
        updatedAt = updatedAt,
        pinned = pinned,
        tags = tags,
        cover = cover,
        conversion = conversion,
        trashedAt = trashedAt,
        locked = locked,
        kind = kind,
      ),
      revision = revision,
    )
  }

  private fun decodeIndex(raw: ByteArray, allowForward: Boolean = false, headerKind: String? = null): Index {
    require(raw.isNotEmpty() && raw.last() == '\n'.code.toByte())
    val codec = if (allowForward) textReader else json
    val record = codec.decodeFromString<Index>(PampaNoteContainer.utf8(raw))
    require(NotebookDocument.validId(record.info.id) && NotebookDocument.validId(record.info.folderId) && record.revision >= 0)
    require(DocumentKind.isValid(record.info.kind))
    require(headerKind == null || headerKind == record.info.kind)
    require(record.info.title.length <= 2048 && record.info.tags.size <= 256 && record.info.tags.all { it.length <= 256 })
    require(record.publication == null || NotebookDocument.validId(record.publication))
    require(record.received == null || record.received.matches(PampaNoteContainer.hashPattern))
    return record
  }

  private fun decodeHeader(raw: ByteArray, profile: Profile, count: Int, allowForward: Boolean = false): Header {
    val codec = if (allowForward) textReader else json
    val header = codec.decodeFromString<Header>(PampaNoteContainer.utf8(raw))
    require(header.format == PampaNoteContainer.MAGIC && header.profile == profile)
    if (allowForward) {
      require(header.version >= VERSION)
    } else {
      require(header.version == VERSION)
    }
    require(header.kind == null || DocumentKind.isValid(header.kind))
    require(header.notes in 1..MAX_NOTES)
    val minBlobs = if (allowForward && header.version > VERSION) 0 else 1
    require(header.blobs in minBlobs..PampaNoteContainer.MAX_ENTRIES)
    require(profile == Profile.CURRENT || header.notes == 1)
    require(count == header.notes + header.blobs + 1)
    return header
  }

  private fun readValidatedHeader(
    zip: ZipFile,
    profile: Profile,
    checkCancelled: () -> Unit = {},
  ): Pair<Header, ByteArray> {
    require(zip.size() in 1..PampaNoteContainer.MAX_ENTRIES)
    val raw = PampaNoteContainer.readEntry(zip, headerName, PampaNoteContainer.CHUNK_BYTES.toLong(), checkCancelled)
    val header = decodeHeader(raw, profile, zip.size(), allowForward = true)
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
    return header to raw
  }
}
