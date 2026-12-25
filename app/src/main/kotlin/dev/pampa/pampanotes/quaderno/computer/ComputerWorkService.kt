package dev.pampa.pampanotes.quaderno.computer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.transcription.ComputerState
import dev.pampa.pampanotes.core.quaderno.transcription.HearingStage
import dev.pampa.pampanotes.quaderno.QuadernoActivity
import kotlin.math.roundToInt

/**
 * While the computer hears a recording the device can be put away: without this Android would close the app, and the computer would begin
 * again. It says how far it is, and nothing of the note.
 */
class ComputerWorkService : Service() {
  private val lock by lazy {
    getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pampa:computer")?.apply { setReferenceCounted(false) }
  }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    try {
      val channel = NotificationChannel(CHANNEL, getString(R.string.qlottocr_channel), NotificationManager.IMPORTANCE_LOW)
      checkNotNull(getSystemService(NotificationManager::class.java)).createNotificationChannel(channel)
      ServiceCompat.startForeground(this, NOTIFICATION, notification(this, last), if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)
      lock?.acquire(LONGEST)
    } catch (_: Exception) {
      // From behind Android may not allow it: the work goes on as long as the app is there.
      stopSelf()
    }
    begun = true
    if (last !is ComputerState.Working) stopSelf()
    return START_NOT_STICKY
  }

  override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

  override fun onDestroy() {
    begun = false
    lock?.let { if (it.isHeld) it.release() }
    super.onDestroy()
  }

  companion object {
    private const val CHANNEL = "quaderno-computer"
    private const val NOTIFICATION = 0x5143
    private const val LONGEST = 2 * 60 * 60_000L
    @Volatile private var last: ComputerState = ComputerState.Idle
    /** Android ends the app if a service which it has been asked for goes away before it begins: then it ends by itself, as soon as it does. */
    @Volatile private var begun = false

    /** Only for as long as the computer works. */
    internal fun follow(context: Context, state: ComputerState) {
      val before = last
      last = state
      val service = Intent(context, ComputerWorkService::class.java)
      if (state !is ComputerState.Working) {
        if (before is ComputerState.Working && begun) context.stopService(service)
        return
      }
      if (before !is ComputerState.Working) {
        try { context.startForegroundService(service) } catch (_: Exception) { /* As in onStartCommand. */ }
      } else if (said(context, before) != said(context, state)) {
        try { context.getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION, notification(context, state)) } catch (_: SecurityException) { /* It is not wanted. */ }
      }
    }

    private fun notification(context: Context, state: ComputerState): Notification {
      val hearing = (state as? ComputerState.Working)?.hearing
      return Notification.Builder(context, CHANNEL)
        .setSmallIcon(android.R.drawable.stat_notify_sync)
        .setContentTitle(context.getString(R.string.qlottocr_working))
        .setContentText(said(context, state))
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setProgress(100, ((hearing?.fraction ?: 0f) * 100).roundToInt(), hearing?.stage != HearingStage.LISTENING && hearing?.stage != HearingStage.SENDING)
        .setContentIntent(PendingIntent.getActivity(context, 0, Intent(context, QuadernoActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        .build()
    }
  }
}

/** How far the computer is, in a few words. */
internal fun said(context: Context, state: ComputerState): String {
  val hearing = (state as? ComputerState.Working)?.hearing ?: return ""
  val percent = (hearing.fraction * 100).roundToInt()
  return when (hearing.stage) {
    HearingStage.SENDING -> context.getString(R.string.qlottocr_sending, percent)
    HearingStage.QUEUED -> context.getString(R.string.qlottocr_queued)
    HearingStage.PREPARING -> context.getString(R.string.qlottocr_preparing)
    HearingStage.LISTENING -> context.getString(R.string.qlottocr_listening, percent)
    HearingStage.FINISHING -> context.getString(R.string.qlottocr_finishing)
  }
}
