package dev.pampa.pampanotes.quaderno.playback

import android.media.AudioAttributes
import android.media.MediaPlayer
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.File
import java.io.FileDescriptor
import java.nio.file.Files
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal interface LocalTrack : AutoCloseable {
  interface Listener {
    fun prepared()
    fun sought()
    fun completed()
    fun failed()
  }

  val positionMs: Long
  val durationMs: Long
  var speed: Float
  fun prepare(fd: FileDescriptor, listener: Listener)
  fun seek(positionMs: Long)
  fun start()
  fun pause()
}

internal class AndroidTrack : LocalTrack {
  private val player = MediaPlayer()
  override val positionMs get() = player.currentPosition.toLong()
  override val durationMs get() = player.duration.toLong()
  override var speed: Float
    get() = player.playbackParams.speed
    set(value) {
      // A non-zero PlaybackParams speed can itself start a stopped player.
      val params = player.playbackParams.setSpeed(value)
      if (player.isPlaying) player.playbackParams = params
    }

  override fun prepare(fd: FileDescriptor, listener: LocalTrack.Listener) {
    player.setAudioAttributes(AudioAttributes.Builder()
      .setUsage(AudioAttributes.USAGE_MEDIA)
      .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
      .build())
    player.setOnErrorListener { _, _, _ ->
      listener.failed()
      true
    }
    player.setOnPreparedListener { listener.prepared() }
    player.setOnSeekCompleteListener { listener.sought() }
    player.setOnCompletionListener { listener.completed() }
    player.setDataSource(fd)
    player.prepareAsync()
  }

  override fun seek(positionMs: Long) = player.seekTo(positionMs, MediaPlayer.SEEK_CLOSEST)
  override fun start() = player.start()
  override fun pause() = player.pause()
  override fun close() = player.release()
}

internal suspend fun NotebookStore.withAudio(
  cache: File,
  noteId: String,
  asset: Asset,
  use: suspend (FileDescriptor) -> Unit,
) {
  require(asset.mime.startsWith("audio/") && asset.bytes in 1..NotebookDocument.MAX_ASSET)
  val space = cache.usableSpace
  require(space == 0L || space >= asset.bytes + (32L shl 20))
  val temp = File.createTempFile("qn-play-", ".tmp", cache)
  try {
    temp.inputStream().use { input ->
      temp.outputStream().use { output ->
        Files.delete(temp.toPath())
        val task = currentCoroutineContext()
        copyAsset(noteId, asset, output, check = { task.ensureActive() })
        task.ensureActive()
      }
      use(input.fd)
    }
  } finally {
    Files.deleteIfExists(temp.toPath())
  }
}
