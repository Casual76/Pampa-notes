package dev.pampa.pampanotes.ui.importing

import android.content.Intent
import android.net.Uri
import android.os.Build
import dev.pampa.pampanotes.core.export.PampaNoteFormat
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Quello che c'e' da importare, in attesa che il wizard lo raccolga.
 *
 * Perche' non passa dalla rotta: un URI di condivisione e' lungo, va codificato due volte per
 * starci dentro, e soprattutto **scade**. Una rotta la si ritrova identica dopo la morte del
 * processo, l'URI no: il wizard riaperto troverebbe permessi revocati e file che non si aprono.
 * Qui vive in memoria, e se il processo muore la richiesta se ne va con lui, che e' il
 * comportamento giusto.
 */
/** Richiesta presa in carico da un singolo `ImportViewModel`, distinta da un [token] univoco. */
data class OwnedImportRequest(
  val request: ImportRequest,
  val token: Long,
)

@Singleton
class ImportRequestHolder @Inject constructor() {
  private val lock = Any()
  private val queue = ArrayDeque<ImportRequest>()
  private var nextToken = 0L
  /** Richiesta attualmente in carico al `ImportViewModel` attivo e relativo token di proprieta'. */
  private var inFlight: OwnedImportRequest? = null
  /** Vero dal momento in cui il ViewModel attivo ha avviato la scrittura (`RUNNING`): niente ri-accodamento su cambio pannello. */
  private var inFlightStartedRun = false
  /**
   * Token del ViewModel che sta congelando `syncPanes` (`RUNNING` e relativa schermata `DONE`):
   * resta attivo finche' l'utente non chiude il wizard o apre la nota importata, evitando sia di
   * interrompere la scrittura sia di perdere la schermata finale `DONE` su rotazione.
   */
  private var holdingPanesToken: Long? = null
  private val _isRunning = MutableStateFlow(false)
  val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()
  /** Cartelle `pending-imports/<id>` attualmente in carico a un `ImportViewModel` vivo: evita doppi accodamenti su ricreazione. */
  private val activeCleanupDirs = HashSet<String>()
  private val _pending = MutableStateFlow<ImportRequest?>(null)
  val pending: StateFlow<ImportRequest?> = _pending.asStateFlow()

  fun offer(request: ImportRequest) {
    synchronized(lock) {
      val dir = request.cleanupDirPath
      if (dir != null && (dir in activeCleanupDirs || queue.any { it.cleanupDirPath == dir })) return
      queue.addLast(request)
      _pending.value = queue.firstOrNull()
    }
  }

  /**
   * Segna che il ViewModel [owned] ha avviato la scrittura dell'import (`RUNNING`): congela
   * `syncPanes` finche' il ViewModel non viene chiuso/smontato (`releasePaneHold`), impedendo sia
   * la cancellazione della scrittura sia la perdita dello stato `DONE`. Restituisce `false` se la
   * proprieta' era gia' stata trasferita a un altro pannello.
   */
  fun markRunning(owned: OwnedImportRequest): Boolean = synchronized(lock) {
    if (inFlight?.token != owned.token) return@synchronized false
    inFlightStartedRun = true
    holdingPanesToken = owned.token
    _isRunning.value = true
    true
  }

  /** Rilascia il congelamento di `syncPanes` quando il ViewModel in `RUNNING`/`DONE` si chiude. */
  fun releasePaneHold(token: Long) {
    synchronized(lock) {
      if (holdingPanesToken == token) {
        holdingPanesToken = null
        _isRunning.value = false
      }
    }
  }

  /**
   * Chiamato sincronicamente da `syncPanes` PRIMA di spostare `Routes.IMPORT` sull'altro pannello:
   * trasferisce subito la richiesta attiva in testa alla coda cosi' il nuovo `ImportViewModel` la
   * riceve immediatamente in `init` con un nuovo `token` (prima che il vecchio `onCleared` giri a
   * fine transizione), rendendo il vecchio `onCleared` un no-op garantito. Se l'import ha gia'
   * avviato la scrittura (`RUNNING`), NON viene ri-accodato.
   */
  fun transferInFlightForPaneMove() {
    synchronized(lock) {
      val moving = inFlight?.request ?: return
      if (inFlightStartedRun) return
      inFlight = null
      moving.cleanupDirPath?.let { activeCleanupDirs.remove(it) }
      if (moving.cleanupDirPath == null || queue.none { it.cleanupDirPath == moving.cleanupDirPath }) {
        queue.addFirst(moving)
      }
      _pending.value = queue.firstOrNull()
    }
  }

