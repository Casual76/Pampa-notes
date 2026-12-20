package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.PublicationStep.*
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.core.quaderno.voice.WaveDrafts
import dev.pampa.pampanotes.core.quaderno.voice.attachCapture
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Lotto AX · A stroke finished while recording is on the disk before the note is, whatever is being published. */
class RecordingInkTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()
  private val library get() = folder.root.resolve("library")
  private val noBackup get() = folder.root.resolve("outside")
  private val voices get() = folder.root.resolve("voices")
  private val drafts get() = WaveDrafts(voices)
  private val told = mutableListOf<InkRecoveryReport>()

  private fun open() = NotebookStore(library).apply { assertEquals(InkRecoveryReport(), recoverInk(noBackup) { true }) }
  private fun NotebookStore.session(note: NotebookDocument = save(NotebookDocument(info = NoteInfo(id = "note"),
    pages = listOf(NotePage(id = "page"))))) = editSession(note, { page, _ -> page }, {})

  private fun stroke(id: String, at: Long?) = PenStroke(id = id, audio = at?.let { AudioAnchor("live", it, it + 100) },
    points = InkPoints.Builder().apply { add(30f, 20f, 1) }.buildOwned())
  private fun NotebookSession.add(id: String, at: Long? = null) {
    val page = state.value.page
    edit(page.copy(strokes = StrokeAppend(page.strokes, stroke(id, at))))
  }
  private fun NotebookSession.saved() = assertTrue(runBlocking { flush() })
  private fun NotebookSession.record(vararg ink: String) {
    assertTrue(reserveRecording(CaptureDraft(recordingId = "lesson", partId = "live", title = "Lezione", startedAt = 5)))
    saved()
    ink.forEachIndexed { i, id -> add(id, i * 1_000L); saved() }
  }
  private fun NotebookSession.finish() {
    val wave = drafts.target("live")
    val part = drafts.inspect("live")
    assertTrue(finishRecording("live", part, wave.takeIf { part != null }) { wave.delete() })
  }

  private fun wave(ms: Int) = drafts.target("live").writeBytes(ByteBuffer.allocate(44 + ms * 32).order(ByteOrder.LITTLE_ENDIAN)
    .put("RIFF".encodeToByteArray()).putInt(36 + ms * 32).put("WAVEfmt ".encodeToByteArray()).putInt(16).putShort(1)
    .putShort(1).putInt(16_000).putInt(32_000).putShort(2).putShort(16).put("data".encodeToByteArray()).putInt(ms * 32).array())

  private val journals get() = noBackup.walk().filter { it.extension == "head" }.toList()

  /** Every open journal ends with this stroke. Without one, two seconds are enough to say that it is not there. */
  private fun durable(id: String) {
    val end = System.nanoTime() + 2_000_000_000L
    while (System.nanoTime() < end) {
      val last = runCatching { journals.map { head ->
        val scope = InkJournalCodec.readHead(head.readBytes()).base.scope
        InkJournal(head.parentFile!!, scope) { true }.read()?.additions?.lastOrNull()?.stroke?.id
      } }.getOrNull()
      if (!last.isNullOrEmpty() && last.all { it == id }) return
      Thread.sleep(2)
    }
  }

  /** What the disk holds at this moment, for a process which does not see the next one. */
  private fun disk(): () -> Unit {
    val files = listOf(library, noBackup, voices).flatMap { root -> root.walk() }
      .mapNotNull { file -> runCatching { file to if (file.isFile) file.readBytes() else null }.getOrNull() }
    return {
      for (root in listOf(library, noBackup, voices)) root.deleteRecursively()
      for ((file, bytes) in files) if (bytes == null) file.mkdirs() else file.apply { parentFile!!.mkdirs() }.writeBytes(bytes)
    }
  }

  /** At the next [cut] the pen goes on, then the process is gone. */
  private fun NotebookStore.dieAt(cut: PublicationStep, meanwhile: () -> Unit = {}): () -> (() -> Unit) {
    var image: (() -> Unit)? = null
    observeInkPublication = { step ->
      if (step == cut && image == null) {
        meanwhile()
        image = disk()
      }
    }
    return { checkNotNull(image) { "Nothing was published up to $cut" } }
  }

  private fun leave(session: NotebookSession) = runBlocking { session.releaseInk() }

  /** The same order as the app: the ink of each note, then the voices still in their drafts. */
  private fun reopen(store: NotebookStore = NotebookStore(library)): NotebookDocument {
    told += store.recoverInk(noBackup) { true }
    for (id in store.catalog().recordingDrafts) {
      val note = store.load(id)
      val part = drafts.inspect("live")
      store.save(note.attachCapture(part), if (part == null) emptyMap() else mapOf(part.asset.sha256 to drafts.target("live")))
      drafts.target("live").delete()
    }
    return store.load("note")
  }

  private fun NotebookDocument.ids() = pages.flatMap { it.strokes }.map { it.id }
  private fun NotebookDocument.links() = pages.flatMap { it.strokes }.associate { it.id to it.audio?.let { a -> a.startMs to a.endMs } }

  /** Nothing is left over, and opening again changes nothing. */
  private fun settled(note: NotebookDocument) {
    assertEquals(emptyList<File>(), noBackup.walk().filter { it.isFile }.toList())
    val bytes = library.resolve("note.pn").readBytes()
    assertEquals(note, reopen())
    assertArrayEquals(bytes, library.resolve("note.pn").readBytes())
    assertNull("nothing to offer apart", NotebookStore(library).apply { recoverInk(noBackup) { true } }.separateInk(note))
  }

  // ---------- The process dies between a stroke and the note ----------

  private fun writing(cut: PublicationStep) {
    val store = open()
    val session = store.session()
    session.record("s1")
    wave(60_000)
    val died = store.dieAt(cut) { for (i in 3..6) session.add("s$i", i * 1_000L); durable("s6") }
    session.add("s2", 2_000)
    session.saved(); leave(session); died()()
    val note = reopen()
    assertEquals((1..6).map { "s$it" }, note.ids())
    assertEquals(mapOf("s1" to (0L to 100L)) + (2..6).associate { "s$it" to (it * 1_000L to it * 1_000L + 100) }, note.links())
    assertNull(note.draft)
    assertEquals(60_000L, note.recordings.single().parts.single().durationMs)
    settled(note)
  }
  @Test fun strokesWrittenWhileANoteIsStagedAreThereAfterADeath() = writing(STAGED)
  @Test fun strokesWrittenWhileANoteIsPreparedAreThereAfterADeath() = writing(PREPARED)
  @Test fun strokesWrittenWhileANoteIsInstalledAreThereAfterADeath() = writing(INSTALLED)

  // ---------- «Termina» moves the voice into the note ----------

  /** [pending]: the last stroke goes into the note together with the voice instead of before it. */
  private fun finishing(cut: PublicationStep, pending: Boolean) {
    val store = open()
    val session = store.session()
    session.record("s1", "s2")
    wave(60_000)
    val died: () -> (() -> Unit)
    if (pending) {
      var queued = false
      var next: (() -> (() -> Unit))? = null
      store.observeInkPublication = { if (it == INSTALLED && !queued) {
        queued = true
        session.add("s3", 3_000); session.finish()
        next = store.dieAt(cut) { session.add("s4", 59_000); session.add("s5"); durable("s5") }
      } }
      assertTrue(session.mark("live", 2_500))
      session.saved()
      died = { checkNotNull(next)() }
    } else {
      session.add("s3", 3_000); session.saved()
      died = store.dieAt(cut) { session.add("s4", 59_000); session.add("s5"); durable("s5") }
      session.finish()
    }
    session.saved(); leave(session)
    assertEquals((1..5).map { "s$it" }, NotebookStore(library).load("note").ids())
    died()()
    val note = reopen()
    assertEquals((1..5).map { "s$it" }, note.ids())
    assertEquals(mapOf("s1" to (0L to 100L), "s2" to (1_000L to 1_100L), "s3" to (3_000L to 3_100L),
      "s4" to (59_000L to 59_100L), "s5" to null), note.links())
    assertEquals(60_000L, note.recordings.single().parts.single().durationMs)
    assertNull(note.draft)
    settled(note)
  }
  @Test fun strokesWrittenBeforeTheVoiceEntersTheNoteAreThereAfterADeath() = finishing(STAGED, pending = false)
  @Test fun strokesWrittenWhileTheVoiceIsBeingInstalledAreThereAfterADeath() = finishing(PREPARED, pending = false)
  @Test fun strokesWrittenJustAfterTheVoiceIsInTheNoteAreThereAfterADeath() = finishing(INSTALLED, pending = false)
  @Test fun aStrokeWhichEntersWithTheVoiceIsThereOnceBeforeIt() = finishing(STAGED, pending = true)
  @Test fun aStrokeWhichEntersWithTheVoiceIsThereOnceWhileItIsInstalled() = finishing(PREPARED, pending = true)
  @Test fun aStrokeWhichEntersWithTheVoiceIsThereOnceAfterIt() = finishing(INSTALLED, pending = true)

  /** The pen never stops: the strokes of the next publication belong to the generation which has just been installed. */
  @Test fun strokesWrittenAcrossTwoPublicationsAreThereAfterADeathInTheSecond() = runBlocking {
    for (cut in PublicationStep.entries) {
      val store = open()
      val session = store.session()
      session.record("s1"); wave(60_000)
      var died: (() -> (() -> Unit))? = null
      store.observeInkPublication = { if (it == PREPARED && died == null) {
        session.add("s2", 2_000); session.add("s3"); durable("s3")
        died = store.dieAt(cut) { session.add("s4"); durable("s4") }
      } }
      session.finish()
      // The second publication is the one with the strokes written during the first.
      session.saved(); leave(session)
      checkNotNull(died)()()
      val note = reopen()
      assertEquals("$cut", listOf("s1", "s2", "s3", "s4"), note.ids())
      assertEquals(2_000L to 2_100L, note.links()["s2"])
      settled(note)
      library.deleteRecursively(); noBackup.deleteRecursively()
    }
  }

  /** No room after all, or a disk which fails: the note goes back to the voice in its draft, the strokes stay. */
  @Test fun strokesAreThereWhenTheVoiceCouldNotEnterAndThenTheProcessDies() {
    val store = open()
    val session = store.session()
    session.record("s1"); wave(60_000)
    var full = true
    store.observeInkPublication = { if (it == PREPARED && full) {
      session.add("s2", 2_000); session.add("s3"); durable("s3")
      throw IOException("No space left on device")
    } }
    session.finish()
    assertFalse(runBlocking { session.flush() })
    val image = disk()
    // The same process goes on and succeeds.
    full = false
    session.add("s4"); session.saved()
    assertEquals(listOf("s1", "s2", "s3", "s4"), store.load("note").ids())
    assertEquals(emptyList<File>(), noBackup.walk().filter { it.isFile }.toList())
    leave(session)
    image()
    val note = reopen()
    assertEquals(listOf("s1", "s2", "s3"), note.ids())
    assertEquals(2_000L to 2_100L, note.links()["s2"])
    assertEquals(1, note.recordings.size)
    settled(note)
  }

  // ---------- The beginning of a recording and its marks ----------

  private fun during(cut: PublicationStep, command: NotebookSession.() -> Unit, before: NotebookSession.() -> Unit) {
    val store = open()
    val session = store.session()
    session.add("s1"); session.saved()
    session.before()
    val died = store.dieAt(cut) { session.add("s2"); session.add("s3"); durable("s3") }
    session.command()
    session.saved(); leave(session); died()()
    val note = reopen()
    assertEquals("$cut", listOf("s1", "s2", "s3"), note.ids())
    settled(note)
    library.deleteRecursively(); noBackup.deleteRecursively(); voices.deleteRecursively()
  }
  @Test fun strokesWrittenWhileTheRecordingIsBeginningAreThereAfterADeath() = PublicationStep.entries.forEach { cut ->
    during(cut, { assertTrue(reserveRecording(CaptureDraft(partId = "live"))) }) {}
  }
  @Test fun strokesWrittenWhileAMarkIsSavedAreThereAfterADeath() = PublicationStep.entries.forEach { cut ->
    during(cut, { assertTrue(mark("live", 500, "Qui")) }) { record(); wave(5_000) }
  }

  /** The stroke is on the disk before the note being saved has a fingerprint: the second run begins with it. */
  @Test fun aStrokeWrittenBeforeTheNoteIsPreparedIsThereAfterADeath() {
    val store = open()
    val session = store.session()
    session.record("s1"); wave(60_000)
    val died = store.dieAt(INSTALLED)
    DocumentLocks.hold(library, listOf("note")) {
      assertTrue(session.mark("live", 500, "Qui"))
      Thread.sleep(100) // The save has taken its snapshot, without s2, and waits for the note.
      session.add("s2", 2_000); durable("s2")
    }
    session.saved(); leave(session); died()()
    val note = reopen()
    assertEquals(listOf("s1", "s2"), note.ids())
    settled(note)
  }

  /** Two runs on the disk, and «Termina» has got as far as [cut]. */
  private fun twoRuns(cut: PublicationStep): File {
    val store = open()
    val session = store.session()
    session.record("s1"); wave(60_000)
    val died = store.dieAt(cut) { session.add("s2", 2_000); durable("s2") }
    session.finish(); session.saved(); leave(session); died()()
    return noBackup.walk().single { it.name == ".ahead.note" }
  }
  /** The first run has gone and the second does not have its place yet. */
  @Test fun theSecondRunAloneBringsItsStrokesBack() {
    assertTrue(twoRuns(INSTALLED).resolveSibling("note").deleteRecursively())
    val note = reopen()
    assertEquals(listOf("s1", "s2"), note.ids())
    settled(note)
  }
  @Test fun aDamagedSecondRunDoesNotHoldTheFirst() {
    val head = twoRuns(STAGED).walk().single { it.extension == "head" }
    head.writeBytes(head.readBytes().dropLast(1).toByteArray())
    val note = reopen()
    assertEquals(listOf("s1", "s2"), note.ids())
    settled(note)
  }

  // ---------- The process dies again while it recovers ----------

  @Test fun aDeathDuringTheRecoveryOfTheInkOrOfTheVoiceChangesNothing() {
    for (first in listOf(STAGED, PREPARED)) for (cut in PublicationStep.entries) {
      val store = open()
      val session = store.session()
      session.record("s1"); wave(60_000)
      val died = store.dieAt(first) { session.add("s3", 3_000); durable("s3") }
      session.add("s2", 2_000)
      session.saved(); leave(session); died()()
      val again = NotebookStore(library)
      val second = again.dieAt(cut)
      assertEquals(if (first == STAGED) 2 else 1, again.recoverInk(noBackup) { true }.restoredStrokes)
      second()()
      // Now with the ink in the note and the voice about to enter it, then with the voice in it and its draft still there.
      val third = NotebookStore(library).apply { recoverInk(noBackup) { true } }
      val waiting = disk()
      val part = checkNotNull(drafts.inspect("live"))
      third.save(third.load("note").attachCapture(part), mapOf(part.asset.sha256 to drafts.target("live")))
      for (image in listOf(disk(), waiting)) {
        image()
        val note = reopen()
        assertEquals("$first $cut", listOf("s1", "s2", "s3"), note.ids())
        assertEquals(listOf(0L, 2_000L, 3_000L), note.links().values.map { it!!.first })
        assertEquals(1, note.recordings.single().parts.size)
        settled(note)
      }
      library.deleteRecursively(); noBackup.deleteRecursively()
    }
  }

  // ---------- The voice is shorter than the ink, or is not there ----------

  private fun voiceOf(ms: Int?): NotebookDocument {
    val store = open()
    val session = store.session()
    session.record("s1")
    if (ms != null) wave(ms)
    val died = store.dieAt(STAGED) { session.add("s3", 4_950); session.add("s4", 9_000); durable("s4") }
    session.add("s2", 2_000)
    session.saved(); leave(session); died()()
    return reopen().also {
      assertEquals(listOf("s1", "s2", "s3", "s4"), it.ids())
      assertNull(it.draft)
      settled(it)
    }
  }
  @Test fun aVoiceRecoveredShorterKeepsEveryStrokeAndOnlyTheMomentsItHas() = assertEquals(
    mapOf("s1" to (0L to 100L), "s2" to (2_000L to 2_100L), "s3" to (4_950L to 5_000L), "s4" to null), voiceOf(5_000).links())
  @Test fun aVoiceWithNothingInItKeepsEveryStrokeWithoutAMoment() =
    assertEquals(setOf<Any?>(null), voiceOf(null).links().values.toSet())

  // ---------- After the recovery ----------

  @Test fun undoAndRedoWorkAfterTheRecoveryAndWhatWasUndoneDoesNotComeBack() {
    val store = open()
    val session = store.session()
    session.record("s1"); wave(60_000)
    val died = store.dieAt(STAGED) { session.add("s3", 3_000); durable("s3") }
    session.add("s2", 2_000)
    session.saved(); leave(session); died()()
    val found = reopen()
    val next = NotebookStore(library).apply { recoverInk(noBackup) { true } }
    val later = next.session(found)
    later.add("s4"); later.undo(); later.redo(); later.add("s5"); later.undo()
    later.saved()
    assertEquals(listOf("s1", "s2", "s3", "s4"), next.load("note").ids())
    later.redo(); later.saved(); leave(later)
    assertEquals(listOf("s1", "s2", "s3", "s4", "s5"), reopen().ids())
    settled(reopen())
  }

  /** While the voice enters the note, as at any other moment: what was taken away is not brought back. */
  @Test fun aStrokeUndoneWhileTheVoiceEntersDoesNotComeBack() {
    for (cut in PublicationStep.entries) {
      val store = open()
      val session = store.session()
      session.record("s1"); wave(60_000)
      val died = store.dieAt(cut) {
        session.add("s2"); durable("s2"); session.undo()
        val end = System.nanoTime() + 2_000_000_000L
        // The second run is leaving while this reads it: a file which is no longer there is not an answer yet.
        while (System.nanoTime() < end && journals.any { head -> runCatching {
            val scope = InkJournalCodec.readHead(head.readBytes()).base.scope
            InkJournal(head.parentFile!!, scope) { true }.read()?.barrier == null
          }.getOrDefault(true) }) Thread.sleep(2)
      }
      session.finish(); session.saved(); leave(session)
      died()()
      val note = reopen()
      assertEquals("$cut", listOf("s1"), note.ids())
      settled(note)
      library.deleteRecursively(); noBackup.deleteRecursively()
    }
  }

  // ---------- The order: first the ink, then the voice ----------

  @Test fun aVoiceWaitsInItsDraftUntilTheInkIsBack() {
    val store = open()
    val session = store.session()
    session.record("s1"); wave(60_000)
    val died = store.dieAt(STAGED) { session.add("s3", 3_000); durable("s3") }
    session.add("s2", 2_000)
    session.saved(); leave(session); died()()
    val later = NotebookStore(library)
    later.observeInkPublication = { if (it == STAGED) throw IOException("Not now") }
    assertEquals(1, later.recoverInk(noBackup) { true }.interrupted)
    later.observeInkPublication = null
    val part = checkNotNull(drafts.inspect("live"))
    assertThrows(InkRecoveryPending::class.java) {
      later.save(later.load("note").attachCapture(part), mapOf(part.asset.sha256 to drafts.target("live")))
    }
    assertEquals(2, later.retryInk("note") { true }.restoredStrokes)
    val note = reopen()
    assertEquals(listOf("s1", "s2", "s3"), note.ids())
    assertEquals(1, note.recordings.size)
    settled(note)
  }

  // ---------- The limits ----------

  /** The note cannot be saved for hours: the journal fills up, says so once, and never invents or repeats a stroke. */
  @Test fun aFullJournalKeepsWhatItHasAndTheNoteTakesTheRest() {
    val store = open()
    val session = store.session()
    session.record("s1"); wave(60_000)
    var warnings = 0
    store.onInkUnavailable = { warnings++ }
    store.observeInkPublication = { if (it == STAGED) throw IOException("No space left on device") }
    session.add("t0", 10); assertFalse(runBlocking { session.flush() })
    val count = InkJournalCodec.MAX_RECORDS + 200
    for (i in 1..count) {
      session.add("t$i", 10)
      if (i % 500 == 0) assertFalse(runBlocking { session.flush() })
    }
    assertFalse(runBlocking { session.flush() })
    val image = disk()
    assertTrue(warnings in 1..5)
    store.observeInkPublication = null
    session.add("last"); session.saved(); leave(session)
    assertEquals(listOf("s1") + (0..count).map { "t$it" } + "last", store.load("note").ids())
    image()
    val note = reopen()
    val ids = note.ids()
    println("[ax] a full journal brings back ${ids.size - 1} of ${count + 1} strokes")
    assertTrue(ids.size > 2_000)
    assertEquals(listOf("s1") + (0 until ids.size - 1).map { "t$it" }, ids)
    settled(note)
  }

  @Test fun aProtectedNoteRecordedInNeverPutsInkOutsideItself() {
    val store = open()
    val session = store.session()
    session.add("s1"); session.saved()
    assertTrue(runBlocking { session.changeLock(true) { error("No reread") }.commandSaved })
    session.record(); wave(60_000)
    val died = store.dieAt(PREPARED) { session.add("s3", 3_000); Thread.sleep(100) }
    session.add("s2", 2_000); session.saved()
    assertEquals(emptyList<File>(), journals)
    assertTrue(session.mark("live", 100)); session.finish(); session.saved()
    assertEquals(emptyList<File>(), journals)
    leave(session)
    assertEquals(listOf("s1", "s2", "s3"), store.load("note").ids())
    died()()
    val note = reopen()
    assertTrue(note.info.locked)
    assertEquals("as before, a protected note has only what was saved", listOf("s1", "s2"), note.ids())
    assertEquals(1, note.recordings.size)
  }

  /** D54 · The process dies just after the note became protected, while the voice was entering it. */
  @Test fun aNoteProtectedWhileTheVoiceEntersLeavesNoInkOutsideItAfterADeath() {
    val store = open()
    val session = store.session()
    session.record("s1"); wave(60_000)
    var locking: Thread? = null
    var image: (() -> Unit)? = null
    store.observeInkPublication = { step ->
      if (step == PREPARED && locking == null) {
        session.add("s2", 2_000); durable("s2")
        locking = thread { runBlocking { session.changeLock(true) { error("No reread") } } }
        while (!session.state.value.document.info.locked) Thread.sleep(2)
      } else if (step == INSTALLED && image == null && store.inspect("note").info.locked) image = disk()
    }
    session.finish(); session.saved(); checkNotNull(locking).join(); leave(session)
    checkNotNull(image)()
    val note = reopen()
    assertTrue(note.info.locked)
    assertEquals(listOf("s1", "s2"), note.ids())
    settled(note)
  }

  /** Strokes which the note cannot take, as beyond its limit of points, do not close it and do not keep its voice outside. */
  @Test fun strokesWhichCannotEnterTheNoteStayApartAndTheVoiceEnters() {
    val store = open()
    val session = store.session()
    session.record("s1"); wave(60_000)
    val died = store.dieAt(STAGED) { session.add("s3", 3_000); durable("s3") }
    session.add("s2", 2_000); session.saved(); leave(session); died()()
    val place = journals.single().parentFile!!
    val journal = InkJournal(place, InkJournalCodec.readHead(journals.single().readBytes()).base.scope) { true }
    val old = checkNotNull(journal.read())
    place.listFiles()!!.forEach { it.delete() }
    journal.start(old.base).append(old.additions.map { it.copy(pageId = "gone") })
    val note = reopen()
    assertEquals(listOf("s1"), note.ids())
    assertNull(note.draft)
    assertEquals(1, note.recordings.size)
    val next = NotebookStore(library).apply { recoverInk(noBackup) { true } }
    assertFalse(next.waitingForInk("note"))
    val apart = next.keepInk(checkNotNull(next.separateInk(next.load("note"))), "Tratti") { true }
    assertEquals(2, apart.pages.sumOf { it.strokes.size })
  }

  /** The note went its own way: its strokes are offered as a sheet of their own, which has no voice to point to. */
  @Test fun strokesOfANoteWhichWentItsOwnWayAreOfferedWithoutTheirMoment() {
    val store = open()
    val session = store.session()
    session.record("s1"); wave(60_000)
    val died = store.dieAt(STAGED) { session.add("s3", 3_000); durable("s3") }
    session.add("s2", 2_000)
    session.saved(); leave(session); died()()
    val other = NotebookStore(library)
    val plain = other.load("note")
    other.save(plain.copy(info = plain.info.copy(title = "Altrove")))
    val later = NotebookStore(library)
    assertEquals(1, later.recoverInk(noBackup) { true }.interrupted)
    assertNull("not during a recording", later.separateInk(later.load("note")))
    val note = reopen(later)
    assertEquals(listOf("s1"), note.ids())
    val copy = later.keepInk(checkNotNull(later.separateInk(note)), "Tratti") { true }
    assertEquals(listOf(null, null), copy.pages.single().strokes.map { it.audio })
    assertEquals(SaveState.SAVED, later.session(copy).state.value.save)
  }
}
