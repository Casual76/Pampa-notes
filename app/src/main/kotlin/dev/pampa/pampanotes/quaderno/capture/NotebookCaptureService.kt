package dev.pampa.pampanotes.quaderno.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.quaderno.QuadernoActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class NotebookCaptureService : Service() {
  private var owner: CaptureSession? = null

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val token = intent?.data?.schemeSpecificPart
    val session = owner
    if (session != null) {
      if (token == session.token) {
        when (intent?.action) {
          PAUSE -> session.pause()
          RESUME -> session.resume()
          FINISH -> session.finish()
        }
      }
    } else {
      if (intent?.action == START && token != null) promote(token, notebookRecorder.pending(token))
      else stopSelf(startId)
    }
    return START_NOT_STICKY
  }

  private fun promote(token: String, session: CaptureSession?) {
    try {
      val channel = NotificationChannel(CHANNEL, getString(R.string.qcapture_channel), NotificationManager.IMPORTANCE_LOW)
      checkNotNull(getSystemService(NotificationManager::class.java)).createNotificationChannel(channel)
      show(token, MicState(session?.partId, MicPhase.STARTING))
      if (session == null || !canStartCapture()) {
        session?.serviceLost()
        close()
        return
      }
      owner = session
      val confirmed = session.confirm { state ->
        withContext(Dispatchers.Main.immediate) {
          if (owner === session) {
            when (state.phase) {
              MicPhase.STOPPED, MicPhase.FAILED -> close()
              else -> show(token, state)
            }
          }
        }
      }
      if (!confirmed) close()
    } catch (_: Exception) {
      session?.serviceLost()
      close()
    }
  }

  private fun show(token: String, state: MicState) {
    val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
    ServiceCompat.startForeground(this, NOTIFICATION, notification(this, token, state), type)
  }

  private fun close() {
    owner = null
    stopForeground(STOP_FOREGROUND_REMOVE)
    stopSelf()
  }

  override fun onDestroy() {
    owner?.serviceLost()
    owner = null
    stopForeground(STOP_FOREGROUND_REMOVE)
    super.onDestroy()
  }

  internal companion object {
    private const val CHANNEL = "quaderno_capture"
    private const val NOTIFICATION = 0x5143
    private const val START = "dev.pampa.pampanotes.quaderno.capture.START"
    private const val PAUSE = "dev.pampa.pampanotes.quaderno.capture.PAUSE"
    private const val RESUME = "dev.pampa.pampanotes.quaderno.capture.RESUME"
    private const val FINISH = "dev.pampa.pampanotes.quaderno.capture.FINISH"

    private fun command(context: Context, token: String, action: String) =
      Intent(context, NotebookCaptureService::class.java)
        .setAction(action)
        .setData(Uri.fromParts("qcapture", token, null))

    fun request(context: Context, token: String) {
      checkNotNull(context.startForegroundService(command(context, token, START)))
    }

    fun notification(context: Context, token: String, state: MicState): Notification {
      val paused = state.phase == MicPhase.PAUSED
      val text = context.getString(when {
        state.phase == MicPhase.STARTING -> R.string.qcapture_starting
        paused && state.waiting -> R.string.qcapture_waiting
        paused && state.busy -> R.string.qn_record_busy
        paused && state.interrupted -> R.string.qcapture_interrupted
        paused -> R.string.qcapture_paused
        state.awayMs > 0 -> R.string.qcapture_went_on
        else -> R.string.qcapture_recording
      })
      fun action(name: String) = PendingIntent.getService(
        context, 0, command(context, token, name), PendingIntent.FLAG_IMMUTABLE,
      )
      val open = Intent(context, QuadernoActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
      val content = PendingIntent.getActivity(context, NOTIFICATION, open, PendingIntent.FLAG_IMMUTABLE)
      fun builder() = NotificationCompat.Builder(context, CHANNEL)
        .setSmallIcon(android.R.drawable.ic_btn_speak_now)
        .setContentTitle(context.getString(R.string.app_name))
        .setContentText(text)
        .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setOngoing(true)
        .setSilent(true)
        .setShowWhen(false)
        .setOnlyAlertOnce(true)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

      val notification = builder()
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setPublicVersion(builder().build())
        .setContentIntent(content)
      // While it waits the actions are already the ones of a recording: the voice can come back under a finger, and the
      // places of two longer words would put «Termina» there. «Pausa» now means that it must not go on by itself.
      if (paused && !state.waiting) {
        notification.addAction(0, context.getString(R.string.qcapture_resume), action(RESUME))
      } else if (paused || state.phase == MicPhase.RECORDING) {
        notification.addAction(0, context.getString(R.string.qcapture_pause), action(PAUSE))
      }
      return notification.addAction(0, context.getString(R.string.qcapture_finish), action(FINISH)).build()
    }
  }
}
