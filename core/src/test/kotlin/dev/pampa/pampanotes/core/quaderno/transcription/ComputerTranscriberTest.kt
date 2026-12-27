package dev.pampa.pampanotes.core.quaderno.transcription

import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.BatchAction
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.storage.NotebookTranscriptions
import dev.pampa.pampanotes.core.quaderno.storage.TranscriptionPreferences
import dev.pampa.pampanotes.core.testing.TinyHttpServer
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Lotto CR · A recording which was asked for, a computer which answers, goes away, refuses, and words which reach their note. */
class ComputerTranscriberTest {
  @get:Rule val folder = TemporaryFolder()
  private val root by lazy { folder.newFolder() }
  private val jobs by lazy { folder.newFolder() }
  private val kept by lazy { folder.newFolder() }
  private val cache by lazy { folder.newFolder() }
  private val server = TinyHttpServer()
  private val ledger get() = TranscriptionLedger(jobs, TranscriptionOwner("here", "tablet"))
  private var home: HomeComputer? = null
  private var there = true
  private val arrived = CopyOnWriteArrayList<HeardWords>()
  private val sent = AtomicInteger()
  private var answer: (Int) -> TinyHttpServer.Response = { words("Ciao a tutti.") }

  private fun words(text: String) = TinyHttpServer.Response(200,
    """{"text":"$text","language":"it","duration":1.0,"model_used":"cohere-transcribe-2","segments":[{"start":0.0,"end":0.9,"text":" $text","words":[]}]}""")

  @After fun stop() = server.close()

  private class Device(val store: NotebookStore, val queue: NotebookTranscriptions)

  /** The app as it is after a restart: the same files, and nothing in memory. */
  private fun device(): Device {
    val queue = NotebookTranscriptions(ledger, { TranscriptionPreferences(paired = home != null) }, { !it.locked && it.trashedAt == null })
    return Device(NotebookStore(root, queue), queue).also { it.store.catalog() }
  }

  private var closed = object : OpenNote {
    override fun isOpen(noteId: String) = false
    override suspend fun receive(noteId: String, recordingId: String, parts: List<RecordingPart>, version: RecordingVersion, wanted: () -> Boolean): NotebookSession.Reception? = null
  }

  /** The note on the screen, which can be too busy to listen. */
  private class Screen(val session: NotebookSession) : OpenNote {
    var free = true
    override fun isOpen(noteId: String) = noteId == session.noteId
    override suspend fun receive(noteId: String, recordingId: String, parts: List<RecordingPart>, version: RecordingVersion, wanted: () -> Boolean): NotebookSession.Reception? = when {
      !isOpen(noteId) -> null
      !free -> NotebookSession.Reception.LATER
      else -> session.receiveTranscript(recordingId, parts, version, wanted = wanted).let { if (session.flush()) it else NotebookSession.Reception.LATER }
    }
  }

  private fun transcriber(device: Device, open: OpenNote = closed) =
    ComputerTranscriber(device.store, device.queue, kept, cache, { home }, open, { "Voce $it" }, arrived::add, reachable = { there }, pollMs = 40)

  private fun answering() {
    home = HomeComputer(server.url(""), code = "segreto")
    server.respond { request ->
      when {
        request.path == "/health" -> TinyHttpServer.Response(200, """{"features":["server_chunks"],"instance":"a"}""")
        request.header("Authorization") != "Bearer segreto" -> TinyHttpServer.Response(401, "{}")
        request.path == "/v1/audio/transcriptions" -> answer(sent.incrementAndGet())
        request.method == "DELETE" -> TinyHttpServer.Response(200, "{}")
        else -> TinyHttpServer.Response(200, """{"state":"transcribing","fraction":0.5}""")
      }
    }
  }

  private fun Device.lesson(vararg sounds: String, id: String = newId()): NotebookDocument {
    val files = sounds.associate { sound -> folder.newFile().apply { writeText(sound) }.let { NotebookArchive.sha256(it) to it } }
    val parts = files.map { (sha, file) -> RecordingPart(asset = Asset(sha, file.length(), "audio/mp4"), durationMs = 1_000) }
    val note = store.save(NotebookDocument(info = NoteInfo(id = id), recordings = listOf(Recording(parts = parts))), files)
    store.requestTranscription(listOf(id))
    return note
  }

  private fun NotebookStore.versions(note: NotebookDocument) = load(note.info.id).recordings.single().versions

