package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.PublicationStep.*
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.core.quaderno.voice.WaveDrafts
import dev.pampa.pampanotes.core.quaderno.voice.attachCapture
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Lotto AX · A real process, killed while a lesson is written, ended and recovered. */
class RecordingExitTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()

  @Test fun killedWhileTheNoteIsSaved() = killed("write", STAGED, recovered = COUNT)
  @Test fun killedBeforeTheVoiceEntersTheNote() = killed("finish", STAGED, recovered = COUNT - 1)
  @Test fun killedWhileTheVoiceEntersTheNote() = killed("finish", PREPARED, recovered = COUNT - 1)
  @Test fun killedWithTheVoiceJustInTheNote() = killed("finish", INSTALLED, recovered = COUNT - 1)
  @Test fun killedAgainWhileTheInkComesBack() {
    for (again in PublicationStep.entries) killed("finish", STAGED, recovered = COUNT - 1, again)
  }

  private fun killed(phase: String, cut: PublicationStep, recovered: Int, again: PublicationStep? = null) {
    val work = folder.newFolder()
    for (name in listOf("library", "noBackup", "voices")) work.resolve(name).mkdir()
    WaveDrafts(work.resolve("voices")).target("live").writeBytes(Lesson.wave)
    stop(work, phase, cut)
    if (again != null) stop(work, "recover", again)
    val store = NotebookStore(work.resolve("library"))
    val report = store.recoverInk(work.resolve("noBackup")) { true }
    assertEquals(0, report.interrupted)
    if (again == null) assertEquals(recovered, report.restoredStrokes)
    Lesson.voice(store, work)
    val note = store.load(Lesson.ID)
    assertEquals((1..COUNT).map(Lesson::stroke), note.pages.single().strokes)
    assertEquals(10_000L, note.recordings.single().parts.single().durationMs)
    assertNull(note.draft)
    assertTrue(work.resolve("noBackup").walk().none { it.isFile })
    assertEquals(InkRecoveryReport(), NotebookStore(work.resolve("library")).recoverInk(work.resolve("noBackup")) { true })
    assertEquals(note, NotebookStore(work.resolve("library")).load(Lesson.ID))
  }

  private fun stop(work: File, phase: String, cut: PublicationStep) {
    val classpath = listOf(Lesson::class.java, NotebookStore::class.java, InkPoints::class.java, Unit::class.java,
      Dispatchers::class.java, KSerializer::class.java, Json::class.java)
      .map { File(checkNotNull(it.protectionDomain?.codeSource?.location).toURI()).absolutePath }
      .distinct().joinToString(File.pathSeparator)
    val signal = work.resolve("ready").apply { delete() }
    val executable = if (File.separatorChar == '\\') "java.exe" else "java"
    val child = ProcessBuilder(File(System.getProperty("java.home"), "bin/$executable").absolutePath, "-Xms16m", "-Xmx64m",
      "-Djava.io.tmpdir=$work", "-Duser.home=$work", "-cp", classpath, Lesson::class.java.name, phase, cut.name).apply {
      directory(work)
      environment().keys.retainAll(setOf("LANG", "LC_ALL", "LC_CTYPE", "SystemRoot", "WINDIR", "TMP", "TEMP"))
      redirectErrorStream(true)
      redirectOutput(work.resolve("child.log"))
    }.start()
    try {
      child.outputStream.close()
      val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
      while (!signal.isFile) {
        check(System.nanoTime() - deadline < 0) { "No $phase at $cut: ${work.resolve("child.log").readText()}" }
        check(!child.waitFor(10, TimeUnit.MILLISECONDS)) { "Ended before $phase at $cut: ${work.resolve("child.log").readText()}" }
      }
    } finally {
      child.destroyForcibly()
      check(child.waitFor(10, TimeUnit.SECONDS))
    }
  }

  private object Lesson {
    const val ID = "lesson"
    /** Ten seconds of silence. */
    val wave: ByteArray = java.nio.ByteBuffer.allocate(44 + 320_000).order(java.nio.ByteOrder.LITTLE_ENDIAN)
      .put("RIFF".encodeToByteArray()).putInt(36).put("WAVEfmt ".encodeToByteArray()).putInt(16).putShort(1).putShort(1)
      .putInt(16_000).putInt(32_000).putShort(2).putShort(16).put("data".encodeToByteArray()).putInt(0).array()

    fun stroke(number: Int) = PenStroke(id = "s$number", audio = AudioAnchor("live", number * 10L, number * 10L + 5),
      points = InkPoints.Builder(2).apply { add(100f, number.toFloat(), 0, .5f); add(120f, number + 4f, 8, .75f) }.buildOwned())

    fun voice(store: NotebookStore, work: File) {
      for (id in store.catalog().recordingDrafts) {
        val drafts = WaveDrafts(work.resolve("voices"))
        val part = checkNotNull(drafts.inspect("live"))
        store.save(store.load(id).attachCapture(part), mapOf(part.asset.sha256 to drafts.target("live")))
      }
    }

    @JvmStatic fun main(args: Array<String>) {
      thread(isDaemon = true) { run(args[0], PublicationStep.valueOf(args[1])) }.join(40_000)
    }

    private fun run(phase: String, cut: PublicationStep) {
      val work = File("").absoluteFile
      val ready = work.resolve("ready")
      val store = NotebookStore(work.resolve("library"))
      val forever = CountDownLatch(1)
      var armed = phase == "recover"
      val stopped = CountDownLatch(1)
      store.observeInkPublication = { step ->
        if (armed && step == cut) {
          if (phase == "recover") check(ready.createNewFile()) else stopped.countDown()
          forever.await()
        }
      }
      store.recoverInk(work.resolve("noBackup")) { true }
      check(phase != "recover")
      val session = store.editSession(store.save(NotebookDocument(info = NoteInfo(id = ID))), { page, _ -> page }, {})
      fun add(number: Int) {
        val page = session.state.value.page
        session.edit(page.copy(strokes = StrokeAppend(page.strokes, stroke(number))))
      }
      check(session.reserveRecording(CaptureDraft(partId = "live")))
      check(runBlocking { session.flush() })
      if (phase == "finish") {
        add(1)
        check(runBlocking { session.flush() })
        armed = true
        val drafts = WaveDrafts(work.resolve("voices"))
        check(session.finishRecording("live", drafts.inspect("live"), drafts.target("live")))
      } else {
        armed = true
        add(1)
      }
      stopped.await()
      val written = CountDownLatch(1)
      var last = 0L
      store.observeInkCommit = { if (it > last) last = it; if (last > COUNT) written.countDown() }
      for (number in 2..COUNT) add(number)
      written.await()
      check(ready.createNewFile())
      forever.await()
    }
  }

  private companion object { const val COUNT = 60 }
}
