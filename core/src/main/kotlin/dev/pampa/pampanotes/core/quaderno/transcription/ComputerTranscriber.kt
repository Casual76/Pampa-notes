package dev.pampa.pampanotes.core.quaderno.transcription

import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.RecordingPart
import dev.pampa.pampanotes.core.quaderno.model.RecordingVersion
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.storage.NotebookTranscriptions
import dev.pampa.pampanotes.core.quaderno.storage.TranscriptDelivery
import dev.pampa.pampanotes.core.quaderno.storage.TranscriptionStep
import dev.pampa.pampanotes.core.quaderno.storage.completeTranscription
import dev.pampa.pampanotes.core.quaderno.storage.nextTranscription
import dev.pampa.pampanotes.core.quaderno.storage.useTranscriptionPart
import dev.pampa.pampanotes.core.quaderno.storage.wantsTranscription
import dev.pampa.pampanotes.core.transcription.AbandonedCompanionJobs
import dev.pampa.pampanotes.core.transcription.CompanionAuth
import dev.pampa.pampanotes.core.transcription.CompanionFeatures
import dev.pampa.pampanotes.core.transcription.CompanionUpload
import dev.pampa.pampanotes.core.transcription.EndpointResolver
import dev.pampa.pampanotes.core.transcription.OpenAiCompatProvider
import dev.pampa.pampanotes.core.transcription.RawSegment
import dev.pampa.pampanotes.core.transcription.RemoteProgress
import dev.pampa.pampanotes.core.transcription.RemoteStage
import dev.pampa.pampanotes.core.transcription.TranscribeRequest
import dev.pampa.pampanotes.core.transcription.TranscriptResult
import dev.pampa.pampanotes.core.transcription.TranscriptionError
import dev.pampa.pampanotes.core.transcription.TranscriptionHttp
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The computer at home. [outside] is its address when one is not there, [voices] asks it who speaks. */
data class HomeComputer(val address: String, val outside: String = "", val code: String = "", val voices: Boolean = false) {
  /** Its code is not said, not even by mistake. */
  override fun toString() = "HomeComputer($address, $outside)"
}

enum class HearingStage { SENDING, QUEUED, PREPARING, LISTENING, FINISHING }

/** What the computer is doing now. [fraction] is of the whole recording, and only counts while it listens or while it is sent. */
data class Hearing(val noteId: String, val recordingId: String, val stage: HearingStage, val fraction: Float = 0f)

sealed interface ComputerState {
  /** There is nothing to hear, or nothing which can be heard. */
  data object Idle : ComputerState
  /** It does not answer: it is off, or one is not at home. Nothing is wrong, and the recordings wait. */
  data class Away(val waiting: Int) : ComputerState
  /** It answers, and wants another code. */
  data object Refused : ComputerState
  /** This device has no room for the recording which has to be sent. */
  data object NoRoom : ComputerState
  data class Working(val hearing: Hearing) : ComputerState
}

/** The words of [recordingId] are in their note. [compare]: next to others which somebody had chosen, and not in their place. */
data class HeardWords(val noteId: String, val recordingId: String, val compare: Boolean)

/** The note on the screen writes itself: nobody else can put words in it. */
interface OpenNote {
  fun isOpen(noteId: String): Boolean
  /** Null when it is not this one. Otherwise the words are saved when it answers that it has them. */
  suspend fun receive(
    noteId: String, recordingId: String, parts: List<RecordingPart>, version: RecordingVersion, wanted: () -> Boolean,
  ): NotebookSession.Reception?
}

/**
 * Hears the recordings which are waiting, one at a time, with the computer at home. What to do is decided by the queue, which is on the
 * disk: here it is done, and said. If the app is closed halfway the recording is asked for again, and if only the words were left to be
 * put in their note they are not asked for twice.
 */
