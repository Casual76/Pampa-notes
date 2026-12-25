package dev.pampa.pampanotes.core.quaderno.transcription

import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.storage.NotebookTranscriptions
import dev.pampa.pampanotes.core.quaderno.storage.TranscriptionPreferences
import dev.pampa.pampanotes.core.testing.TinyHttpServer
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
    val queue = NotebookTranscriptions(ledger, { TranscriptionPreferences(paired = home != null) }, { !it.locked })
    return Device(NotebookStore(root, queue), queue).also { it.store.catalog() }
  }

  private var closed = object : OpenNote {
    override fun isOpen(noteId: String) = false
    override suspend fun receive(noteId: String, recordingId: String, parts: List<RecordingPart>, version: RecordingVersion): Boolean? = null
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
    there = false
    hears.run()
    assertEquals(ComputerState.Away(2), hears.state.value)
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
    transcriber(device).run()
    assertEquals(ComputerTranscriber.MAX_LOSSES, sent.get())
    assertEquals(broken.info.id, device.queue.waiting().single { it.failed }.noteId)
    assertEquals("Bene.", device.store.versions(good).single().text)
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
    val open = object : OpenNote {
      var free = false
      override fun isOpen(noteId: String) = noteId == session.noteId
      override suspend fun receive(noteId: String, recordingId: String, parts: List<RecordingPart>, version: RecordingVersion): Boolean? =
        if (!isOpen(noteId)) null else free && session.receiveTranscript(recordingId, parts, version) && session.flush()
    }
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
