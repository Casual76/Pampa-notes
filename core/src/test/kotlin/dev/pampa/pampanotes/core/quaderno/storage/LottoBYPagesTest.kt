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

  /** Lotto CJ · A page which is moved goes on speaking there, and the pages which follow it later find the same voice. */
  @Test fun movedPagesTakeTheirVoiceOnce() {
    val lesson = lesson()
    val first = store.copyPages("a", at("a"), setOf("due"), "nuova", NoteInfo(id = "nuova", title = "Fisica (2)"), voices = true)
    val there = first.recordings.single()
    assertEquals(listOf("Voce", listOf(voice.first)), listOf(there.title, there.parts.map { it.asset }))
    assertEquals(AudioAnchor(there.parts.single().id, 100L), first.pages.single().strokes.single().audio)
    assertTrue(voice.first.sha256 in blobs("nuova"))
    // The names are of the other note, where the voice may have been cut in the meantime.
    assertNotEquals("parte", there.parts.single().id)
    store.save(first.copy(recordings = listOf(there.copy(parts = there.parts.map { it.copy(trimStartMs = 50L) }))))
    val both = store.copyPages("a", at("a"), setOf("tre"), "nuova", voices = true)
    assertEquals(50L, both.recordings.single().parts.single().trimStartMs)
    assertEquals(there.parts.single().id, both.pages.last().text.anchors.single().audio.partId)
    // Over there the file was still to come: it comes with the page.
    val waiting = store.save(NotebookDocument(info = NoteInfo(id = "attesa"), paginated = true, recordings = listOf(there), missingMedia = setOf(voice.first.sha256)))
    assertEquals(setOf(voice.first.sha256), waiting.missingMedia)
    val complete = store.copyPages("a", at("a"), setOf("tre"), "attesa", voices = true)
    assertFalse(voice.first.sha256 in complete.missingMedia)
    assertTrue(voice.first.sha256 in blobs("attesa"))
    // The lesson went on after the first page had gone: the same voice, one piece longer.
    val more = media(400, 9, "audio/mp4")
    val longer = store.save(lesson.copy(recordings = lesson.recordings.map { it.copy(parts = it.parts + RecordingPart("poi", more.first, 2_000L)) },
      pages = lesson.pages + NotePage(id = "quattro", text = PageText("Dopo", anchors = listOf(TextAnchor(0, 4, AudioAnchor("poi", 9L)))))), mapOf(more.first.sha256 to more.second))
    val gone = store.copyPages("a", longer.revision, setOf("quattro"), "attesa", voices = true)
    val one = gone.recordings.single()
    assertEquals(listOf(voice.first, more.first), one.parts.map { it.asset })
    assertEquals(AudioAnchor(one.parts[1].id, 9L), gone.pages.last().text.anchors.single().audio)
    // A page without a voice does not bring one, and the lesson has all of its own.
    assertTrue(store.copyPages("a", at("a"), setOf("uno"), "altra", NoteInfo(id = "altra"), voices = true).recordings.isEmpty())
    assertEquals(longer, store.load("a"))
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

  @Test fun wholeNotesBecomeOne() {
    val lesson = lesson()
    val rest = store.save(NotebookDocument(info = NoteInfo(id = "b", title = "Ripasso"), pages = listOf(NotePage(id = "rotolo", height = 5_000f,
      images = listOf(PageImage(id = "x", asset = lost.first, left = 0f, top = 0f, width = 9f, height = 4f))))), mapOf(lost.first.sha256 to lost.second))
    val before = bytes("a") to bytes("b")
    val joined = store.joinNotes(listOf("b" to rest.revision, "a" to lesson.revision), NoteInfo(id = "insieme", title = "Tutto"))
    assertEquals(joined, NotebookStore(directory).load("insieme"))
    assertEquals(before, bytes("a") to bytes("b"))
    assertEquals(listOf(5_000f) + lesson.pages.map { it.height }, joined.pages.map { it.height })
    assertEquals("Prima\n", joined.pages[1].text.value)
    assertTrue(joined.recordings.isEmpty())
    assertTrue("what a note was waiting for, the other had", joined.missingMedia.isEmpty())
    val turned = store.joinNotes(listOf("a" to lesson.revision, "b" to rest.revision), NoteInfo(id = "girate"))
    assertTrue("in the other order too", turned.missingMedia.isEmpty() && lost.first.sha256 in blobs("girate"))
    assertTrue(blobs("insieme").containsAll(listOf(photo.first, pdf.first, lost.first).map { it.sha256 }))
    assertThrows(StaleRevision::class.java) { store.joinNotes(listOf("b" to rest.revision + 1, "a" to lesson.revision), NoteInfo(id = "altra")) }
    assertThrows(IllegalArgumentException::class.java) { store.joinNotes(listOf("b" to rest.revision, "a" to lesson.revision), NoteInfo(id = "insieme")) }
    store.save(rest.copy(info = rest.info.copy(locked = true)))
    assertThrows(SecurityException::class.java) { store.joinNotes(listOf("a" to at("a"), "b" to at("b")), NoteInfo(id = "altra")) }
    assertFalse(File(directory, "altra.pn").exists())
    assertTrue(directory.listFiles()!!.none { it.isDirectory })
  }

  /** Taken off its page, a photo stays in the note for Undo and for the original: another one can still need it. */
  @Test fun aPhotoKeptAsideFillsThePageWhichWaitsForIt() {
    val lesson = lesson()
    val aside = store.save(NotebookDocument(info = NoteInfo(id = "b"), pages = listOf(NotePage(id = "vuota")), originals = listOf(lost.first)),
      mapOf(lost.first.sha256 to lost.second))
    val joined = store.joinNotes(listOf("a" to lesson.revision, "b" to aside.revision), NoteInfo(id = "insieme"))
    assertTrue(joined.missingMedia.isEmpty())
    assertTrue(lost.first.sha256 in blobs("insieme"))
    assertTrue(joined.originals.isEmpty())
  }

  /** Each of them opens, and all together they are more than a phone can hold: they are refused while they are read. */
  @Test fun notesWhichAreTooMuchTogetherAreRefused() {
    val room = NotebookDocument.editablePoints
    val long = InkPoints.Builder(1_000).apply { for (i in 0 until 1_000) add(i % 100f, i / 100f, i, .5f) }.build()
    val each = room / 1_000 / 2 + 1
    val notes = List(3) { n -> store.save(NotebookDocument(info = NoteInfo(id = "n$n"), pages = listOf(NotePage(id = "p$n",
      strokes = List(each) { PenStroke(id = "$n-$it", points = long) })))) }
    assertThrows(IllegalArgumentException::class.java) { store.joinNotes(notes.map { it.info.id to it.revision }, NoteInfo(id = "insieme")) }
    assertFalse(File(directory, "insieme.pn").exists())
    assertTrue(directory.listFiles()!!.none { it.isDirectory })
  }

  /** Long histories of transcriptions stay behind, and do not count for what is joined. Long texts do. */
  @Test fun onlyWhatIsJoinedCounts() {
    val part = RecordingPart("parte", voice.first, 4_000L)
    val history = List(3) { RecordingVersion(id = "v$it", text = "parola ".repeat(400_000), model = "prova") }
    val talked = List(3) { n -> store.save(NotebookDocument(info = NoteInfo(id = "t$n"), pages = listOf(NotePage(id = "p$n", text = PageText("Pagina $n"))),
      recordings = listOf(Recording(id = "voce", title = "Voce", parts = listOf(part), versions = history, currentVersion = "v0"))), mapOf(voice.first.sha256 to voice.second)) }
    val joined = store.joinNotes(talked.map { it.info.id to it.revision }, NoteInfo(id = "insieme"))
    assertEquals(listOf("Pagina 0", "Pagina 1", "Pagina 2"), joined.pages.map { it.text.value })
    val written = List(3) { n -> store.save(NotebookDocument(info = NoteInfo(id = "w$n"), pages = listOf(NotePage(id = "p$n", text = PageText("a".repeat(6 shl 20)))))) }
    assertThrows(IllegalArgumentException::class.java) { store.joinNotes(written.map { it.info.id to it.revision }, NoteInfo(id = "troppo")) }
    assertFalse(File(directory, "troppo.pn").exists())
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
