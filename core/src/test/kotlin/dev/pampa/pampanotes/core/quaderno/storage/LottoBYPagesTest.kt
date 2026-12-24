package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Lotto BY · Pages go from a note to another with what is in them, and the first note stays as it was. */
class LottoBYPagesTest {
  @get:Rule val folder = TemporaryFolder()
  private val directory by lazy { folder.newFolder() }
  private val store by lazy { NotebookStore(directory) }

  private fun media(size: Int, seed: Int, mime: String): Pair<Asset, File> {
    val file = folder.newFile().apply { writeBytes(ByteArray(size) { ((it + seed) % 11).toByte() }) }
    return Asset(NotebookArchive.sha256(file), file.length(), mime) to file
  }
  private fun ink(id: String, audio: AudioAnchor? = null) =
    PenStroke(id = id, points = InkPoints.Builder(2).apply { add(1f, 10f, 0, .5f); add(6f, 20f, 4, .6f) }.build(), audio = audio)

  private val photo by lazy { media(900, 1, "image/png") }
  private val lost by lazy { media(300, 2, "image/png") }
  private val pdf by lazy { media(700, 3, "application/pdf") }
  private val voice by lazy { media(500, 4, "audio/mp4") }

  private fun lesson(): NotebookDocument {
    val anchor = AudioAnchor("parte", 100L)
    val pages = listOf(
      NotePage(id = "uno", text = PageText("Prima\n", tables = listOf(TextTable(id = "orario", offset = 5, headerRow = true, rows = listOf(listOf("Lun", "Mar")))))),
      NotePage(id = "due", strokes = listOf(ink("tratto", anchor)), pdf = PdfBackground(pdf.first, 4),
        text = PageText("\n", figures = listOf(TextFigure(0, 40, "foto"))),
        images = listOf(PageImage(id = "foto", asset = photo.first, left = 0f, top = 0f, width = 90f, height = 40f))),
      NotePage(id = "tre", text = PageText("Terza", anchors = listOf(TextAnchor(0, 5, anchor))),
        images = listOf(PageImage(id = "persa", asset = lost.first, left = 0f, top = 0f, width = 90f, height = 40f))),
    )
    return store.save(NotebookDocument(info = NoteInfo(id = "a", title = "Fisica"), paginated = true, pages = pages,
      recordings = listOf(Recording(id = "voce", title = "Voce", parts = listOf(RecordingPart("parte", voice.first, 4_000L)))),
      missingMedia = setOf(lost.first.sha256)),
      mapOf(photo.first.sha256 to photo.second, pdf.first.sha256 to pdf.second, voice.first.sha256 to voice.second))
  }
  private fun at(id: String) = store.inspect(id).revision
  private fun blobs(id: String) = ZipFile(File(directory, "$id.pn")).use { zip -> zip.entries().asSequence().map { it.name.removePrefix("blobs/") }.toSet() }
  private fun bytes(id: String) = File(directory, "$id.pn").readBytes().toList()

  @Test fun pagesBecomeANoteOfTheirOwn() {
    val lesson = lesson()
    val before = bytes("a")
    val told = mutableListOf<String>()
    store.onNoteChanged = { told += it.info.id }
    val made = store.copyPages("a", at("a"), setOf("tre", "due"), "nuova", NoteInfo(id = "nuova", title = "Fisica (2)", folderId = "sci"))
    assertEquals(listOf("nuova"), told)
    assertEquals("the first note is not touched", before, bytes("a"))
    val note = NotebookStore(directory).load("nuova")
    assertEquals(made, note)
    assertTrue(note.paginated)
    assertEquals("sci", note.info.folderId)
    val (second, third) = note.pages
    assertEquals("in the order of the note, not of the touches", lesson.pages[1].pdf, second.pdf)
    assertEquals("Terza", third.text.value)
    // Everything has a name of its own, and the figure still finds its photo.
    assertTrue(note.pages.none { it.id in setOf("uno", "due", "tre") })
    assertNotEquals("tratto", second.strokes.single().id)
    assertEquals(lesson.pages[1].strokes.single().points, second.strokes.single().points)
    assertEquals(second.images.single().id, second.text.figures.single().imageId)
    // The voice stays with the lesson.
    assertTrue(note.recordings.isEmpty())
    assertNull(second.strokes.single().audio)
    assertTrue(third.text.anchors.isEmpty())
    assertTrue(blobs("nuova").containsAll(listOf(photo.first.sha256, pdf.first.sha256)))
    assertFalse(voice.first.sha256 in blobs("nuova"))
    assertEquals("a photo which is not here is still waited for", setOf(lost.first.sha256), note.missingMedia)
  }

