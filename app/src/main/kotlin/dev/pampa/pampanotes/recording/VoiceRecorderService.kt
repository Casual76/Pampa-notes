package dev.pampa.pampanotes.recording

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import dev.pampa.pampanotes.MainActivity
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.work.AppNotifications
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Servizio in primo piano `microphone` per il registratore vocale nativo (`engine-audio`).
 *
 * - Usa sempre un titolo generico e `VISIBILITY_PRIVATE` + `publicVersion` (mai titoli di note
 *   sulla schermata di blocco o nella tendina notifiche).
 * - Conferma in modo esplicito la promozione a `startForeground()` tramite [startAndConfirm] prima
 *   che il controller apra il microfono (Android 14+ safe, zero crash `did not call startForeground`).
 * - Gli aggiornamenti di stato ([update]) aggiornano direttamente la notifica solo se il servizio e'
 *   effettivamente in primo piano per quel token, senza mai creare un servizio normale orfano.
 */
class VoiceRecorderService : Service() {

  @EntryPoint
  @InstallIn(SingletonComponent::class)
  interface RecorderEntryPoint {
    fun controller(): VoiceRecorderController
  }

  private fun controller(): VoiceRecorderController =
    EntryPointAccessors.fromApplication(applicationContext, RecorderEntryPoint::class.java).controller()

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val action = intent?.action ?: ACTION_START
    val token = intent?.getLongExtra(EXTRA_TOKEN, 0L) ?: 0L
    val paused = intent?.getBooleanExtra(EXTRA_PAUSED, false) ?: false

