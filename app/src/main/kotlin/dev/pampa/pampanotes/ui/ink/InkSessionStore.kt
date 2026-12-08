package dev.pampa.pampanotes.ui.ink

import dev.antigravity.fluidengine.ink.FluidInkCodec
import dev.antigravity.fluidengine.ink.FluidInkStroke
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPagePassword
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageSource
import dev.pampa.pampanotes.core.files.AppFiles
import dev.pampa.pampanotes.ui.viewer.NoteAttachmentSaver
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Tratti modificabili e riferimento opzionale all'originale letti da un sidecar `.ink` + `.base`. */
data class EditableInkSidecar(
  val strokes: List<FluidInkStroke>,
  val baseSourceId: String?,
)

/** Lease attivo su una sessione PDFium condivisa dal visore con `engine-ink`. */
class SharedPdfLease internal constructor(
  val source: FluidPageSource,
  private val onRelease: () -> Unit,
) {
  private val released = AtomicBoolean(false)

  fun release() {
    if (released.compareAndSet(false, true)) onRelease()
  }
}

/**
 * Ponte singleton per l'editor `engine-ink`:
 * 1. condivide e affitta (lease) la sessione PDFium gia' aperta (anche sbloccata da password) fra
 *    `SourceViewerScreen` e `InkAnnotationScreen`, impedendo al visore di spostare/chiudere quel
 *    renderer finche' l'annotazione o l'export non sono finiti;
 * 2. trattiene i controller attivi per `sessionId` cosi' una ricreazione dell'Activity durante un
 *    salvataggio `NonCancellable` riaggancia lo stesso controller e il suo `Channel` senza doppi invii;
 * 3. serializza per sessione le bozze su disco (`FluidInkCodec` in `cacheDir/ink-drafts/`) con file
 *    temporanei univoci e conserva anche una bozza esplicitamente svuotata (`emptyList()` vs `null`);
 * 4. rilegge i sidecar `.ink` + `.base` (entrambi obbligatori, mai letture parziali).
 */
