package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import java.io.File
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Lotto BU · A library of many notes: a file is opened when it changed, and a card is written without its pages. */
class LottoBULibraryTest {
  @get:Rule val folder = TemporaryFolder()
  private val directory by lazy { folder.newFolder() }
  private val store by lazy { NotebookStore(directory) }

  private fun file(id: String) = File(directory, "$id.pn")
  /** As if the note had been written a while ago. */
  private fun settle(vararg ids: String) = ids.forEach { assertTrue(file(it).setLastModified(System.currentTimeMillis() - 60_000L)) }
  private fun stroke(id: String, x: Float) = PenStroke(id = id, points = InkPoints.Builder(2).apply { add(x, 10f, 0, .5f); add(x + 5, 20f, 4, .6f) }.build())
  private fun reads(block: () -> Unit): Int { val before = store.cardsRead; block(); return store.cardsRead - before }
  private fun blobs(id: String) = ZipFile(file(id)).use { zip ->
    zip.entries().asSequence().filter { it.name.startsWith("blobs/") }.associate { it.name to zip.getInputStream(it).readBytes().toList() }
  }

  private fun lesson(id: String): NotebookDocument {
    val photo = folder.newFile().apply { writeBytes(ByteArray(900) { (it % 7).toByte() }) }
    val asset = Asset(NotebookArchive.sha256(photo), photo.length(), "image/png")
    val voice = folder.newFile().apply { writeBytes(ByteArray(700) { (it % 5).toByte() }) }
    val part = RecordingPart("$id-part", Asset(NotebookArchive.sha256(voice), voice.length(), "audio/mp4"), 4_000L)
    return store.save(NotebookDocument(
      info = NoteInfo(id = id, title = "Lezione", tags = setOf("Fisica")), paginated = true,
      pages = List(3) { NotePage(id = "$id-$it", text = PageText("Pagina $it"), strokes = List(4) { s -> stroke("$id-$it-$s", s * 20f) },
        images = if (it == 0) listOf(PageImage(id = "$id-photo", asset = asset, left = 0f, top = 0f, width = 100f, height = 80f)) else emptyList()) },
      recordings = listOf(Recording(id = "$id-voice", title = "Voce", parts = listOf(part))),
    ), mapOf(asset.sha256 to photo, part.asset.sha256 to voice))
  }

  @Test fun onlyWhatChangedIsOpenedAgain() {
    val notes = List(5) { store.save(NotebookDocument(info = NoteInfo(id = "n$it", title = "Nota $it"))) }
    val ids = notes.map { it.info.id }.toTypedArray()
    settle(*ids)
    var catalog = store.catalog()
    assertEquals("all of them, once", 0, reads { catalog = store.catalog() })
    assertEquals(5, catalog.notes.size)
    store.save(notes[2].copy(info = notes[2].info.copy(title = "Cambiata")))
    assertEquals(1, reads { catalog = store.catalog() })
    assertEquals("Cambiata", catalog.notes.single { it.id == "n2" }.title)
    assertEquals(NotebookStore(directory).catalog(), catalog)
    // Just written: another write in the same instant would not be told apart, so it is read again.
    assertEquals(1, reads { store.catalog() })
    settle(*ids)
    store.catalog()
    assertEquals(0, reads { store.catalog() })
    assertTrue(file("n0").delete())
    file("n1").writeBytes(ByteArray(64))
    catalog = store.catalog()
    assertEquals(setOf("n2", "n3", "n4"), catalog.notes.mapTo(hashSetOf()) { it.id })
    assertEquals(1, catalog.unreadable)
    assertEquals(NotebookStore(directory).catalog(), catalog)
  }

  @Test fun theCardOfALessonKnowsItsVoiceAndItsDraftAlsoTheSecondTime() {
    lesson("a")
    store.save(NotebookDocument(info = NoteInfo(id = "b"), draft = CaptureDraft("rec", "part", startedAt = 1L)))
    settle("a", "b")
    val first = store.catalog()
    val second = store.catalog()
    assertEquals(first, second)
    assertEquals(mapOf("a" to 4_000L), second.durations)
    assertEquals(setOf("b"), second.recordingDrafts)
  }

  @Test fun anInterruptedWriteIsStillPutRight() {
    store.save(NotebookDocument(info = NoteInfo(id = "a", title = "Una")))
    settle("a")
    store.catalog()
    val leftover = File(directory, "a.pn.next").apply { writeText("a metà") }
    assertEquals(listOf("Una"), store.catalog().notes.map { it.title })
    assertFalse(leftover.exists())
  }

  @Test fun aCardChangesAndThePagesStayByteForByte() {
    val lesson = lesson("a")
    val before = blobs("a")
    val told = mutableListOf<Pair<NoteInfo, Long>>()
    store.onInfoChanged = { info, revision -> told += info to revision }
    store.onNoteChanged = { fail("the pages are the same") }
    for ((step, change) in listOf<(NoteInfo) -> NoteInfo>(
      { it.copy(pinned = true) }, { it.copy(trashedAt = 9L) }, { it.copy(trashedAt = null, folderId = "altra") },
      { it.copy(tags = (1..40).mapTo(linkedSetOf()) { n -> "corso di fisica numero $n" }) },
    ).withIndex()) {
      val old = store.load("a")
      assertTrue(store.updateInfo("a", change))
      val now = store.load("a")
      assertEquals(old.copy(info = change(old.info), revision = lesson.revision + step + 1), now)
      assertEquals(before, blobs("a"))
      assertEquals(now.info to now.revision, told.last())
    }
    // An editor which opens it now goes on from there.
    val saved = store.also { it.onNoteChanged = null }.save(store.load("a").let { it.copy(info = it.info.copy(title = "Dopo")) })
    assertEquals("Dopo", NotebookStore(directory).load("a").info.title)
    assertEquals(lesson.revision + 5, saved.revision)
    assertThrows(StaleRevision::class.java) { store.save(lesson) }
  }