  @Test fun aRecordingComesBackWithItsWords() = runBlocking {
    answering()
    val device = device()
    answer = { words(if (it == 1) "Prima parte." else "Seconda parte.") }
    val note = device.lesson("uno", "due")
    val hears = transcriber(device)
    val seen = CopyOnWriteArrayList<ComputerState>()
    val watch = launch(Dispatchers.Default) { hears.state.collect(seen::add) }
    hears.run()
    watch.cancel()
    val saved = device.store.load(note.info.id).recordings.single()
    assertEquals("Prima parte.\n\nSeconda parte.", saved.versions.single().text)
    assertEquals("cohere-transcribe-2", saved.versions.single().model)
    assertEquals(saved.versions.single().id, saved.currentVersion)
    assertEquals(saved.parts.map { it.id }, saved.versions.single().anchors.map { it.audio.partId })
    assertEquals(listOf(HeardWords(note.info.id, saved.id, compare = false)), arrived)
    assertEquals(ComputerState.Idle, hears.state.value)
    assertTrue("$seen", seen.any { it is ComputerState.Working && it.hearing.recordingId == saved.id })
    assertTrue("nothing is left here", device.queue.waiting().isEmpty() && kept.list()!!.isEmpty() && cache.list()!!.isEmpty())
    val asked = server.requests.first { it.path == "/v1/audio/transcriptions" }
    assertTrue(String(asked.body).let { "uno" in it && "due" !in it && note.info.id !in it })
    hears.run()
    assertEquals("once", 2, sent.get())
  }

  @Test fun aComputerWhichIsOffIsNotAnError() = runBlocking {
    answering()
    val device = device()
    val note = device.lesson("uno")
    device.lesson("due")
    val hears = transcriber(device)
    // Something is left from another time: it is not an answer, and the recording does not stay stuck.
    File(kept, "${device.queue.waiting().first().key}.json").writeText("rotto")
    there = false
    hears.run()
    assertEquals(ComputerState.Away(2), hears.state.value)
    there = true
    answer = { there = false; TinyHttpServer.Response(500, "{}") }
    hears.run()
    assertEquals("both are still waiting", ComputerState.Away(2), hears.state.value)
    answer = { words("Ciao a tutti.") }
    assertTrue(device.queue.waiting().none { it.failed })
    there = true
    hears.run()
    assertEquals(ComputerState.Idle, hears.state.value)
    assertEquals("Ciao a tutti.", device.store.versions(note).single().text)
    // Nobody has ever linked one.
    home = null
    hears.run()
    assertEquals(ComputerState.Idle, hears.state.value)
  }

  @Test fun aCodeWhichIsNotAcceptedIsSaidAndNothingIsLost() = runBlocking {
    answering()
    home = home!!.copy(code = "altro")
    val device = device()
    val note = device.lesson("uno")
    val hears = transcriber(device)
    hears.run()
    assertEquals(ComputerState.Refused, hears.state.value)
    assertEquals(false, device.queue.waiting().single().failed)
    home = home!!.copy(code = "segreto")
    hears.run()
    assertEquals(1, device.store.versions(note).size)
  }

  @Test fun aRecordingWhichMakesTheComputerFallDoesNotStopTheOthers() = runBlocking {
    answering()
    val device = device()
    val broken = device.lesson("rotta")
    val good = device.lesson("buona")
    server.respond { request ->
      when {
        request.path == "/health" -> TinyHttpServer.Response(200, """{"features":[]}""")
        request.path != "/v1/audio/transcriptions" -> TinyHttpServer.Response(404, "{}")
        "rotta" in String(request.body) -> TinyHttpServer.Response(500, "{}").also { sent.incrementAndGet() }
        else -> words("Bene.")
      }
    }
    val hears = transcriber(device)
    hears.run()
    // The good one does not wait for it, and it is not sent again at once.
    assertEquals("Bene.", device.store.versions(good).single().text)
    assertEquals(1, sent.get())
    assertEquals(ComputerState.Away(1), hears.state.value)
    repeat(3) { hears.run() }
    assertEquals(ComputerTranscriber.MAX_LOSSES, sent.get())
    assertEquals(broken.info.id, device.queue.waiting().single { it.failed }.noteId)
    assertEquals(ComputerState.Idle, hears.state.value)
  }

