package dev.pampa.pampanotes.quaderno.capture

import dev.antigravity.fluidengine.audio.FluidMicrophoneFailure
import dev.antigravity.fluidengine.audio.FluidPcmSource
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.timeline.ListeningIndex
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.core.quaderno.voice.WaveDrafts
import dev.pampa.pampanotes.core.quaderno.voice.attachCapture
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

internal class FakePcm : FluidPcmSource {
  override var onInterrupted: (() -> Unit)? = null
  @Volatile override var failure = FluidMicrophoneFailure.Unknown
  @Volatile var starts = 0
  @Volatile var stops = 0
  @Volatile var allowed = true
  @Volatile var rate = 0
  private val blocks = LinkedBlockingQueue<ShortArray>()

  fun send(samples: ShortArray) {
    blocks.add(samples)
  }

  override fun start(sampleRate: Int): Boolean {
    starts++
    rate = sampleRate
    return allowed
  }

  override fun read(frame: ShortArray): Int {
    val block = blocks.poll(80, TimeUnit.MILLISECONDS) ?: return 0
    if (block.isEmpty()) return -1
    block.copyInto(frame)
    return block.size
  }

  override fun stop() {
    stops++
  }
}

class CaptureControllerTest {
  @get:Rule val folder = TemporaryFolder()
  private val drafts by lazy { folder.newFolder("voice-drafts") }
  private val part = "part-1"
  private val target by lazy { File(drafts, "$part.wav") }
  private val mic = FakePcm()
  @Volatile private var free = 100L * 1024 * 1024
  @Volatile private var granted = true
  private val controller = CaptureController { free }
  private val session get() = checkNotNull(controller.session(part))

  private suspend fun start(
    file: File = target,
    request: (CaptureSession) -> Unit = { it.confirm {} },
  ) = controller.start(part, file, folder.root, { granted }, request) { mic }

  private suspend fun await(phase: MicPhase) = withTimeout(5_000) {
    controller.state.first { it.phase == phase }
  }

  private suspend fun sent(samples: ShortArray, total: Long) {
    mic.send(samples)
    withTimeout(5_000) {
      while (controller.elapsedMs() != total) delay(5)
    }
  }

  @After fun close() = runBlocking {
    controller.session(part)?.finish()
    withTimeout(5_000) { while (controller.session(part) != null) delay(5) }
  }

  @Test fun ilWavConservaAncheSilenziEBlocchiParzialiAttraversoDuePause() = runBlocking {
    val first = ShortArray(319) { if (it < 200) 0 else it.toShort() }
    val second = ShortArray(201) { (-it).toShort() }
    val third = ShortArray(128)
    assertTrue(start())
    assertEquals(16_000, mic.rate)
    sent(first, 19)
    session.pause()
    assertEquals(MicState(part, MicPhase.PAUSED, false, 19), await(MicPhase.PAUSED))
    controller.release(part)
    assertFalse(start())
    assertNull(controller.session("altra"))
    assertEquals(19L, controller.elapsedMs())
    session.resume()
    await(MicPhase.RECORDING)
    sent(second, 32)
    mic.onInterrupted!!.invoke()
    assertEquals(MicState(part, MicPhase.PAUSED, true, 32), await(MicPhase.PAUSED))
    session.resume()
    assertFalse(await(MicPhase.RECORDING).interrupted)
    sent(third, 40)
    session.finish()
    assertEquals(MicState(part, MicPhase.STOPPED, true, 40), await(MicPhase.STOPPED))
    assertEquals(3, mic.starts)
    assertEquals(mic.starts, mic.stops)
    assertEquals(40L, controller.elapsedMs())

    val bytes = target.readBytes()
    val wav = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    assertEquals("RIFF", String(bytes, 0, 4))
    assertEquals(bytes.size - 8, wav.getInt(4))
    assertEquals("WAVE", String(bytes, 8, 4))
    assertEquals(1, wav.getShort(20).toInt())
    assertEquals(1, wav.getShort(22).toInt())
    assertEquals(16_000, wav.getInt(24))
    assertEquals(16, wav.getShort(34).toInt())
    assertEquals(bytes.size - 44, wav.getInt(40))
    val pcm = ShortArray((bytes.size - 44) / 2)
    wav.position(44)
    wav.asShortBuffer().get(pcm)
    assertArrayEquals(first + second + third, pcm)
    assertEquals(listOf(target), drafts.listFiles()!!.toList())
    controller.release("altra")
    assertFalse(start())
    controller.release(part)
    assertEquals(MicState(), controller.state.value)
    assertEquals(0L, controller.elapsedMs())
    assertArrayEquals(bytes, target.readBytes())
  }