class ComputerTranscriber(
  private val store: NotebookStore,
  private val queue: NotebookTranscriptions,
  /** Words which are waiting for their note to be free. */
  private val kept: File,
  private val cache: File,
  private val computer: () -> HomeComputer?,
  private val open: OpenNote,
  private val voiceName: (Int) -> String,
  private val arrived: (HeardWords) -> Unit = {},
  private val http: TranscriptionHttp = TranscriptionHttp(userAgent = "PampaNotes"),
  private val reachable: suspend (String) -> Boolean = EndpointResolver.Companion::reachable,
  private val pollMs: Long = 1_000,
) {
  @Serializable private class Kept(val noteId: String, val recordingId: String, val parts: List<RecordingPart>, val version: RecordingVersion)
  private class Withdrawn : Exception("Nobody wants it any more")
  private class NoRoom(cause: Throwable) : Exception(cause)
  private enum class After { GO_ON, LOST, REFUSED, NO_ROOM }

  private val turn = Mutex()
  private val abandoned = AbandonedCompanionJobs()
  /** Tickets of the words which could not be put in their note yet. */
  private val held = ConcurrentHashMap<String, Ticket>()
  /** Words which could not even be written on the disk: they last as long as the app. */
  private val unwritten = HashMap<String, Kept>()
  /** Some words are ready, and their note cannot take them now. */
  val holding get() = held.isNotEmpty()
  /** How many times the computer has gone away on the same recording: maybe it is the recording. */
  private val losses = HashMap<String, Int>()
  private val now = MutableStateFlow<ComputerState>(ComputerState.Idle)
  val state: StateFlow<ComputerState> = now.asStateFlow()

  /** Until there is nothing left that can be heard now. Who calls it says when it is worth trying again. */
  suspend fun run() = turn.withLock {
    withContext(Dispatchers.IO) { cache.listFiles()?.forEach { it.delete() } }
    val end = try { work() } finally { if (now.value is ComputerState.Working) now.value = ComputerState.Idle }
    now.value = end
  }

  private suspend fun work(): ComputerState {
    /** The queue has nothing to do for them now: their audio has not arrived, or a recording is going on in their note. */
    val resting = HashSet<String>()
    var lost = 0
    while (true) {
      currentCoroutineContext().ensureActive()
      val all = withContext(Dispatchers.IO) { queue.waiting() }
      sweep(all)
      val home = computer()?.takeIf { queue.route?.computer == true } ?: return ComputerState.Idle
      for (next in all) if (next.key !in resting) held[next.key]?.let { ticket ->
        // Cancelled, and asked for again since: what was heard is the answer to this request too, and it has a ticket of its own.
        if (!withContext(Dispatchers.IO) { queue.isActive(ticket) }) held -= next.key
        else { resting += next.key; deliver(next, ticket) }
      }
      // An hour of the computer is only in memory: nothing else is heard until there is room for it.
      if (unwritten.isNotEmpty()) return ComputerState.NoRoom
      val waiting = all.filter { !it.failed && !held.containsKey(it.key) && it.key !in resting }
      if (waiting.isEmpty()) return if (lost > 0) ComputerState.Away(lost) else ComputerState.Idle
      val address = listOf(home.address, home.outside).firstOrNull { it.isNotBlank() && reachable(it) }
      // Words which have already been heard need no computer.
      val ready = if (address != null) waiting else waiting.filter { hasWords(it.key) }
      if (ready.isEmpty()) return ComputerState.Away(waiting.size + lost)
      for (next in ready) {
        if (computer() != home || unwritten.isNotEmpty()) break
        val step = withContext(Dispatchers.IO) { store.nextTranscription(next.key, conditions()) }
        val ticket = step.ticket
        when {
          ticket == null -> resting += next.key
          hasWords(next.key) -> deliver(next, ticket)
          step.action == Action.RECONCILE -> report(ticket, Outcome.MISSING)
          step.action == Action.START && address != null -> when (hear(next, ticket, step, home, address)) {
            After.GO_ON -> Unit
            // Not again at once: the computer may be starting, and the others can be heard in the meantime.
            After.LOST -> { resting += next.key; lost++; break }
            After.REFUSED -> return ComputerState.Refused
            After.NO_ROOM -> return ComputerState.NoRoom
          }
          // Given to somebody who cannot begin now: it has to be given back.
          else -> { resting += next.key; report(ticket, Outcome.UNKNOWN) }
        }
      }
    }
  }

  private fun conditions() = Conditions(queue.owner, PcAvailability.ONLINE)
  private fun file(key: String) = File(kept, "$key.json")
  private fun hasWords(key: String) = key in unwritten || file(key).exists()
  private suspend fun report(ticket: Ticket, outcome: Outcome) = withContext(NonCancellable + Dispatchers.IO) { store.reportTranscription(ticket, outcome) }

  private suspend fun hear(next: NotebookTranscriptions.Waiting, ticket: Ticket, step: TranscriptionStep, home: HomeComputer, address: String): After {
    fun say(stage: HearingStage, fraction: Float = 0f) {
      now.value = ComputerState.Working(Hearing(next.noteId, next.recordingId, stage, fraction.coerceIn(0f, 1f)))
    }
    try {
      say(HearingStage.PREPARING)
      val service = OpenAiCompatProvider(http, address, CompanionAuth.fixed(home.code), pollIntervalMs = pollMs, abandoned = abandoned, autoChunks = true)
      val request = TranscribeRequest(model = MODEL, diarize = home.voices && CompanionFeatures.DIARIZE in service.features())
      val long = step.parts.sumOf { it.durationMs }.coerceAtLeast(1L)
      var before = 0L
      var model = ""
      val heard = step.parts.map { part ->
        val result = wanted(ticket, home) { send(service, ticket, part, request) { stage, fraction -> say(stage, (before + part.durationMs * fraction) / long) } }
        before += part.durationMs
        if (model.isEmpty()) model = result?.modelUsed.orEmpty()
        HeardPart(part, result?.segments(part).orEmpty())
      }
      val version = heardVersion(heard, model.ifEmpty { MODEL }, voiceName)
      if (version == null) report(ticket, Outcome.FAILED) else {
        losses -= next.key
        keep(next, step.parts, version)
        deliver(next, ticket)
      }
    } catch (cancelled: CancellationException) {
      report(ticket, Outcome.UNKNOWN)
      throw cancelled
    } catch (_: Withdrawn) {
      report(ticket, Outcome.UNKNOWN)
    } catch (_: NoRoom) {
      report(ticket, Outcome.UNKNOWN)
      return After.NO_ROOM
    } catch (failure: Exception) {
      val error = TranscriptionError.from(failure)
      if (error is TranscriptionError.Unauthorized) {
        report(ticket, Outcome.UNKNOWN)
        return After.REFUSED
      }
      // The computer may be back in a moment, and a note which has just been protected is out of the queue the next time. A recording
      // which cannot be read, or which makes the computer fall every time, waits for whoever uses the app.
      val lost = (losses[next.key] ?: 0) + 1
      val again = (error.retryable || failure is SecurityException) && lost < MAX_LOSSES
      if (again) losses[next.key] = lost else losses -= next.key
      report(ticket, if (again) Outcome.UNKNOWN else Outcome.FAILED)
      return if (again) After.LOST else After.GO_ON
    }
    return After.GO_ON
  }

  /** While somebody still wants it. A cancelled one also stops the computer. */
  private suspend fun <T> wanted(ticket: Ticket, home: HomeComputer, block: suspend () -> T): T = coroutineScope {
    val watch = watch(ticket, home)
    try { block() } finally { watch.cancel() }
  }

  private fun CoroutineScope.watch(ticket: Ticket, home: HomeComputer) = launch(Dispatchers.IO) {
    var turns = 0
    while (true) {
      delay(pollMs * 2)
      // The note itself is looked at less often: it can be a big file.
      if (!stillWanted(ticket, home, note = ++turns % 5 == 0)) throw Withdrawn()
    }
  }

  private fun stillWanted(ticket: Ticket, home: HomeComputer?, note: Boolean): Boolean =
    home != null && computer() == home && queue.route?.computer == true && queue.isActive(ticket) && (!note || store.wantsTranscription(ticket))

  private suspend fun send(
    service: OpenAiCompatProvider, ticket: Ticket, part: RecordingPart, request: TranscribeRequest, say: (HearingStage, Float) -> Unit,
  ): TranscriptResult? {
    val audio = File(cache, "qn-heard-${part.asset.sha256.take(16)}.${KINDS.firstOrNull { (kind, _) -> kind in part.asset.mime }?.second ?: "m4a"}")
    try {
      withContext(Dispatchers.IO) {
        cache.mkdirs()
        store.useTranscriptionPart(ticket, part.id, ::conditions) { input ->
          val out = try { audio.outputStream() } catch (full: IOException) { throw NoRoom(full) }
          out.use {
            val buffer = ByteArray(64 * 1024)
            while (true) {
              val read = input.read(buffer)
              if (read < 0) break
              try { out.write(buffer, 0, read) } catch (full: IOException) { throw NoRoom(full) }
            }
          }
        }
      }
      return service.transcribeUpload(audio, part.asset.mime, request,
        CompanionUpload(sha256 = part.asset.sha256, name = null, archive = false, maxMinutes = null),
        onProgress = { say(HearingStage.SENDING, it.fraction) },
        onRemote = { say(it.stage(), it.listened()) })
    } catch (_: TranscriptionError.NoSpeech) {
      return null
    } finally {
      withContext(NonCancellable + Dispatchers.IO) { audio.delete() }
    }
  }

  private fun RemoteProgress.stage() = when (stage) {
    RemoteStage.RECEIVED, RemoteStage.QUEUED -> HearingStage.QUEUED
    RemoteStage.DECODING, RemoteStage.DOWNLOADING_MODEL, RemoteStage.LOADING_MODEL -> HearingStage.PREPARING
    RemoteStage.TRANSCRIBING -> HearingStage.LISTENING
    else -> HearingStage.FINISHING
  }

  /** Of a long recording the computer hears a piece at a time. */
  private fun RemoteProgress.listened(): Float {
    val pieces = chunks?.takeIf { it > 1 } ?: return if (stage == RemoteStage.TRANSCRIBING) fraction else 0f
    return ((chunk ?: 1) - 1 + if (stage == RemoteStage.TRANSCRIBING) fraction else 0f) / pieces
  }

  private fun TranscriptResult.segments(part: RecordingPart): List<RawSegment> =
    segments.ifEmpty { if (text.isBlank()) emptyList() else listOf(RawSegment(0, part.durationMs, text)) }

  /** An hour of the computer is in there: on the disk as long as it can be, and otherwise in memory. */
  private suspend fun keep(next: NotebookTranscriptions.Waiting, parts: List<RecordingPart>, version: RecordingVersion) {
    val words = Kept(next.noteId, next.recordingId, parts, version)
    if (!write(next.key, words)) unwritten[next.key] = words
  }

  private suspend fun write(key: String, words: Kept): Boolean = withContext(Dispatchers.IO) {
    val draft = File(kept, "$key.tmp")
    try {
      kept.mkdirs()
      draft.writeText(JSON.encodeToString(Kept.serializer(), words))
      Files.move(draft.toPath(), file(key).toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
      true
    } catch (_: IOException) {
      draft.delete()
      false
    }
  }

  private suspend fun deliver(next: NotebookTranscriptions.Waiting, ticket: Ticket) {
    val file = file(next.key)
    // Somebody may have made room since.
    unwritten[next.key]?.let { if (write(next.key, it)) unwritten -= next.key }
    val words = unwritten[next.key] ?: withContext(Dispatchers.IO) {
      try { JSON.decodeFromString(Kept.serializer(), file.readText()) } catch (_: Exception) { null }
    }
    if (words == null) {
      held -= next.key
      report(ticket, Outcome.UNKNOWN)
      withContext(Dispatchers.IO) { file.delete() }
      return
    }
    var beside = false
    val outcome = try {
      // The open note is written by whoever has it, before the queue is asked: so it is asked here whether somebody still wants it.
      val home = computer()
      val wanted = withContext(Dispatchers.IO) { stillWanted(ticket, home, note = true) }
      // Without a computer nothing is decided: another one may be on its way, and these words are good all the same.
      val taken = if (home == null || queue.route?.computer != true) NotebookSession.Reception.LATER
        else if (wanted) open.receive(words.noteId, words.recordingId, words.parts, words.version) { stillWanted(ticket, home, note = false) } else null
      beside = taken == NotebookSession.Reception.BESIDE
      val saved = beside || taken == NotebookSession.Reception.TAKEN
      when (taken) {
        NotebookSession.Reception.LATER -> TranscriptDelivery.DEFERRED
        NotebookSession.Reception.TOO_LARGE -> { report(ticket, Outcome.FAILED); TranscriptDelivery.REJECTED }
        else -> withContext(Dispatchers.IO) { store.completeTranscription(ticket, conditions(), words.version) { !saved && open.isOpen(it) } }
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      // A full device, or a note which was being written: the words stay here, and are put in it the next time.
      TranscriptDelivery.DEFERRED
    }
    if (outcome == TranscriptDelivery.DEFERRED) {
      held[next.key] = ticket
      return
    }
    held -= next.key
    unwritten -= next.key
    withContext(Dispatchers.IO) { file.delete() }
    if (outcome != TranscriptDelivery.CANCELLED && outcome != TranscriptDelivery.REJECTED) {
      arrived(HeardWords(words.noteId, words.recordingId, beside || outcome == TranscriptDelivery.COMPARE))
    }
  }

  /** Words of a recording which nobody waits for any more. */
  private suspend fun sweep(waiting: List<NotebookTranscriptions.Waiting>) = withContext(Dispatchers.IO) {
    val keys = waiting.mapTo(hashSetOf()) { it.key }
    held.keys.retainAll(keys)
    unwritten.keys.retainAll(keys)
    kept.listFiles()?.forEach { if (it.name.substringBefore('.') !in keys) it.delete() }
  }

  companion object {
    const val MAX_LOSSES = 3
    /** The companion uses the model which was chosen on it. */
    private const val MODEL = "whisper-1"
    private val JSON = Json { ignoreUnknownKeys = true }
    /** The companion reads a file by its name. */
    private val KINDS = listOf("wav" to "wav", "mpeg" to "mp3", "ogg" to "ogg", "opus" to "ogg", "flac" to "flac", "webm" to "webm")

    /** Whether a computer answers at [address] and accepts [code]. What it can do, or null when it does not answer. */
    suspend fun check(address: String, code: String, http: TranscriptionHttp = TranscriptionHttp(userAgent = "PampaNotes")): Set<String>? {
      if (!EndpointResolver.reachable(address)) return null
      val service = OpenAiCompatProvider(http, address, CompanionAuth.fixed(code))
      service.listModels()
      return service.features()
    }
  }
}