  @Test fun aNoteWhichIsProtectedOrChangedInTheMeantimeTakesNothing() = runBlocking {
    answering()
    for (change in listOf<suspend (NotebookSession) -> Unit>(
      { it.changeLock(true) { true } },
      { it.trimRecordingPart(it.state.value.document.recordings.single().id, it.state.value.document.recordings.single().parts.single().id, 100, 800) },
      { it.removeRecording(it.state.value.document.recordings.single().id) },
      { ledger.update { queue -> queue.cancel(queue.jobs.keys) } },
    )) {
      val device = device()
      val note = device.lesson("uno${sent.get()}")
      val session = NotebookSession(device.store.load(note.info.id), device.store::save)
      val screen = Screen(session)
      answer = { runBlocking { change(session); session.flush() }; words("Troppo tardi.") }
      val hears = transcriber(device, screen)
      withTimeout(20_000) { hears.run() }
      assertTrue(session.state.value.document.recordings.all { it.versions.isEmpty() })
      assertTrue(device.store.load(note.info.id).recordings.all { it.versions.isEmpty() })
      assertTrue("nobody waits for it", device.queue.waiting().isEmpty())
      hears.run()
      assertTrue(kept.list()!!.isEmpty() && arrived.isEmpty())
    }
  }

  @Test fun anotherComputerDoesNotGetWhatWasBegunWithTheFirst() = runBlocking {
    answering()
    val device = device()
    val note = device.lesson("uno", "due")
    val first = server.url("")
    val other = TinyHttpServer()
    other.respond { if (it.path == "/health") TinyHttpServer.Response(200, """{"features":[]}""") else if (it.method == "POST") words("Dall'altro.") else TinyHttpServer.Response(200, "{}") }
    answer = { home = HomeComputer(other.url(""), code = "altro"); Thread.sleep(400); words("Dal primo.") }
    transcriber(device).run()
    assertEquals("only what was on its way", 1, server.requests.count { it.path == "/v1/audio/transcriptions" })
    assertTrue(other.requests.none { it.header("Authorization") == "Bearer segreto" })
    assertTrue(first != other.url(""))
    assertEquals("Dall'altro.\n\nDall'altro.", device.store.versions(note).single().text)
    other.close()
  }

  @Test fun wordsWhichCannotBeWrittenOnTheDiskAreNotAskedForTwice() = runBlocking {
    answering()
    val device = device()
    val note = device.lesson("uno")
    device.lesson("tre")
    // A file is where the folder should be: nothing can be written in it.
    val blocked = folder.newFile()
    val session = NotebookSession(device.store.load(note.info.id), device.store::save)
    val screen = Screen(session).also { it.free = false }
    val hears = ComputerTranscriber(device.store, device.queue, blocked, cache, { home }, screen, { "" }, arrived::add, reachable = { there }, pollMs = 40)
    hears.run()
    assertTrue(hears.holding)
    assertEquals("nothing else is heard until there is room", ComputerState.NoRoom, hears.state.value)
    assertEquals(1, sent.get())
    // With some room again they are on the disk, also before their note can take them.
    assertTrue(blocked.delete())
    hears.run()
    assertEquals(1, blocked.list()!!.size)
    assertEquals(ComputerState.Idle, hears.state.value)
    screen.free = true
    hears.run()
    assertEquals("and then the other one", 2, sent.get())
    assertEquals("Ciao a tutti.", session.state.value.document.recordings.single().versions.single().text)
    assertFalse(hears.holding)
    // And without room for the audio nothing is sent, and nothing is said to be broken.
    device.lesson("due")
    val full = ComputerTranscriber(device.store, device.queue, kept, folder.newFile(), { home }, closed, { "" }, arrived::add, reachable = { there }, pollMs = 40)
    full.run()
    assertEquals(ComputerState.NoRoom, full.state.value)
    assertEquals(2, sent.get())
    assertFalse(device.queue.waiting().single().failed)
  }

  @Test fun aRecordingWithoutWordsWaitsForWhoeverAsksAgain() = runBlocking {
    answering()
    answer = { TinyHttpServer.Response(200, """{"text":"","segments":[]}""") }
    val device = device()
    val note = device.lesson("silenzio")
    transcriber(device).run()
    assertTrue(device.queue.waiting().single().failed)
    assertTrue(device.store.versions(note).isEmpty() && arrived.isEmpty())
  }

  @Test fun whenTheAppIsClosedHalfwayItIsAskedForAgain() = runBlocking {
    answering()
    val first = device()
    val note = first.lesson("uno")
    answer = { Thread.sleep(3_000); words("Tardi.") }
    val work = launch(Dispatchers.Default) { transcriber(first).run() }
    withTimeout(5_000) { while (sent.get() == 0) delay(10) }
    work.cancel()
    work.join()
    assertTrue("the computer stops too", server.requests.any { it.method == "DELETE" })
    answer = { words("Eccomi.") }
    val second = device()
    transcriber(second).run()
    assertEquals("Eccomi.", second.store.versions(note).single().text)
  }

