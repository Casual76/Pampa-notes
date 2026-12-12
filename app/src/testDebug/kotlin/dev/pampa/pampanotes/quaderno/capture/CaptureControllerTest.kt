package dev.pampa.pampanotes.quaderno.capture

import dev.antigravity.fluidengine.audio.FluidMicrophoneFailure
import dev.antigravity.fluidengine.audio.FluidPcmSource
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

  @Test fun ingressoPersoPoiRipresaFallitaConservaIlWav() = runBlocking {
    assertTrue(start())
    sent(ShortArray(320) { 9 }, 20)
    mic.failure = FluidMicrophoneFailure.Lost
    mic.send(ShortArray(0))
    assertTrue(await(MicPhase.PAUSED).interrupted)
    mic.allowed = false
    session.resume()
    assertRecoverable()
    assertEquals(2, mic.starts)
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
}
