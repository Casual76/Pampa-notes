package dev.pampa.pampanotes.diagnostics

import dev.pampa.pampanotes.core.db.JobEntity
import dev.pampa.pampanotes.core.db.JobState
import dev.pampa.pampanotes.core.settings.PampaSettings
import dev.pampa.pampanotes.ui.home.SyncHealth
import dev.pampa.pampanotes.ui.settings.AccountSignIn

/**
 * B5 · La sezione di Pampa Notes nei rapporti di «Segnala un problema» (`FluidReportSections`, via
 * `FluidDiagnostics.addSection`): com'e' messa la sincronizzazione, la coda dei lavori e il computer di casa.
 *
 * **Solo forme e conteggi, mai contenuti.** Niente titoli di note, cartelle o sessioni, niente indirizzi
 * (il server personalizzato o l'IP del PC sono di chi usa l'app), niente token, niente nomi di dispositivi
 * (le fasi `elsewhere:<dispositivo>` dei lavori non entrano), niente messaggi d'errore liberi: dell'ultimo
 * errore del sync si dice solo la famiglia. Il testo passa comunque dal filtro dei dati personali
 * dell'engine; questa e' la prima difesa, non l'unica.
 */
object PampaReportSection {
  const val KEY = "pampa-notes"
  const val TITLE = "Pampa Notes"
  const val TITLE_ITALIAN = "Pampa Notes"

  /** La famiglia dell'ultimo errore di sincronizzazione, senza il testo del server. */
  internal fun syncErrorKind(error: String): String {
    if (error.isBlank()) return "none"
    if (SyncHealth.isAuthError(error)) return "auth"
    val e = error.lowercase()
    return when {
      "altro account" in e || "another account" in e -> "foreign_account"
      "troppo grand" in e || "too large" in e || "too_large" in e -> "too_large"
      "protocollo" in e || "409" in e -> "protocol"
      "timeout" in e || "unable to resolve" in e || "failed to connect" in e || "unreachable" in e -> "network"
      "server non configurato" in e -> "not_configured"
      else -> "other"
    }
  }

  /** Il testo della sezione: righe `chiave: valore`, in inglese, per chi legge il rapporto. */
  fun render(
    settings: PampaSettings,
    jobs: List<JobEntity>,
    foreignAccount: Boolean,
    now: Long = System.currentTimeMillis(),
  ): String = buildString {
    appendLine("[sync]")
    appendLine("enabled: ${settings.syncEnabled}")
    appendLine("signed_in: ${settings.syncHasToken}")
    appendLine("via_pampa_account: ${settings.syncViaPampa}")
    val server = when {
      settings.syncServerUrl.isBlank() -> "none"
      AccountSignIn.isOfficialSyncUrl(settings.syncServerUrl) -> "official"
      else -> "custom"
    }
    appendLine("server: $server")
    appendLine("foreign_account: $foreignAccount")
    appendLine("last_sync_age_min: ${if (settings.lastSyncAt > 0) ((now - settings.lastSyncAt).coerceAtLeast(0) / 60_000) else "never"}")
    appendLine("last_error: ${syncErrorKind(settings.lastSyncError)}")

    appendLine("[queue]")
    val active = jobs.filter { it.state.isActive }
    appendLine("active: ${active.size}")
    active.groupBy { it.provider }.toSortedMap().forEach { (provider, list) ->
      val states = list.groupingBy { it.state.name.lowercase() }.eachCount().toSortedMap()
        .entries.joinToString(", ") { "${it.key}=${it.value}" }
      appendLine("  ${safeToken(provider)}: $states")
    }
    val failed = jobs.filter { it.state == JobState.FAILED }
    appendLine("failed: ${failed.size}")
    failed.mapNotNull { it.errorCode }.groupingBy { safeToken(it) }.eachCount().toSortedMap().forEach { (code, count) ->
      appendLine("  $code: $count")
    }

    appendLine("[computer]")
    appendLine("configured: ${settings.hasEndpoint}")
    appendLine("home_address: ${settings.endpointUrl.isNotBlank()}")
    appendLine("remote_address: ${settings.endpointRemoteUrl.isNotBlank()}")
    appendLine("has_token: ${settings.endpointHasToken}")
    appendLine("from_account: ${settings.endpointFromAccount}")
    appendLine("archive: ${settings.archiveEnabled}")
    appendLine("archive_wifi_only: ${settings.archiveOnlyUnmetered}")
    appendLine("keep_all_here: ${settings.mirrorEnabled}")
    appendLine("computer_only: ${settings.customOnly}")
    appendLine("provider: ${settings.transcriptionProvider.id}")
    appendLine("auto_transcribe: ${settings.autoTranscribeOnImport}")
    appendLine("recordings_locked: ${settings.lockRecordingsSection}")
  }.trimEnd()

  /** Solo lettere, cifre, `_`, `-` e `.`: un codice d'errore o un provider, mai una frase. */
  private fun safeToken(raw: String): String =
    raw.filter { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }.take(40).ifEmpty { "?" }
}