  @Test fun pagesGoAtTheEndOfAnotherNote() {
    lesson()
    val rest = store.save(NotebookDocument(info = NoteInfo(id = "b", title = "Ripasso", updatedAt = 1L),
      pages = listOf(NotePage(id = "rotolo", height = 5_000f, text = PageText("Appunti"),
        images = listOf(PageImage(id = "sua", asset = photo.first, left = 0f, top = 0f, width = 9f, height = 4f)))),
      missingMedia = setOf(photo.first.sha256)))
    store.copyPages("a", at("a"), setOf("due"), "b")
    store.copyPages("a", at("a"), setOf("due", "uno"), "b")
    val note = NotebookStore(directory).load("b")
    assertTrue(note.paginated)
    assertEquals(rest.pages.single(), note.pages.first())
    assertEquals(listOf(null, pdf.first, null, pdf.first), note.pages.map { it.pdf?.asset })
    assertEquals("Prima\n", note.pages[2].text.value)
    val table = note.pages[2].text.tables.single()
    assertEquals(listOf(listOf("Lun", "Mar")), table.rows)
    assertNotEquals("orario", table.id)
    assertEquals("twice the same page is two pages", 4, note.pages.map { it.id }.distinct().size)
    assertTrue("the photo it was waiting for has come with them", note.missingMedia.isEmpty())
    assertTrue(note.info.updatedAt > rest.info.updatedAt)
    assertEquals("Ripasso", note.info.title)
  }

  /** The pages were looked at, and then something was undone: what would be copied is not what was seen. */
  @Test fun onlyTheRevisionWhichWasSeenIsCopied() {
    val seen = lesson()
    store.save(seen.copy(pages = seen.pages.map { it.copy(strokes = emptyList()) }))
    assertThrows(StaleRevision::class.java) { store.copyPages("a", seen.revision, setOf("due"), "nuova", NoteInfo(id = "nuova")) }
    assertFalse(File(directory, "nuova.pn").exists())
  }

  /** The other note says that it has the same photo, but its copy is spoilt. */
  @Test fun aSpoiltPhotoOverThereIsNotGivenToThePageWhichArrives() {
    lesson()
    store.save(NotebookDocument(info = NoteInfo(id = "b"), pages = listOf(NotePage(id = "sua",
      images = listOf(PageImage(id = "x", asset = photo.first, left = 0f, top = 0f, width = 9f, height = 4f))))), mapOf(photo.first.sha256 to photo.second))
    val target = File(directory, "b.pn")
    val parts = ZipFile(target).use { zip -> zip.entries().asSequence().associate { it.name to zip.getInputStream(it).readBytes() } }
    ZipOutputStream(target.outputStream()).use { zip ->
      for ((name, content) in parts) {
        if (name.endsWith(photo.first.sha256)) content[10] = (content[10] + 1).toByte()
        zip.putNextEntry(ZipEntry(name)); zip.write(content); zip.closeEntry()
      }
    }
    val raw = target.readBytes()
    assertEquals("the note opens all the same", 1, NotebookStore(directory).load("b").pages.size)
    assertTrue(runCatching { store.copyPages("a", at("a"), setOf("due"), "b") }.isFailure)
    assertEquals(raw.toList(), bytes("b"))
    assertTrue("nothing is left behind", directory.listFiles()!!.none { it.isDirectory })
  }

  @Test fun whatCannotReceivePagesStaysAsItIs() {
    lesson()
    store.save(NotebookDocument(info = NoteInfo(id = "chiusa", locked = true)))
    store.save(NotebookDocument(info = NoteInfo(id = "cestino", trashedAt = 1L)))
    store.save(NotebookDocument(info = NoteInfo(id = "voce"), draft = CaptureDraft("rec", "part", startedAt = 1L)))
    store.save(NotebookDocument(info = NoteInfo(id = "aperta")))
    fun files() = directory.listFiles()!!.associate { it.name to it.readBytes().toList() }
    val before = files()
    val open: (NoteInfo) -> Boolean = { !it.locked }
    assertThrows(SecurityException::class.java) { store.copyPages("a", at("a"), setOf("uno"), "chiusa", allowed = open) }
    assertThrows("a protected page never goes to an open note", SecurityException::class.java) {
      store.copyPages("chiusa", at("chiusa"), store.load("chiusa").pages.mapTo(hashSetOf()) { it.id }, "aperta")
    }
    assertThrows(IllegalStateException::class.java) { store.copyPages("a", at("a"), setOf("uno"), "cestino") }
    assertThrows(RecordingToRecover::class.java) { store.copyPages("a", at("a"), setOf("uno"), "voce") }
    assertThrows(IllegalArgumentException::class.java) { store.copyPages("a", at("a"), setOf("uno", "sparita"), "aperta") }
    assertThrows(IllegalArgumentException::class.java) { store.copyPages("a", at("a"), setOf("uno"), "nessuna") }
    assertThrows(IllegalArgumentException::class.java) { store.copyPages("a", at("a"), setOf("uno"), "aperta", NoteInfo(id = "aperta")) }
    assertThrows(IllegalArgumentException::class.java) { store.copyPages("a", at("a"), emptySet(), "aperta") }
    assertEquals(before, files())
  }
}