@Singleton
class InkSessionStore @Inject constructor(
  private val files: AppFiles,
) {
  data class SharedKey(val noteId: String, val sourceId: String)

  private val sharedPdfs = ConcurrentHashMap<SharedKey, FluidPageSource>()
  private val leaseLock = Any()
  private val leaseCounts = HashMap<SharedKey, Int>()
  private val leaseCallbacks = HashMap<SharedKey, MutableList<Pair<FluidPageSource, () -> Unit>>>()
  private val _leasedKeys = MutableStateFlow<Set<SharedKey>>(emptySet())
  val leasedKeys: StateFlow<Set<SharedKey>> = _leasedKeys.asStateFlow()

  private val draftLocks = ConcurrentHashMap<String, Mutex>()
  private val draftLatestRevision = ConcurrentHashMap<String, AtomicInteger>()

  private data class RetainedInk(
    val controller: InkAnnotationController,
    val scope: CoroutineScope,
  )

  private val controllers = ConcurrentHashMap<String, RetainedInk>()

  internal fun getOrCreateController(
    sessionId: String,
    factory: (CoroutineScope) -> InkAnnotationController,
  ): InkAnnotationController {
    val retained = controllers.computeIfAbsent(sessionId) {
      val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
      RetainedInk(factory(scope), scope)
    }
    return retained.controller
  }

  internal fun disposeController(sessionId: String) {
    val removed = controllers.remove(sessionId) ?: return
    removed.controller.close()
    removed.scope.cancel()
  }

  fun registerSharedPdf(noteId: String, sourceId: String, source: FluidPageSource) {
    if (noteId.isBlank() || sourceId.isBlank()) return
    sharedPdfs[SharedKey(noteId, sourceId)] = source
  }

  fun unregisterSharedPdf(noteId: String, sourceId: String, source: FluidPageSource) {
    val key = SharedKey(noteId, sourceId)
    sharedPdfs.remove(key, source)
    val callbacks = synchronized(leaseLock) {
      val list = leaseCallbacks[key] ?: return@synchronized emptyList()
      val matching = list.filter { it.first === source }.map { it.second }
      list.removeAll { it.first === source }
      if (list.isEmpty()) leaseCallbacks.remove(key)
      matching
    }
    callbacks.forEach { runCatching { it() } }
  }

  /** Rimuove qualunque registrazione precedente per `(noteId, sourceId)` (es. documento chiuso/evicted). */
  fun unregisterSharedPdf(noteId: String, sourceId: String) {
    if (noteId.isBlank() || sourceId.isBlank()) return
    sharedPdfs.remove(SharedKey(noteId, sourceId))
  }

  fun sharedPdf(noteId: String, sourceId: String): FluidPageSource? {
    val candidate = sharedPdfs[SharedKey(noteId, sourceId)] ?: return null
    if (!candidate.countFinal || candidate.count <= 0) return null
    if (candidate is FluidPagePassword && candidate.locked) return null
    return candidate
  }

  /**
   * Acquisisce un lease sulla sessione PDFium condivisa per `(noteId, sourceId)`: finche' il lease
   * non viene rilasciato, il visore congela la propria lista cosi' uno sync non puo' chiudere il
   * renderer sotto i piedi di `engine-ink`.
   */
  fun acquireSharedPdfLease(
    noteId: String,
    sourceId: String,
    onInvalidated: () -> Unit = {},
  ): SharedPdfLease? {
    val key = SharedKey(noteId, sourceId)
    var entry: Pair<FluidPageSource, () -> Unit>? = null
    val source = synchronized(leaseLock) {
      val candidate = sharedPdf(noteId, sourceId) ?: return null
      leaseCounts[key] = (leaseCounts[key] ?: 0) + 1
      val pair = candidate to onInvalidated
      entry = pair
      leaseCallbacks.getOrPut(key) { ArrayList() }.add(pair)
      _leasedKeys.update { it + key }
      candidate
    }
    return SharedPdfLease(source) {
      synchronized(leaseLock) {
        entry?.let { pair ->
          leaseCallbacks[key]?.let { list ->
            list.remove(pair)
            if (list.isEmpty()) leaseCallbacks.remove(key)
          }
        }
        val next = (leaseCounts[key] ?: 1) - 1
        if (next <= 0) {
          leaseCounts.remove(key)
          _leasedKeys.update { it - key }
        } else {
          leaseCounts[key] = next
        }
      }
    }
  }

  private fun draftFile(sessionId: String): File {
    val safe = sessionId.replace(Regex("[^A-Za-z0-9._-]"), "_")
    val dir = File(files.temp.parentFile ?: files.temp, "ink-drafts")
    return File(dir, "$safe.ink")
  }

  /**
   * Salva la bozza serializzata per sessione usando un file temporaneo univoco. Anche una lista
   * vuota viene scritta su disco (e non cancellata), cosi' cancellare tutti i tratti da una
   * annotazione esistente e ricreare l'editor mantiene il foglio vuoto.
   */
  suspend fun saveDraft(sessionId: String, revision: Int, strokes: List<FluidInkStroke>) = withContext(Dispatchers.IO) {
    if (sessionId.isBlank()) return@withContext
    val revTracker = draftLatestRevision.computeIfAbsent(sessionId) { AtomicInteger(-1) }
    revTracker.accumulateAndGet(revision) { prev, next -> maxOf(prev, next) }
    val lock = draftLocks.computeIfAbsent(sessionId) { Mutex() }
    lock.withLock {
      if (revision < revTracker.get()) return@withLock
      val dest = draftFile(sessionId)
      runCatching {
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, "${dest.name}.${UUID.randomUUID()}.tmp")
        try {
          tmp.outputStream().buffered().use { out ->
            FluidInkCodec.write(strokes, out)
            out.flush()
          }
          if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
          }
        } catch (e: Throwable) {
          runCatching { tmp.delete() }
          throw e
        }
      }
    }
  }

  /**
   * Restituisce `null` se non esiste ancora nessuna bozza per [sessionId], oppure i tratti salvati
   * (anche `emptyList()` se l'utente ha cancellato esplicitamente tutti i tratti).
   */
  suspend fun loadDraft(sessionId: String): List<FluidInkStroke>? = withContext(Dispatchers.IO) {
    if (sessionId.isBlank()) return@withContext null
    val lock = draftLocks.computeIfAbsent(sessionId) { Mutex() }
    lock.withLock {
      val file = draftFile(sessionId)
      if (!file.exists()) return@withLock null
      runCatching { file.inputStream().buffered().use(FluidInkCodec::read) }.getOrNull()
    }
  }

  suspend fun clearDraft(sessionId: String) = withContext(Dispatchers.IO) {
    if (sessionId.isBlank()) return@withContext
    val lock = draftLocks.computeIfAbsent(sessionId) { Mutex() }
    lock.withLock {
      draftLatestRevision.remove(sessionId)
      runCatching { draftFile(sessionId).delete() }
    }
  }

  suspend fun loadEditableSidecar(sourceId: String): EditableInkSidecar? = withContext(Dispatchers.IO) {
    if (sourceId.isBlank()) return@withContext null
    val inkFile = files.inkFile(sourceId)
    val metaFile = files.inkMetaFile(sourceId)
    // Entrambi i file (`.ink` e `.base`) sono obbligatori: un `.base` mancante o corrotto non
    // deve mai far riaprire una copia annotata di un PDF/foto come foglio bianco.
    if (!inkFile.exists() || !metaFile.exists()) return@withContext null
    val rawMeta = runCatching { metaFile.readText().trim() }.getOrNull() ?: return@withContext null
    val baseId: String? = when {
      rawMeta == NoteAttachmentSaver.BLANK_MARKER -> null
      rawMeta.startsWith(NoteAttachmentSaver.BASE_PREFIX) ->
        rawMeta.removePrefix(NoteAttachmentSaver.BASE_PREFIX).trim().takeIf { it.isNotBlank() } ?: return@withContext null
      else -> return@withContext null
    }
    val strokes = runCatching { inkFile.inputStream().buffered().use(FluidInkCodec::read) }.getOrNull()
      ?: return@withContext null
    EditableInkSidecar(strokes = strokes, baseSourceId = baseId)
  }
}
