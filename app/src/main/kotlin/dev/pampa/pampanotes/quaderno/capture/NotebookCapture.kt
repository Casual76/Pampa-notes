package dev.pampa.pampanotes.quaderno.capture

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import dev.antigravity.fluidengine.audio.FluidMicrophone
import java.io.File
import kotlinx.coroutines.flow.StateFlow

internal enum class MicPhase { IDLE, STARTING, RECORDING, PAUSED, STOPPING, STOPPED, FAILED }

internal data class MicState(
  val partId: String? = null,
  val phase: MicPhase = MicPhase.IDLE,
  val interrupted: Boolean = false,
  val durationMs: Long = 0L,
  /** Still interrupted after asking to resume. */
  val busy: Boolean = false,
  /** It goes on by itself as soon as the phone gives the microphone back. */
  val waiting: Boolean = false,
  /** It went on by itself, after this long without voice. */
  val awayMs: Long = 0L,
)

internal val notebookRecorder = CaptureController()

internal object NotebookCapture {
  val state: StateFlow<MicState> = notebookRecorder.state

  suspend fun start(context: Context, partId: String, target: File): Boolean {
    val app = context.applicationContext
    return notebookRecorder.start(
      partId, target, app.filesDir,
      permitted = { app.hasMicPermission() },
      request = { session ->
        check(app.canStartCapture())
        NotebookCaptureService.request(app, session.token)
      },
      phone = AndroidPhoneAudio(app),
      microphone = { HeardMicrophone(FluidMicrophone(app, it)) { app.microphoneMuted() } },
    )
  }

  fun pause(partId: String) { notebookRecorder.session(partId)?.pause() }
  fun resume(partId: String) { notebookRecorder.session(partId)?.resume() }
  fun finish(partId: String) { notebookRecorder.session(partId)?.finish() }
  fun release(partId: String) = notebookRecorder.release(partId)
  fun elapsedMs(): Long = notebookRecorder.elapsedMs()
  fun minutesLeft(context: Context): Long = notebookRecorder.minutesLeft(File(context.filesDir, "voice-drafts"))
}

private fun Context.hasMicPermission() =
  ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

internal fun Context.canStartCapture() = hasMicPermission() && onScreen()

/** Somebody has the app in front: from the background Android starts neither a recording nor a player. */
internal fun Context.onScreen(): Boolean {
  val process = ActivityManager.RunningAppProcessInfo()
  ActivityManager.getMyMemoryState(process)
  return process.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
}
