package dev.pampa.pampanotes.quaderno.capture

import dev.antigravity.fluidengine.audio.FluidAudioRecorder
import dev.antigravity.fluidengine.audio.FluidMicrophoneConfig
import dev.antigravity.fluidengine.audio.FluidMicrophoneFailure
import dev.antigravity.fluidengine.audio.FluidPcmSource
import dev.antigravity.fluidengine.audio.FluidRecorderConfig
import dev.antigravity.fluidengine.audio.FluidRecorderStatus
import dev.antigravity.fluidengine.audio.FluidRecordingFormat
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import java.io.File
import java.util.UUID
import java.util.concurrent.Semaphore
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal const val SAMPLE_RATE = 16_000
private const val RESERVE = 8L * 1024 * 1024
private const val MARGIN = 4L * 1024 * 1024
/** What has to be free for a voice of so many [bytes] to go from its draft into the note, where it is written twice. */
internal fun roomToKeep(bytes: Long) = bytes * 2 + MARGIN
private const val FOREGROUND_TIMEOUT = 3_000L

internal class CaptureController(
  private val settle: Long = Interruption.SETTLE,
  private val available: (File) -> Long = { it.usableSpace },
) {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val mutable = MutableStateFlow(MicState())
  val state = mutable.asStateFlow()
  @Volatile private var current: CaptureSession? = null

  suspend fun start(
    partId: String,
    target: File,
    filesDir: File,
    permitted: () -> Boolean,
    request: (CaptureSession) -> Unit,
    phone: PhoneAudio? = null,
    microphone: (FluidMicrophoneConfig) -> FluidPcmSource,
  ): Boolean {
    currentCoroutineContext().ensureActive()
    val session = synchronized(this) {
      if (mutable.value.phase != MicPhase.IDLE || !NotebookDocument.validId(partId)) return false
      val session = CaptureSession(partId, mutable, Interruption(phone, settle))
      current = session
      mutable.value = MicState(partId, MicPhase.STARTING)
      session
    }
    scope.launch {
      val result = session.record(filesDir, target, available, permitted, request, microphone)
      synchronized(this@CaptureController) {
        current = null
        mutable.value = result
      }
      session.started.complete(false)
    }
    return try {
      session.started.await()
    } catch (cancelled: CancellationException) {
      session.finish()
      throw cancelled
    }
  }

  fun session(partId: String) = current?.takeIf { it.partId == partId }
  fun pending(token: String) = current?.takeIf { it.token == token && it.awaitingForeground }

  fun elapsedMs(): Long = current?.elapsedMs() ?: state.value.durationMs

  /**
   * How long the voice can still grow in [directory] and enter its note in the end: every minute takes the room of three. The recording itself goes on
   * for longer, until [RESERVE], and then waits in its draft. Less than zero: what is written already would have to wait.
   */
  fun minutesLeft(directory: File): Long {
    val free = available(directory)
    val written = elapsedMs() * SAMPLE_RATE * 2 / 1_000
    if (free < roomToKeep(written)) return -1L
    return minOf(free - RESERVE, (free - roomToKeep(written)) / 3).coerceAtLeast(0L) / (SAMPLE_RATE * 2 * 60)
  }

  @Synchronized fun release(partId: String) {
    val state = mutable.value
    if (state.partId == partId && (state.phase == MicPhase.STOPPED || state.phase == MicPhase.FAILED)) {
      mutable.value = MicState()
    }
  }
}