    when (action) {
      ACTION_START -> {
        val notification = buildNotification(this, paused = paused)
        val started = runCatching {
          val fgsType = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
          ServiceCompat.startForeground(this, AppNotifications.ID_RECORDING_FOREGROUND, notification, fgsType)
        }.onFailure { error ->
          Log.w(LOG_TAG, "Unable to start microphone foreground service", error)
          if (token != 0L) {
            pendingStarts.remove(token)?.complete(false)
          }
          if (runningToken == token) runningToken = 0L
          controller().onForegroundServiceFailed(token, error)
        }.isSuccess
        if (!started) {
          stopSelf()
          return START_NOT_STICKY
        }
        val waiter = if (token != 0L) pendingStarts.remove(token) else null
        if (token != 0L && waiter == null) {
          // Il chiamante ha gia' rinunciato (timeout o annullamento): onorato `startForeground`,
          // chiudiamo subito il servizio senza lasciare una notifica orfana.
          stopForegroundCompat()
          stopSelf()
          return START_NOT_STICKY
        }
        runningToken = token
        waiter?.complete(true)
      }

      ACTION_PAUSE -> {
        controller().pause()
      }

      ACTION_RESUME -> {
        controller().resume()
      }

      ACTION_FINISH -> {
        controller().finish()
      }

      ACTION_STOP -> {
        if (token == 0L || runningToken == token) {
          runningToken = 0L
          stopForegroundCompat()
          stopSelf()
        }
      }
    }
    return START_NOT_STICKY
  }

  override fun onDestroy() {
    val lostToken = runningToken
    runningToken = 0L
    if (lostToken != 0L) {
      pendingStarts.remove(lostToken)?.complete(false)
    }
    for ((key, deferred) in pendingStarts) {
      if (pendingStarts.remove(key, deferred)) {
        deferred.complete(false)
      }
    }
    stopForegroundCompat()
    super.onDestroy()
  }

  private fun stopForegroundCompat() {
    runCatching {
      ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }
    runCatching {
      getSystemService(NotificationManager::class.java)?.cancel(AppNotifications.ID_RECORDING_FOREGROUND)
    }
  }

  companion object {
    private const val LOG_TAG = "PampaNotes"
    private const val ACTION_START = "dev.pampa.pampanotes.recording.START"
    private const val ACTION_PAUSE = "dev.pampa.pampanotes.recording.PAUSE"
    private const val ACTION_RESUME = "dev.pampa.pampanotes.recording.RESUME"
    private const val ACTION_FINISH = "dev.pampa.pampanotes.recording.FINISH"
    private const val ACTION_STOP = "dev.pampa.pampanotes.recording.STOP"
    private const val EXTRA_TOKEN = "token"
    private const val EXTRA_PAUSED = "paused"
    private const val REQ_OPEN = 301
    private const val REQ_TOGGLE = 302
    private const val REQ_FINISH = 303
    private const val FGS_CONFIRM_TIMEOUT_MS = 3_000L

    @Volatile
    private var runningToken: Long = 0L

    private val pendingStarts = ConcurrentHashMap<Long, CompletableDeferred<Boolean>>()

    fun isActive(token: Long): Boolean = token != 0L && runningToken == token

    suspend fun startAndConfirm(context: Context, token: Long, paused: Boolean = false): Boolean {
      val ack = CompletableDeferred<Boolean>()
      pendingStarts[token] = ack
      val launched = runCatching {
        val intent = Intent(context, VoiceRecorderService::class.java).apply {
          action = ACTION_START
          putExtra(EXTRA_TOKEN, token)
          putExtra(EXTRA_PAUSED, paused)
        }
        ContextCompat.startForegroundService(context, intent)
      }.onFailure { error ->
        Log.w(LOG_TAG, "startForegroundService failed for VoiceRecorderService", error)
      }.isSuccess
      if (!launched) {
        pendingStarts.remove(token, ack)
        return false
      }
      return try {
        withTimeoutOrNull(FGS_CONFIRM_TIMEOUT_MS) { ack.await() } == true
      } finally {
        pendingStarts.remove(token, ack)
      }
    }

    /**
     * Aggiorna la notifica solo se il servizio e' attivamente in primo piano per [token].
     * Non chiama mai `startService()`, evitando servizi normali orfani o notifiche non rimovibili.
     */
    fun update(context: Context, token: Long, paused: Boolean) {
      if (!isActive(token)) return
      runCatching {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager?.notify(AppNotifications.ID_RECORDING_FOREGROUND, buildNotification(context, paused = paused))
      }
    }

    fun stop(context: Context, token: Long) {
      pendingStarts.remove(token)?.complete(false)
      val wasActive = (token == 0L && runningToken != 0L) || (token != 0L && runningToken == token)
      if (!wasActive) return
      runningToken = 0L
      runCatching {
        context.stopService(Intent(context, VoiceRecorderService::class.java))
      }
      runCatching {
        context.getSystemService(NotificationManager::class.java)?.cancel(AppNotifications.ID_RECORDING_FOREGROUND)
      }
    }

    private fun buildNotification(context: Context, paused: Boolean): Notification {
      val openIntent = Intent(context, MainActivity::class.java).apply {
        addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
      }
      val openPending = PendingIntent.getActivity(
        context,
        REQ_OPEN,
        openIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

      val toggleAction = if (paused) ACTION_RESUME else ACTION_PAUSE
      val toggleLabel = context.getString(if (paused) R.string.recorder_action_resume else R.string.recorder_action_pause)
      val togglePending = PendingIntent.getService(
        context,
        REQ_TOGGLE,
        Intent(context, VoiceRecorderService::class.java).setAction(toggleAction),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

      val finishPending = PendingIntent.getService(
        context,
        REQ_FINISH,
        Intent(context, VoiceRecorderService::class.java).setAction(ACTION_FINISH),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

      val genericTitle = context.getString(R.string.recorder_default_title)
      val statusText = context.getString(if (paused) R.string.recorder_notification_paused else R.string.recorder_notification_recording)

      val publicVersion = NotificationCompat.Builder(context, AppNotifications.CHANNEL_RECORDING)
        .setContentTitle(context.getString(R.string.app_name))
        .setContentText(statusText)
        .setSmallIcon(android.R.drawable.ic_btn_speak_now)
        .setOngoing(true)
        .setSilent(true)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .build()

      return NotificationCompat.Builder(context, AppNotifications.CHANNEL_RECORDING)
        .setContentTitle(genericTitle)
        .setContentText(statusText)
        .setSmallIcon(android.R.drawable.ic_btn_speak_now)
        .setOngoing(true)
        .setSilent(true)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setPublicVersion(publicVersion)
        .setContentIntent(openPending)
        .addAction(0, toggleLabel, togglePending)
        .addAction(0, context.getString(R.string.recorder_action_done), finishPending)
        .build()
    }
  }
}
