package dev.pampa.pampanotes.quaderno.playback

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import dev.pampa.pampanotes.core.playback.SilenceSkipper
import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.RecordingPart
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.timeline.ListeningIndex
import dev.pampa.pampanotes.core.quaderno.timeline.WritingMoment
import dev.pampa.pampanotes.core.quaderno.timeline.silences
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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

/** When the voice stops by itself, for whoever falls asleep listening. */
internal sealed interface Rest {
  data object Never : Rest
  /** [at] is in the time of [now]. */
  data class Later(val minutes: Int, val at: Long) : Rest {
    fun minutesLeft(): Int = ((at - now() + 59_999L) / 60_000L).coerceIn(1L, minutes.toLong()).toInt()
  }
  data object AfterThisPart : Rest

  companion object { fun now() = System.nanoTime() / 1_000_000 }
}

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
  val followFromMs: Long = 0L,
  /** Silent for a call or another sound: it goes on by itself when they end. */
  val waiting: Boolean = false,
  /** The person asked to hear it, and has not stopped it since: also while it loads or waits. */
  val wanted: Boolean = false,
  /** Its long silences are known, and can be passed over. */
  val silences: Boolean = false,
  /** Another part comes after this one by itself. */
  val followed: Boolean = false,
  /** How long the last silence which was passed over is, until [positionMs] is a few seconds after it. */
  val skippedMs: Long = 0L,
  val rest: Rest = Rest.Never,
  /** A cut which is being tried: nobody is listening to the lesson. */
  val preview: Boolean = false,
  /** The note it was asked from: the same part can be in a copy of it. */
  val noteId: String? = null,
) {
  /** It sounds, or it will in a moment without asking anybody. */
  val going get() = playing || wanted && !waiting

  /** During the lead, keep the page the reader chose in view. */
  fun moment(timeline: ListeningIndex): WritingMoment? {
    if (failed || loading || partId == null || positionMs < followFromMs) return null
    if (trimEndMs > 0L && followFromMs >= trimEndMs) return null
    return timeline.at(partId, positionMs)
  }
}

/** Resolve the original source time again after preparation. A decoder can report
 * a shorter part than the stored metadata. The end of a trim is exclusive. */
private data class Cue(val pointMs: Long, val leadSeconds: Int?)

private fun Playback.forCue(cue: Cue?): Playback {
  if (cue == null) return copy(followFromMs = 0L)
  val end = if (trimEndMs > 0) trimEndMs else Long.MAX_VALUE
  val target = cue.pointMs.coerceIn(trimStartMs, end)
  val first = ListeningLead.startMs(target, cue.leadSeconds ?: 0)
  return copy(
    positionMs = first.coerceIn(trimStartMs, (end - 1L).coerceAtLeast(trimStartMs)),
    followFromMs = if (cue.leadSeconds == null) 0L else target,
  )
}

