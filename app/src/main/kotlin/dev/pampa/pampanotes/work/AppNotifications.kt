package dev.pampa.pampanotes.work

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.WorkManager
import java.util.UUID
import dev.pampa.pampanotes.MainActivity
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.db.TranscriptionRunEntity
import dev.pampa.pampanotes.ui.common.RunText
import dev.pampa.pampanotes.ui.common.jobErrorRes

/** I canali di notifica: uno per i lavori in corso (silenzioso), uno per gli esiti. */
object AppNotifications {
  const val CHANNEL_JOBS = "jobs"
  const val CHANNEL_RESULTS = "results"
  const val CHANNEL_RECORDING = "recording"

  const val ID_TRANSCRIPTION_FOREGROUND = 1001
  const val ID_REFINEMENT_FOREGROUND = 1002
  const val ID_ARCHIVE_FOREGROUND = 1003
  const val ID_FETCH_FOREGROUND = 1004
  private const val ID_NEEDS_APP = 1005
  private const val ID_TAILSCALE = 1006
  const val ID_RECORDING_FOREGROUND = 1007
  private const val ID_RESULT_BASE = 2000

  fun createChannels(context: Context) {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    manager.createNotificationChannel(
      // Bassa importanza: un lavoro che dura venti minuti non deve suonare, deve solo restare
      // visibile abbastanza da tenere il processo vivo e da farsi annullare.
      NotificationChannel(CHANNEL_JOBS, context.getString(R.string.channel_jobs), NotificationManager.IMPORTANCE_LOW).apply {
        description = context.getString(R.string.channel_jobs_detail)
        setShowBadge(false)
      },
    )
    manager.createNotificationChannel(
      NotificationChannel(CHANNEL_RESULTS, context.getString(R.string.channel_results), NotificationManager.IMPORTANCE_DEFAULT).apply {
        description = context.getString(R.string.channel_results_detail)
      },
    )
    manager.createNotificationChannel(
      NotificationChannel(CHANNEL_RECORDING, context.getString(R.string.channel_recording), NotificationManager.IMPORTANCE_LOW).apply {
        description = context.getString(R.string.channel_recording_detail)
        setShowBadge(false)
      },
    )
  }

  /**
   * La notifica del lavoro in corso.
   *
   * Porta il tasto per annullare: senza, l'unico modo di fermare una trascrizione partita per
   * sbaglio su un file da un'ora e' aprire l'app e cercarla.
   */
  fun buildProgress(
    context: Context,
    title: String,
    text: String?,
    progress: Float?,
    workId: UUID,
  ): Notification = buildProgress(context, title, text, progress, WorkManager.getInstance(context).createCancelPendingIntent(workId))

  /**
   * Come sopra, con il tasto «Annulla» che fa quello che dice [cancel]: per le trascrizioni annulla
   * il lavoro e non il worker (vedi `JobCancelReceiver`). Null: nessun tasto.
   */
  fun buildProgress(
    context: Context,
    title: String,
    text: String?,
    progress: Float?,
    cancel: PendingIntent?,
  ): Notification {
    val builder = NotificationCompat.Builder(context, CHANNEL_JOBS)
      .setContentTitle(title)
      .setSmallIcon(android.R.drawable.stat_sys_upload)
      .setOngoing(true)
      .setSilent(true)
      .setContentIntent(openApp(context))
    cancel?.let { builder.addAction(0, context.getString(R.string.action_cancel), it) }
    text?.let(builder::setContentText)
    if (progress != null) {
      builder.setProgress(100, (progress * 100).toInt().coerceIn(0, 100), false)
    } else {
      builder.setProgress(0, 0, true)
    }
    return builder.build()
  }

  /**
   * La trascrizione e' pronta, e com'e' andata: «40 min in 48 s — 50× il tempo reale · 5.214
   * parole». E' il momento in cui la velocita' interessa, quindi si dice qui e non solo nella home.
   *
   * @param run i numeri appena scritti; null se non si sono potuti scrivere, e allora le sole parole.
   */
  fun notifyDone(context: Context, jobId: String, wordCount: Int, run: TranscriptionRunEntity? = null) {
    notify(
      context = context,
      jobId = jobId,
      title = context.getString(R.string.notification_done_title),
      text = RunText.notification(context.resources, run, wordCount),
    )
  }