  @Test fun soloUnaRichiestaEIlMicrofonoAttendeLaConferma() = runBlocking {
    val pending = CompletableDeferred<CaptureSession>()
    val first = async { start { pending.complete(it) } }
    val requested = withTimeout(5_000) { pending.await() }
    assertSame(requested, controller.pending(requested.token))
    assertNull(controller.pending("vecchio"))
    assertFalse(start())
    assertEquals(MicPhase.STARTING, controller.state.value.phase)
    assertFalse(target.exists())
    assertEquals(0, mic.starts)
    requested.serviceLost()
    assertFalse(first.await())
    assertFalse(requested.confirm {})
    assertEquals(MicPhase.FAILED, controller.state.value.phase)
    assertFalse(target.exists())
    assertEquals(0, mic.starts)
  }

  @Test fun nienteSovrascrittureNemmenoSeLaBozzaCompareDuranteLavvio() = runBlocking {
    val other = folder.newFile("altro.wav")
    assertFalse(start(other))
    controller.release(part)
    assertFalse(start {
      target.writeText("audio precedente")
      it.confirm {}
    })
    controller.release(part)
    assertFalse(start())
    assertEquals("audio precedente", target.readText())
    assertEquals(0, mic.starts)
  }

  @Test fun spazioOPermessoInsufficientiImpedisconoAncheIlServizio() = runBlocking {
    var requests = 0
    granted = false
    assertFalse(start { requests++ })
    controller.release(part)
    granted = true
    free = 1L
    assertFalse(start { requests++ })
    assertFalse(target.exists())
    assertEquals(0, requests)
    assertEquals(0, mic.starts)
  }

  @Test fun spazioEsauritoChiudeEDichiaraRecuperabiliICampioniScritti() = runBlocking {
    assertTrue(start())
    sent(ShortArray(320) { 1 }, 20)
    free = 0L
    assertRecoverable()
  }

  @Test fun ilServizioPersoInPausaNonRiattivaIlMicrofono() = runBlocking {
    assertTrue(start())
    sent(ShortArray(320), 20)
    session.pause()
    await(MicPhase.PAUSED)
    val old = session
    old.serviceLost()
    old.resume()
    assertRecoverable()
    assertEquals(1, mic.starts)
  }

  /** «Riprendi» with the call still going on. Giving up would end the lesson, with the rest of it unrecorded. */
  @Test fun aResumeWithoutTheMicrophoneStaysPausedUntilItIsFree() = runBlocking {
    assertTrue(start())
    sent(ShortArray(320) { 9 }, 20)
    mic.failure = FluidMicrophoneFailure.Lost
    mic.send(ShortArray(0))
    assertTrue(await(MicPhase.PAUSED).interrupted)
    mic.allowed = false
    val seen = mutableListOf<MicState>()
    val watching = launch(Dispatchers.Unconfined) { controller.state.collect { seen += it } }
    repeat(3) { turn ->
      withTimeout(5_000) { while (mic.starts < turn + 2 || !controller.state.value.busy) { session.resume(); delay(20) } }
    }
    assertEquals(MicState(part, MicPhase.PAUSED, true, 20, busy = true), controller.state.value)
    mic.allowed = true
    withTimeout(5_000) { while (controller.state.value.phase != MicPhase.RECORDING) { session.resume(); delay(20) } }
    watching.cancel()
    assertTrue("$seen", seen.dropLast(1).none { it.phase == MicPhase.RECORDING })
    assertFalse(controller.state.value.busy)
    sent(ShortArray(160) { 7 }, 30)
    session.finish()
    assertEquals(MicState(part, MicPhase.STOPPED, true, 30), await(MicPhase.STOPPED))
    val voice = target.readBytes().drop(44).toByteArray()
    val samples = ByteBuffer.wrap(voice).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    assertEquals(List(320) { 9.toShort() } + List(160) { 7.toShort() }, List(samples.remaining()) { samples.get() })
  }

  @Test fun aLessonEndedWithoutTheMicrophoneKeepsItsVoice() = runBlocking {
    assertTrue(start())
    sent(ShortArray(320) { 9 }, 20)
    session.pause(); await(MicPhase.PAUSED)
    mic.allowed = false
    session.resume()
    withTimeout(5_000) { while (!controller.state.value.busy) delay(5) }
    session.finish()
    assertEquals(MicState(part, MicPhase.STOPPED, true, 20), await(MicPhase.STOPPED))
    assertEquals(684L, target.length())
  }

  /** «Termina» before the busy microphone has answered to «Riprendi». */
  @Test fun aLessonEndedWhileTheMicrophoneIsRefusedIsNotInterrupted() = runBlocking {
    val slow = object : FluidPcmSource by mic {
      override fun start(sampleRate: Int) = mic.start(sampleRate).also { if (!it) session.finish() }
    }
    assertTrue(controller.start(part, target, folder.root, { true }, { it.confirm {} }) { slow })
    sent(ShortArray(320) { 9 }, 20)
    session.pause(); await(MicPhase.PAUSED)
    mic.allowed = false
    session.resume()
    val end = withTimeout(5_000) { controller.state.first { it.phase == MicPhase.STOPPED || it.phase == MicPhase.FAILED } }
    assertEquals(MicState(part, MicPhase.STOPPED, true, 20), end)
    assertEquals(684L, target.length())
  }

