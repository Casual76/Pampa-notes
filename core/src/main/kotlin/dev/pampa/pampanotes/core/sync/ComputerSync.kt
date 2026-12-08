package dev.pampa.pampanotes.core.sync

import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import dev.pampa.pampanotes.core.settings.SyncSessionSnapshot
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Il computer di casa segue l'account: indirizzi, nome, modello e token del companion salgono
 * al Worker (`/v1/account/computer`) e scendono sugli altri dispositivi. Chi entra con Google su
 * un telefono nuovo trova il PC gia' collegato, e chi lo ricollega col QR su un dispositivo lo
 * ritrova ricollegato sugli altri.
 *
 * Gira dentro ogni giro di sincronizzazione, dopo che il token si e' dimostrato buono. Un giro
 * qui costa una GET, e una PUT solo quando qualcosa e' cambiato. La chiave di Groq non passa di
 * qui: e' dell'utente e del suo account Groq, non del computer di casa.
 *
 * B2 · La sessione con cui si chiede si fotografa prima della rete ([SyncSessionSnapshot]), e quello che
 * torna si scrive solo se la sessione e' ancora quella: un'uscita da remoto, un cambio di server o un
 * rinnovo arrivati mentre la GET era in volo vincono, e la risposta si butta in silenzio.
 */
@Singleton
class ComputerSync @Inject constructor(
  private val api: SyncApi,
  private val settingsStore: PampaSettingsStore,
) {

  enum class Outcome { UNCHANGED, PUSHED, APPLIED }

  suspend fun sync(baseUrl: String, token: String, deviceId: String): Outcome {
    val session = settingsStore.syncSessionSnapshot()
    // La sessione di adesso non e' quella con cui il giro e' partito: niente da chiedere con le credenziali
    // di prima, e niente da scrivere sopra quelle di adesso.
    if (session.serverUrl != baseUrl || session.token != token) return Outcome.UNCHANGED
    return sync(session, deviceId)
  }

  /** Il giro con una sessione gia' fotografata: [session] e' anche la condizione di ogni scrittura. */
  suspend fun sync(session: SyncSessionSnapshot, deviceId: String): Outcome {
    val baseUrl = session.serverUrl
    val token = session.token?.takeIf { it.isNotBlank() } ?: return Outcome.UNCHANGED
    val settings = settingsStore.current()
    val local = ComputerMerge.Local(
      hasEndpoint = settings.hasEndpoint,
      updatedAt = settings.endpointUpdatedAt,
      dirty = settings.endpointDirty,
    )
    val remote = api.getComputer(baseUrl, token)
    // Il computer qui e' quello dell'account di prima (cambio di account, SyncRepository): non sale
    // su questo — porterebbe il token del companion di qualcun altro — ma quello di questo account,
    // se c'e', scende e prende il suo posto, qualunque sia la data.
    if (settingsStore.computerIsForeign()) {
      if (remote == null || !remote.hasEndpoint) return Outcome.UNCHANGED
      val applied = apply(remote, session)
      if (applied) settingsStore.clearComputerForeign()
      return if (applied) Outcome.APPLIED else Outcome.UNCHANGED
    }
    return when (ComputerMerge.decide(local, remote)) {
      ComputerMerge.Decision.NOTHING -> Outcome.UNCHANGED
      ComputerMerge.Decision.APPLY -> if (apply(requireNotNull(remote), session)) Outcome.APPLIED else Outcome.UNCHANGED
      ComputerMerge.Decision.PUSH -> {
        // B2 · Rilegge endpoint e token nello stesso snapshot che verifica la sessione: una modifica o
        // un'uscita da remoto avvenute mentre la GET era in volo bloccano il push invece di spedire un
        // token nuovo alla sessione vecchia.
        val push = settingsStore.computerPushSnapshot(expectedSession = session, expectedUpdatedAt = local.updatedAt)
          ?: return Outcome.UNCHANGED
        // Un computer configurato prima che seguisse l'account non ha una data: prende quella di adesso.
        val at = local.updatedAt.takeIf { it > 0 } ?: System.currentTimeMillis()
        val response = api.putComputer(
          baseUrl,
          token,
          PutComputerRequest(
            url = push.url,
            remoteUrl = push.remoteUrl,
            name = push.name,
            model = push.model,
            // Senza token qui: se il computer non c'e' piu' lo si toglie anche la', altrimenti resta
            // quello che l'account ha. Un token illeggibile (Keystore di un altro telefono) non deve
            // cancellare quello buono.
            token = push.token ?: if (push.hasEndpoint) null else "",
            updatedAt = at,
            deviceId = deviceId,
          ),
        )
        if (response.accepted) {
          // L'ora che il server ha tenuto, non la nostra: un orologio avanti viene riportato al suo,
          // e se si tenesse la nostra il giro dopo la rimanderebbe come piu' recente, all'infinito.
          val kept = response.computer.updatedAt.takeIf { it > 0 } ?: at
          settingsStore.markEndpointSynced(expectedUpdatedAt = local.updatedAt, syncedAt = kept, expectedSession = session)
          Outcome.PUSHED
        } else {
          // Qualcuno ha scritto dopo di noi: la sua versione e' nella risposta.
          if (apply(response.computer, session)) Outcome.APPLIED else Outcome.UNCHANGED
        }
      }
    }
  }

  private suspend fun apply(remote: AccountComputer, session: SyncSessionSnapshot): Boolean = settingsStore.applyRemoteEndpoint(
    url = remote.url,
    remoteUrl = remote.remoteUrl,
    name = remote.name,
    model = remote.model,
    token = remote.token,
    updatedAt = remote.updatedAt,
    expectedSession = session,
  )
}
