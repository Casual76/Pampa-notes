package dev.pampa.pampanotes.core.sync

import androidx.room.withTransaction
import dev.pampa.pampanotes.core.db.DamagedDatabase
import dev.pampa.pampanotes.core.db.PampaDatabase
import dev.pampa.pampanotes.core.db.SyncMetaEntity
import dev.pampa.pampanotes.core.db.SyncOutboxEntity
import dev.pampa.pampanotes.core.db.SyncStateEntity
import dev.pampa.pampanotes.core.settings.PampaSettings
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import dev.pampa.pampanotes.core.settings.SyncErrorKind
import dev.pampa.pampanotes.core.settings.SyncSessionSnapshot
import dev.pampa.pampanotes.core.files.Hashing
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Come si chiama questo dispositivo nell'indice: il nome scelto in Impostazioni, o il modello. Lo
 * stesso nome finisce nelle statistiche ([dev.pampa.pampanotes.core.db.TranscriptionRunEntity.deviceName]),
 * ed e' da li' che la home capisce se un record e' stato fatto qui o altrove.
 */
fun PampaSettings.deviceLabel(): String = syncDeviceName.ifBlank { android.os.Build.MODEL ?: "dispositivo" }

/** Com'e' andato un giro. */
data class SyncReport(
  val pushed: Int = 0,
  val rejected: Int = 0,
  val pulled: Int = 0,
  val deleted: Int = 0,
  val forked: Int = 0,
  val rebaselined: Boolean = false,
  val error: String? = null,
  val seq: Long = 0,
  /** Righe che il server non prende perche' troppo grandi: restano qui, e lo si scrive. */
  val tooLarge: Int = 0,
  /**
   * Il giro si e' fermato perche' questo database e' stato sincronizzato con un altro account (vedi
   * [SyncRepository.adoptAccount]). [error] dice cosa fare.
   */
  val foreignAccount: Boolean = false,
  /**
   * B4 · Il Worker ha risposto 401: la sessione di questo dispositivo non vale piu' (scaduta, revocata,
   * un ambito che manca). Con Account Pampa se ne puo' chiedere una nuova in silenzio
   * (`AccountSignIn.refreshPampaSessionIfNeeded`); con un codice scritto a mano no.
   */
  val unauthorized: Boolean = false,
  /**
   * B4 · L'epoca della sessione con cui si e' fatto il giro ([PampaSettingsStore.syncSessionSnapshot]): il
   * rinnovo dopo un 401 riguarda solo quella, non una sessione nata nel frattempo.
   */
  val sessionGeneration: Long? = null,
) {
  val ok: Boolean get() = error == null
  /** The exchange completed even if some oversized local rows still need user action. */
  val completed: Boolean get() = ok || (tooLarge > 0 && error == SyncSizeFailures.error(tooLarge))
}

/**
 * Un giro di sincronizzazione: push di quello che e' cambiato qui, pull di quello che e' cambiato
 * altrove, applicazione, e `lastPullSeq` che avanza. Un giro alla volta.
 *
 * Il primo giro di un dispositivo e' speciale, e lo e' anche quello dopo un ripristino di backup:
 * il database ha un `deviceId` che non e' quello di questo telefono (vive nelle preferenze, che
 * un backup non porta), quindi e' un database venuto da altrove. Se non si sa di chi e', si riparte
 * da zero: identita' nuova, impronte azzerate, e **tutto quello che c'e' entra nell'outbox** — i
 * trigger registrano solo il futuro, e senza questa seminatura un archivio gia' pieno non salirebbe
 * mai. Ma se l'account e' quello di sempre (chi esce e rientra, un backup ripristinato sullo stesso
 * account) le impronte e il punto del pull restano: cambia solo l'id. Azzerarle voleva dire tirare
 * tutto da capo senza sapere cosa si era concordato — note cancellate qui che rinascevano, ogni nota
 * cambiata altrove biforcata in una copia di conflitto. Con l'id nuovo le righe scritte con quello
 * vecchio sono «di un altro», e il pull le riporta: e' cosi' che un backup vecchio ritrova le
 * modifiche fatte dopo ([afterRestore]).
 *
 * **Un altro account no.** Chi esce e rientra con un altro account Google sullo stesso telefono
 * trova qui le note del primo: ripartire da zero come un dispositivo nuovo vorrebbe dire seminarle
 * tutte nell'outbox e mandarle nell'indice del secondo — le lezioni di una persona nell'account di
 * un'altra, senza che nessuno l'abbia chiesto. Per questo `status.ownerId` si ricorda
 * (`sync_owner_id`), e se cambia mentre il database ha righe concordate col primo account il giro
 * **si ferma** e lo dice. Tre uscite, tutte esplicite: rientrare col primo account, portare le note
 * nel secondo ([adoptAccount], una scelta da chiedere all'utente), o un database vuoto — cioe' un
 * telefono che col primo account non aveva mai sincronizzato niente — dove non c'e' niente da
 * proteggere e si prosegue da soli. Cambiare *server* non conta: e' un altro mondo, e chi passa
 * dal Worker di prova a quello vero ci arriva con tutto (`setSyncServerUrl` dimentica l'account).
 *
 * **Prima si tira, poi si manda.** Quello che e' cambiato altrove va visto — e se serve
 * biforcato — prima di proporre il proprio: mandando per primi, un dispositivo rimasto indietro
 * scriverebbe sopra una modifica che non ha mai letto. Il push dichiara per ogni riga la base su
 * cui ha scritto (`baseHash`), e il server rifiuta quelle la cui base non e' piu' la versione
 * corrente: succede solo se qualcosa e' arrivato fra il pull e il push, e un secondo giro dei due
 * lo sistema. Le righe rifiutate **restano nell'outbox**: e' l'unico modo in cui il merge le puo'
 * vedere sporche e biforcarle invece di sovrascriverle.
 *
 * Il push rilegge ogni riga al momento di mandarla: se non c'e' piu' diventa un tombstone, e se
 * la sua impronta e' ancora quella concordata (toccata, non cambiata) si toglie dall'outbox e
 * basta. I lotti sono limitati per numero e per peso, e hanno un nome deterministico ([PushPlanner]).
 */
