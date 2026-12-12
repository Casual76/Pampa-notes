package dev.pampa.pampanotes.core.quaderno.transcription

import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.*
import java.security.MessageDigest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** One checksummed snapshot. Only the final path is committed, never the temporary file. */
internal class TranscriptionLedgerFile(
  directory: File,
  private val owner: TranscriptionOwner,
  private val maxBytes: Int = MAX_BYTES,
) {
  private val root = directory.toPath()
  val scope = sha256(json.encodeToString(owner).encodeToByteArray(throwOnInvalidSequence = true)).toHexString()
  private val storedOwner = TranscriptionOwner(scope, "local")
  private val name = ".transcription-$scope.ledger"
  private val target = root.resolve(name)
  private val next = root.resolve("$name.next")
  private val lock = root.resolve("$name.lock")

  fun read(): TranscriptionLedgerState =
    if (Files.notExists(target, NOFOLLOW_LINKS)) TranscriptionLedgerState(TranscriptionQueue(owner)) else load(target)

  /** One worker process owns a library. A read of the next audio buffer must
   * see a completed cancellation, without decoding the ledger on each read. */
  fun running(ticket: Ticket, expected: TranscriptionJob): () -> Boolean {
    var checked: Any? = null
    return {
      if (checked === generation) true else synchronized(monitor) {
        val running = expected.readInput && expected.phase(ticket.pass) == Phase.RUNNING &&
          read().queue.active(ticket) == expected
        if (running) checked = generation
        running
      }
    }
  }

  fun change(transform: (TranscriptionLedgerState) -> TranscriptionLedgerState): TranscriptionLedgerState =
    synchronized(monitor) {
      Files.createDirectories(root)
      // The JVM rejects overlapping file locks, hence the additional in-process monitor.
      FileChannel.open(lock, CREATE, WRITE, NOFOLLOW_LINKS).use { channel ->
        channel.lock().use {
          val current = read()
          val changed = transform(current)
          if (changed != current) {
            val newRequests = changed.queue.jobs.any { (key, job) ->
              val previous = current.queue.jobs[key]
              previous == null || previous.pending != job.pending || previous.finished && !job.finished
            }
            if (newRequests || changed.batches.isNotEmpty()) verifyCapacity(changed)
            try {
              save(changed)
            } finally {
              // Directory synchronization can fail after the new file is installed.
              generation = Any()
            }
          }
          changed
        }
      }
    }

  private fun verifyCapacity(state: TranscriptionLedgerState) {
    val projected = state.queue.jobs.toMutableMap()
    for (batch in state.batches) for (pending in batch.requests) {
      projected[pending.requestKey] = TranscriptionJob(pending)
    }
    val maximum = projected.mapValues { (_, job) ->
      if (job.finished) job else job.copy(
        pc = Phase.UNCERTAIN, local = Phase.UNCERTAIN, attempt = Long.MAX_VALUE, readInput = true,
        localAttempt = Long.MAX_VALUE, pcAttempt = Long.MAX_VALUE,
        automaticLocal = "a".repeat(64), localVersion = "v".repeat(128), pcVersion = "v".repeat(128),
      )
    }
    val future = TranscriptionLedgerState(state.queue.copy(jobs = maximum)).replaceOwner(owner, storedOwner)
    require(json.encodeToString(future).encodeToByteArray(throwOnInvalidSequence = true).size <= maxBytes) {
      "Insufficient space for confirmed transcription jobs"
    }
  }

  private fun save(state: TranscriptionLedgerState) {
    val masked = state.replaceOwner(owner, storedOwner)
    val payload = json.encodeToString(masked).encodeToByteArray(throwOnInvalidSequence = true)
    require(payload.size in 1..maxBytes)
    Files.deleteIfExists(next)
    try {
      FileChannel.open(next, CREATE_NEW, WRITE).use { channel ->
        val output = Channels.newOutputStream(channel)
        output.write(sha256(payload))
        output.write(payload)
        channel.force(true)
      }
      if (load(next) != state) throw IOException("Transcription ledger verification failed")
      Files.move(next, target, ATOMIC_MOVE, REPLACE_EXISTING)
      FileChannel.open(root, READ).use { it.force(true) }
    } finally {
      Files.deleteIfExists(next)
    }
  }

  private fun load(path: Path): TranscriptionLedgerState {
    val payload = FileChannel.open(path, READ, NOFOLLOW_LINKS).use { channel ->
      val length = channel.size() - DIGEST_BYTES
      if (length !in 1..maxBytes.toLong()) throw IOException("Invalid transcription ledger length")
      val input = DataInputStream(Channels.newInputStream(channel))
      val checksum = ByteArray(DIGEST_BYTES)
      val bytes = ByteArray(length.toInt())
      input.readFully(checksum)
      input.readFully(bytes)
      if (input.read() != -1 || !checksum.contentEquals(sha256(bytes))) {
        throw IOException("Damaged transcription ledger")
      }
      bytes
    }
    try {
      val state = json.decodeFromString<TranscriptionLedgerState>(payload.decodeToString(throwOnInvalidSequence = true))
      return state.replaceOwner(storedOwner, owner)
    } catch (_: IllegalArgumentException) {
      // Serialization errors can include input excerpts.
      throw IOException("Invalid transcription ledger")
    }
  }

  private fun TranscriptionLedgerState.replaceOwner(
    expected: TranscriptionOwner,
    replacement: TranscriptionOwner,
  ): TranscriptionLedgerState {
    require(queue.owner == expected)
    fun convert(pending: PendingTranscription): PendingTranscription {
      require(pending.order.owner == expected && pending.order.allowed && pending.generation > 0)
      require(NotebookDocument.validId(pending.noteId) && NotebookDocument.validId(pending.recordingId))
      return pending.copy(order = pending.order.copy(owner = replacement))
    }
    val convertedJobs = queue.jobs.mapValues { (key, job) ->
      val pending = convert(job.pending)
      val original = if (expected == owner) job.pending else pending
      require(key == original.requestKey && job.attempt >= 0)
      job.copy(pending = pending)
    }
    val convertedBatches = batches.map { batch ->
      require(batch.requests.isNotEmpty() && batch.requests.all { it.order.operationId == batch.operationId })
      batch.copy(requests = batch.requests.map(::convert))
    }
    return TranscriptionLedgerState(queue.copy(owner = replacement, jobs = convertedJobs), convertedBatches)
  }

  companion object {
    val monitor = Any()
    @Volatile private var generation = Any()
    val json = Json { encodeDefaults = true }
    const val MAX_BYTES = 8 * 1024 * 1024
    const val DIGEST_BYTES = 32
    fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
  }
}
