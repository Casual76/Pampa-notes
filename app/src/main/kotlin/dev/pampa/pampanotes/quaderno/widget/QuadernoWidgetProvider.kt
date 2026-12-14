package dev.pampa.pampanotes.quaderno.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.quaderno.ACTION_QUADERNO_NEW_NOTE
import dev.pampa.pampanotes.quaderno.ACTION_QUADERNO_NEW_TEMPLATE
import dev.pampa.pampanotes.quaderno.ACTION_QUADERNO_SEARCH
import dev.pampa.pampanotes.quaderno.QuadernoActivity

/**
 * Lotto 5 (NUCLEO §1.7) · Widget rapido per la schermata Home di Quaderno.
 *
 * Sicurezza e riservatezza (D54):
 * - Zero accessi a rete (`INTERNET` assente) e zero letture su disco nel BroadcastReceiver.
 * - Non espone mai titoli, tag, anteprime o conteggi di note (100% sicuro anche su schermata di blocco / note bloccate).
 * - Tutti i `PendingIntent` sono espliciti verso [QuadernoActivity] e `FLAG_IMMUTABLE`.
 */
class QuadernoWidgetProvider : AppWidgetProvider() {
  override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
    if (appWidgetIds.isEmpty()) return
    // H4 · Filtra contro gli ID posseduti dal provider per bloccare broadcast APPWIDGET_UPDATE falsificati (DoS main-thread).
    val owned = appWidgetManager.getAppWidgetIds(ComponentName(context, QuadernoWidgetProvider::class.java)).toSet()
    val targetIds = appWidgetIds.filter { it in owned }.distinct().toIntArray()
    if (targetIds.isEmpty()) return
    appWidgetManager.updateAppWidget(targetIds, buildRemoteViews(context))
  }

  companion object {
    private const val REQ_NEW_NOTE = 5101
    private const val REQ_NEW_TEMPLATE = 5102
    private const val REQ_SEARCH = 5103

    internal fun actionIntent(context: Context, action: String): Intent =
      Intent(action).apply {
        component = ComponentName(context.packageName, QuadernoActivity::class.java.name)
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
      }

    internal fun buildRemoteViews(context: Context): RemoteViews {
      val views = RemoteViews(context.packageName, R.layout.quaderno_widget)
      views.setOnClickPendingIntent(
        R.id.quaderno_widget_new,
        pendingLaunch(context, REQ_NEW_NOTE, ACTION_QUADERNO_NEW_NOTE),
      )
      views.setOnClickPendingIntent(
        R.id.quaderno_widget_templates,
        pendingLaunch(context, REQ_NEW_TEMPLATE, ACTION_QUADERNO_NEW_TEMPLATE),
      )
      views.setOnClickPendingIntent(
        R.id.quaderno_widget_search,
        pendingLaunch(context, REQ_SEARCH, ACTION_QUADERNO_SEARCH),
      )
      return views
    }

    private fun pendingLaunch(context: Context, requestCode: Int, action: String): PendingIntent =
      PendingIntent.getActivity(
        context,
        requestCode,
        actionIntent(context, action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
  }
}