  /**
   * Chiamato a import completato (`DONE`) o chiuso esplicitamente dall'utente (`cancelAndClean`).
   * Restituisce `true` solo se [owned] e' ancora il proprietario corrente: un vecchio ViewModel
   * con token superato non tocca `activeCleanupDirs`/coda ne' cancella la cartella sul disco.
   * Non rilascia `holdingPanesToken`: il blocco dei pannelli sulla schermata `DONE` dura finche'
   * l'utente non esce dal wizard (`releasePaneHold`).
   */
  fun markFinished(owned: OwnedImportRequest): Boolean = synchronized(lock) {
    if (inFlight?.token != owned.token) return@synchronized false
    inFlight = null
    inFlightStartedRun = false
    owned.request.cleanupDirPath?.let { dirPath ->
      activeCleanupDirs.remove(dirPath)
      queue.removeAll { it.cleanupDirPath == dirPath }
    }
    _pending.value = queue.firstOrNull()
    true
  }

  /**
   * Chiamato da `ImportViewModel.onCleared()`: restituisce `true` solo se [owned] e' ancora il
   * proprietario corrente senza essere stato trasferito da `syncPanes` ne' concluso/chiuso (cioe'
   * un import abbandonato, ad es. toccando una materia dalla barra laterale del tablet).
   */
  fun onViewModelCleared(owned: OwnedImportRequest): Boolean = synchronized(lock) {
    if (holdingPanesToken == owned.token) {
      holdingPanesToken = null
      _isRunning.value = false
    }
    if (inFlight?.token != owned.token) return@synchronized false
    inFlight = null
    inFlightStartedRun = false
    owned.request.cleanupDirPath?.let { activeCleanupDirs.remove(it) }
    true
  }

  /**
   * B1 · Il wizard [owned] ha diviso un lotto misto e tiene solo [uris] (con la destinazione che vale per loro):
   * la richiesta in corso diventa quella. Senza, un cambio di pannello ([transferInFlightForPaneMove]) la
   * rimetterebbe in coda intera, e il wizard nuovo rimanderebbe una seconda volta i gruppi gia' in coda.
   *
   * @return la richiesta in carico ristretta, o null se [owned] non e' piu' il proprietario.
   */
  /**
   * B1 · Operazione atomica sotto [lock] per dividere un lotto misto: verifica che [owned] sia ancora il
   * proprietario corrente, restringe `inFlight` ai soli [uris] trattenuti e accoda [extraRequests] senza
   * lasciare finestre in cui un cambio di pannello ([transferInFlightForPaneMove]) possa rimettere in coda
   * il lotto intero insieme ai gruppi gia' divisi.
   *
   * @return la richiesta in carico ristretta, o null se [owned] non e' piu' il proprietario.
   */
  fun splitInFlight(
    owned: OwnedImportRequest,
    uris: List<Uri>,
    intoNoteId: String?,
    intoFolderId: String?,
    extraRequests: List<ImportRequest>,
  ): OwnedImportRequest? = synchronized(lock) {
    if (inFlight?.token != owned.token) return@synchronized null
    val narrowed = owned.copy(request = owned.request.copy(uris = uris, intoNoteId = intoNoteId, intoFolderId = intoFolderId))
    inFlight = narrowed
    for (extra in extraRequests) {
      val dir = extra.cleanupDirPath
      if (dir != null && (dir in activeCleanupDirs || queue.any { it.cleanupDirPath == dir })) continue
      queue.addLast(extra)
    }
    _pending.value = queue.firstOrNull()
    narrowed
  }

  fun narrowInFlight(
    owned: OwnedImportRequest,
    uris: List<Uri>,
    intoNoteId: String?,
    intoFolderId: String?,
  ): OwnedImportRequest? = splitInFlight(owned, uris, intoNoteId, intoFolderId, emptyList())

  fun hasPending(): Boolean = synchronized(lock) { queue.isNotEmpty() }

  /** Legge e rimuove la testa della coda assegnando un token univoco al ViewModel chiamante. */
  fun takeOwned(): OwnedImportRequest? = synchronized(lock) {
    val head = if (queue.isEmpty()) null else queue.removeFirst()
    val owned = head?.let { OwnedImportRequest(request = it, token = ++nextToken) }
    if (owned != null) {
      inFlight = owned
      inFlightStartedRun = false
      owned.request.cleanupDirPath?.let { activeCleanupDirs.add(it) }
    }
    _pending.value = queue.firstOrNull()
    owned
  }

