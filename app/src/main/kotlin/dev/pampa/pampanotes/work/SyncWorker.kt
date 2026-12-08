package dev.pampa.pampanotes.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dev.pampa.pampanotes.core.importing.StartupRepairs
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import dev.pampa.pampanotes.core.sync.SyncReport
import dev.pampa.pampanotes.core.sync.SyncRepository
import dev.pampa.pampanotes.ui.settings.AccountSignIn

/**
 * Un giro di sincronizzazione con l'indice in cloud.
 *
 * **Non** in primo piano: dura secondi, e' testo. Il worker della trascrizione ha una notifica
 * perche' dura ore; questo no, e una notifica per un lavoro di tre secondi sarebbe rumore.
 * L'esito finisce nei dati del lavoro, da dove la pagina Sincronizzazione lo legge.
 */
@HiltWorker
class SyncWorker @AssistedInject constructor(
  @Assisted context: Context,
  @Assisted params: WorkerParameters,
  private val repository: SyncRepository,
  private val settingsStore: PampaSettingsStore,
  private val scheduler: WorkScheduler,
  private val repairs: StartupRepairs,
  private val relayScheduler: CloudRelayScheduler,
  private val accountSignIn: AccountSignIn,
) : CoroutineWorker(context, params) {

  override suspend fun doWork(): Result {
    val before = settingsStore.current()
    if (!before.syncEnabled) return Result.success()
    var report = repository.syncNow()
    // B4 · Una sessione Account Pampa rifiutata (401) si rinnova in silenzio con un JWT fresco dallo
    // Store, e il giro si rifa' una volta: prima restava «token non riconosciuto» in pagina finche'
    // qualcuno non usciva e rientrava a mano. Un altro account o un codice scritto a mano no.
    if (shouldRefreshSession(report, before.syncViaPampa) &&
      accountSignIn.refreshPampaSessionIfNeeded(applicationContext, rejectedGeneration = report.sessionGeneration)
    ) {
      report = repository.syncNow()
    }
    // Dopo il pull, non prima: le note che un altro dispositivo ha gia' riparato arrivano sistemate,
    // e qui non si riscrive niente. Quello che cambia sale col prossimo giro.
    if (repairs.run() && report.completed) scheduler.syncSoon()
    // Le righe nuove sono arrivate: se si e' chiesto di tenere tutto anche qui, i loro file si
    // vanno a prendere adesso. Il worker si chiude da solo se non c'e' niente da scaricare.
    if (report.completed) relayScheduler.kick()
    val settings = settingsStore.current()
    if (report.completed && settings.mirrorEnabled && settings.hasEndpoint) scheduler.fetchNow(settings.archiveOnlyUnmetered)
    val data = workDataOf(
      KEY_PUSHED to report.pushed,
      KEY_PULLED to report.pulled,
      KEY_DELETED to report.deleted,
      KEY_FORKED to report.forked,
      KEY_REJECTED to report.rejected,
      KEY_TOO_LARGE to report.tooLarge,
      KEY_ERROR to report.error,
    )
    if (report.ok) return Result.success(data)
    // Un token sbagliato o un protocollo diverso non si sistemano riprovando fra un minuto: si
    // chiude con l'errore scritto, e lo si legge in pagina. Il resto — rete, server giu' — si riprova.
    // Un altro account neppure: aspetta una scelta di chi usa il telefono, non un altro tentativo.
    val permanent = report.foreignAccount || report.tooLarge > 0 || report.unauthorized ||
      report.error?.let { it.contains("401") || it.contains("token") || it.contains("protocollo") } == true
    return if (permanent || runAttemptCount >= MAX_ATTEMPTS) Result.success(data) else Result.retry()
  }

  companion object {
    const val KEY_PUSHED = "pushed"
    const val KEY_PULLED = "pulled"
    const val KEY_DELETED = "deleted"
    const val KEY_FORKED = "forked"
    const val KEY_REJECTED = "rejected"
    const val KEY_TOO_LARGE = "too_large"
    const val KEY_ERROR = "error"
    private const val MAX_ATTEMPTS = 4

    /**
     * B4 · Vale la pena chiedere una sessione nuova: il Worker ha detto 401 (o, da un server di prima,
     * un errore che lo nomina) a una sessione aperta con Account Pampa. Mai per un altro account — quello
     * aspetta una scelta di chi usa il telefono — ne' per un codice scritto a mano.
     */
    internal fun shouldRefreshSession(report: SyncReport, syncViaPampa: Boolean): Boolean =
      syncViaPampa && !report.ok && !report.foreignAccount &&
        (report.unauthorized || report.error?.contains("401") == true)
  }
}