internal class NotebookPlayer internal constructor(
  private val store: NotebookStore,
  private val cacheDir: () -> File,
  startWorker: () -> CoroutineDispatcher,
  private val io: CoroutineDispatcher,
  private val newTrack: () -> LocalTrack,
  shutdown: () -> Unit,
  private val route: ListeningRoute,
  /** How fast it was heard the last time, also before the app was closed. */
  private val usualSpeed: () -> Float = { 1f },
  private val keepSpeed: (Float) -> Unit = {},
  private val leadSeconds: () -> Int = { ListeningLead.DEFAULT_SECONDS },
  private val monotonicMs: () -> Long = { System.nanoTime() / 1_000_000 },
) : AutoCloseable {
  companion object {
    val SPEEDS = listOf(0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f)
    /** How long it is said that a silence has been passed over. */
    private const val SAID_MS = 3_000L
    /** To go on by less than this, near the end of a silence, would only be a stumble. */
    private const val WORTH_MS = 3_000L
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
    { ListeningLead(app).speed }, { ListeningLead(app).speed = it },
    { ListeningLead(app).seconds }, SystemClock::elapsedRealtime,
  )

  private data class Source(
    val noteId: String, val parts: List<RecordingPart>, val index: Int, val missing: Set<String>,
  ) {
    val part get() = parts[index]
    val available get() = !part.needsReview && part.asset.sha256 !in missing
    val next: Source? get() = parts.getOrNull(index + 1)?.let { copy(index = index + 1) }?.takeIf { it.available }
  }

  private val status = MutableStateFlow(Playback())
  val state: StateFlow<Playback> = status.asStateFlow()
  /**
   * Asked where a command to play is given, before anything can sound. A note which is covered says no; one which may be
   * heard behind another app gets ready for it here, while the app is certainly in front.
   */
  var permit: () -> Boolean = { true }
  /** How many times the sound was taken away for good: headphones pulled out, another player. */
  private val taken = AtomicInteger()
  /** [taken] when the last command to play was given. What was asked before the headphones went out is no longer wanted. */
  private var wish = 0
  private var preferredSpeed = 1f
  /** Whoever tries a cut listens to where it falls: the usual speed is for studying, and there it can neither be seen nor changed. */
  private val wantedSpeed get() = if (state.value.preview) 1f else preferredSpeed
  /** Whether nobody has to listen to the long silences. */
  @Volatile var passSilences = false
  /** Where nobody speaks in each part of the recording which is heard, as its words were when it began. */
  private var silences: Map<String, List<SilenceSkipper.Gap>> = emptyMap()
  /** What [silences] was made of. A version never changes: another one takes its place. */
  private var silencesOf: Pair<List<RecordingPart>, List<String>>? = null
  /** One for each part, since somebody asked to hear it: the silence which was chosen then is no longer chosen now. */
  private var skippers: Map<String, SilenceSkipper> = emptyMap()
  /** The point which was chosen, until it is heard: before it there can be a few seconds of lead, or the end of a silence. */
  private var chosen = -1L
  /** Monotonic instant when playback paused without a subsequent seek; null while playing or previewing. */
  private var pausedAtMs: Long? = null
  private var resting: Job? = null
  private var selected: Source? = null
  private var active: Session? = null
  private val worker by lazy(startWorker)
  private lateinit var scope: CoroutineScope
  private val commands = Channel<() -> Unit>(Channel.UNLIMITED)
  private val loop = CoroutineScope(io).launch(start = CoroutineStart.LAZY) {
    try {
      withContext(worker) {
        scope = this
        preferredSpeed = usualSpeed()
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

  /** The part of which a cut is being tried, from when it is asked until something else is. */
  val previewing: String? get() = trying?.partId
  private class Try(val partId: String)
  @Volatile private var trying: Try? = null

  fun play(note: NotebookDocument, partId: String, positionMs: Long = 0L, preview: Boolean = false) =
    playFrom(note, partId, positionMs, null, preview)

  fun playLinked(note: NotebookDocument, anchor: AudioAnchor, leadSeconds: Int) =
    playFrom(note, anchor.partId, anchor.startMs, leadSeconds)

  private fun playFrom(note: NotebookDocument, partId: String, positionMs: Long, leadSeconds: Int?, preview: Boolean = false) {
    if (!permit()) return
    val attempt = if (preview) Try(partId) else null
    trying = attempt
    val asked = taken.get()
    val queued = commands.trySend {
      wish = asked
      for (recording in note.recordings) {
        val index = recording.parts.indexOfFirst { it.id == partId }
        if (index < 0) continue
        val source = Source(note.info.id, recording.parts, index, note.missingMedia)
        if (!source.available) {
          // What was heard before goes on: it is not a try.
          if (trying === attempt) trying = null
          return@trySend
        }
        // Whoever tries a cut listens to what is there.
        if (attempt == null) {
          val made = recording.parts to recording.versions.map { it.id }
          if (silencesOf != made) {
            silences = recording.silences()
            silencesOf = made
          }
          skippers = silences.mapValues { SilenceSkipper(it.value) }
        }
        // Whoever goes to a point which is silent wants to hear it. The beginning is not chosen.
        chosen = if (positionMs > source.part.effectiveStartMs) positionMs else -1L
        pausedAtMs = null
        // «At the end of this part» was said of another one.
        if (selected?.part?.id != partId && state.value.rest == Rest.AfterThisPart) status.value = state.value.copy(rest = Rest.Never)
        val cue = if (leadSeconds != null || source.part.isTrimmed) Cue(positionMs, leadSeconds) else null
        val current = active
        if (current != null && selected == source) {
          if (state.value.waiting) current.askAgain()
          current.request(positionMs, true, cue, preview)
        } else {
          val same = current?.handOver()
          open(source, positionMs, true, cue, same, preview)
          if (same?.mine == false) active?.askAgain()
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
      chosen = positionMs
      pausedAtMs = null
      active?.request(positionMs) ?: open(source, positionMs, false, preview = state.value.preview)
    }
  }

  fun setSpeed(speed: Float) {
    if (speed !in SPEEDS) return
    command {
      if (selected == null) return@command
      preferredSpeed = speed
      keepSpeed(speed)
      updateSpeed()
    }
  }

  /**
   * After [minutes], or at the end of this part when it is zero. Null: it goes on. The minutes are for whoever falls asleep: they
   * count also when another recording is chosen in the meantime.
   */
  fun restAfter(minutes: Int?) = command {
    if (selected == null) return@command
    resting?.cancel()
    status.value = state.value.copy(rest = when (minutes) {
      null -> Rest.Never
      // After the last one it stops all the same.
      0 -> if (state.value.followed) Rest.AfterThisPart else Rest.Never
      else -> Rest.Later(minutes, Rest.now() + minutes * 60_000L)
    })
    if (minutes != null && minutes > 0) resting = scope.launch {
      delay(minutes * 60_000L)
      status.value = state.value.copy(rest = Rest.Never)
      active?.setPlaying(false)
    }
  }

  // While paused or seeking this is just a choice for the next start. All times stay in source ms.
  private fun updateSpeed() {
    val speed = active?.applySpeed() ?: wantedSpeed
    val unconfirmed = active?.speedUnconfirmed == true && state.value.playing
    status.value = state.value.copy(speed = speed, speedUnavailable = unconfirmed || speed != wantedSpeed,
      speedUnconfirmed = unconfirmed)
  }

  /** «Pausa» and «Riproduci» are two commands. With one, a pause which arrives late would start the voice again. */
  fun resume() {
    if (!permit()) return
    val asked = taken.get()
    command {
      wish = asked
      goOn()
    }
  }

  private fun goOn() {
    val source = selected ?: return
    val current = active
    if (current == null) {
      val start = if (state.value.failed) state.value.positionMs else source.part.effectiveStartMs
      open(source, start, true, preview = state.value.preview)
    } else {
      if (state.value.waiting) current.askAgain()
      current.goOn()
    }
  }

  fun pause() {
    command { active?.setPlaying(false) }
  }

  fun stop() {
    trying = null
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
    resting?.cancel()
    silences = emptyMap()
    silencesOf = null
    skippers = emptyMap()
    chosen = -1L
    pausedAtMs = null
    status.value = Playback()
  }

  private fun open(source: Source, positionMs: Long, play: Boolean, cue: Cue? = null, turn: Turn? = null, preview: Boolean = false) {
    if (!source.available) {
      clear()
      if (turn != null) route.release()
      status.value = Playback(source.part.id, failed = true, speed = preferredSpeed)
      return
    }
    active?.release()
    pausedAtMs = null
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
      speed = if (preview) 1f else preferredSpeed,
      trimStartMs = minPos,
      trimEndMs = maxPos.coerceAtLeast(minPos),
      wanted = play,
      silences = !silences[part.id].isNullOrEmpty(),
      followed = source.next != null,
      rest = state.value.rest,
      preview = preview,
      noteId = source.noteId,
    ).forCue(cue)
    val session = Session(source, play, cue, turn)
    active = session
    session.load()
  }

  /**
   * The sound of the phone, from when it is asked for to when it is given back. The parts of a recording share it: between
   * one and the next, headphones pulled out or another player are still heard.
   */
  private inner class Turn : ListeningRoute.Listener {
    private val held = AtomicBoolean(true)
    private var gone = false
    val mine get() = held.get()

    // The phone answers on its own thread, even before the request has returned: one thing at a time.
    @Synchronized fun ask() {
      val answer = route.acquire(this)
      if (answer == ListeningRoute.Turn.LATER) held.set(false)
      check(answer != ListeningRoute.Turn.NEVER)
      // Lost while the command was on its way: the turn of before heard it, and it is no longer there to say so.
      if (taken.get() != wish) end()
    }

    private fun end() {
      gone = true
      held.set(false)
      tell { setPlaying(false) }
    }

    // A seek callback can run before the queued pause. Revoke this acquisition immediately.
    @Synchronized override fun lost() {
      taken.incrementAndGet()
      end()
    }

    @Synchronized override fun lent() {
      held.set(false)
      tell { giveWay() }
    }

    @Synchronized override fun returned() {
      // Headphones pulled out meanwhile: the voice must not come back from the speaker.
      if (gone) return
      held.set(true)
      tell { takeBack() }
    }

    private fun tell(news: Session.() -> Unit) = command { active?.takeIf { it.turn === this }?.news() }
  }

  private inner class Session(
    private val source: Source,
    private var playWhenReady: Boolean,
    private var pendingCue: Cue?,
    turn: Turn?,
  ) : LocalTrack.Listener {
    private var loading: Job? = null
    private var progress: Job? = null
    private lateinit var track: LocalTrack
    private var measuredDuration = 0L
    private var ready = false
    private var seeking: Long? = null
    private var correctionMs = 0L
    /** Where the last silence which was passed over ends. */
    private var landed = 0L

    private var lastKnownSpeed = 1f
    var speedUnconfirmed = false
      private set
    var turn: Turn? = turn
      private set
    private val canPlay get() = turn?.mine == true
    /** The part ended while the sound was somebody else's. */
    private var ended = false
    /** «Riproduci» while the end is still being looked for: the last part is wanted from the beginning. */
    private var again = false
    private val following get() = source.next

    /** What is heard next keeps the turn: with a new one, headphones pulled out in between would find nobody. */
    fun handOver(): Turn? = turn.also { turn = null }

    private fun listen(play: Boolean) {
      if (play == (turn != null)) return
      if (play) turn = Turn().also { it.ask() }
      else {
        turn = null
        route.release()
      }
    }

    fun giveWay() = guarded {
      if (canPlay) return@guarded
      if (state.value.playing) hush()
      status.value = state.value.copy(waiting = true, skippedMs = 0L)
    }

    /** The decoder stops where it is. When that is the end, what comes next is the following part. */
    private fun hush() {
      progress?.cancel()
      track.pause()
      val now = track.positionMs
      status.value = at(now).copy(playing = false, skippedMs = 0L)
      if (over(now)) {
        ended = true
        pausedAtMs = null
      } else if (!state.value.preview && pausedAtMs == null) {
        pausedAtMs = monotonicMs()
      }
    }

    /** At the end of a cut. A whole file says by itself when it is over. */
    private fun over(positionMs: Long): Boolean {
      val (_, end) = bounds()
      return source.part.isTrimmed && end > 0L && positionMs >= end
    }

    fun takeBack() = guarded {
      if (!canPlay) return@guarded
      status.value = state.value.copy(waiting = false)
      if (ended) next() else goOnFrom(aMomentBefore())
    }

    /** After a long pause, a little before it: a word begun half an hour ago says nothing. Null: from where it is. */
    private fun aMomentBefore(): Long? {
      val pausedAt = pausedAtMs ?: return null
      if (ended || state.value.preview || state.value.playing) return null
      val position = state.value.positionMs
      return ListeningLead.resumeStartMs(position, pausedAt, bounds().first, leadSeconds(), monotonicMs()).takeIf { it < position }
    }

    private fun goOnFrom(positionMs: Long?) {
      pausedAtMs = null
      if (positionMs == null) return setPlaying(true)
      chosen = positionMs
      request(positionMs, play = true)
    }

    /** «Riprendi», or another word, during the call: the phone is asked again instead of waiting for its answer. */
    fun askAgain() = guarded {
      turn = Turn().also { it.ask() }
      status.value = state.value.copy(waiting = false)
    }

    /** Asked by the person: the last part, once it is over, is heard again. */
    fun goOn() = guarded {
      val before = aMomentBefore()
      if (following == null) {
        ended = false
        again = state.value.loading
      }
      goOnFrom(before)
    }

    fun applySpeed(): Float {
      if (!state.value.playing || !canPlay || seeking != null) return wantedSpeed
      if (!speedUnconfirmed && lastKnownSpeed == 1f && wantedSpeed == 1f) return 1f
      // Some decoders reset their parameters on seek. Check again only after start.
      readSpeed()
      if (!speedUnconfirmed && lastKnownSpeed == wantedSpeed || !canPlay) return lastKnownSpeed
      try {
        track.speed = wantedSpeed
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
          // In a call: known now, not when a long lesson has been copied.
          status.value = state.value.copy(waiting = playWhenReady && !canPlay)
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

    fun request(positionMs: Long, play: Boolean = playWhenReady, cue: Cue? = null, preview: Boolean = state.value.preview) = guarded {
      listen(play)
      playWhenReady = play
      if (state.value.playing) {
        progress?.cancel()
        track.pause()
      }
      correctionMs = 0L
      ended = false
      again = false
      pendingCue = if (ready) null else cue
      status.value = at(positionMs).forCue(cue).copy(playing = false, loading = true, wanted = play,
        waiting = play && !canPlay, skippedMs = 0L, preview = preview)
      if (ready && seeking == null) seekTo(state.value.positionMs)
    }

    override fun prepared() = guarded {
      if (ready) return@guarded
      ready = true
      status.value = at(state.value.positionMs).forCue(pendingCue)
      pendingCue = null
      if (source.part.isTrimmed) check(state.value.trimEndMs > state.value.trimStartMs)
      val position = state.value.positionMs
      if (position == 0L) resumeIfRequested() else seekTo(position)
    }

    private fun seekTo(positionMs: Long, target: Long = positionMs) {
      seeking = target
      track.seek(positionMs)
    }

    override fun sought() = guarded {
      val target = seeking ?: return@guarded
      seeking = null
      val latest = state.value.positionMs
      if (target != latest) {
        seekTo(latest)
        return@guarded
      }
      if (source.part.isTrimmed) {
        // A compressed stream can land on the other side of a cut. Check the
        // decoder before starting it. A newer request always has priority.
        val (low, high) = bounds()
        val actual = track.positionMs
        if (target in low until high && actual !in low until high) {
          // A decoder can round several consecutive requests to the same
          // frame. Probe further inwards without crossing the other edge.
          val direction = if (actual < low) 1L else -1L
          val distance = maxOf(kotlin.math.abs(target - actual), 6L, correctionMs * 2 + 2)
          val inner = (target + direction * distance.coerceAtMost(250L)).coerceIn(low, high - 1)
          val change = kotlin.math.abs(inner - target)
          check(change > correctionMs)
          correctionMs = change
          seekTo(inner, target)
          return@guarded
        }
      }
      resumeIfRequested()
    }

    private fun resumeIfRequested() {
      status.value = state.value.copy(loading = false)
      // «Ten seconds on», close to the end of a cut: the part is over, it does not begin again.
      if (over(state.value.positionMs) && !again) ended = true
      again = false
      setPlaying(playWhenReady)
    }

    fun setPlaying(play: Boolean) = guarded {
      val wasWanted = playWhenReady || state.value.playing
      listen(play)
      playWhenReady = play
      if (play) {
        pausedAtMs = null
      } else {
        again = false
        if (wasWanted && !state.value.preview && !ended && pausedAtMs == null) pausedAtMs = monotonicMs()
      }
      status.value = state.value.copy(waiting = play && !canPlay, wanted = play, skippedMs = if (play) state.value.skippedMs else 0L)
      // What comes after a part which is over is the following one, or nothing.
      if (ended && play) {
        if (canPlay) next()
        return@guarded
      }
      if (!ready || seeking != null || state.value.playing == play) return@guarded
      if (play) {
        if (!canPlay) return@guarded
        val (startBound, endBound) = bounds()
        if (source.part.isTrimmed && endBound > startBound && state.value.positionMs >= endBound) {
          chosen = -1L
          request(startBound, play = true)
          return@guarded
        }
        track.start()
        status.value = state.value.copy(playing = true)
        updateSpeed()
        progress = scope.launch {
          // The end of a cut closes this decoder from here: it must not be asked anything more.
          while (active === this@Session) {
            var delayMs = 150L
            guarded {
              val (_, maxPos) = bounds()
              val remaining = maxPos - track.positionMs
              // Close to a cut even one normal tick can outlast the remaining
              // audio. Allow for a change to the fastest playback speed.
              if (source.part.isTrimmed && remaining <= 1_000L) delayMs = (remaining / SPEEDS.last()).toLong().coerceIn(1L, 60L)
            }
            delay(delayMs)
            guarded {
              val latest = track.positionMs
              if (over(latest)) completed() else heard(latest)
            }
          }
        }
      } else hush()
    }

    private fun heard(positionMs: Long) {
      status.value = at(positionMs).let { if (it.skippedMs > 0 && positionMs - landed > SAID_MS * it.speed) it.copy(skippedMs = 0L) else it }
      // Whoever tries a cut listens to what is there.
      val skipper = skippers[source.part.id]?.takeIf { trying == null } ?: return
      if (chosen >= 0L) {
        // The end of the part can come before the point which was asked for.
        if (positionMs < chosen && chosen < bounds().second) return
        skipper.onUserSeek(chosen)
        chosen = -1L
      }
      val jump = skipper.onTick(positionMs, playing = true) ?: return
      if (!passSilences || jump.skippedMs < WORTH_MS) return
      landed = jump.toMs
      request(jump.toMs, play = true)
      if (!state.value.failed) status.value = state.value.copy(skippedMs = jump.skippedMs)
    }

    /** It can arrive after the pause of a call, or of a finger: the part is over all the same. */
    override fun completed() = guarded {
      // While another point is looked for, this is the end of before.
      if (state.value.loading) return@guarded
      pausedAtMs = null
      if (state.value.playing && canPlay) next() else ended = true
    }

    private fun next() {
      val next = following
      chosen = -1L
      pausedAtMs = null
      if (next != null && state.value.rest == Rest.AfterThisPart) {
        // The next one is ready, for the day after.
        release()
        status.value = state.value.copy(rest = Rest.Never)
        open(next, next.part.effectiveStartMs, false, preview = state.value.preview)
      } else if (next != null) {
        open(next, next.part.effectiveStartMs, true, turn = handOver(), preview = state.value.preview)
      } else {
        val (_, maxPos) = bounds()
        val end = maxPos.takeIf { it > 0 } ?: maxOf(state.value.positionMs, track.positionMs)
        release()
        resting?.cancel()
        status.value = state.value.copy(positionMs = end, playing = false, wanted = false, rest = Rest.Never, skippedMs = 0L)
      }
    }

    override fun failed() {
      if (active !== this) return
      pausedAtMs = null
      release()
      resting?.cancel()
      status.value = state.value.copy(playing = false, loading = false, failed = true, waiting = false, wanted = false, rest = Rest.Never, skippedMs = 0L)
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
        silences = !silences[source.part.id].isNullOrEmpty(),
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
