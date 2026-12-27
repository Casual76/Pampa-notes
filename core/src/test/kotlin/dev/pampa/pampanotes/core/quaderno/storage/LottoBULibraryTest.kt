package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.core.importing.PampaNoteContainer
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Lotto BU · A library of many notes: a file is opened when it changed, and a card is written without its pages. */
class LottoBULibraryTest {
  @get:Rule val folder = TemporaryFolder()
  private val directory by lazy { folder.newFolder() }
  // However slow the machine, what the test writes is still recent.
  private val store by lazy { NotebookStore(directory).also { it.settleMs = 3_600_000L } }

  private fun file(id: String) = File(directory, "$id.pn")
  /** The catalog of later: what was written until now has settled. */
  private fun settle(): NotebookCatalog { store.settleMs = -1L; return store.catalog().also { store.settleMs = 3_600_000L } }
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
    var catalog = settle()
    assertEquals("all of them, once", 0, reads { catalog = store.catalog() })
    assertEquals(5, catalog.notes.size)
    store.save(notes[2].copy(info = notes[2].info.copy(title = "Cambiata")))
    assertEquals(1, reads { catalog = store.catalog() })
    assertEquals("Cambiata", catalog.notes.single { it.id == "n2" }.title)
    assertEquals(NotebookStore(directory).catalog(), catalog)
    // Just written: another write in the same instant would not be told apart, so it is read again.
    assertEquals(1, reads { store.catalog() })
    settle()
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
    val first = settle()
    var second = first
    assertEquals(0, reads { second = store.catalog() })
    assertEquals(first, second)
    assertEquals(mapOf("a" to 4_000L), second.durations)
    assertEquals(setOf("b"), second.recordingDrafts)
  }

  @Test fun anInterruptedWriteIsStillPutRight() {
    store.save(NotebookDocument(info = NoteInfo(id = "a", title = "Una")))
    settle()
    val leftover = File(directory, "a.pn.next").apply { writeText("a metà") }
    assertEquals(listOf("Una"), store.catalog().notes.map { it.title })
    assertFalse(leftover.exists())
  }

  @Test fun aCardChangesAndThePagesStayByteForByte() {
    val lesson = lesson("a")
    val before = blobs("a")
    val told = mutableListOf<Pair<NoteInfo, Long>>()
    store.onInfoChanged = { info, revision -> told += info to revision }
    var pages = 0
    store.onNoteChanged = { pages++ }
    for ((step, change) in listOf<(NoteInfo) -> NoteInfo>(
      { it.copy(pinned = true) }, { it.copy(trashedAt = 9L) }, { it.copy(trashedAt = null, folderId = "altra") },
      { it.copy(tags = (1..40).mapTo(linkedSetOf()) { n -> "corso di fisica numero $n" }) },
    ).withIndex()) {
      val old = store.load("a")
      assertTrue(store.updateInfo("a", change = change))
      val now = store.load("a")
      assertEquals(old.copy(info = change(old.info), revision = lesson.revision + step + 1), now)
      assertEquals(before, blobs("a"))
      assertEquals(now.info to now.revision, told.last())
    }
    assertEquals("the pages are the same", 0, pages)
    // An editor which opens it now goes on from there.
    val saved = store.also { it.onNoteChanged = null }.save(store.load("a").let { it.copy(info = it.info.copy(title = "Dopo")) })
    assertEquals("Dopo", NotebookStore(directory).load("a").info.title)
    assertEquals(lesson.revision + 5, saved.revision)
    assertThrows(StaleRevision::class.java) { store.save(lesson) }
  }

  @Test fun nothingIsWrittenWhenNothingChanges() {
    val lesson = lesson("a")
    assertTrue(file("a").setLastModified(System.currentTimeMillis() - 60_000L))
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
    assertThrows("also when there is nothing to change", RecordingToRecover::class.java) { store.updateInfo("b") { it.copy() } }
  }

  @Test fun tagsChangeOnManyNotesWithoutTheirPages() {
    val ids = List(6) { lesson("n$it").info.id }
    var pages = 0
    store.onNoteChanged = { pages++ }
    val before = ids.associateWith(::blobs)
    assertEquals(6, store.renameTagGlobally("fisica", "Fisica 2"))
    assertEquals(6, store.batchUpdateTags(ids, add = listOf("esame"), remove = emptyList()))
    assertEquals(0, store.batchUpdateTags(ids, add = listOf("Esame")))
    assertEquals(6, store.deleteTagGlobally("FISICA 2"))
    for (id in ids) assertEquals(setOf("esame"), store.load(id).info.tags)
    assertEquals(before, ids.associateWith(::blobs))
    assertEquals("no page has to be read", 0, pages)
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

  /** A copy put in its place keeps its size and its time, but it is another file. */
  @Test fun aFileReplacedWithTheSameTimeAndSizeIsReadAgain() {
    val free = store.save(NotebookDocument(info = NoteInfo(id = "a", title = "Aperta")))
    settle()
    assertEquals(0, reads { store.catalog() })
    val other = NotebookStore(folder.newFolder("altrove"))
    other.save(free.copy(info = free.info.copy(title = "Chiusa", locked = true), revision = 0L))
    val copy = File(folder.root, "altrove/a.pn").readBytes()
    val before = file("a")
    val time = Files.getLastModifiedTime(before.toPath())
    // As long as the first: the comment of a ZIP is free.
    val size = maxOf(before.length().toInt(), copy.size)
    fun padded(bytes: ByteArray) = bytes.copyOf(size).also { out ->
      val gap = size - bytes.size
      out[bytes.size - 2] = gap.toByte(); out[bytes.size - 1] = (gap shr 8).toByte()
    }
    before.writeBytes(padded(before.readBytes()))
    Files.setLastModifiedTime(before.toPath(), time)
    assertFalse(settle().notes.single().locked)
    RandomAccessFile(before, "rw").use { it.write(padded(copy)) }
    Files.setLastModifiedTime(before.toPath(), time)
    assertTrue(store.catalog().notes.single().locked)
  }

  /** The system tells the time of a change by its ticks: two copies in the same one can look like the same file. */
  @Test fun aCopyOfAMomentAgoIsReadAgainAlsoWithAnOldDate() {
    store.save(NotebookDocument(info = NoteInfo(id = "a", title = "Aperta")))
    assertTrue(file("a").setLastModified(System.currentTimeMillis() - 60_000L))
    assertEquals(3, reads { repeat(3) { store.catalog() } })
    settle()
    assertEquals(0, reads { store.catalog() })
  }

  /** Restored when the phone believed it was next year: no file will ever be old, but one which stays as it is can be trusted. */
  @Test fun filesFromAWrongClockSettleToo() {
    store.save(NotebookDocument(info = NoteInfo(id = "a", title = "Aperta")))
    var passed = 0L
    store.settleMs = 2_000L
    val lastYear = System.currentTimeMillis() - 365L * 86_400_000L
    store.clock = { lastYear + passed }
    store.ticks = { passed }
    assertEquals(2, reads { repeat(2) { store.catalog() } })
    passed = 1_500L
    assertEquals(1, reads { store.catalog() })
    passed = 2_500L
    assertEquals("the same for two seconds: read once more, and known", 1, reads { store.catalog() })
    assertEquals(0, reads { store.catalog() })
    // The phone sleeps, and the other clock does not count it.
    store.clock = { lastYear + passed + 9_000L }
    assertEquals(0, reads { store.catalog() })
    // Put back, the time of a new change can be the one of a change of before.
    store.clock = { lastYear + passed + 5_000L }
    assertEquals(1, reads { store.catalog() })
  }

  /** What stays on the disk when a newer version stops right before it puts its generation in the place of the note. */
  private fun stopNewer(id: String, generation: Map<String, ByteArray>) {
    fun mine() = directory.listFiles()!!.filter { it.name.startsWith("$id.pn") }
    val stopped = hashMapOf<String, ByteArray>()
    PrivateZip(file(id)) { step ->
      if (step == PublicationStep.PREPARED) mine().forEach { stopped[it.name] = it.readBytes() }
    }.publish(emptySet()) { zip ->
      for ((name, content) in generation) { zip.putNextEntry(ZipEntry(name)); zip.write(content); zip.closeEntry() }
    }
    mine().forEach { it.delete() }
    for ((name, bytes) in stopped) File(directory, name).writeBytes(bytes)
    PreparedSave.read(File(directory, "$id.pn.pending"))
  }

  /** The same note as version 3 would write it. */
  private fun newer(file: File): Map<String, ByteArray> = ZipFile(file).use { zip ->
    zip.entries().asSequence().associate { entry ->
      val content = zip.getInputStream(entry).readBytes()
      entry.name to when (entry.name) {
        PampaNoteContainer.HEADER -> content.decodeToString().replace("\"version\":2", "\"version\":3").encodeToByteArray()
        PampaNoteContainer.chunk(0) -> content.decodeToString().replace("Prima", "Dopo!").replace("\"revision\":1", "\"revision\":2").encodeToByteArray()
        else -> content
      }
    }
  }
  private fun files() = directory.listFiles()!!.associate { it.name to it.readBytes().toList() }

  /** A newer version was writing when it was interrupted: its generation is the good one, and this version must not lose it. */
  @Test fun whatANewerVersionWasWritingIsLeftToIt() {
    val note = store.save(NotebookDocument(info = NoteInfo(id = "a", title = "Prima", trashedAt = 1L)))
    stopNewer("a", newer(file("a")))
    val before = files()
    assertEquals(setOf("a.pn", "a.pn.next", "a.pn.pending"), before.keys)
    assertEquals(setOf("a"), store.catalog().unsupported)
    assertFalse(store.inspect("a").supported)
    assertThrows(UnsupportedDocument::class.java) { store.updateInfo("a") { it.copy(pinned = true) } }
    assertThrows(UnsupportedDocument::class.java) { store.save(note.copy(info = note.info.copy(title = "Sopra"))) }
    assertThrows(UnsupportedDocument::class.java) { store.purge("a", note.revision) }
    // Not an editor which could not save, and not what another device sends: it asks to erase the note it has seen.
    assertThrows(UnsupportedDocument::class.java) { store.prepareForEditing("a", { true }) }
    assertThrows(UnsupportedDocument::class.java) { store.replicaState("a") { true } }
    assertThrows(UnsupportedDocument::class.java) { store.applyRemotePurge("a", note.revision, PurgedNote("a", 5L, 9L)) { true } }
    assertTrue(store.purged().isEmpty())
    assertEquals(before, files())
  }

  /** Stopped before it had anything to put in its place: that version too would throw the copy away. */
  @Test fun aCopyANewerVersionWasPreparingDoesNotCloseTheNote() {
    val note = store.save(NotebookDocument(info = NoteInfo(id = "a", title = "Prima")))
    stopNewer("a", newer(file("a")))
    assertTrue(File(directory, "a.pn.pending").delete())
    assertTrue(store.catalog().unsupported.isEmpty())
    assertTrue(store.inspect("a").supported)
    assertEquals(note, store.replicaState("a") { true }!!.note)
    assertEquals(note, store.loadForEditing("a", { true }))
    val saved = store.save(note.copy(info = note.info.copy(title = "Seconda")))
    assertEquals(saved, NotebookStore(directory).load("a"))
    assertEquals(setOf("a.pn"), files().keys)
  }

  @Test fun aRecordingIsNotCopiedToTheNoteItCannotLeave() {
    val from = lesson("a")
    val to = store.save(NotebookDocument(info = NoteInfo(id = "b", title = "Arrivo")))
    stopNewer("a", newer(file("a")))
    val before = files()
    assertThrows(UnsupportedDocument::class.java) { store.moveRecording("a", "b", from.recordings.single().id) }
    assertThrows(UnsupportedDocument::class.java) { store.moveRecording("b", "a", "qualsiasi") }
    assertEquals(before, files())
    assertEquals(to, store.load("b"))
  }

  /** The first writing of a note: there is no file yet, and a backup without it would call itself complete. */
  @Test fun theFirstWritingOfANewerVersionIsCounted() {
    store.save(NotebookDocument(info = NoteInfo(id = "b", title = "Altra")))
    val other = NotebookStore(folder.newFolder("altrove"))
    other.save(NotebookDocument(info = NoteInfo(id = "a", title = "Prima")))
    stopNewer("a", newer(File(folder.root, "altrove/a.pn")))
    val before = files()
    assertEquals(setOf("a.pn.next", "a.pn.pending", "b.pn"), before.keys)
    assertEquals(1, store.catalog().unreadable)
    assertEquals(listOf("b"), store.catalog().notes.map { it.id })
    assertThrows(IllegalArgumentException::class.java) { store.backupRevisions() }
    assertThrows(java.io.IOException::class.java) { store.replicaState("a") { true } }
    assertThrows(java.io.IOException::class.java) { store.applyRemotePurge("a", null, PurgedNote("a", 5L, 9L)) { true } }
    assertTrue(store.purged().isEmpty())
    assertEquals(before, files())
    // Stopped while it was still preparing it, nobody had been told that it was saved.
    assertTrue(File(directory, "a.pn.pending").delete())
    assertEquals(0, store.catalog().unreadable)
    assertEquals(setOf("b"), store.backupRevisions().keys)
  }

  /** Three blocks of ink with a stroke each take more words than one with all of them. */
  @Test fun aFullNoteStillGoesToTheTrash() {
    val strokes = List(257) { stroke("s$it", it.toFloat()) }
    fun page(size: Int, ink: List<PenStroke>) = listOf(NotePage(id = "p", text = PageText("x".repeat(size)), strokes = ink))
    val note = store.save(NotebookDocument(info = NoteInfo(id = "a", createdAt = 1L, updatedAt = 1L), pages = page(10, strokes)))
    val kept = listOf(strokes[0], strokes[128], strokes[256])
    var low = NotebookArchive.MAX_METADATA / 2
    var high = NotebookArchive.MAX_METADATA
    fun saves(size: Int) = runCatching { NotebookArchive.Plan(listOf(note.copy(pages = page(size, kept), revision = 9L)), NotebookArchive.Profile.PRIVATE) }.isSuccess
    while (high - low > 1) { val middle = (low + high) / 2; if (saves(middle)) low = middle else high = middle }
    // Each block takes the 67 characters of its digest: with three there are ten left, and the trash wants fourteen.
    val full = store.save(note.copy(pages = page(low - 2 * 67 - 10, kept)))
    assertEquals("three of ink and the pages", 4, blobs("a").size)
    val later = NotebookStore(directory)
    val told = mutableListOf<Long>()
    later.onNoteChanged = { told += it.revision }
    later.onInfoChanged = { _, revision -> told += revision }
    assertTrue(later.updateInfo("a") { it.copy(trashedAt = 1L) })
    assertEquals("the ink is packed again", 2, blobs("a").size)
    assertEquals(listOf(full.revision + 1), told)
    val trashed = NotebookStore(directory).load("a")
    assertEquals(full.pages, trashed.pages)
    assertEquals(1L, trashed.info.trashedAt)
  }
}