  @Test fun nothingIsWrittenWhenNothingChanges() {
    val lesson = lesson("a")
    settle("a")
    val state = file("a").lastModified() to file("a").length()
    assertFalse(store.updateInfo("a") { null })
    assertFalse(store.updateInfo("a") { it.copy() })
    assertThrows(IllegalStateException::class.java) { store.updateInfo("a") { check(false); it } }
    // The lock, the identity and the kind are not for this door.
    assertThrows(IllegalArgumentException::class.java) { store.updateInfo("a") { it.copy(locked = true) } }
    assertThrows(IllegalArgumentException::class.java) { store.updateInfo("a") { it.copy(id = "b") } }
    assertThrows(IllegalArgumentException::class.java) { store.updateInfo("a") { it.copy(folderId = "../fuori") } }
    assertEquals(state, file("a").lastModified() to file("a").length())
    assertEquals(lesson, store.load("a"))
    store.save(NotebookDocument(info = NoteInfo(id = "b"), draft = CaptureDraft("rec", "part", startedAt = 1L)))
    assertThrows(RecordingToRecover::class.java) { store.updateInfo("b") { it.copy(pinned = true) } }
  }

  @Test fun tagsChangeOnManyNotesWithoutTheirPages() {
    val ids = List(6) { lesson("n$it").info.id }
    store.onNoteChanged = { fail("no page has to be read") }
    val before = ids.associateWith(::blobs)
    assertEquals(6, store.renameTagGlobally("fisica", "Fisica 2"))
    assertEquals(6, store.batchUpdateTags(ids, add = listOf("esame"), remove = emptyList()))
    assertEquals(0, store.batchUpdateTags(ids, add = listOf("Esame")))
    assertEquals(6, store.deleteTagGlobally("FISICA 2"))
    for (id in ids) assertEquals(setOf("esame"), store.load(id).info.tags)
    assertEquals(before, ids.associateWith(::blobs))
  }

  /** The body and the card share a limit, and past it the note could not be opened any more. */
  @Test fun aLongerCardNeverTakesTheRoomOfTheBody() {
    val room = NotebookArchive.MAX_METADATA
    fun note(size: Int) = NotebookDocument(info = NoteInfo(id = "a", createdAt = 1L), pages = listOf(NotePage(id = "p", text = PageText("x".repeat(size)))))
    var low = room / 2
    var high = room
    while (high - low > 1) {
      val middle = (low + high) / 2
      if (runCatching { NotebookArchive.Plan(listOf(note(middle).copy(revision = 1L)), NotebookArchive.Profile.PRIVATE) }.isSuccess) low = middle else high = middle
    }
    val full = store.save(note(low - 200))
    assertTrue(store.updateInfo("a") { it.copy(tags = setOf("a".repeat(100))) })
    assertThrows(IllegalArgumentException::class.java) { store.updateInfo("a") { it.copy(tags = setOf("a".repeat(250), "b".repeat(250))) } }
    assertEquals(full.pages, NotebookStore(directory).load("a").pages)
  }

  @Test fun theInkOfTheOtherPagesIsReadOnceAndADamagedOneIsStillFound() {
    var note = lesson("a")
    val untouched = NotebookArchive.Plan(listOf(note), NotebookArchive.Profile.PRIVATE).payloadDigests
    fun edit(text: String) = note.copy(pages = note.pages.toMutableList().also { it[2] = it[2].copy(text = PageText(text)) })
    note = store.save(edit("uno"))
    // The same file, damaged on the disk where nobody writes any more: its time says that it is another one.
    val name = ZipFile(file("a")).use { zip -> zip.entries().asSequence().first { it.name.removePrefix("blobs/") in untouched && it.size < 400 }.name }
    val bytes = file("a").readBytes()
    val at = ZipFile(file("a")).use { zip -> zip.getInputStream(zip.getEntry(name)).readBytes() }.let { content ->
      val packed = java.io.ByteArrayOutputStream().also { out -> java.util.zip.DeflaterOutputStream(out, java.util.zip.Deflater(java.util.zip.Deflater.DEFAULT_COMPRESSION, true)).use { it.write(content) } }.toByteArray()
      bytes.indices.first { i -> i + packed.size <= bytes.size && packed.indices.all { bytes[i + it] == packed[it] } } + packed.size / 2
    }
    val damaged = bytes.copyOf().also { it[at] = (it[at] + 1).toByte() }
    Thread.sleep(20)
    file("a").writeBytes(damaged)
    assertTrue(runCatching { store.save(edit("due")) }.isFailure)
    file("a").writeBytes(bytes)
    assertEquals("due", store.save(edit("due")).pages[2].text.value)
    assertEquals(store.load("a"), NotebookStore(directory).load("a"))
  }
}