  /** No tap on «Riprendi» is lost, however close to the refusal of the one before. */
  @Test fun everyResumeAsksForTheMicrophoneAgain() = runBlocking {
    assertTrue(start())
    sent(ShortArray(320) { 9 }, 20)
    session.pause(); await(MicPhase.PAUSED)
    mic.allowed = false
    repeat(60) { turn ->
      session.resume()
      assertNotNull("tap $turn", withTimeoutOrNull(500) { while (mic.starts < turn + 2) delay(1); true })
      delay(20)
    }
  }

  @Test fun aMicrophoneWhichDoesNotOpenAtTheBeginningBeginsNothing() = runBlocking {
    mic.allowed = false
    assertFalse(start())
    assertEquals(MicState(part, MicPhase.FAILED), await(MicPhase.FAILED))
    assertNull(WaveDrafts(drafts).inspect(part))
    assertTrue(Thread.getAllStackTraces().keys.none { it.name == "FluidAudioRecorder" })
    controller.release(part)
    assertTrue(target.delete())
    mic.allowed = true
    assertTrue(start())
  }

  @Test fun erroreDiLetturaNonButtaLaBozza() = runBlocking {
    assertTrue(start())
    sent(ShortArray(320), 20)
    mic.send(ShortArray(0))
    assertRecoverable()
  }

  private suspend fun assertRecoverable() {
    assertEquals(MicState(part, MicPhase.FAILED, true, 20L), await(MicPhase.FAILED))
    assertEquals(684L, target.length())
    assertEquals(640, ByteBuffer.wrap(target.readBytes()).order(ByteOrder.LITTLE_ENDIAN).getInt(40))
    assertEquals(listOf(target), drafts.listFiles()!!.toList())
  }

  @Test fun sampleClockMatchesWordsAndInkOnBothSidesOfAPauseAfterReopening() = runBlocking {
    val full = System.getenv("PAMPA_QUADERNO_STRESS") == "1"
    val count = if (full) 180_000 else 100
    val markers = listOf(1, count / 2, count - 1)
    val quiet = ShortArray(320)
    val points = mutableListOf<Long>()
    val sample = ShortArray(320) { if (it == 0) 12_345 else 0 }
    free = 2L shl 30
    assertTrue(start())
    var sent = 0
    for (marker in markers + count) {
      repeat(marker - sent) { mic.send(if (sent in markers) sample else quiet); sent++ }
      withTimeout(60_000L) { while (controller.elapsedMs() != marker * 20L) delay(2) }
      if (marker in markers) points.add(controller.elapsedMs())
      if (marker == count / 2) {
        session.pause()
        assertEquals(marker * 20L, await(MicPhase.PAUSED).durationMs)
        delay(100)
        assertEquals(marker * 20L, controller.elapsedMs())
        session.resume()
        await(MicPhase.RECORDING)
      }
    }
    session.finish()
    assertEquals(count * 20L, await(MicPhase.STOPPED).durationMs)
    val restored = requireNotNull(WaveDrafts(drafts).inspect(part))
    assertEquals(count * 20L, restored.durationMs)
    assertEquals(44L + count * 640L, target.length())
    val times = points.map { AudioAnchor(part, it) }
    val page = NotePage(text = PageText("abc", anchors = times.mapIndexed { i, at -> TextAnchor(i, i + 1, at) }),
      strokes = times.mapIndexed { i, at ->
        PenStroke(points = InkPoints.Builder().apply { add(100f + i * 30f, 450f, 0) }.build(), audio = at)
      })
    val document = NotebookDocument(pages = listOf(page),
      draft = CaptureDraft(partId = part, bookmarks = times.map { Bookmark(label = "Cue", audio = it) })).attachCapture(restored)
    val library = folder.newFolder()
    val note = NotebookStore(library).save(document, mapOf(restored.asset.sha256 to target))
    val reopened = NotebookStore(library).load(note.info.id)
    assertEquals(times, reopened.recordings.single().bookmarks.map { it.audio })
    val index = ListeningIndex(reopened)
    java.io.RandomAccessFile(target, "r").use { wav ->
      times.forEachIndexed { i, at ->
        assertEquals(at, index.hit(page.id, 100f + i * 30f, 450f, 1f).single())
        assertEquals(at, index.hit(page.id, 50f, 50f, 1f, i).single())
        assertEquals(at, index.at(part, at.startMs)?.anchor)
        wav.seek(44L + 32L * at.startMs)
        assertEquals(12_345, java.lang.Short.reverseBytes(wav.readShort()).toInt())
      }
    }
    if (full) println("PCM blocks=$count bytes=" + target.length() + " anchors=" + points)
  }
}