  @Test fun theNoteOnTheScreenTakesTheWordsItself() = runBlocking {
    answering()
    val device = device()
    val note = device.lesson("uno")
    val session = NotebookSession(device.store.load(note.info.id), device.store::save)
    val open = Screen(session).also { it.free = false }
    val hears = transcriber(device, open)
    hears.run()
    assertEquals("the words wait here", 1, kept.list()!!.size)
    assertTrue(arrived.isEmpty())
    // Also after a restart, and with the computer off: they are not asked for twice.
    there = false
    open.free = true
    val restarted = device()
    transcriber(restarted, open).run()
    assertEquals(1, sent.get())
    assertEquals("Ciao a tutti.", session.state.value.document.recordings.single().versions.single().text)
    assertEquals(session.state.value.document.recordings, device.store.load(note.info.id).recordings)
    assertTrue(restarted.queue.waiting().isEmpty() && kept.list()!!.isEmpty())
    assertEquals(1, arrived.size)
  }

  /** Lotto DD · The note was busy, somebody cancelled, and asked again: the same recording is not heard for another hour, and does not stay still either. */
  @Test fun wordsWhichWereWaitingAreTheAnswerToWhoAsksAgain() = runBlocking {
    answering()
    val device = device()
    val note = device.lesson("uno")
    val session = NotebookSession(device.store.load(note.info.id), device.store::save)
    val open = Screen(session).also { it.free = false }
    val hears = transcriber(device, open)
    hears.run()
    assertTrue(hears.holding && kept.list()!!.size == 1)
    val ids = listOf(note.info.id)
    val stopped = device.store.applyTranscription(device.store.reviewTranscription(ids) { true }, BatchAction.CANCEL) { true }
    device.store.applyTranscription(stopped, BatchAction.RESTART) { true }
    open.free = true
    hears.run()
    assertEquals("Ciao a tutti.", session.state.value.document.recordings.single().versions.single().text)
    assertEquals("heard once", 1, sent.get())
    assertTrue(device.queue.waiting().isEmpty() && kept.list()!!.isEmpty() && !hears.holding)
    assertEquals(1, arrived.size)
  }

  @Test fun whoCancelsAlsoStopsTheComputer() = runBlocking {
    answering()
    val device = device()
    val note = device.lesson("uno")
    answer = { Thread.sleep(2_500); words("Troppo tardi.") }
    val hears = transcriber(device)
    val work = launch(Dispatchers.Default) { hears.run() }
    withTimeout(5_000) { while (sent.get() == 0) delay(10) }
    ledger.update { it.cancel(it.jobs.keys) }
    withTimeout(2_000) { work.join() }
    assertTrue(server.requests.any { it.method == "DELETE" })
    assertTrue(device.store.versions(note).isEmpty() && device.queue.waiting().isEmpty())
  }

  /** D54 · Not only its words are not taken: nobody goes on listening to it. */
  @Test fun protectingTheNoteAlsoStopsTheComputer() = runBlocking {
    answering()
    val device = device()
    val note = device.lesson("uno")
    answer = { Thread.sleep(9_000); words("Troppo tardi.") }
    val work = launch(Dispatchers.Default) { transcriber(device).run() }
    withTimeout(5_000) { while (sent.get() == 0) delay(10) }
    device.store.save(device.store.load(note.info.id).let { it.copy(info = it.info.copy(locked = true)) })
    withTimeout(6_000) { work.join() }
    assertTrue(server.requests.any { it.method == "DELETE" })
    assertTrue(device.store.versions(note).isEmpty() && kept.list()!!.isEmpty())
  }

  @Test fun aNoteWhichHasBeenProtectedIsNotHeard() = runBlocking {
    answering()
    val device = device()
    val note = device.lesson("uno")
    device.store.save(device.store.load(note.info.id).let { it.copy(info = it.info.copy(locked = true)) }, emptyMap())
    transcriber(device).run()
    assertEquals(0, sent.get())
    assertTrue(device.queue.waiting().isEmpty())
  }

  @Test fun theComputerIsAskedBeforeItIsLinked() = runBlocking {
    answering()
    assertEquals(setOf("server_chunks"), ComputerTranscriber.check(server.url(""), "segreto"))
    assertThrows(Exception::class.java) { runBlocking { ComputerTranscriber.check(server.url(""), "altro") } }
    assertNull("nobody is there", ComputerTranscriber.check("http://127.0.0.1:1", "segreto"))
  }
}
