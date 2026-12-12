package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.importing.PampaNoteContainer
import dev.pampa.pampanotes.core.quaderno.model.*
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NotebookPreviewTest {
  @get:Rule val folder = TemporaryFolder()
  private val library get() = File(folder.root, "notes")
  private val store get() = NotebookStore(library)
  private fun file(info: NoteInfo) = File(library, "${info.id}.pn")

  private fun points(count: Int) = InkPoints.Builder(count).apply {
    repeat(count) { add(12.75f + it, 50.25f + it, it, .7f, .8f, -1.5f) }
  }.build()

  private class Reads(file: File) : ZipFile(file) {
    val opened = mutableListOf<String>()
    val bytes get() = opened.sumOf { getEntry(it).size }
    override fun getInputStream(entry: ZipEntry): InputStream {
      opened += entry.name
      return super.getInputStream(entry)
    }
  }

  @Test fun preservesGraphicsAndStylesWithoutOpeningVoiceMediaOrLaterInk() {
    val stress = System.getenv("PAMPA_QUADERNO_STRESS") == "1"
    val files = mutableMapOf<String, File>()
    fun asset(mime: String): Asset {
      val source = folder.newFile().also { it.writeText(mime) }
      val hash = NotebookArchive.sha256(source)
      files[hash] = source
      return Asset(hash, source.length(), mime)
    }
    val part = RecordingPart(asset = asset("audio/mp4"), durationMs = 7_200_000)
    val version = RecordingVersion(text = "voce ".repeat(if (stress) 1_600_000 else 400_000), model = "local")
    val recording = Recording(parts = listOf(part), versions = listOf(version), currentVersion = version.id)
    val anchor = AudioAnchor(part.id, 100, 800)
    val text = PageText("A\n📖", spans = listOf(TextSpan(0, 1, TextStyle(bold = true, color = 70))),
      anchors = listOf(TextAnchor(0, 1, anchor)),
      paragraphs = listOf(ParagraphSpan(2, ParagraphStyle(alignment = ParagraphAlignment.CENTER))))
    val image = PageImage(asset = asset("image/png"), left = -12f, top = 41.5f, width = 300f,
      height = 201f, crop = Crop(.25f, .1f, 1f, .65f), rotation = 35f, locked = true)
    val first = NotePage(width = 801f, height = 1300f, paper = Paper.GRID, text = text,
      strokes = listOf(PenStroke(brush = Brush.PENCIL, points = points(5), audio = anchor)),
      images = listOf(image), pdf = PdfBackground(asset("application/pdf"), 7))
    val samples = points(128)
    val later = List(if (stress) NotebookDocument.MAX_PAGES - 1 else 1000) {
      NotePage(id = "p$it", text = PageText("altro $it"), strokes = listOf(PenStroke(id = "s$it", points = samples)))
    }
    val saved = store.save(NotebookDocument(pages = listOf(first) + later, paginated = true,
      recordings = listOf(recording), originals = listOf(asset("application/sdocx"))), files)
    val expected = first.copy(text = text.copy(anchors = emptyList()),
      strokes = first.strokes.map { it.copy(audio = null) })
    assertEquals(expected, store.preview(saved.info))
    val previewBytes = Reads(file(saved.info)).use { zip ->
      assertEquals(expected, NotebookArchive.preview(zip, saved.info) {})
      assertEquals(4, zip.opened.size) // header, index, body and first ink block
      zip.bytes
    }
    Reads(file(saved.info)).use { zip ->
      NotebookArchive.read(zip, NotebookArchive.Profile.PRIVATE, verifyAssets = false)
      assertEquals(saved.pages.size + 4, zip.opened.size)
      assertTrue(previewBytes < zip.bytes / 10)
      if (stress) println("PAGES=${saved.pages.size} PREVIEW_BYTES=$previewBytes LOAD_BYTES=${zip.bytes}")
    }
  }

  @Test fun refusesStaleCatalogEntriesAndTrashButReadsTheLatestPageEvenWithUnchangedInfo() {
    val first = store.save(NotebookDocument(info = NoteInfo(folderId = "scienze")))
    val page = NotePage(text = PageText("aggiornata"))
    val updated = store.save(first.copy(pages = listOf(page)))
    assertEquals(page, store.preview(first.info))
    assertThrows(StaleRevision::class.java) { store.preview(first.info.copy(title = "diverso")) }
    val moved = store.save(updated.copy(info = first.info.copy(folderId = "altra")))
    assertThrows(StaleRevision::class.java) { store.preview(first.info) }
    assertEquals(page, store.preview(moved.info))
    val trashed = store.save(moved.copy(info = moved.info.copy(trashedAt = 123)))
    assertThrows(SecurityException::class.java) { store.preview(trashed.info) }
    assertThrows(StaleRevision::class.java) { store.preview(moved.info) }
  }

  @Test fun availabilityForTheFirstSheetIncludesNoAudioOriginalOrLaterPage() {
    val background = Asset("a".repeat(64), 100, "application/pdf")
    val photo = PageImage(asset = Asset("b".repeat(64), 22, "image/png"),
      left = 14f, top = 120f, width = 17f, height = 15f)
    val other = photo.copy(id = "later", asset = photo.asset.copy(sha256 = "c".repeat(64)))
    val voice = Asset("d".repeat(64), 124, "audio/wav")
    val original = Asset("e".repeat(64), 534, "application/sdocx")
    val page = NotePage(text = PageText("Prisma"), pdf = PdfBackground(background, 1), images = listOf(photo))
    val note = NotebookDocument(paginated = true, pages = listOf(page, NotePage(images = listOf(other))),
      recordings = listOf(Recording(parts = listOf(RecordingPart(asset = voice, durationMs = 1)))),
      originals = listOf(original))
    val saved = store.save(note.copy(missingMedia = note.assets().mapTo(hashSetOf()) { it.sha256 }))
    val preview = store.previewWithMedia(saved.info)
    assertEquals(page, preview.page)
    assertEquals(setOf(background.sha256, photo.asset.sha256), preview.missingMedia)
  }

  @Test fun cancellationPropagatesDuringInkAndClosesTheSnapshot() {
    val page = NotePage(strokes = listOf(PenStroke(points = points(40_000))))
    val info = store.save(NotebookDocument(pages = listOf(page))).info
    Reads(file(info)).use { zip ->
      var checkpoints = 0
      val stop = CancellationException("stop")
      assertSame(stop, assertThrows(CancellationException::class.java) {
        NotebookArchive.preview(zip, info) {
          if (zip.opened.size == 4 && ++checkpoints == 3) throw stop
        }
      })
    }
    assertThrows(CancellationException::class.java) { store.preview(info) { throw CancellationException() } }
    assertEquals(page, store.preview(info))
  }

  @Test fun aConcurrentEditInvalidatesThePreviewInFlight() {
    val previous = store.save(NotebookDocument())
    var checks = 0
    val current = NotePage(text = PageText("nuova"))
    assertThrows(StaleRevision::class.java) {
      store.preview(previous.info) {
        if (++checks == 4) store.save(previous.copy(pages = listOf(current)))
      }
    }
    assertEquals(current, store.preview(previous.info))
  }

  @Test fun interruptedPublicationIsLeftToNormalRecovery() {
    val info = store.save(NotebookDocument()).info
    for (suffix in listOf(".pending", ".rollback")) {
      val marker = File(file(info).path + suffix).apply { writeText("interrupted") }
      assertThrows(StaleRevision::class.java) { store.preview(info) }
      assertEquals("interrupted", marker.readText())
      assertTrue(marker.delete())
    }
  }

  @Test fun oldInlineVoiceAndEscapedDelimitersDoNotChangeTheFirstSheet() {
    val version = RecordingVersion(text = "🌀 }], \"pages\": [".repeat(20_000), model = "old")
    val voice = Recording(parts = emptyList(), versions = listOf(version), currentVersion = version.id)
    val first = NotePage(text = PageText("prima \\ \" }\n📖"))
    val next = NotePage(text = PageText("} ], \"pages\": [ {} ]"))
    val old = NotebookDocument(revision = 1, pages = listOf(first, next), paginated = true, recordings = listOf(voice))
    library.mkdirs()
    // The replica writer still emits the original inline recordings representation.
    ZipOutputStream(file(old.info).outputStream()).use { out ->
      NotebookArchive.Plan(listOf(old), NotebookArchive.Profile.PRIVATE, replica = true)
        .write(out, emptySet()) { error("No assets") }
    }
    assertEquals(old, store.load(old.info.id))
    assertEquals(first, store.preview(old.info))
  }

  private fun archive(note: NotebookDocument, change: (MutableMap<String, ByteArray>, String) -> Unit) {
    val entries = mutableMapOf<String, ByteArray>()
    NotebookArchive.Plan(listOf(note), NotebookArchive.Profile.PRIVATE).backupPayloads { name, raw ->
      entries[name] = raw
    }
    val row = PampaNoteContainer.chunk(0)
    val digest = PampaNoteContainer.hashPattern.find(entries.getValue(row).decodeToString())!!.value
    change(entries, NotebookArchive.blob(digest))
    library.mkdirs()
    ZipOutputStream(file(note.info).outputStream()).use { out ->
      entries.forEach { (name, bytes) ->
        out.putNextEntry(ZipEntry(name))
        out.write(bytes)
        out.closeEntry()
      }
    }
  }

  @Test fun checksDigestEvenWhenZipCrcIsValidForBodyAndFirstInk() {
    val note = NotebookDocument(pages = listOf(NotePage(strokes = listOf(PenStroke(points = points(2))))))
    for (body in listOf(true, false)) {
      archive(note) { entries, content ->
        if (body) {
          entries[content] = entries.getValue(content).decodeToString().replace("1080.0", "1081.0").encodeToByteArray()
        } else {
          val ink = entries.keys.single { it.startsWith("blobs/") && it != content }
          entries.getValue(ink).let { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        }
      }
      assertThrows(IllegalArgumentException::class.java) { store.preview(note.info) }
    }
  }

  @Test fun checksCrcAndCountsTheIndexAgainstTheMetadataLimit() {
    val info = store.save(NotebookDocument()).info
    for (crc in listOf(true, false)) {
      val zip = object : ZipFile(file(info)) {
        override fun getEntry(name: String): ZipEntry? = super.getEntry(name)?.also {
          if (name.startsWith("blobs/")) {
            if (crc) it.crc = it.crc xor 1L else it.size = NotebookArchive.MAX_METADATA.toLong()
          }
        }

        override fun getInputStream(entry: ZipEntry): InputStream {
          if (!crc && entry.name.startsWith("blobs/")) fail("Oversize content must be rejected before reading")
          return super.getInputStream(entry)
        }
      }
      zip.use { assertThrows(IllegalArgumentException::class.java) { NotebookArchive.preview(it, info) {} } }
    }
  }

  @Test fun rejectsAmbiguousOrInvalidPagesEvenWithValidDigest() {
    val note = NotebookDocument(paginated = true, pages = listOf(NotePage(id = "one"), NotePage(id = "two")))
    val invalid = listOf<(String) -> String>(
      { it.replace("\"pages\":", "\"pa\\u0067es\":[],\"pages\":") },
      { it.replace("\"paginated\":true", "\"paginated\":false,\"paginated\":true") },
      { it.replace("\"paginated\":true", "\"paginated\":false") },
      { it.replace("\"two\"", "\"one\"") },
      { it.replace("\"id\":\"one\"", "\"i\\u0064\":\"other\",\"id\":\"one\"") },
      { it.replace("\"id\":\"two\"", "\"id\":\"also\",\"id\":\"two\"") },
      { it.replace("\"width\":1080.0", "\"width\":0.0") },
      { body -> body.replace("],\"recordings\":",
        (1 until NotebookDocument.MAX_PAGES).joinToString("") { n -> ",{\"id\":\"page-$n\"}" } + "],\"recordings\":") },
    )
    for (rewrite in invalid) {
      archive(note) { entries, content ->
        val newBody = rewrite(entries.remove(content)!!.decodeToString()).encodeToByteArray()
        val digest = MessageDigest.getInstance("SHA-256").digest(newBody).toHexString()
        val row = PampaNoteContainer.chunk(0)
        entries[row] = entries.getValue(row).decodeToString().replace(content.substringAfter('/'), digest).encodeToByteArray()
        entries[NotebookArchive.blob(digest)] = newBody
      }
      assertThrows(IllegalArgumentException::class.java) { store.preview(note.info) }
    }
  }
}
