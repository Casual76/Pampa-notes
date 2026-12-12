package dev.pampa.pampanotes.core.quaderno.samsung

import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * Lettore locale, sincrono. Lo ZipFile resta di chi chiama. Il costruttore legge solo nota
 * e indici. [checkCancelled] può lanciare anche per una scadenza decisa dal chiamante.
 *
 * Le chiamate a [readPage] e [copyMedia] completano la verifica dei rispettivi membri.
 * Eventi e byte in uscita sono provvisori fino al ritorno senza errori: convertirli in
 * un'area di lavoro e pubblicare il risultato solo dopo la verifica.
 */
class SdocxReader(
  private val zip: ZipFile,
  private val limits: SdocxLimits = SdocxLimits(),
  private val checkCancelled: () -> Unit = {},
) {
  private val entries = mutableMapOf<String, ZipEntry>()
  private class PageRef(val member: ZipEntry, val digest: ByteArray)
  private val pages: List<PageRef>
  val pageCount: Int get() = pages.size

  /** Hints for an explicit reimport comparison. Entry names such as p0
   * remain readable but cannot establish continuity between archives. */
  internal fun pageKeys(): List<UUID>? {
    val seen = hashSetOf<UUID>()
    return pages.map { reference ->
      checkCancelled()
      val raw = reference.member.name.removeSuffix(".page")
      if (raw.length != 36) return null
      val uuid = try { UUID.fromString(raw) } catch (_: IllegalArgumentException) { return null }
      if (!raw.equals(uuid.toString(), ignoreCase = true) || uuid == UUID(0, 0) || !seen.add(uuid)) return null
      uuid
    }
  }
  val mediaVersion: Int
  val media: Map<Int, SamsungMedia>
  val note: SamsungNote
  val declaredBytes: Long

  init {
    budget(limits.maxTotalBytes >= 0 && zip.size() <= limits.maxEntries)
    var total = 0L
    for (entry in zip.entries()) {
      checkCancelled()
      budget(entry.size >= 0 && entry.size <= limits.maxTotalBytes - total)
      total += entry.size
      expect(entries.put(entry.name, entry) == null)
    }
    declaredBytes = total
    val index = Binary(metadata("pageIdInfo.dat"))
    val noteDigest = index.bytes(32)
    val ids = mutableSetOf<String>()
    val count = index.short()
    budget(count <= limits.maxEntries)
    expect(count == entries.keys.count { it.endsWith(".page") })
    pages = List(count) {
      checkCancelled()
      val id = index.string()
      memberName(id)
      expect(ids.add(id))
      val page = member("$id.page")
      budget(page.size <= limits.maxPageBytes)
      PageRef(page, index.bytes(32))
    }
    index.end()

    val mediaIndex = Binary(metadata(MEDIA_INFO))
    mediaVersion = version(mediaIndex.int())
    media = readMedia(mediaIndex)
    val raw = metadata("note.note")
    expect(raw.size >= 32)
    val length = raw.size - 32
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(raw, 0, length)
    integrity(noteDigest.contentEquals(raw.copyOfRange(length, raw.size)))
    integrity(digest.digest().contentEquals(noteDigest))
    note = SamsungNoteDecoder(limits, media, checkCancelled).decode(Binary(raw).block(length))
  }

  private fun memberName(name: String) {
    expect(name.isNotEmpty() && name != "." && name != ".." && '/' !in name && '\\' !in name && '\u0000' !in name)
  }

  private fun member(name: String): ZipEntry =
    entries[name]?.takeUnless { it.isDirectory } ?: throw SdocxReadException(SdocxFailure.FORMAT)

  private fun metadata(name: String): ByteArray {
    val entry = member(name)
    budget(entry.size <= limits.maxMetadataBytes)
    return read(entry) { it.bytes(entry.size.toInt()) }
  }

  private fun readMedia(index: Binary): Map<Int, SamsungMedia> {
    val resources = mutableMapOf<Int, SamsungMedia>()
    val names = mutableSetOf<String>()
    val count = index.short()
    budget(count <= limits.maxEntries)
    repeat(count) {
      checkCancelled()
      val record = index.block()
      val id = record.int()
      val name = record.string()
      memberName(name)
      val path = "media/$name"
      expect(path != MEDIA_INFO && names.add(path))
      val entry = member(path)
      val hash = ByteArray(32) { (hexDigit(record) * 16 + hexDigit(record)).toByte() }
      // Nel profilo osservato restano 11 byte di metadati per risorsa.
      record.skip(11)
      record.end()
      val kind = when (name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg" -> SamsungMediaKind.JPEG
        "png" -> SamsungMediaKind.PNG
        "spi" -> SamsungMediaKind.SPI
        "pdf" -> SamsungMediaKind.PDF
        "m4a", "aac", "wav", "mp3", "ogg", "amr", "3gp" -> SamsungMediaKind.AUDIO
        else -> SamsungMediaKind.OTHER
      }
      val media = SamsungMedia(id, kind, entry.size, path, hash)
      expect(resources.put(id, media) == null)
    }
    index.skip(4)
    index.end()
    expect(entries.values.none {
      !it.isDirectory && it.name.startsWith("media/") && it.name != MEDIA_INFO && it.name !in names
    })
    return resources
  }

  private fun hexDigit(record: Binary): Int =
    record.byte().toChar().digitToIntOrNull(16) ?: throw SdocxReadException(SdocxFailure.FORMAT)

  /** Senza destinazione esegue soltanto la verifica. Non chiude lo stream del chiamante. */
  fun copyMedia(id: Int, destination: OutputStream? = null): VerifiedMedia {
    val item = media.getValue(id)
    return read(member(item.entryName)) { input ->
      val sha = MessageDigest.getInstance("SHA-256")
      val buffer = ByteArray(64 * 1024)
      val spi = if (item.kind == SamsungMediaKind.SPI) SamsungSpi(item.byteCount) else null
      var remaining = item.byteCount
      while (remaining > 0) {
        val size = minOf(remaining, buffer.size.toLong()).toInt()
        input.fill(buffer, size)
        spi?.update(buffer, size)
        sha.update(buffer, 0, size)
        destination?.write(buffer, 0, size)
        remaining -= size
      }
      integrity(sha.digest().contentEquals(item.sha256))
      VerifiedMedia(item.byteCount, spi?.finish())
    }
  }

  /** Una pagina per chiamata, un oggetto per evento, in ordine di sorgente. Nessuna cache di tratti. */
  fun readPage(
    index: Int,
    onHeader: (SamsungPage) -> Unit = {},
    onObject: (SamsungPlacement) -> Unit = {},
  ): SamsungPage {
    val ref = pages[index]
    return read(ref.member) { input ->
      val headerSize = input.int()
      budget(headerSize in 4..limits.maxMetadataBytes)
      val data = Binary(input.bytes(headerSize - 4))
      val layerCount = input.int()
      budget(layerCount in 0..limits.maxLayers)
      val page = header(data, index, layerCount)
      onHeader(page)
      val objects = SamsungObjectDecoder(note.strings, media, limits.maxSamplesPerPage, checkCancelled)
      var ordinal = 0
      repeat(layerCount) { layer ->
        val layerHeader = input.int()
        budget(layerHeader in 4..limits.maxMetadataBytes)
        input.skip(layerHeader - 4)
        val roots = input.int()
        budget(roots in 0..limits.maxObjectsPerPage - ordinal)
        // Pila esplicita: il numero dei figli non decide la profondità dello stack JVM.
        val stack = ArrayDeque<Group>()
        stack.addLast(Group(roots, null))
        while (stack.isNotEmpty()) {
          val group = stack.last()
          if (group.remaining == 0) {
            stack.removeLast()
            continue
          }
          group.remaining--
          checkCancelled()
          budget(ordinal < limits.maxObjectsPerPage)
          val prefix = Binary(input.bytes(7))
          val kind = prefix.byte()
          val children = prefix.short()
          val length = prefix.count()
          expect(length >= 32)
          budget(length - 32 <= limits.maxObjectBytes)
          val element = if (kind == 1 || kind == 3) {
            objects.decode(kind, input.bytes(length - 32))
          } else {
            input.skip(length - 32)
            SamsungUnknown(kind, length - 32)
          }
          input.skip(32)
          val current = ordinal++
          if (children > 0) {
            budget(stack.size <= limits.maxDepth && children <= limits.maxObjectsPerPage - ordinal)
            stack.addLast(Group(children, current))
          }
          onObject(SamsungPlacement(layer, current, group.parent, element))
        }
        input.skip(32)
      }
      // L'indice ripete il campo della pagina. L'algoritmo per ricalcolarlo resta da verificare.
      integrity(input.bytes(32).contentEquals(ref.digest))
      input.skip(26)
      page
    }
  }

  private class Group(var remaining: Int, val parent: Int?)

  private fun header(data: Binary, index: Int, layers: Int): SamsungPage {
    val flexAt = data.count()
    supported(flexAt == 128 && data.byte() == 4)
    data.skip(4)
    supported(data.byte() == 4)
    val fields = data.int()
    data.skip(4)
    val width = data.count()
    val height = data.count()
    expect(width > 0 && height > 0)
    data.skip(90)
    val version = version(data.int())
    data.skip(4)
    val pdf = if (fields and 0x100 == 0) null else {
      // Profilo osservato: i due campi precedenti occupano otto byte complessivi.
      supported(fields and 0xff == 0x60)
      data.skip(8)
      supported(data.short() == 1)
      val id = data.int()
      SamsungPdf(id, data.count(), media[id]?.kind == SamsungMediaKind.PDF)
    }
    return SamsungPage(index, version, width, height, layers, pdf, fields)
  }

  private inline fun <T> read(entry: ZipEntry, parse: (MemberInput) -> T): T {
    checkCancelled()
    return zip.getInputStream(entry).buffered().use { stream ->
      val input = MemberInput(stream, entry.size, checkCancelled)
      val result = parse(input)
      input.finish(entry.crc)
      result
    }
  }

  private companion object {
    const val MEDIA_INFO = "media/mediaInfo.dat"
  }
}

/** Il limite centrale viene verificato anche sui byte decompressi. I salti partecipano al CRC. */
private class MemberInput(
  private val input: InputStream,
  private var left: Long,
  private val checkCancelled: () -> Unit,
) {
  private val crc = CRC32()
  private val scratch = ByteArray(8192)

  fun int(): Int = Binary(bytes(4)).int()

  fun bytes(size: Int): ByteArray {
    expect(size >= 0 && size <= left)
    return ByteArray(size).also { fill(it, size) }
  }

  fun skip(size: Int) {
    expect(size >= 0 && size <= left)
    var remaining = size
    while (remaining > 0) {
      val part = minOf(remaining, scratch.size)
      fill(scratch, part)
      remaining -= part
    }
  }

  fun fill(buffer: ByteArray, size: Int) {
    expect(size >= 0 && size <= left)
    var offset = 0
    while (offset < size) {
      checkCancelled()
      val read = input.read(buffer, offset, minOf(size - offset, 65536))
      expect(read > 0)
      crc.update(buffer, offset, read)
      left -= read
      offset += read
    }
  }

  fun finish(expectedCrc: Long) {
    checkCancelled()
    integrity(left == 0L && input.read() == -1 && crc.value == expectedCrc)
  }
}