internal class CaptureSession(
  val partId: String,
  private val state: MutableStateFlow<MicState>,
  private val interruption: Interruption,
) {
  private enum class Command { PAUSE, RESUME, GO_ON, FINISH, STATUS }

  val token = UUID.randomUUID().toString()
  val started = CompletableDeferred<Boolean>()
  private val foreground = CompletableDeferred<(suspend (MicState) -> Unit)?>()
  val awaitingForeground get() = !foreground.isCompleted
  private val commands = Channel<Command>(Channel.UNLIMITED)
  @Volatile private var lost = false
  @Volatile private var finishing = false
  @Volatile private var samples = 0L
  private var wasInterrupted = false
  /** «Riprendi» while a call or another app still has the microphone. */
  @Volatile private var refused = false

  fun confirm(update: suspend (MicState) -> Unit) = foreground.complete(update)

  fun serviceLost() {
    lost = true
    finish()
  }

  fun pause() {
    commands.trySend(Command.PAUSE)
  }

  fun resume() {
    commands.trySend(Command.RESUME)
  }

  fun finish() {
    finishing = true
    foreground.complete(null)
    commands.trySend(Command.FINISH)
  }

  fun elapsedMs() = samples * 1000L / SAMPLE_RATE

  private inner class SampleCounter(private val source: FluidPcmSource) : FluidPcmSource by source {
    private val released = Semaphore(1)
    private var begun = false
    override val failure get() = if (refused) FluidMicrophoneFailure.Busy else source.failure
    override var onInterrupted: (() -> Unit)?
      get() = source.onInterrupted
      set(value) {
        source.onInterrupted = value?.let { pause -> { interruption.arrived(); pause() } }
      }

    override fun start(sampleRate: Int): Boolean {
      released.acquireUninterruptibly()
      val opened = try {
        !finishing && source.start(sampleRate)
      } catch (_: Exception) {
        runCatching { source.stop() }
        false
      }
      // The engine cannot go on after a microphone which does not open. The lesson stays paused instead, as after a call.
      // «Termina» meanwhile finds it paused too, and the lesson ends as it should.
      refused = !opened && begun
      begun = begun || opened
      if (!opened && !refused) released.release()
      return opened || refused
    }

    override fun read(frame: ShortArray): Int {
      val count = try {
        if (refused) -1 else source.read(frame)
      } catch (_: Exception) {
        -1
      }
      if (count > 0) samples += count
      if (count < 0) interruption.arrived()
      return count
    }

    override fun stop() {
      runCatching { source.stop() }
      released.release()
    }
  }

  suspend fun record(
    filesDir: File,
    target: File,
    available: (File) -> Long,
    permitted: () -> Boolean,
    request: (CaptureSession) -> Unit,
    microphone: (FluidMicrophoneConfig) -> FluidPcmSource,
  ): MicState {
    val directory = File(filesDir, "voice-drafts")
    fun canWrite() = available(directory) > RESERVE && samples * 2L < Int.MAX_VALUE - RESERVE
    var engine: FluidAudioRecorder? = null
    val finished = try {
      check(target == File(directory, "$partId.wav") && directory.isDirectory)
      check(directory.canonicalFile == File(filesDir.canonicalFile, "voice-drafts"))
      check(!target.exists() && !finishing && permitted() && canWrite())
      request(this)
      val update = withTimeoutOrNull(FOREGROUND_TIMEOUT) { foreground.await() }
      check(update != null && !finishing && permitted() && canWrite())
      val config = FluidRecorderConfig(
        sampleRate = SAMPLE_RATE, format = FluidRecordingFormat.Wav, trimSilence = false, saveEnvelope = false,
      )
      val recorder = FluidAudioRecorder(SampleCounter(microphone(config.microphone)), config)
      engine = recorder
      check(!finishing && target.createNewFile())
      check(recorder.start(ProtectedDraft(target)))
      capture(recorder, update, permitted, ::canWrite)
      val last = recorder.status.value
      if (last is FluidRecorderStatus.Paused && last.interrupted) wasInterrupted = true
      last !is FluidRecorderStatus.Failed
    } catch (_: Exception) {
      false
    }

    foreground.complete(null)
    commands.close()
    val stopping = MicState(partId, MicPhase.STOPPING, wasInterrupted || lost, elapsedMs())
    state.value = stopping
    val result = runCatching { engine?.stop() }.getOrNull()
    // From R39 a voice without its last moments is handed over too: it is kept, but not as if nothing had happened.
    val success = finished && !lost && result != null && result.complete && result.durationMillis > 0
    val terminal = stopping.copy(
      phase = if (success) MicPhase.STOPPED else MicPhase.FAILED,
      interrupted = wasInterrupted || lost || (!success && samples > 0),
      durationMs = result?.durationMillis ?: elapsedMs(),
    )
    runCatching { foreground.await()?.invoke(terminal) }
    return terminal
  }

  private suspend fun capture(
    recorder: FluidAudioRecorder,
    update: suspend (MicState) -> Unit,
    permitted: () -> Boolean,
    canWrite: () -> Boolean,
  ) = coroutineScope {
    val observer = launch { recorder.status.collect { commands.trySend(Command.STATUS) } }
    val monitor = launch {
      while (isActive) {
        delay(1_000L)
        commands.send(Command.STATUS)
      }
    }
    try {
      while (true) {
        check(!lost && canWrite() && permitted())
        val status = recorder.status.value
        val paused = status as? FluidRecorderStatus.Paused
        check(paused != null || status is FluidRecorderStatus.Recording)
        val busy = refused
        val phase = if (paused != null || busy) MicPhase.PAUSED else MicPhase.RECORDING
        val interrupted = busy || paused?.interrupted == true
        wasInterrupted = wasInterrupted || interrupted
        val goOn = interruption.look(interrupted)
        val told = interrupted && !interruption.held
        val next = MicState(partId, phase, told, elapsedMs(), busy && told, interruption.waiting,
          if (phase == MicPhase.RECORDING) interruption.awayMs else 0L)
        if (state.value != next.copy(durationMs = state.value.durationMs)) {
          state.value = next
          try {
            update(next)
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (_: Exception) {
            // A notification which is not updated is not a reason to stop listening.
          }
          started.complete(true)
        }
        // In the queue: a «Pausa» or a «Termina» which is already there comes first.
        if (goOn) commands.trySend(Command.GO_ON)
        when (commands.receive()) {
          Command.FINISH -> break
          Command.PAUSE -> {
            // Even if the phone was faster.
            interruption.pausedByHand()
            if (paused == null) recorder.pause()
          }
          // Not [paused]: a refused microphone may have been seen while the engine was still giving up.
          Command.RESUME -> if (recorder.status.value is FluidRecorderStatus.Paused && !finishing) {
            interruption.resumedByHand()
            check(permitted() && canWrite() && recorder.resume())
          }
          Command.GO_ON -> if (recorder.status.value is FluidRecorderStatus.Paused && !interruption.held && !finishing) {
            check(permitted() && canWrite() && recorder.resume())
          }
          Command.STATUS -> Unit
        }
      }
    } finally {
      interruption.leave()
      monitor.cancel()
      observer.cancel()
    }
  }

  private class ProtectedDraft(file: File) : File(file.path) {
    override fun delete() = false
  }
}