@Singleton
class SyncRepository @Inject constructor(
  private val db: PampaDatabase,
  private val payloads: SyncPayloads,
  private val applier: SyncApplier,
  private val api: SyncApi,
  private val settingsStore: PampaSettingsStore,
  private val computer: ComputerSync,
  private val damaged: DamagedDatabase,
) {
  private val oneAtATime = Mutex()

  suspend fun syncNow(): SyncReport = oneAtATime.withLock {
    val settings = settingsStore.current()
    // Indirizzo e token dalla stessa lettura: un cambio di server a meta' non manda il token di uno all'altro.
    val session = settingsStore.syncSessionSnapshot()
    val url = session.serverUrl.takeIf { it.isNotBlank() } ?: return@withLock failed("server non configurato")
    val token = session.token?.takeIf { it.isNotBlank() }
      ?: return@withLock failed("accesso non configurato", authProblem = true, generation = session.generation)
    val deviceName = settings.deviceLabel()

    try {
      // Questo database e' nato vuoto al posto di uno rovinato: con l'id di prima il pull salterebbe le righe
      // scritte da qui, cioe' quasi tutte, e gli appunti non tornerebbero mai. Come dopo un ripristino.
      // Prima si legge: e' questa lettura ad aprirlo, e quindi a scoprire che era rovinato.
      val bornEmpty = db.sync().state() == null
      if (bornEmpty && damaged.isKept) afterRestore()
      val deviceId = settingsStore.syncDeviceId()
      val status = api.status(url, token)
      val names = status.devices.associate { it.deviceId to it.name.orEmpty() }
      // L'account che questo database conosceva *prima* di questo giro: `checkAccount` impara quello
      // nuovo quando non ne conosceva nessuno, e un account appena imparato non garantisce niente.
      val knownOwner = settingsStore.syncOwnerId()
      // Prima di tutto il resto, computer compreso: niente deve passare da un account all'altro.
      if (!checkAccount(status.ownerId, deviceId)) return@withLock failed(FOREIGN_ACCOUNT, foreignAccount = true, generation = session.generation)
      val state = ensureIdentity(deviceId, status.ownerId, sameAccount = knownOwner == status.ownerId)
      // Protect sourced rows dropped by older clients BEFORE any pull/rebaseline can consider
      // their missing outbox entry proof that the older server version may overwrite them.
      val sizeFailures = sizeFailures(url, status.ownerId, deviceId)
      if (!sizeFailures.recovered) {
        recoverCloudSourceOutbox()
        sizeFailures.finishRecovery()
      }
      // Le statistiche scritte prima che viaggiassero: prendono il nome di qui, e l'UPDATE le mette
      // nell'outbox. Dopo la seminatura di un dispositivo nuovo, cosi' non ci si pestano i piedi.
      db.stats().claimUnnamed(deviceName)
      syncComputer(session, deviceId)
      var pulled = pull(url, token, deviceId, deviceName, names, status.ownerId, state.lastPullSeq, countOrphans = true)
      // Prima del push, sempre: i tombstone dei figli di una riga rinata non devono salire.
      reviveChildren(url, token, deviceId, deviceName, names, status.ownerId)
      var pushed = push(url, token, deviceId, deviceName, sizeFailures)
      if (pushed.rejected > 0) {
        pulled += pull(url, token, deviceId, deviceName, names, status.ownerId, db.sync().state()?.lastPullSeq ?: 0, countOrphans = false)
        reviveChildren(url, token, deviceId, deviceName, names, status.ownerId)
        // Rifiutate e troppo grandi si contano una volta, com'e' finita: il secondo push le rimanda.
        val again = push(url, token, deviceId, deviceName, sizeFailures)
        pushed = Pushed(pushed.sent + again.sent, again.rejected, again.tooLarge)
      }
      val report = SyncReport(
        pushed = pushed.sent,
        rejected = pushed.rejected,
        pulled = pulled.applied,
        deleted = pulled.deleted,
        forked = pulled.forked,
        rebaselined = pulled.rebaselined,
        seq = db.sync().state()?.lastPullSeq ?: 0,
        tooLarge = pushed.tooLarge,
        error = if (pushed.tooLarge > 0) SyncSizeFailures.error(pushed.tooLarge) else null,
      )
      settingsStore.setLastSync(
        System.currentTimeMillis(),
        report.error.orEmpty(),
        if (report.error.isNullOrBlank()) null else SyncErrorKind.OTHER,
      )
      report.copy(sessionGeneration = session.generation)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (error: Exception) {
      val unauthorized = (error as? SyncException)?.code == 401
      failed(
        error.message ?: error::class.java.simpleName,
        unauthorized = unauthorized,
        authProblem = unauthorized,
        generation = session.generation,
      )
    }
  }

  /**
   * Le note di qui entrano nell'account con cui si e' entrati adesso, come da un dispositivo nuovo.
   * Solo su richiesta esplicita dell'utente, dopo un giro fermato con [SyncReport.foreignAccount]:
   * e' la scelta «sono mie, portale qui». Il giro vero lo fa chi chiama, subito dopo.
   */
  suspend fun adoptAccount() = oneAtATime.withLock {
    val url = settingsStore.current().syncServerUrl.takeIf { it.isNotBlank() } ?: return@withLock
    val token = settingsStore.syncToken() ?: return@withLock
    val status = api.status(url, token)
    switchAccount(status.ownerId, settingsStore.syncDeviceId())
  }

  /**
   * Da chiamare subito dopo aver ripristinato un backup, prima del riavvio dell'app.
   *
   * Il database ripristinato ha il `deviceId` di questo telefono, e un `lastPullSeq` e delle
   * impronte di quando il backup e' stato fatto. Senza fare niente, il giro dopo tirerebbe dal punto
   * del backup **escludendo le righe di questo dispositivo** (il pull non rimanda a chi le ha
   * scritte): tutto quello che il telefono aveva scritto dopo il backup resterebbe nell'indice e non
   * tornerebbe mai qui. E con lo stesso id il server lascerebbe al database vecchio sovrascrivere le
   * righe nuove come se fossero sue (un dispositivo puo' riscrivere la sua ultima versione).
   *
   * Qui si dimentica l'id: il primo giro ne prende uno nuovo, e siccome l'account e' lo stesso
   * [ensureIdentity] tiene impronte e punto del pull. Le righe scritte con l'id di prima sono
   * adesso «di un altro», arrivano col pull e passano dal merge a tre vie come ogni altra modifica.
   * Non tocca il database (che in quel momento puo' essere chiuso o appena sostituito): solo le
   * preferenze.
   */
  suspend fun afterRestore() {
    settingsStore.forgetSyncDevice()
    settingsStore.setSyncOrphanAttempts(emptyMap())
    settingsStore.clearSyncReviveRoots(settingsStore.syncReviveRoots())
  }

  /**
   * @return false se questo database e' di un altro account e il giro si deve fermare.
   */
  private suspend fun checkAccount(ownerId: String, deviceId: String): Boolean {
    val known = settingsStore.syncOwnerId()
    if (known == ownerId) {
      // Si e' rientrati con l'account giusto: la domanda lasciata in sospeso non vale piu'.
      if (settingsStore.syncForeignOwner.first().isNotEmpty()) settingsStore.setSyncOwnerId(ownerId)
      return true
    }
    if (known == null) {
      // Il primo giro, o il primo dopo l'aggiornamento che ha introdotto il controllo: si impara.
      settingsStore.setSyncOwnerId(ownerId)
      return true
    }
    if (!holdsSyncedData()) {
      switchAccount(ownerId, deviceId)
      return true
    }
    settingsStore.setSyncForeignOwner(ownerId)
    android.util.Log.w("SyncRepository", "account cambiato ($known -> $ownerId) con note sincronizzate: giro fermato")
    return false
  }

  /** Qualcosa qui e' stato concordato con un account: un'impronta, o almeno una pagina tirata. */
  private suspend fun holdsSyncedData(): Boolean {
    val sync = db.sync()
    return sync.metaCount() > 0 || (sync.state()?.lastPullSeq ?: 0) > 0
  }

  /**
   * Da qui il database e' di [ownerId]: si riparte come un dispositivo nuovo, e il computer di
   * prima resta configurato ma non sale ([PampaSettingsStore.disownComputer]).
   */
  private suspend fun switchAccount(ownerId: String, deviceId: String) {
    db.withTransaction {
      val sync = db.sync()
      sync.upsertState(SyncStateEntity(lastPullSeq = 0, deviceId = deviceId))
      sync.clearAllMeta()
      sync.clearAllOrigin()
      seedOutbox()
    }
    settingsStore.setSyncOrphanAttempts(emptyMap())
    settingsStore.clearSyncReviveRoots(settingsStore.syncReviveRoots())
    settingsStore.disownComputer()
    settingsStore.setSyncOwnerId(ownerId)
  }

  /**
   * Il computer di casa che segue l'account ([ComputerSync]). Subito dopo lo stato, prima delle
   * righe: il primo giro di un dispositivo appena entrato puo' essere lungo, e se si interrompe a
   * meta' il computer deve essere arrivato lo stesso — e' quello che serve per trascrivere.
   * Un suo errore non ferma il giro: le note contano di piu', e al prossimo giro ci si riprova.
   */
  private suspend fun syncComputer(session: SyncSessionSnapshot, deviceId: String) {
    try {
      computer.sync(session, deviceId)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (error: Exception) {
      android.util.Log.w("SyncRepository", "computer di casa: ${error.message}")
    }
  }

  /**
   * Un giro fallito. B4 · [authProblem] scrive il tipo dell'errore ([SyncErrorKind.AUTH]) accanto al testo: la
   * home guida la riga «ricollega l'account» da li', non dalle parole del messaggio.
   */
  private suspend fun failed(
    message: String,
    foreignAccount: Boolean = false,
    unauthorized: Boolean = false,
    authProblem: Boolean = unauthorized,
    generation: Long? = null,
  ): SyncReport {
    settingsStore.setLastSync(System.currentTimeMillis(), message, if (authProblem) SyncErrorKind.AUTH else SyncErrorKind.OTHER)
    return SyncReport(error = message, foreignAccount = foreignAccount, unauthorized = unauthorized, sessionGeneration = generation)
  }

  /**
   * Lo stato di sync di *questo* dispositivo.
   *
   * Un id diverso da quello del database vuol dire un dispositivo che si presenta in un altro modo:
   * uscito e rientrato, ripristinato da un backup, o un database arrivato da altrove. Se l'account e'
   * quello che questo database conosceva gia' ([sameAccount]) e nessuna sua riga viene dall'indice di
   * un altro, quello che e' stato concordato vale ancora: impronte e `lastPullSeq` restano, cambia
   * solo l'id, e nell'outbox entra solo quello che il server non ha mai visto (i trigger hanno gia'
   * messo in coda quello che e' cambiato dopo). Altrimenti — un account nuovo, o non si sa — si
   * riparte da zero.
   */
  private suspend fun ensureIdentity(deviceId: String, ownerId: String, sameAccount: Boolean): SyncStateEntity {
    val sync = db.sync()
    val state = sync.state()
    if (state != null && state.deviceId == deviceId) return state
    if (state != null && sameAccount && holdsSyncedData() && sync.foreignOriginCount(ownerId) == 0) {
      val kept = state.copy(deviceId = deviceId)
      db.withTransaction {
        sync.upsertState(kept)
        seedUnsynced()
      }
      android.util.Log.i("SyncRepository", "id del dispositivo nuovo, stesso account: impronte e seq ${kept.lastPullSeq} tenuti")
      return kept
    }
    val fresh = SyncStateEntity(lastPullSeq = 0, deviceId = deviceId)
    db.withTransaction {
      sync.upsertState(fresh)
      sync.clearAllMeta()
      sync.clearAllOrigin()
      seedOutbox()
    }
    settingsStore.setSyncOrphanAttempts(emptyMap())
    settingsStore.clearSyncReviveRoots(settingsStore.syncReviveRoots())
    return fresh
  }

  private suspend fun seedOutbox() {
    val sync = db.sync()
    sync.seedFolders(); sync.seedNotes(); sync.seedSources(); sync.seedSessions()
    sync.seedAudioParts(); sync.seedTranscripts(); sync.seedExportPresets(); sync.seedTranscriptionRuns()
  }

  private suspend fun seedUnsynced() {
    val sync = db.sync()
    sync.seedUnsyncedFolders(); sync.seedUnsyncedNotes(); sync.seedUnsyncedSources(); sync.seedUnsyncedSessions()
    sync.seedUnsyncedAudioParts(); sync.seedUnsyncedTranscripts(); sync.seedUnsyncedExportPresets(); sync.seedUnsyncedTranscriptionRuns()
  }

  private data class Pushed(val sent: Int = 0, val rejected: Int = 0, val tooLarge: Int = 0) {
    operator fun plus(other: Pushed) = Pushed(sent + other.sent, rejected + other.rejected, tooLarge + other.tooLarge)
  }

  private fun sizeFailures(url: String, ownerId: String, deviceId: String): SyncSizeFailures {
    val scope = Hashing.sha256("wire1\n$url\n$ownerId\n$deviceId")
    return SyncSizeFailures(File(db.openHelper.writableDatabase.path + ".sync-size-$scope.json"))
  }

  private suspend fun push(url: String, token: String, deviceId: String, deviceName: String,
    sizeFailures: SyncSizeFailures): Pushed {
    val sync = db.sync()
    val entries = sync.outbox()
    sizeFailures.retain(entries.map { SyncSizeFailures.key(it.tbl, it.rowId) }.toSet())
    if (entries.isEmpty()) return Pushed()
    val now = System.currentTimeMillis()
    var result = Pushed()

    // Si rilegge tutto adesso: la riga puo' essere sparita, o cambiata da quando la voce e' nata.
    val staged = mutableListOf<Pair<SyncOutboxEntity, WireChange>>()
    for (entry in entries) {
      val encoded = payloads.encode(entry.tbl, entry.rowId)
      val meta = sync.meta(entry.tbl, entry.rowId)
      when {
        encoded == null -> {
          sizeFailures.remove(entry.tbl, entry.rowId)
          // Non c'e' piu'. Se il server non l'ha mai saputa, non c'e' niente da dirgli.
          if (meta == null) { sync.clearOutbox(entry.tbl, entry.rowId, entry.id); continue }
          staged += entry to WireChange(entry.tbl, entry.rowId, WireChange.OP_DELETE, updatedAt = now, baseHash = meta.hash)
        }
        meta != null && meta.hash == encoded.hash -> {
          sizeFailures.remove(entry.tbl, entry.rowId)
          // Toccata, non cambiata: `notes.touch()` e i suoi fratelli. Niente da mandare.
          sync.clearOutbox(entry.tbl, entry.rowId, entry.id)
        }
        else -> {
          val change = WireChange(
            tbl = entry.tbl, id = entry.rowId, op = WireChange.OP_UPSERT,
            updatedAt = encoded.updatedAt, hash = encoded.hash, payload = encoded.payload, segments = encoded.segments,
            baseHash = meta?.hash.orEmpty(),
          )
          if (sizeFailures.blocked(entry.tbl, entry.rowId, encoded.hash) || SyncSizeFailures.exceedsLimits(change)) {
            sizeFailures.record(entry.tbl, entry.rowId, encoded.hash)
            result += Pushed(tooLarge = 1)
          } else {
            sizeFailures.remove(entry.tbl, entry.rowId)
            staged += entry to change
          }
        }
      }
    }

    // Prima i padri: una fonte che sale in un blocco prima della sua nota arriverebbe agli altri
    // dispositivi senza il padre. L'outbox e' in ordine di ultima modifica, e una nota ritoccata
    // dopo aver ricevuto una sessione ci sta dietro.
    staged.sortBy { SyncMerge.orderOf(it.second.tbl) }

    val sizes = staged.associate { it.first.id to PushPlanner.sizeOf(it.second) }
    for (batch in PushPlanner.chunk(staged, sizeOf = { sizes.getValue(it.first.id) })) {
      val batchId = PushPlanner.batchId(deviceId, batch.map { (entry, change) -> PushPlanner.Item(entry.id, change) })
      val response = api.push(url, token, PushRequest(deviceId = deviceId, deviceName = deviceName, batchId = batchId, changes = batch.map { it.second }))
      val reasons = response.rejected.associate { (it.tbl to it.id) to it.reason }
      for ((entry, change) in batch) {
        when (reasons[change.tbl to change.id]) {
          null -> {
            sizeFailures.remove(change.tbl, change.id)
            sync.clearOutbox(entry.tbl, entry.rowId, entry.id)
            if (change.isDelete) sync.deleteMeta(change.tbl, change.id)
            else sync.upsertMeta(SyncMetaEntity(change.tbl, change.id, serverSeq = response.seq, hash = change.hash, updatedAt = change.updatedAt))
            result += Pushed(sent = 1)
          }
          // Keep the outbox and agreed server base. The durable ledger suppresses repeat uploads
          // of this exact content, while edits/deletion/account changes can proceed normally.
          REASON_TOO_LARGE -> {
            android.util.Log.w("SyncRepository", "push: ${change.tbl}/${change.id} troppo grande per l'indice (${sizes[entry.id]} byte), resta solo qui")
            sizeFailures.record(change.tbl, change.id, change.hash)
            result += Pushed(tooLarge = 1)
          }
          // Rifiutata: resta nell'outbox, sporca, cosi' il pull che segue la puo' biforcare.
          else -> result += Pushed(rejected = 1)
        }
      }
    }
    return result
  }

  /**
   * Older releases removed rejected rows from the outbox. Once per wire codec/device identity,
   * recover only sourced transcripts whose current content differs from the agreed server base.
   * Read IDs first (not a whole-account text bundle); each row still uses ordinary incremental push.
   * Finishing is durable only after every row was inspected, so interruption can safely retry.
   */
  private suspend fun recoverCloudSourceOutbox() {
    val ids = db.openHelper.readableDatabase.query(
      "SELECT id FROM transcripts WHERE cloudSourceJson IS NOT NULL AND cloudSourceJson != ''",
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
    for (id in ids) {
      val encoded = payloads.encode("transcripts", id) ?: continue
      db.withTransaction {
        val sync = db.sync()
        if (sync.outboxEntry("transcripts", id) == null && sync.meta("transcripts", id)?.hash != encoded.hash) {
          sync.markDirty(SyncOutboxEntity(tbl = "transcripts", rowId = id, op = WireChange.OP_UPSERT))
        }
      }
    }
  }

  private data class Pulled(val applied: Int, val deleted: Int, val forked: Int, val rebaselined: Boolean) {
    operator fun plus(other: Pulled) = Pulled(applied + other.applied, deleted + other.deleted, forked + other.forked, rebaselined || other.rebaselined)
  }

  /**
   * @param countOrphans se questo pull consuma un tentativo per le righe senza padre (vedi [OrphanLedger]).
   */
  private suspend fun pull(url: String, token: String, deviceId: String, deviceName: String, names: Map<String, String>, ownerId: String, from: Long, countOrphans: Boolean): Pulled {
    var since = from
    var applied = 0
    var deleted = 0
    var forked = 0
    // Le righe arrivate prima del loro padre (vedi SyncApplier.apply): si ripresentano con la
    // pagina dopo, e il punto da cui ripartire non le scavalca finche' non sono entrate — se il
    // giro si interrompe, il prossimo le riprende.
    var parked = emptyList<WireChange>()
    while (true) {
      val page = api.pull(url, token, deviceId, since)
      if (page.rebaseline) return rebaseline(url, token, deviceId, deviceName, names, ownerId, countOrphans)
      val outcome = applier.apply(parked + page.changes, ownerId, deviceName, names)
      settingsStore.addSyncReviveRoots(outcome.revived)
      applied += outcome.applied; deleted += outcome.deleted; forked += outcome.forked
      parked = outcome.orphans
      since = page.seq
      db.sync().upsertState(SyncStateEntity(lastPullSeq = OrphanLedger.resumePoint(parked, since), deviceId = deviceId))
      if (!page.more) break
    }
    settleOrphans(parked, since, deviceId, countOrphans)
    return Pulled(applied, deleted, forked, rebaselined = false)
  }

  /**
   * In fondo al pull, le righe ancora senza padre: `lastPullSeq` resta appena prima della piu'
   * vecchia, cosi' il giro dopo le riscarica; dopo [OrphanLedger.MAX_RUNS] giri si lasciano andare.
   */
  private suspend fun settleOrphans(parked: List<WireChange>, pageSeq: Long, deviceId: String, count: Boolean) {
    val previous = settingsStore.syncOrphanAttempts()
    val verdict = OrphanLedger.settle(parked, previous, pageSeq, count)
    if (verdict.abandoned.isNotEmpty()) {
      android.util.Log.w(
        "SyncRepository",
        "pull: ${verdict.abandoned.size} righe senza padre dopo ${OrphanLedger.MAX_RUNS} giri, saltate: " +
          verdict.abandoned.take(5).joinToString { "${it.tbl}/${it.id}" },
      )
    }
    if (parked.size > verdict.abandoned.size) {
      android.util.Log.i("SyncRepository", "pull: ${parked.size - verdict.abandoned.size} righe aspettano il padre, si riprova dal seq ${verdict.resumeFrom}")
    }
    if (verdict.attempts != previous) settingsStore.setSyncOrphanAttempts(verdict.attempts)
    db.sync().upsertState(SyncStateEntity(lastPullSeq = verdict.resumeFrom, deviceId = deviceId))
  }

  /**
   * Da capo: il server ha potato piu' indietro di dove eravamo. Si tira tutto, e alla fine le
   * righe locali che il server non ha — e che non sono sporche — si cancellano: sono quelle il cui
   * tombstone e' stato potato prima che lo vedessimo.
   *
   * Il pull chiede anche le righe **di questo dispositivo** (`includeOwn`): senza, tutto quello che
   * questo dispositivo aveva mandato — e che il server ha, eccome — sembrava sparito, e si
   * cancellava. Le proprie righe contano come viste ma non si applicano: la versione di qui e'
   * almeno recente quanto quella che il server ha avuto da qui. Se in tutto l'indice non ce n'e'
   * nemmeno una, il Worker non conosce `includeOwn`, e non si cancella niente: meglio una riga di
   * troppo che una lezione in meno.
   *
   * Le **cartelle** non si cancellano mai da qui: una cartella si porta via in cascata tutto quello
   * che ha dentro, e una cartella che il server non ha piu' si svuota lo stesso con i tombstone
   * sintetici delle sue note — quello che resta e' vuoto, e si toglie a mano.
   */
  private suspend fun rebaseline(url: String, token: String, deviceId: String, deviceName: String, names: Map<String, String>, ownerId: String, countOrphans: Boolean): Pulled {
    val seen = mutableMapOf<String, MutableSet<String>>()
    var sawOwn = false
    var parked = emptyList<WireChange>()
    var since = 0L
    var applied = 0
    var deleted = 0
    var forked = 0
    while (true) {
      val page = api.pull(url, token, deviceId, since, includeOwn = true)
      page.changes.filter { !it.isDelete }.forEach { seen.getOrPut(it.tbl) { mutableSetOf() } += it.id }
      val (own, others) = page.changes.partition { it.deviceId == deviceId }
      if (own.isNotEmpty()) sawOwn = true
      val outcome = applier.apply(parked + others, ownerId, deviceName, names)
      settingsStore.addSyncReviveRoots(outcome.revived)
      applied += outcome.applied; deleted += outcome.deleted; forked += outcome.forked
      parked = outcome.orphans
      since = page.seq
      if (!page.more) break
    }
    val dirty = db.sync().outbox().map { it.tbl to it.rowId }.toSet()
    val now = System.currentTimeMillis()
    val stale = buildList {
      // Le righe che il server non conosce e che nessuno ha toccato qui: il tombstone e' stato
      // potato prima che arrivasse. Un tombstone sintetico le tratta come una cancellazione
      // remota, quarantena dei file e figli cambiati qui compresi. Solo quelle che il server ha
      // conosciuto (una versione concordata in `sync_meta`): una riga che non gli e' mai arrivata
      // — rifiutata perche' troppo grande, e uscita dall'outbox — non e' sparita dall'indice, non
      // c'e' mai stata, e cancellarla voleva dire perdere una lezione che esisteva solo qui.
      for (table in STALE_TABLES) {
        val known = db.sync().metaIds(table).toHashSet()
        localIds(table).forEach { if (it in known && it !in seen[table].orEmpty() && table to it !in dirty) add(WireChange(table, it, WireChange.OP_DELETE, now)) }
      }
    }
    // Ma solo se il server aveva davvero qualcosa, e anche quello mandato da qui: un indice vuoto,
    // o uno che non dice le righe di questo dispositivo, non deve svuotare un telefono.
    if (seen.isNotEmpty() && sawOwn && stale.isNotEmpty()) {
      val outcome = applier.apply(stale, ownerId, deviceName)
      deleted += outcome.deleted
    } else if (stale.isNotEmpty()) {
      android.util.Log.w("SyncRepository", "riallineamento: ${stale.size} righe assenti dal server tenute (nessuna riga di questo dispositivo nell'indice)")
    }
    settleOrphans(parked, since, deviceId, countOrphans)
    return Pulled(applied, deleted, forked, rebaselined = true)
  }

  /**
   * I figli delle righe cancellate qui e rinate da un pull ([ApplyOutcome.revived]).
   *
   * Una nota cancellata qui si porta via in cascata sessioni, registrazioni, trascrizioni e fonti,
   * e i loro tombstone aspettano il push. Se intanto altrove la nota e' cambiata davvero, il merge
   * la fa rinascere — ma i figli qui non ci sono piu', e i loro tombstone, saliti, li
   * cancellerebbero ovunque: la nota resterebbe, le sue lezioni no. Qui si tira tutto l'indice
   * (anche le righe di questo dispositivo: i figli sono quasi sempre suoi), si risale di padre in
   * padre, e le righe che stanno sotto una rinata e qui mancano si riscrivono, scordando il loro
   * tombstone nella stessa transazione.
   *
   * E' un pull intero, ma succede solo quando una cancellazione di qui incrocia una modifica fatta
   * altrove. Delle righe si tengono in memoria solo il padre (per tutte) e il payload di quelle che
   * qui mancano. Le radici stanno in DataStore finche' non e' andata: un giro interrotto a meta'
   * ci riprova, e il push non parte prima.
   */
  private suspend fun reviveChildren(url: String, token: String, deviceId: String, deviceName: String, names: Map<String, String>, ownerId: String) {
    val roots = settingsStore.syncReviveRoots()
    if (roots.isEmpty()) return
    val here = REVIVE_TABLES.associateWith { localIds(it).toHashSet() }
    val parents = HashMap<String, String>()
    val missing = HashMap<String, WireChange>()
    var since = 0L
    while (true) {
      val page = api.pull(url, token, deviceId, since, includeOwn = true)
      for (change in page.changes) {
        if (change.isDelete) continue
        val key = SyncPlan.key(change.tbl, change.id)
        SyncPlan.parentOf(change.tbl, change.payload)?.let { parents[key] = SyncPlan.key(it.tbl, it.id) }
        val ids = here[change.tbl] ?: continue
        if (change.id !in ids && (missing[key]?.seq ?: -1) < change.seq) missing[key] = change
      }
      since = page.seq
      if (!page.more) break
    }
    val wanted = missing.values.filter { SyncPlan.descendsFrom(SyncPlan.key(it.tbl, it.id), roots, parents) }
    if (wanted.isNotEmpty()) {
      val outcome = applier.apply(wanted, ownerId, deviceName, names, revive = wanted.map { SyncPlan.key(it.tbl, it.id) }.toSet())
      settingsStore.addSyncReviveRoots(outcome.revived)
      android.util.Log.i("SyncRepository", "riallineamento dei figli di ${roots.size} righe rinate: ${outcome.applied} riportate, ${outcome.orphans.size} senza padre")
    }
    settingsStore.clearSyncReviveRoots(roots)
  }

  private suspend fun localIds(table: String): List<String> = when (table) {
    "folders" -> db.folders().all().map { it.id }
    "notes" -> db.notes().all().map { it.id }
    "sessions" -> db.sessions().all().map { it.id }
    "audio_parts" -> db.audioParts().all().map { it.id }
    "transcripts" -> db.transcripts().all().map { it.id }
    "sources" -> db.sources().all().map { it.id }
    else -> emptyList()
  }

  private companion object {
    const val REASON_TOO_LARGE = "too_large"
    /** Senza `folders`, apposta: vedi [rebaseline]. */
    val STALE_TABLES = listOf("notes", "sessions", "audio_parts", "transcripts", "sources")
    /** Le tabelle con un padre, e le cartelle che possono esserlo: quelle che [reviveChildren] riporta. */
    val REVIVE_TABLES = listOf("folders", "notes", "sessions", "audio_parts", "transcripts", "sources")
    const val FOREIGN_ACCOUNT =
      "Questo dispositivo contiene note sincronizzate con un altro account: rientra con quello per continuare, " +
        "oppure scegli di portarle in questo account."
  }
}
