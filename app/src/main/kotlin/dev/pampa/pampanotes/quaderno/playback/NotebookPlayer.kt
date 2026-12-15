package dev.pampa.pampanotes.quaderno.playback

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.RecordingPart
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class Playback(
  val partId: String? = null,
  val positionMs: Long = 0L,
  val durationMs: Long = 0L,
  val playing: Boolean = false,
  val loading: Boolean = false,
  val failed: Boolean = false,
  val speed: Float = 1f,
  val speedUnavailable: Boolean = false,
  val speedUnconfirmed: Boolean = false,
  val trimStartMs: Long = 0L,
  val trimEndMs: Long = durationMs,
)

internal class NotebookPlayer internal constructor(
  private val store: NotebookStore,
  private val cacheDir: () -> File,
  startWorker: () -> CoroutineDispatcher,
  private val io: CoroutineDispatcher,
  private val newTrack: () -> LocalTrack,
  shutdown: () -> Unit,
  private val route: ListeningRoute,
) : AutoCloseable {
  companion object {
    val SPEEDS = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)
  }

  constructor(context: Context, store: NotebookStore) : this(
    context.applicationContext ?: context, store, HandlerThread("Quaderno audio"),
  )

  private constructor(app: Context, store: NotebookStore, thread: HandlerThread) : this(
    store, { app.cacheDir }, {
      thread.start()
      Handler(thread.looper).asCoroutineDispatcher()
    }, Dispatchers.IO,
    ::AndroidTrack, { thread.quitSafely() }, AndroidListeningRoute(app),
  )

  private data class Source(
    val noteId: String, val parts: List<RecordingPart>, val index: Int, val missing: Set<String>,
  ) {
    val part get() = parts[index]
    val available get() = !part.needsReview && part.asset.sha256 !in missing
  }

  private val status = MutableStateFlow(Playback())
  val state: StateFlow<Playback> = status.asStateFlow()
  private var preferredSpeed = 1f
  private var selected: Source? = null
  private var active: Session? = null
  private val worker by lazy(startWorker)
  private lateinit var scope: CoroutineScope
  private val commands = Channel<() -> Unit>(Channel.UNLIMITED)
  private val loop = CoroutineScope(io).launch(start = CoroutineStart.LAZY) {
    try {
      withContext(worker) {
        scope = this
        try {
          for (command in commands) command()
        } finally {
          clear()
        }
      }
    } finally {
      shutdown()
    }
  }

  fun play(note: NotebookDocument, partId: String, positionMs: Long = 0L) {
    val queued = commands.trySend {
      for (recording in note.recordings) {
        val index = recording.parts.indexOfFirst { it.id == partId }
        if (index < 0) continue
        val source = Source(note.info.id, recording.parts, index, note.missingMedia)
        if (!source.available) return@trySend
        val current = active
        if (current != null && selected == source) {
          current.request(positionMs, true)
        } else {
          open(source, positionMs, true)
        }
        return@trySend
      }
      clear()
      status.value = Playback(partId, failed = true)
    }
    if (queued.isSuccess) loop.start()
  }

  fun seek(positionMs: Long) {
    command {
      val source = selected ?: return@command
      active?.request(positionMs) ?: open(source, positionMs, false)
    }
  }

  fun setSpeed(speed: Float) {
    if (speed !in SPEEDS) return
    command {
      if (selected == null) return@command
      preferredSpeed = speed
      updateSpeed()
    }
  }

  // While paused or seeking this is just a choice for the next start. All times stay in source ms.
  private fun updateSpeed() {
    val speed = active?.applySpeed() ?: preferredSpeed
    val unconfirmed = active?.speedUnconfirmed == true && state.value.playing
    status.value = state.value.copy(speed = speed, speedUnavailable = unconfirmed || speed != preferredSpeed,
      speedUnconfirmed = unconfirmed)
  }

  fun toggle() {
    command {
      val source = selected ?: return@command
      val current = active
      if (current == null) {
        val start = if (state.value.failed) state.value.positionMs else source.part.effectiveStartMs
        open(source, start, true)
      } else current.setPlaying(!current.playWhenReady)
    }
  }

  fun pause() {
    command { active?.setPlaying(false) }
  }

  fun stop() {
    command { clear() }
  }

  private fun command(action: () -> Unit) {
    if (loop.isActive) commands.trySend(action)
  }

  override fun close() {
    commands.close()
    if (!loop.isActive) loop.cancel()
  }

  private fun clear() {
    active?.release()
    selected = null
    status.value = Playback()
  }

  private fun open(source: Source, positionMs: Long, play: Boolean) {
    if (!source.available) {
      clear()
      status.value = Playback(source.part.id, failed = true, speed = preferredSpeed)
      return
    }
    active?.release()
    selected = source
    val part = source.part
    val minPos = part.effectiveStartMs
    val maxPos = part.trimEndMs ?: part.durationMs
    val clamped = if (part.isTrimmed) {
      positionMs.coerceIn(minPos, part.trimEndMs ?: Long.MAX_VALUE)
    } else positionMs.coerceAtLeast(0L)
    status.value = Playback(
      partId = part.id,
      positionMs = clamped,
      durationMs = part.durationMs,
      loading = true,
      speed = preferredSpeed,
      trimStartMs = minPos,
      trimEndMs = maxPos.coerceAtLeast(minPos),
    )
    val session = Session(source, play)
    active = session
    session.load()
  }

  private inner class Session(private val source: Source, var playWhenReady: Boolean) : LocalTrack.Listener {
    private var loading: Job? = null
    private var progress: Job? = null
    private lateinit var track: LocalTrack
    private var measuredDuration = 0L
    private var ready = false
    private var seeking: Long? = null

    private var lastKnownSpeed = 1f
    var speedUnconfirmed = false
      private set
    private var permission: AtomicBoolean? = null
    private val canPlay get() = permission?.get() == true

    private fun listen(play: Boolean) {
      if (play == (permission != null)) return
      if (play) {
        val granted = AtomicBoolean(true)
        check(route.acquire {
          // A seek callback can run before the queued pause. Revoke this acquisition immediately.
          granted.set(false)
          command { if (permission === granted) setPlaying(false) }
        })
        permission = granted
      } else {
        permission = null
        route.release()
      }
    }

    fun applySpeed(): Float {
      if (!state.value.playing || !canPlay || seeking != null) return preferredSpeed
      if (!speedUnconfirmed && lastKnownSpeed == 1f && preferredSpeed == 1f) return 1f
      // Some decoders reset their parameters on seek. Check again only after start.
      readSpeed()
      if (!speedUnconfirmed && lastKnownSpeed == preferredSpeed || !canPlay) return lastKnownSpeed
      try {
        track.speed = preferredSpeed
        speedUnconfirmed = true
      } catch (_: RuntimeException) {
        // A decoder may reject the rate, or accept a different one. Keep the track and read it back.
      }
      readSpeed()
      return lastKnownSpeed
    }

    private fun readSpeed() {
      val actual = try { track.speed } catch (_: RuntimeException) { return }
      if (actual.isFinite() && actual > 0f) {
        lastKnownSpeed = actual
        speedUnconfirmed = false
      }
    }

    fun load() {
      loading = scope.launch {
        guarded {
          listen(playWhenReady)
          withContext(io) {
            store.withAudio(cacheDir(), source.noteId, source.part.asset) { fd ->
              withContext(worker) {
                if (active === this@Session) {
                  track = newTrack()
                  track.prepare(fd, this@Session)
                }
              }
            }
          }
        }
      }
    }

    fun request(positionMs: Long, play: Boolean = playWhenReady) = guarded {
      listen(play)
      playWhenReady = play
      if (state.value.playing) {
        progress?.cancel()
        track.pause()
      }
      status.value = at(positionMs).copy(playing = false, loading = true)
      if (ready && seeking == null) seekTo(state.value.positionMs)
    }

    override fun prepared() = guarded {
      if (ready) return@guarded
      ready = true
      status.value = at(state.value.positionMs)
      val position = state.value.positionMs
      if (position == 0L) resumeIfRequested() else seekTo(position)
    }

    private fun seekTo(positionMs: Long) {
      seeking = positionMs
      track.seek(positionMs)
    }

    override fun sought() = guarded {
      val target = seeking ?: return@guarded
      seeking = null
      val latest = state.value.positionMs
      if (target != latest) seekTo(latest) else resumeIfRequested()
    }

    private fun resumeIfRequested() {
      status.value = state.value.copy(loading = false)
      setPlaying(playWhenReady)
    }

    fun setPlaying(play: Boolean) = guarded {
      listen(play)
      playWhenReady = play
      if (!ready || seeking != null || state.value.playing == play) return@guarded
      if (play) {
        if (!canPlay) return@guarded
        val (startBound, endBound) = bounds()
        if (source.part.isTrimmed && endBound > startBound && state.value.positionMs >= endBound) {
          request(startBound, play = true)
          return@guarded
        }
        track.start()
        status.value = state.value.copy(playing = true)
        updateSpeed()
        progress = scope.launch {
          while (true) {
            val pos = track.positionMs
            val (_, maxPos) = bounds()
            val delayMs = if (source.part.isTrimmed && maxPos - pos in 0L..1_000L) 60L else 150L
            delay(delayMs)
            guarded {
              val latest = track.positionMs
              val (_, endBound) = bounds()
              if (source.part.isTrimmed && endBound > 0L && latest >= endBound) {
                completed()
              } else {
                status.value = at(latest)
              }
            }
          }
        }
      } else {
        progress?.cancel()
        track.pause()
        status.value = at(track.positionMs).copy(playing = false)
      }
    }

    override fun completed() = guarded {
      if (!state.value.playing || !canPlay) return@guarded
      val next = if (source.index < source.parts.lastIndex) source.copy(index = source.index + 1) else null
      if (next != null && next.available) {
        open(next, next.part.effectiveStartMs, true)
      } else {
        val (_, maxPos) = bounds()
        val end = maxPos.takeIf { it > 0 } ?: maxOf(state.value.positionMs, track.positionMs)
        release()
        status.value = state.value.copy(positionMs = end, playing = false)
      }
    }

    override fun failed() {
      if (active !== this) return
      release()
      status.value = state.value.copy(playing = false, loading = false, failed = true)
    }

    private fun bounds(): Pair<Long, Long> {
      val duration = measuredDuration.takeIf { it > 0 } ?: source.part.durationMs
      if (duration <= 0L) {
        val minPos = source.part.effectiveStartMs
        val maxPos = source.part.trimEndMs ?: Int.MAX_VALUE.toLong()
        return minPos to maxPos.coerceAtLeast(minPos)
      }
      val minPos = source.part.effectiveStartMs.coerceIn(0L, duration)
      val maxPos = (source.part.trimEndMs ?: duration).coerceIn(minPos, duration)
      return minPos to maxPos
    }

    private fun at(positionMs: Long): Playback {
      if (!ready) {
        val minPos = source.part.effectiveStartMs
        val maxPos = (source.part.trimEndMs ?: source.part.durationMs).coerceAtLeast(minPos)
        val clamped = if (source.part.isTrimmed) {
          positionMs.coerceIn(minPos, source.part.trimEndMs ?: Long.MAX_VALUE)
        } else positionMs.coerceAtLeast(0L)
        return state.value.copy(positionMs = clamped, trimStartMs = minPos, trimEndMs = maxPos)
      }
      if (measuredDuration <= 0) measuredDuration = track.durationMs
      val duration = measuredDuration.takeIf { it > 0 } ?: source.part.durationMs
      val (minPos, maxPos) = bounds()
      return state.value.copy(
        positionMs = positionMs.coerceIn(minPos, maxPos),
        durationMs = duration,
        trimStartMs = minPos,
        trimEndMs = if (duration > 0L) maxPos else duration,
      )
    }

    private inline fun guarded(action: () -> Unit) {
      if (active !== this) return
      try {
        action()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        failed()
      }
    }

    fun release() {
      active = null
      listen(false)
      loading?.cancel()
      progress?.cancel()
      if (::track.isInitialized) track.close()
    }
  }
}
