package dev.pampa.pampanotes.quaderno.computer

import android.content.Context
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.storage.NotebookTranscriptions
import dev.pampa.pampanotes.core.quaderno.transcription.ComputerState
import dev.pampa.pampanotes.core.quaderno.transcription.ComputerTranscriber
import dev.pampa.pampanotes.core.quaderno.transcription.HeardWords
import dev.pampa.pampanotes.core.quaderno.transcription.OpenNote
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Has the recordings heard as long as the app is alive. It looks when somebody says that something has changed, and while the computer does
 * not answer it asks again by itself: every minute for the first half hour, and then every five.
 */
internal class ComputerWork(
  scope: CoroutineScope,
  context: Context,
  store: NotebookStore,
  queue: NotebookTranscriptions,
  private val link: ComputerLink,
  open: OpenNote,
  arrived: (HeardWords) -> Unit,
) {
  private val transcriber = ComputerTranscriber(
    store, queue, File(context.noBackupFilesDir, "quaderno-heard"), File(context.cacheDir, "quaderno-heard"), link::computer, open,
    voiceName = { context.getString(R.string.qlottocr_voice, it) }, arrived = arrived,
  )
  val state = transcriber.state
  private val called = Channel<Unit>(Channel.CONFLATED)

  /** Something may be there to hear, the computer may answer now, or there is none any more. */
  fun look() { called.trySend(Unit) }

  init {
    scope.launch(Dispatchers.Default) {
      var silent = 0
      while (true) {
        val rest = if (silent == 0) null else if (silent <= SOON) MINUTE else 5 * MINUTE
        if (rest == null) called.receive() else withTimeoutOrNull(rest) { called.receive() }
        val again = try {
          transcriber.run()
          // What waits for something else, as another code or an audio which has not arrived, is looked at when that comes.
          state.value is ComputerState.Away || state.value == ComputerState.NoRoom || transcriber.holding
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          // The library cannot be read now.
          true
        }
        silent = if (again && link.isLinked) silent + 1 else 0
      }
    }
    scope.launch {
      try { state.collect { ComputerWorkService.follow(context, it) } } finally { ComputerWorkService.follow(context, ComputerState.Idle) }
    }
  }

  private companion object {
    const val MINUTE = 60_000L
    const val SOON = 30
  }
}