  /**
   * Il testo ripulito e' pronto.
   *
   * Quando il conto delle parole si discosta troppo dal grezzo la notifica lo dice: un testo
   * accorciato del quaranta per cento puo' essere un testo pieno di "ehm" ripulito bene, oppure un
   * riassunto, e la differenza la vede solo chi guarda.
   */
  fun notifyRefined(context: Context, jobId: String, wordCount: Int, suspicious: Boolean) {
    notify(
      context = context,
      jobId = jobId,
      title = context.getString(
        if (suspicious) R.string.notification_refined_check else R.string.notification_refined_title,
      ),
      text = context.resources.getQuantityString(R.plurals.notification_done_words, wordCount, wordCount),
    )
  }

  fun notifyFailed(context: Context, jobId: String, errorCode: String, provider: String) {
    // Il perche' sta gia' nella notifica: «apri i Lavori per vedere» costava un giro per leggerlo.
    notify(
      context = context,
      jobId = jobId,
      title = context.getString(R.string.notification_failed_title),
      text = context.getString(jobErrorRes(errorCode, provider)),
    )
  }

  /**
   * Le trascrizioni sono pronte a partire, ma Android non lascia partire il servizio in primo piano
   * finche' l'app non si apre (un worker svegliato in background, da Android 12). Un tocco la apre,
   * e aprirla sveglia le code. Una sola, qualunque sia la coda: rimetterla la aggiorna senza suonare
   * di nuovo.
   */
  fun notifyNeedsApp(context: Context) {
    post(
      context = context,
      id = ID_NEEDS_APP,
      title = context.getString(R.string.notification_needs_app_title),
      text = context.getString(R.string.notification_needs_app_text),
      alertOnce = true,
    )
  }

  /** Il worker e' partito: la richiesta di aprire l'app non serve piu'. */
  fun cancelNeedsApp(context: Context) {
    runCatching { NotificationManagerCompat.from(context).cancel(ID_NEEDS_APP) }
  }

  /**
   * Il computer di casa non si vede, ne' sulla rete ne' da fuori, e Tailscale e' spento (vedi
   * `TailscaleReminder`). Il tocco apre Tailscale (o lo store, se non c'e'); «Accendi» glielo chiede
   * senza aprirlo, e la coda riparte appena la rete arriva.
   */
  fun notifyTailscale(context: Context, waiting: Int, installed: Boolean) {
    val open = PendingIntent.getActivity(
      context,
      ID_TAILSCALE,
      Tailscale.launchIntent(context) ?: Tailscale.storeIntent(),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    val text = context.resources.getQuantityString(R.plurals.notification_tailscale_text, waiting, waiting)
    val builder = NotificationCompat.Builder(context, CHANNEL_RESULTS)
      .setContentTitle(context.getString(R.string.notification_tailscale_title))
      .setContentText(text)
      .setStyle(NotificationCompat.BigTextStyle().bigText(text))
      .setSmallIcon(android.R.drawable.stat_sys_warning)
      .setAutoCancel(true)
      .setOnlyAlertOnce(true)
      .setContentIntent(open)
    if (installed) {
      val turnOn = PendingIntent.getBroadcast(
        context,
        ID_TAILSCALE,
        TailscaleReceiver.intent(context),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
      )
      builder.addAction(0, context.getString(R.string.tailscale_turn_on), turnOn)
    }
    show(context, ID_TAILSCALE, builder.build())
  }

  fun cancelTailscale(context: Context) {
    runCatching { NotificationManagerCompat.from(context).cancel(ID_TAILSCALE) }
  }

  private fun notify(context: Context, jobId: String, title: String, text: String) {
    post(context, ID_RESULT_BASE + jobId.hashCode().and(0xFFF), title, text)
  }

  private fun post(context: Context, id: Int, title: String, text: String, alertOnce: Boolean = false) {
    val notification = NotificationCompat.Builder(context, CHANNEL_RESULTS)
      .setContentTitle(title)
      .setContentText(text)
      // Due righe invece di una troncata: la frase con la velocita' e' lunga, e la fine e' il bello.
      .setStyle(NotificationCompat.BigTextStyle().bigText(text))
      .setSmallIcon(android.R.drawable.stat_notify_chat)
      .setAutoCancel(true)
      .setOnlyAlertOnce(alertOnce)
      .setContentIntent(openApp(context))
      .build()
    show(context, id, notification)
  }

  private fun show(context: Context, id: Int, notification: Notification) {
    val manager = NotificationManagerCompat.from(context)
    if (!manager.areNotificationsEnabled()) return
    // Da Android 13 il permesso e' a parte: senza, notify non fa niente e lint lo segnala.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) return
    runCatching { manager.notify(id, notification) }
  }

  private fun openApp(context: Context): PendingIntent {
    val intent = Intent(context, MainActivity::class.java).apply {
      flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }
    return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
  }
}