  /** Legge e rimuove la testa della coda: una rotazione non importa due volte e due arrivi non si sovrascrivono. */
  fun take(): ImportRequest? = takeOwned()?.request

  fun clear() {
    synchronized(lock) {
      queue.clear()
      inFlight = null
      activeCleanupDirs.clear()
      _pending.value = null
    }
  }
}

data class ImportRequest(
  val uris: List<Uri> = emptyList(),
  val text: String? = null,
  /** La nota in cui importare, quando si e' partiti da dentro una nota. */
  val intoNoteId: String? = null,
  /**
   * La cartella proposta, quando si e' partiti da dentro una cartella di Registrazioni: il wizard
   * la trova scelta, e chiede solo la nota.
   */
  val intoFolderId: String? = null,
  /**
   * Partiti dalla scheda Registrazioni con piu' cartelle: il wizard sceglie di ripiego la prima di
   * Registrazioni invece della prima materia, e «Nuova cartella» ne crea una di Registrazioni.
   */
  val preferPersonal: Boolean = false,
  /**
   * Cartella persistente (`filesDir/pending-imports/...`) creata da `ShareInSaver` per il passaggio
   * al wizard: ripulita da `ImportViewModel` solo a import concluso o chiuso dall'utente.
   */
  val cleanupDirPath: String? = null,
) {
  val isEmpty: Boolean get() = uris.isEmpty() && text.isNullOrBlank()

  companion object {
    /** I MIME che il selettore file propone: gli stessi dichiarati nel manifest per la condivisione. */
    val PICKER_MIME_TYPES = arrayOf(
      "text/*",
      "application/pdf",
      "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
      "audio/*",
      "image/*",
      "application/zip",
      "application/x-zip-compressed",
      "application/octet-stream",
      PampaNoteFormat.MIME_TYPE,
      // Samsung Notes: il tipo che il sistema assegna a un .sdocx.
      "application/sdoc",
      "application/sdocx",
    )

    /** La richiesta dentro un intent di condivisione, o null se l'intent non ne porta una. */
    fun fromIntent(intent: Intent?): ImportRequest? {
      intent ?: return null
      val single = intent.action == Intent.ACTION_SEND
      val multiple = intent.action == Intent.ACTION_SEND_MULTIPLE
      // "Apri con": il gestore file mette il file in data, non negli extra. Il deep link del server
      // e' un VIEW anche lui, ma con lo schema pampanotes, e non e' un file.
      val view = intent.action == Intent.ACTION_VIEW && intent.data?.scheme in FILE_SCHEMES
      if (!single && !multiple && !view) return null

      val extraUris = when {
        single -> listOfNotNull(streamOf(intent))
        multiple -> streamsOf(intent)
        else -> listOfNotNull(intent.data)
      }
      // DocumentsUI and messaging/file providers may put grants and URIs only in ClipData.
      val clipUris = intent.clipData?.let { clip -> (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri } }.orEmpty()
      val uris = (extraUris + clipUris + listOfNotNull(intent.data)).filter { it.scheme in FILE_SCHEMES }.distinct()
      // A caption/URL accompanying a shared file is not a second document. In particular it must
      // not turn a single Pampa bundle into an unsupported mixed bundle + text import.
      val text = if (uris.isEmpty()) intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() } else null
      if (text == null && uris.isEmpty()) return null

      // Gli extra si tolgono: una rotazione ricrea l'Activity con lo stesso intent, e senza questo
      // ogni giro riproporrebbe lo stesso import.
      intent.removeExtra(Intent.EXTRA_TEXT)
      intent.removeExtra(Intent.EXTRA_STREAM)
      intent.clipData = null
      if (intent.data?.scheme in FILE_SCHEMES) intent.data = null

      return ImportRequest(uris = uris.take(MAX_ITEMS), text = text)
    }

    /** Oltre questo il wizard diventa un elenco da scorrere, e l'import un'attesa senza fine. */
    const val MAX_ITEMS = 40

    private val FILE_SCHEMES = setOf("content", "file")

    @Suppress("DEPRECATION")
    private fun streamOf(intent: Intent): Uri? =
      if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
      else intent.getParcelableExtra(Intent.EXTRA_STREAM)

    @Suppress("DEPRECATION")
    private fun streamsOf(intent: Intent): List<Uri> =
      (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
      else intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)).orEmpty()
  }
}
