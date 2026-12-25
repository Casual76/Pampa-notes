package dev.pampa.pampanotes.core.quaderno.search

import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.DocumentKind
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.storage.IncompleteSearch
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.model.TextTable
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.BitSet

/**
 * N5 · Indice locale veloce e incrementale per Quaderno, persistito fuori dal backup (come `noBackupFilesDir`) e
 * ricostruibile automaticamente dagli archivi `.pn` in caso di corruzione o cambio schema.
 *
 * - D53: nessuna indicizzazione della grafia.
 * - D54: note bloccate, nel cestino o in cartelle non classificate non entrano mai nell'indice e vengono purgate subito
 *   da memoria e disco (compresa la cache del testo PDF non più referenziato da note accessibili).
 * - H4: tracciamento monotonico `mutationGen`/`lastMutationGen` così `sync()` non resuscita mai una nota appena
 *   bloccata, cestinata, eliminata o aggiornata a una revisione superiore.
 * - M8: `allowedNote` in `search()` gira fuori dal lock interno dell'indice, evitando deadlock AB-BA.
 */
class NotebookSearchIndex private constructor(
  private val directory: File,
  private val extractor: DocumentSearchExtractor<NotebookDocument>,
  private val budget: Long,
) : Closeable {
  constructor(
    directory: File, extractor: DocumentSearchExtractor<NotebookDocument> = NotebookSearchExtractor,
  ) : this(directory, extractor, minOf(32L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 8))

  internal constructor(directory: File, maxResidentBytes: Long) :
    this(directory, NotebookSearchExtractor, maxResidentBytes.coerceAtLeast(0L))

  private class CompiledSegment(
    val segment: IndexedSegment,
    val normalized: SearchText.Compiled,
    val clipped: Boolean = false,
  ) {
    fun find(term: String): IntRange? {
      (segment.part as? IndexedPart.Words)?.let { words -> return SearchText.findRange(normalized, term) { at -> at < words.own } }
      val table = segment.part as? IndexedPart.Table
      // Only a literal middle dot inside a cell can start a hit. Try the next occurrence
      // when the first one was inserted by the table flattener.
      if (table == null || !term.startsWith('·')) return SearchText.findRange(normalized, term)
      return SearchText.findRange(normalized, term) { at ->
        table.cells.any { at >= it.start && at < it.end }
      }
    }
  }

  private class Archived(val raw: SearchSpool.Record, val folded: SearchSpool.Record)

  /** The header and candidate filter stay resident. Large text and its offsets live in the
   * same reader's anonymous scratch file. Never hold an entire collection of decoded notes. */
  private class Entry(
    val doc: IndexedDocument,
    val compiled: List<CompiledSegment>,
    val trigrams: BitSet,
    val slot: Int,
    val bytes: Long = 0L,
    val archived: Archived? = null,
    var unavailable: Boolean = false,
  ) {
    fun withHeader(next: IndexedDocument) = Entry(
      if (archived != null) next.copy(segments = emptyList()) else next,
      compiled, trigrams, slot, bytes, archived, unavailable,
    )
  }

  private val lock = Any()
  private val entries = HashMap<String, Entry>()
  private val slotToId = ArrayList<String?>()
  private val freeSlots = ArrayDeque<Int>()
  // This is a candidate filter. Two triples may share a bit, but every candidate is checked
  // against the normalized text. A high-entropy paragraph cannot create a map entry per triple.
  private val postings = arrayOfNulls<BitSet>(1 shl TRIGRAM_BITS)
  private val spool = SearchSpool(directory)
  private var indexedBytes = 0L
  private val pdfTextCache = SearchPages(spool, budget / 4)
  internal val retainedTextBytes get() = synchronized(lock) { indexedBytes + pdfTextCache.residentBytes }
  private val clippedPdf = hashSetOf<String>()
  private val lastMutationGen = HashMap<String, Long>()
  /** H1 · Revisione più alta osservata per nota (impedisce a revisioni stantie di sovrascrivere o resuscitare note bloccate D54). */
  private val highestRevision = HashMap<String, Long>()
  /** H1 · Revisione fino alla quale la nota è stata rimossa/bloccata/cestinata (esclude ogni upsert <= di questa revisione). */
  private val removedRevision = HashMap<String, Long>()
  private var mutationGen = 0L
  private var resetGeneration = 0L
  private var loaded = false
  private var dirty = false
  private var contentDirty = false
  private var pdfDirty = false
  @Volatile private var closed = false
  internal var persistCount = 0
    private set

  private val indexFile = File(directory, INDEX_FILE)
  private val pdfFile = File(directory, PDF_FILE)

  private fun ensureLoadedLocked() {
    if (loaded) return
    loaded = true
    if (!directory.exists()) directory.mkdirs()
    loadPdfCacheLocked()
    loadIndexLocked()
  }

  private fun markMutatedLocked(noteId: String) {
    mutationGen++
    lastMutationGen[noteId] = mutationGen
  }

  /** Aggiorna o rimuove una singola nota in modo incrementale (es. al salvataggio o al cambio blocco/cestino). */
  fun upsert(document: NotebookDocument, pdfPages: Map<String, String> = emptyMap(), persist: Boolean = true) {
    synchronized(lock) {
      if (closed) return
      ensureLoadedLocked()
      val id = document.info.id
      val rev = document.revision
      // H1 · Scarta revisioni stantie arrivate fuori ordine (es. salvataggio precedente completato dopo un blocco D54).
      val prevHighest = highestRevision[id] ?: -1L
      if (rev < prevHighest) return
      if (document.info.trashedAt != null || document.info.locked) {
        highestRevision[id] = rev
        removedRevision[id] = maxOf(removedRevision[id] ?: -1L, rev)
        markMutatedLocked(id)
        val removed = removeLocked(id)
        if (removed) {
          dirty = true
          contentDirty = true
        }
        // L4 · Purga la cache PDF anche se l'indice era appena stato azzerato mentre pdf-text sopravviveva.
        if (pruneUnusedPdfLocked()) pdfDirty = true
        if (persist) persistIfDirtyLocked()
        return
      }
      if (rev <= (removedRevision[id] ?: -1L)) return
      highestRevision[id] = rev
      markMutatedLocked(id)
      var pdfChanged = false
      for ((key, value) in pdfPages) {
        if (value.isNotBlank() && (key in pdfTextCache || pdfTextCache.size < MAX_PDF_CACHE_ENTRIES)) {
          if (rememberPdf(key, value)) pdfChanged = true
        }
      }
      val extracted = extract(document)
      if (extracted == null) {
        val removed = removeLocked(id)
        if (removed) {
          dirty = true
          contentDirty = true
        }
        if (pruneUnusedPdfLocked()) pdfDirty = true
        if (persist) persistIfDirtyLocked()
        return
      }
      // H3 · Fast-path per salvataggi solo-grafia (D53): se il contenuto indicizzabile non è cambiato,
      // aggiorna solo revisione/updatedAt in memoria senza ricostruire trigrammi né forzare fsync su disco.
      val existing = entries[id]
      if (existing != null && !existing.unavailable && !pdfChanged && existing.sameContentAs(extracted)) {
        if (existing.doc.revision != extracted.revision || existing.doc.updatedAt != extracted.updatedAt) {
          entries[id] = existing.withHeader(extracted)
          dirty = true
        }
        // L2 · Se c'era già un vero cambio di contenuto/PDF pendente (da `persist = false`) e qui `persist = true`, non saltarlo.
        if (persist && (contentDirty || pdfDirty)) persistIfDirtyLocked()
        return
      }
      putLocked(extracted)
      dirty = true
      contentDirty = true
      if (pruneUnusedPdfLocked() || pdfChanged) pdfDirty = true
      if (persist) persistIfDirtyLocked()
    }
  }

  private fun extract(document: NotebookDocument) =
    if (extractor === NotebookSearchExtractor) NotebookSearchExtractor.extract(document, pdfTextCache, keepPdfSeparate = true)
    else extractor.extract(document, pdfTextCache)

  private fun Entry.sameContentAs(next: IndexedDocument): Boolean = try {
    sameSearchContent(original(this), next)
  } catch (_: IOException) {
    false
  }

  private fun sameSearchContent(a: IndexedDocument, b: IndexedDocument): Boolean =
    a.folderId == b.folderId &&
      a.documentKind == b.documentKind &&
      a.segments == b.segments &&
      a.partialFields == b.partialFields &&
      a.pendingPdfIds == b.pendingPdfIds &&
      a.pdfAssets == b.pdfAssets &&
      a.pdfPageKeys == b.pdfPageKeys && a.pdfSources == b.pdfSources

  /** Rimuove subito una nota dall'indice in memoria e su disco (es. eliminazione definitiva, cestino o blocco D54). */
  fun remove(noteId: String, persist: Boolean = true, minRevision: Long? = null) {
    synchronized(lock) {
      if (closed) return
      ensureLoadedLocked()
      val floor = minRevision ?: (entries[noteId]?.doc?.revision ?: highestRevision[noteId] ?: -1L)
      if (floor >= 0L) {
        highestRevision[noteId] = maxOf(highestRevision[noteId] ?: -1L, floor)
        removedRevision[noteId] = maxOf(removedRevision[noteId] ?: -1L, floor)
      }
      markMutatedLocked(noteId)
      if (removeLocked(noteId)) {
        dirty = true
        contentDirty = true
      }
      if (pruneUnusedPdfLocked()) pdfDirty = true
      if (persist) persistIfDirtyLocked()
    }
  }

  /**
   * D54 · As [remove], and tells whether nothing of the note is left on the disk either. Both files are written again
   * without it, whatever they were, or are gone; so is what an interrupted writing left beside them. False when it is not
   * certain: whoever protects the note must know it first.
   */
  fun forget(noteId: String, revision: Long): Boolean = synchronized(lock) {
    if (closed) return false
    try {
      remove(noteId, persist = false, minRevision = revision)
      dirty = true
      pdfDirty = true
      persistIfDirtyLocked()
      (!dirty || isGone(indexFile)) && (!pdfDirty || isGone(pdfFile)) && isGone(beside(indexFile)) && isGone(beside(pdfFile))
    } catch (_: IOException) {
      false
    }
  }

  private fun beside(file: File) = File(file.parentFile, "${file.name}.next")

  /** Asked to the disk itself: File.exists answers no also when it is not allowed to look. */
  private fun isGone(file: File): Boolean = try {
    Files.deleteIfExists(file.toPath())
    true
  } catch (_: IOException) {
    false
  }

  /** A reservation is valid for one page and one revision, even when two notes share an asset. */
  fun waitingForPdf(page: PendingPdfPage): Boolean = synchronized(lock) {
    val doc = entries[page.noteId]?.doc
    !closed && doc != null && page.revision == doc.revision &&
      page.pageId in doc.pendingPdfIds && page.cacheKey in doc.pdfPageKeys &&
      doc.hasSource(page.pageId, page.pageIndex, page.cacheKey)
  }

  fun pendingPdfPages(document: NotebookDocument): List<PendingPdfPage> {
    val indexed = synchronized(lock) {
      if (closed) return emptyList()
      entries[document.info.id]?.doc
    } ?: return emptyList()
    if (indexed.revision != document.revision || indexed.pendingPdfIds.isEmpty()) return emptyList()
    return buildList { appendPendingPages(document, indexed) }
  }

  private fun MutableList<PendingPdfPage>.appendPendingPages(document: NotebookDocument, indexed: IndexedDocument) {
    document.pages.forEachIndexed { order, page ->
      val pdf = page.pdf
      if (pdf != null && page.id in indexed.pendingPdfIds &&
        pdfCacheKey(pdf.asset.sha256, pdf.index) in indexed.pdfPageKeys
      ) add(PendingPdfPage(indexed.noteId, indexed.revision, order, page.id, pdf.asset, pdf.index))
    }
  }

  /** Restituisce una copia del testo PDF già in cache per un allegato/pagina. */
  fun cachedPdfText(sha256: String, pdfPageIndex: Int): String? = synchronized(lock) {
    if (closed) return@synchronized null
    ensureLoadedLocked()
    pdfTextCache[pdfCacheKey(sha256, pdfPageIndex)]
  }

  /**
   * Salva in cache il testo estratto di una pagina PDF e aggiorna il segmento PDF della nota solo se è ancora
   * indicizzata alla [expectedRevision] (mai risorgere una nota bloccata, eliminata o cestinata).
   */
  fun populatePdfText(
    noteId: String,
    expectedRevision: Long,
    pageIndex: Int,
    pageId: String,
    asset: Asset,
    pdfPageIndex: Int,
    text: String,
    persist: Boolean = true,
  ): Boolean = synchronized(lock) {
    if (closed) return@synchronized false
    ensureLoadedLocked()
    val current = entries[noteId] ?: return@synchronized false
    val key = pdfCacheKey(asset.sha256, pdfPageIndex)
    if (current.doc.revision != expectedRevision || key !in current.doc.pdfPageKeys ||
      !current.doc.hasSource(pageId, pageIndex, key)
    ) return@synchronized false
    if (key !in pdfTextCache && pdfTextCache.size >= MAX_PDF_CACHE_ENTRIES) return@synchronized false
    val changed = rememberPdf(key, text)
    val value = pdfTextCache[key] ?: return@synchronized false
    attachPdf(entries.getValue(noteId), noteId, pageIndex, pageId, value, changed, persist)
  }

  /** Reuse one verified page across permitted copies without losing the cache's clipping flag. */
  fun attachCachedPdf(page: PendingPdfPage): Boolean = synchronized(lock) {
    if (!waitingForPdf(page)) return@synchronized false
    val text = pdfTextCache[page.cacheKey] ?: return@synchronized false
    attachPdf(entries.getValue(page.noteId), page.noteId, page.pageIndex, page.pageId, text,
      changed = false, persist = false)
  }

  private fun attachPdf(
    current: Entry, noteId: String, pageIndex: Int, pageId: String, clean: String, changed: Boolean, persist: Boolean,
  ): Boolean {
    // A header left behind by a scratch error is not an empty document. Keep
    // the PDF for the next sync, which will reread the missing text from the PN.
    if (current.unavailable) {
      if (persist) persistIfDirtyLocked()
      return false
    }
    if (extractor === NotebookSearchExtractor) {
      // The book owns the page address, not another copy of its text. A new
      // header also invalidates a concurrent search over the previous page.
      val doc = current.doc
      val pending = pageId in doc.pendingPdfIds
      if (pending || changed) {
        entries[noteId] = current.withHeader(
          if (pending) doc.copy(pendingPdfIds = doc.pendingPdfIds - pageId) else doc,
        )
        if (pending) {
          dirty = true
          contentDirty = true
        }
      }
      if (persist) persistIfDirtyLocked()
      return pending || changed
    }
    val doc = try { original(current) } catch (_: IOException) {
      current.unavailable = true
      if (persist) persistIfDirtyLocked()
      return false
    }
    val existingSeg = doc.segments.firstOrNull {
      it.kind == SearchFieldKind.PDF && it.pageId == pageId
    }
    if (existingSeg?.text.orEmpty() == clean && pageId !in current.doc.pendingPdfIds) {
      if (persist) persistIfDirtyLocked()
      return changed
    }
    val ready = doc.copy(pendingPdfIds = current.doc.pendingPdfIds - pageId)
    if (existingSeg == null && clean.isBlank()) {
      // A page without text only changes coverage. Preserve all postings and compiled offsets.
      entries[noteId] = current.withHeader(ready)
    } else {
      val nextSegments = doc.segments.filterNot { it.kind == SearchFieldKind.PDF && it.pageId == pageId }
        .toMutableList()
      if (clean.isNotBlank()) {
        // Keep the order of the extractor even when several attachments finish in reverse.
        val before = nextSegments.indexOfFirst { it.kind.isVoice || (it.pageIndex ?: -1) > pageIndex }
        nextSegments.add(if (before >= 0) before else nextSegments.size,
          IndexedSegment(SearchFieldKind.PDF, clean, pageIndex = pageIndex, pageId = pageId))
      }
      putLocked(ready.copy(segments = nextSegments).boundedForSearch())
    }
    dirty = true
    contentDirty = true
    if (persist) persistIfDirtyLocked()
    return true
  }

  private fun rememberPdf(key: String, raw: String): Boolean {
    val clean = clipSafe(raw, MAX_PDF_PAGE_CHARS)
    val clipped = raw.length != clean.length
    val previous = pdfTextCache[key]
    if (previous == clean && (key in clippedPdf) == clipped) return false
    if (!pdfTextCache.put(key, clean)) {
      clippedPdf.remove(key)
      pdfDirty = true
      return false
    }
    if (clipped) clippedPdf.add(key) else clippedPdf.remove(key)
    pdfDirty = true
    // A refreshed page is shared by all copies that have already received it.
    // Pending pages still need to pass the queue's own access and revision checks.
    if (previous != clean) {
      for ((id, entry) in entries) {
        if (key !in entry.doc.pdfPageKeys) continue
        for (page in entry.doc.pdfSources) {
          if (page.key == key && page.pageId !in entry.doc.pendingPdfIds) {
            attachPdf(entries.getValue(id), id, page.index, page.pageId, clean, changed = true, persist = false)
          }
        }
      }
    }
    return true
  }

  /** Risultato della sincronizzazione incrementale tra catalogo del [NotebookStore] e indice locale. */
  data class SyncReport(
    val unreadable: Int,
    val indexedCount: Int,
    val pendingPdfPages: List<PendingPdfPage>,
    /** H13 · ID idonei già letti durante il sync, così i chiamanti non rilanciano un secondo `store.catalog()`. */
    val eligibleIds: Set<String> = emptySet(),
  )

  /**
   * Allinea l'indice con lo stato corrente di [store]:
   * - 0 letture ZIP per le note già alla stessa revisione (con stessa `folderId` e cache PDF completa).
   * - Rimuove immediatamente note eliminate, cestinate, bloccate (D54) o non autorizzate (`!allowed`).
   * - H4: non sovrascrive mai una nota mutata (bloccata/eliminata/modificata) mentre `sync()` stava leggendo dal disco.
   */
  fun sync(
    store: NotebookStore,
    allowed: (NoteInfo) -> Boolean = { true },
    checkCancelled: () -> Unit = {},
  ): SyncReport {
    checkCancelled()
    val startGen: Long
    val inGeneration: Long
    synchronized(lock) {
      if (closed) return SyncReport(0, 0, emptyList(), emptySet())
      ensureLoadedLocked()
      startGen = mutationGen
      inGeneration = resetGeneration
    }
    val catalog = store.catalog(checkCancelled)
    val eligible = HashMap<String, NoteInfo>(catalog.notes.size)
    for (info in catalog.notes) {
      if (info.id !in catalog.unsupported && DocumentKind.isSupported(info.kind) &&
        info.trashedAt == null && !info.locked && allowed(info)
      ) {
        eligible[info.id] = info
      }
    }

    val staleIds: List<String>
    val removedAny: Boolean
    synchronized(lock) {
      if (closed || inGeneration != resetGeneration) return SyncReport(catalog.unreadable, 0, emptyList(), emptySet())
      ensureLoadedLocked()
      val toRemove = entries.keys.filter { id ->
        id !in eligible && (lastMutationGen[id] ?: 0L) <= startGen
      }
      removedAny = toRemove.isNotEmpty()
      for (id in toRemove) {
        // M3 · Segna mutazione e watermark di revisione anche per le note rimosse dal sync (es. cartella cestinata),
        // impedendo a un `onNoteChanged` in volo con la vecchia revisione di resuscitarle nell'indice.
        val removedRev = entries[id]?.doc?.revision ?: highestRevision[id] ?: -1L
        if (removedRev >= 0L) {
          highestRevision[id] = maxOf(highestRevision[id] ?: -1L, removedRev)
          removedRevision[id] = maxOf(removedRevision[id] ?: -1L, removedRev)
        }
        markMutatedLocked(id)
        removeLocked(id)
      }
      if (removedAny) {
        dirty = true
        contentDirty = true
        if (pruneUnusedPdfLocked()) pdfDirty = true
        // The next cancellable call can abandon this sync. A future reader must already see
        // a cache without the revoked entries, even if the process exits before the next flush.
        persistIfDirtyLocked()
      }
      staleIds = eligible.values.mapNotNull { info ->
        if ((lastMutationGen[info.id] ?: 0L) > startGen) return@mapNotNull null
        val rev = catalog.revisions[info.id] ?: -1L
        val existing = entries[info.id]
        // M6 · Controllo esatto O(1) sulle chiavi pagina PDF anziché `startsWith` su tutta la cache.
        val missingPdfCache = existing != null && (existing.doc.pendingPdfIds.isNotEmpty() ||
          existing.doc.pdfPageKeys.any { it !in pdfTextCache })
        if (existing != null && existing.doc.revision == rev && existing.doc.folderId == info.folderId &&
          !existing.unavailable && !missingPdfCache) null
        else info.id
      }
    }

    var unreadable = catalog.unreadable
    val candidatePdfs = ArrayList<PendingPdfPage>()
    for (id in staleIds) {
      checkCancelled()
      try {
        // A searchable document can contain several megabytes. Keep its bounded index entry
        // before opening the next PN. Store reads and caller callbacks stay outside the lock.
        val doc = store.loadSearchable(id, allowed, checkCancelled) ?: continue
        checkCancelled()
        synchronized(lock) {
          if (closed || inGeneration != resetGeneration) return SyncReport(unreadable, 0, emptyList(), emptySet())
          if ((lastMutationGen[id] ?: 0L) > startGen) return@synchronized
          val current = entries[id]
          if (current != null && current.doc.revision > doc.revision) return@synchronized
          val extracted = extract(doc)
          if (extracted != null) {
            removedRevision.remove(id)
            highestRevision[id] = maxOf(highestRevision[id] ?: -1L, doc.revision)
            putLocked(extracted)
            candidatePdfs.appendPendingPages(doc, extracted)
          } else if (!removeLocked(id)) return@synchronized
          dirty = true
          contentDirty = true
        }
      } catch (_: IOException) {
        unreadable++
      } catch (_: IllegalArgumentException) {
        unreadable++
      } catch (_: SecurityException) {
        // Diventata non autorizzata o bloccata durante la sincronizzazione.
      }
    }

    val count: Int
    val confirmedPdfs: List<PendingPdfPage>
    val finalEligible: Set<String>
    synchronized(lock) {
      if (closed || inGeneration != resetGeneration) return SyncReport(unreadable, 0, emptyList(), emptySet())
      if (dirty && pruneUnusedPdfLocked()) pdfDirty = true
      persistIfDirtyLocked()
      count = entries.size
      // H4 · Filtra i PDF pendenti contro le sole note ancora indicizzate alla stessa revisione.
      confirmedPdfs = candidatePdfs.filter { p ->
        val current = entries[p.noteId]
        current != null && current.doc.revision == p.revision && p.pageId in current.doc.pendingPdfIds && p.cacheKey in current.doc.pdfPageKeys
      }
      finalEligible = eligible.keys.filterTo(hashSetOf()) { it in entries }
    }
    return SyncReport(unreadable, count, confirmedPdfs, finalEligible)
  }

  /** Scrive su disco eventuali aggiornamenti ancora solo in memoria (es. dopo un lotto con `persist = false`). */
  fun flush() {
    synchronized(lock) {
      // H2 · Non caricare mai i file da disco solo per scoprire che non c'è nulla di sporco da scrivere.
      if (closed || !loaded || (!dirty && !pdfDirty)) return
      persistIfDirtyLocked()
    }
  }

  /**
   * Esegue una ricerca veloce sull'indice in memoria:
   * - Restituisce [SearchResponse.noteHits] (titolo/tag/testo/PDF) e [SearchResponse.transcriptHits] (trascrizioni e
   *   segnalibri correnti) separati, ognuno con estratto evidenziato e posizione esatta.
   * - M8: valuta `allowedNote` DOPO aver rilasciato il lock interno dell'indice.
   */
  fun search(
    query: String,
    allowedNote: (String) -> Boolean = { true },
    folderScope: Set<String>? = null,
    writtenOnly: Boolean = false,
    limit: Int = 200,
    incomplete: Boolean = false,
    checkCancelled: () -> Unit = {},
    fields: Set<SearchFieldKind>? = null,
  ): SearchResponse {
    checkCancelled()
    val normQuery = SearchText.normalizeQuery(query)
    if (normQuery.isEmpty()) return SearchResponse(incomplete = incomplete)
    if (fields != null && fields.isEmpty()) return SearchResponse(incomplete = incomplete)
    val words = SearchText.queryWords(normQuery)
    fun included(kind: SearchFieldKind) = (!writtenOnly || !kind.isVoice) && (fields == null || kind in fields)
    val partial = ArrayList<Entry>()
    val pdfQuery = if (included(SearchFieldKind.PDF) && extractor === NotebookSearchExtractor)
      PdfPageFilter.Query(words) else null
    val rawCandidates = synchronized(lock) {
      if (closed) return SearchResponse(incomplete = incomplete)
      ensureLoadedLocked()
      // The missing text may contain the only hit, so coverage cannot depend on the trigram candidates.
      val includePdf = included(SearchFieldKind.PDF)
      for (entry in entries.values) {
        val doc = entry.doc
        if (folderScope != null && doc.folderId !in folderScope) continue
        if (entry.unavailable || doc.partialFields.any { included(it) } ||
          includePdf && (doc.pendingPdfIds.isNotEmpty() || doc.pdfPageKeys.any { it !in pdfTextCache || it in clippedPdf })
        ) partial += entry
      }
      val stored = candidateEntriesLocked(words, folderScope)
      if (pdfQuery == null) stored else {
        val union = LinkedHashSet(stored)
        for (entry in entries.values) {
          val doc = entry.doc
          if (folderScope != null && doc.folderId !in folderScope) continue
          if (entry !in union && doc.pdfPageKeys.any { pdfTextCache.candidate(it, pdfQuery) }) union.add(entry)
        }
        union
      }
    }
    // M8 · Filtro `allowedNote` eseguito fuori dal monitor dell'indice.
    checkCancelled()
    val matched = hashMapOf<String, Entry>()

    val noteHits = ArrayList<SearchHit>()
    val transcriptHits = ArrayList<SearchHit>()
    for (candidate in rawCandidates) {
      checkCancelled()
      if (!allowedNote(candidate.doc.noteId)) continue
      val entry = synchronized(lock) {
        if (candidate.unavailable || entries[candidate.doc.noteId] !== candidate) null
        else try {
          materialize(candidate)
        } catch (_: IOException) {
          candidate.unavailable = true
          partial += candidate
          null
        }
      } ?: continue
      var bestWritten: SearchHit? = null
      var bestVoice: SearchHit? = null

      // 1. Ricerca esatta della frase (priorità massima).
      for (cs in entry.compiled) {
        val seg = cs.segment
        if (writtenOnly && seg.kind.isVoice) continue
        if (fields != null && seg.kind !in fields) continue
        val range = cs.find(normQuery) ?: continue
        val hit = buildHit(entry.doc, seg, range, normQuery, exactPhrase = true)
        if (seg.kind.isVoice) {
          if (bestVoice == null || hit.score > bestVoice.score) bestVoice = hit
        } else {
          if (bestWritten == null || hit.score > bestWritten.score) bestWritten = hit
        }
      }

      // Any exact title, tag or typed match outranks a PDF. Otherwise, read at
      // most one page at a time, checking its ownership again between pages.
      if (bestWritten == null) {
        fun pages(found: Set<String>) = if (pdfQuery == null || candidate.doc.pdfSources.isEmpty()) emptySequence()
        else pdfSegments(candidate, pdfQuery, found, checkCancelled) { partial += candidate }
        if (words.size > 1) {
          bestWritten = matchAllWords(entry.doc, entry.compiled, words, voice = false, fields = fields,
            pdf = ::pages, phrase = normQuery)
        } else {
          for (page in pages(emptySet())) {
            SearchText.scanMatches(page.text, normQuery, checkCancelled) { start, end ->
              bestWritten = buildHit(entry.doc, page, start until end, normQuery, exactPhrase = true)
              false
            }
            if (bestWritten != null) break
          }
        }
      }
      if (words.size > 1 && !writtenOnly && bestVoice == null) {
        bestVoice = matchAllWords(entry.doc, entry.compiled, words, voice = true, fields = fields)
      }

      if (bestWritten != null || bestVoice != null) matched[entry.doc.noteId] = candidate
      bestWritten?.let { noteHits += it }
      bestVoice?.let { transcriptHits += it }
    }

    val comparator = compareByDescending<SearchHit> { it.score }
      .thenByDescending { it.updatedAt }
      .thenBy { it.noteId }
    noteHits.sortWith(comparator)
    transcriptHits.sortWith(comparator)
    val allowedPartial = partial.filter { allowedNote(it.doc.noteId) }
    val confirmed = matched.filterKeys(allowedNote)
    checkCancelled()
    // Permission callbacks can navigate or remove a note. Resolve membership after all of them.
    return synchronized(lock) {
      fun visible(hit: SearchHit): Boolean {
        val expected = confirmed[hit.noteId] ?: return false
        return !expected.unavailable && entries[hit.noteId] === expected
      }
      SearchResponse(
        noteHits = noteHits.asSequence().filter(::visible).take(limit).toList(),
        transcriptHits = transcriptHits.asSequence().filter(::visible).take(limit).toList(),
        incomplete = incomplete || allowedPartial.any { entries[it.doc.noteId] === it },
      )
    }
  }

  /** Compatibilità diretta con `NotebookStore.searchAccessible`: un solo `sync()` (zero doppio `catalog()`). */
  fun searchSyncedIds(
    store: NotebookStore,
    query: String,
    allowed: (NoteInfo) -> Boolean,
    writtenOnly: Boolean = false,
    checkCancelled: () -> Unit = {},
  ): Set<String> {
    val normQuery = SearchText.normalizeQuery(query)
    if (normQuery.isEmpty()) return emptySet()
    val report = sync(store, allowed, checkCancelled)
    val response = search(
      query = query,
      allowedNote = { it in report.eligibleIds },
      writtenOnly = writtenOnly,
      limit = Int.MAX_VALUE,
      incomplete = report.unreadable > 0,
      checkCancelled = checkCancelled,
    )
    val ids = response.allNoteIds()
    if (response.incomplete) throw IncompleteSearch(ids)
    return ids
  }

  fun indexedCount(): Int = synchronized(lock) {
    if (closed) 0 else {
      ensureLoadedLocked()
      entries.size
    }
  }

  fun clear() {
    synchronized(lock) {
      if (closed) return
      mutationGen++
      resetGeneration++
      lastMutationGen.clear()
      highestRevision.clear()
      removedRevision.clear()
      entries.clear()
      indexedBytes = 0L
      slotToId.clear()
      freeSlots.clear()
      postings.fill(null)
      pdfTextCache.clear()
      clippedPdf.clear()
      spool.clear()
      loaded = true
      dirty = false
      contentDirty = false
      pdfDirty = false
      indexFile.delete()
      pdfFile.delete()
      File(directory, "$INDEX_FILE.next").delete()
      File(directory, "$PDF_FILE.next").delete()
    }
  }

  override fun close() {
    synchronized(lock) {
      closed = true
      entries.clear()
      indexedBytes = 0L
      slotToId.clear()
      freeSlots.clear()
      postings.fill(null)
      pdfTextCache.clear()
      clippedPdf.clear()
      spool.close()
      lastMutationGen.clear()
      highestRevision.clear()
      removedRevision.clear()
    }
  }

  private fun candidateEntriesLocked(
    words: List<String>,
    folderScope: Set<String>?,
  ): List<Entry> {
    var matchingSlots: BitSet? = null
    for (word in words) {
      if (word.length < 3) continue
      val tris = SearchText.trigrams(word)
      for (tri in tris) {
        val set = postings[trigramBucket(tri)] ?: return emptyList()
        if (matchingSlots == null) {
          matchingSlots = set.clone() as BitSet
        } else {
          matchingSlots.and(set)
          if (matchingSlots.isEmpty) return emptyList()
        }
      }
    }
    val result = ArrayList<Entry>()
    if (matchingSlots != null) {
      var slot = matchingSlots.nextSetBit(0)
      while (slot >= 0) {
        val id = slotToId.getOrNull(slot)
        val entry = id?.let(entries::get)
        if (entry != null && (folderScope == null || entry.doc.folderId in folderScope)) {
          result += entry
        }
        slot = matchingSlots.nextSetBit(slot + 1)
      }
    } else {
      for (entry in entries.values) {
        if (folderScope == null || entry.doc.folderId in folderScope) {
          result += entry
        }
      }
    }
    return result
  }

  private fun pdfSegments(
    candidate: Entry,
    query: PdfPageFilter.Query,
    found: Set<String>,
    checkCancelled: () -> Unit,
    onUnavailable: () -> Unit,
  ): Sequence<IndexedSegment> = sequence {
    val doc = candidate.doc
    val visited = if (doc.pdfSources.size > doc.pdfPageKeys.size) hashSetOf<String>() else null
    for (source in doc.pdfSources) {
      checkCancelled()
      if (source.pageId in doc.pendingPdfIds || visited?.add(source.key) == false) continue
      val value = synchronized(lock) {
        if (entries[doc.noteId] !== candidate) return@sequence
        if (!pdfTextCache.candidate(source.key, query, found)) null
        else pdfTextCache[source.key].also { if (it == null) onUnavailable() }
      }
      if (value != null) yield(IndexedSegment(SearchFieldKind.PDF, value, source.index, source.pageId))
    }
  }

  private fun matchAllWords(
    doc: IndexedDocument,
    compiled: List<CompiledSegment>,
    words: List<String>,
    voice: Boolean,
    fields: Set<SearchFieldKind>? = null,
    pdf: ((Set<String>) -> Sequence<IndexedSegment>)? = null,
    phrase: String? = null,
  ): SearchHit? {
    val relevant = compiled.asSequence().filter {
      it.segment.kind.isVoice == voice && (fields == null || it.segment.kind in fields)
    }
    val foundWords = LinkedHashMap<String, SearchCondition>(words.size)
    // The map's key view stays live as the lazy sequence consumes the preceding fields and pages.
    val segments = if (pdf == null) relevant else relevant +
      pdf(foundWords.keys).map { CompiledSegment(it, SearchText.compile(it.text)) }
    var bestSeg: IndexedSegment? = null
    var bestRange: IntRange? = null
    var bestTerm = ""
    var bestWeight = -1
    for (cs in segments) {
      if (phrase != null && cs.segment.kind == SearchFieldKind.PDF) {
        val match = cs.find(phrase)
        if (match != null) return buildHit(doc, cs.segment, match, phrase, exactPhrase = true)
      }
      var segMatches = 0
      var firstRange: IntRange? = null
      var firstTerm = ""
      for (word in words) {
        val r = cs.find(word)
        if (r != null) {
          foundWords.getOrPut(word) { cs.segment.condition(r, word, doc) }
          segMatches++
          if (firstRange == null || r.first < firstRange.first) {
            firstRange = r
            firstTerm = word
          }
        }
      }
      if (segMatches > 0 && firstRange != null) {
        val w = segMatches * 100 + fieldPriority(cs.segment.kind)
        if (w > bestWeight) {
          // A later PDF page may cover several words which were previously
          // scattered across the book. Anchor them here to avoid opening unrelated pages.
          if (cs.segment.kind == SearchFieldKind.PDF && segMatches > 1) {
            for (word in words) {
              val prior = foundWords[word] ?: continue
              if (prior.kind != SearchFieldKind.PDF || prior.pageId == cs.segment.pageId) continue
              val match = cs.find(word) ?: continue
              foundWords[word] = cs.segment.condition(match, word, doc)
            }
          }
          bestWeight = w
          bestSeg = cs.segment
          bestRange = firstRange
          bestTerm = firstTerm
        }
      }
    }
    if (foundWords.size < words.size || bestSeg == null || bestRange == null) return null
    return buildHit(doc, bestSeg, bestRange, bestTerm, exactPhrase = false,
      conditions = foundWords.values.toList())
  }

  private fun buildHit(
    doc: IndexedDocument,
    seg: IndexedSegment,
    range: IntRange,
    term: String,
    exactPhrase: Boolean,
    conditions: List<SearchCondition> = emptyList(),
  ): SearchHit {
    val start = range.first
    val end = range.last + 1
    val snippet = SearchText.buildSnippet(seg.text, start, end)
    val baseScore = fieldPriority(seg.kind) * 10 + if (exactPhrase) 100 else 0
    return SearchHit(
      noteId = doc.noteId,
      folderId = doc.folderId,
      field = seg.kind,
      snippet = snippet,
      pageIndex = seg.pageIndex,
      pageId = seg.pageId,
      matchStart = if (seg.pageId != null || seg.kind.isVoice) start else null,
      matchEnd = if (seg.pageId != null || seg.kind.isVoice) end else null,
      position = seg.position(doc, range, term, conditions),
      recordingId = seg.recordingId,
      timeMs = seg.timeMs,
      score = baseScore,
      updatedAt = doc.updatedAt,
    )
  }

  private fun fieldPriority(kind: SearchFieldKind): Int = when (kind) {
    SearchFieldKind.TITLE -> 60
    SearchFieldKind.TAG -> 50
    SearchFieldKind.TEXT -> 40
    SearchFieldKind.PDF -> 35
    SearchFieldKind.BOOKMARK -> 25
    SearchFieldKind.TRANSCRIPT -> 20
  }

  private fun putLocked(incoming: IndexedDocument) {
    val existing = entries[incoming.noteId]
    val id = incoming.noteId
    val slot = if (existing != null) {
      clearPostingsLocked(existing)
      existing.slot
    } else if (freeSlots.isNotEmpty()) {
      freeSlots.removeFirst().also { slotToId[it] = id }
    } else {
      slotToId.size.also { slotToId.add(id) }
    }
    val reusable = existing?.compiled?.associateBy { it.segment }
    // A compatibility character can expand into many normalized letters. Preserve one
    // extra document's worth of units for expansions without starving later fields.
    var spare = NotebookSearchExtractor.MAX_DOC_CHARS
    var adjusted: MutableSet<SearchFieldKind>? = null
    var weight = 0L
    val compiled = ArrayList<CompiledSegment>(incoming.segments.size)
    for (segment in incoming.segments) {
      val max = segment.text.length + spare
      val reuse = reusable?.get(segment)?.takeUnless { it.clipped }
      val item = try {
        if (reuse != null && reuse.normalized.value.length <= max) reuse
        else CompiledSegment(segment, SearchText.compile(segment.text, max))
      } catch (limit: SearchText.NormalizationLimit) {
        if (adjusted == null) adjusted = incoming.partialFields.toMutableSet()
        adjusted.add(segment.kind)
        val count = segment.text.indexEnd(limit.at)
        // Retain the bounded original. Its size defines this allowance. Persisting
        // just the folded prefix would shrink it again on every subsequent load.
        CompiledSegment(segment, SearchText.compile(segment.text.substring(0, count), max), clipped = true)
      }
      val norm = item.normalized
      spare -= (norm.value.length - segment.text.length).coerceAtLeast(0)
      weight += 192L + item.segment.text.length * 2L + norm.value.length * 2L + norm.offsets.storageInts * 4L
      compiled += item
    }
    val doc = if (adjusted == null) incoming else incoming.copy(partialFields = adjusted)
    val trigrams = BitSet(postings.size)
    for (segment in compiled) {
      val text = segment.normalized.value
      for (i in 0 until text.length - 2) {
        trigrams.set(trigramBucket(SearchText.packTrigram(text[i], text[i + 1], text[i + 2])))
      }
    }
    var bucket = trigrams.nextSetBit(0)
    while (bucket >= 0) {
      val matches = postings[bucket] ?: BitSet().also { postings[bucket] = it }
      matches.set(slot)
      bucket = trigrams.nextSetBit(bucket + 1)
    }
    existing?.let(::retire)
    val entry = if (indexedBytes + weight <= budget - budget / 4) {
      indexedBytes += weight
      Entry(doc, compiled, trigrams, slot, bytes = weight)
    } else {
      val header = doc.copy(segments = emptyList())
      try {
        val records = archive(doc, compiled)
        Entry(header, emptyList(), trigrams, slot, archived = records)
      } catch (_: IOException) {
        // Do not publish a stale hit, retain an oversized body or write a failed header
        // as an up-to-date cache. A later sync can read the original PN again.
        val omitted = doc.segments.mapTo(doc.partialFields.toMutableSet()) { it.kind }
        Entry(header.copy(partialFields = omitted), emptyList(), trigrams, slot, unavailable = true)
      }
    }
    entries[id] = entry
  }

  private fun archive(doc: IndexedDocument, compiled: List<CompiledSegment>): Archived {
    val raw = spool.write { writeSegments(it, doc.segments) }
    try {
      val folded = spool.write { out ->
        for (item in compiled) {
          writeUtf8(out, item.normalized.value)
          item.normalized.offsets.write(out)
        }
      }
      return Archived(raw, folded)
    } catch (failure: Throwable) {
      spool.release(raw)
      throw failure
    }
  }

  private fun original(entry: Entry): IndexedDocument {
    val archive = entry.archived ?: return entry.doc
    return entry.doc.copy(segments = spool.read(archive.raw, ::readSegments))
  }

  private fun materialize(entry: Entry): Entry {
    val archive = entry.archived ?: return entry
    val doc = original(entry)
    val compiled = spool.read(archive.folded) { input ->
      doc.segments.map { segment ->
        val text = readUtf8(input, 6 * NotebookSearchExtractor.MAX_DOC_CHARS)
        val offsets = SearchOffsets.read(input, text.length)
        CompiledSegment(segment, SearchText.Compiled(text, offsets))
      }
    }
    return Entry(doc, compiled, entry.trigrams, entry.slot)
  }

  private fun retire(entry: Entry) {
    indexedBytes -= entry.bytes
    entry.archived?.let {
      spool.release(it.raw)
      spool.release(it.folded)
    }
  }

  private fun removeLocked(noteId: String): Boolean {
    val existing = entries.remove(noteId) ?: return false
    retire(existing)
    clearPostingsLocked(existing)
    slotToId[existing.slot] = null
    freeSlots.addLast(existing.slot)
    return true
  }

  private fun clearPostingsLocked(entry: Entry) {
    var bucket = entry.trigrams.nextSetBit(0)
    while (bucket >= 0) {
      val matches = postings[bucket]
      if (matches != null) {
        matches.clear(entry.slot)
        if (matches.isEmpty) postings[bucket] = null
      }
      bucket = entry.trigrams.nextSetBit(bucket + 1)
    }
  }

  private fun trigramBucket(value: Long) =
    ((value * -7046029254386353131L) ushr (64 - TRIGRAM_BITS)).toInt()

  /** D54 · Elimina dalla cache PDF qualsiasi estratto non più referenziato da una nota attiva e non bloccata. */
  private fun pruneUnusedPdfLocked(): Boolean {
    if (pdfTextCache.isEmpty()) return false
    val activeKeys = HashSet<String>()
    for (entry in entries.values) activeKeys.addAll(entry.doc.pdfPageKeys)
    val before = pdfTextCache.size
    pdfTextCache.prune(activeKeys)
    clippedPdf.retainAll(pdfTextCache.keys)
    return pdfTextCache.size != before
  }

  /** L4 · Persiste `indexFile` e `pdfFile` in blocchi try/catch indipendenti così un guasto sull'uno non lascia mai vecchi PDF su disco. */
  private fun persistIfDirtyLocked() {
    if (dirty) persistIndexLocked()
    if (pdfDirty) persistPdfLocked()
    // Never leave a stale snapshot after a failed removal or PDF replacement.
    // Either cache can be reconstructed from permitted notes on the next sync.
    if (dirty || pdfDirty) indexFile.delete()
    if (pdfDirty) pdfFile.delete()
  }

  private fun writeSegments(out: DataOutputStream, segments: List<IndexedSegment>) {
    val boundedSegs = segments.take(MAX_SEGMENTS_PER_DOC)
    out.writeInt(boundedSegs.size)
    for (seg in boundedSegs) {
      out.writeByte(seg.kind.ordinal)
      writeUtf8(out, seg.text)
      out.writeInt(seg.pageIndex ?: -1)
      writeNullableUtf8(out, seg.pageId)
      writeNullableUtf8(out, seg.recordingId)
      out.writeLong(seg.timeMs ?: -1L)
      writePart(out, seg.part)
    }
  }

  private fun readSegments(input: DataInputStream): List<IndexedSegment> {
    val kinds = SearchFieldKind.entries
    val segCount = input.readInt()
    require(segCount in 0..MAX_SEGMENTS_PER_DOC)
    val segments = ArrayList<IndexedSegment>(segCount)
    var remaining = NotebookSearchExtractor.MAX_DOC_CHARS
    repeat(segCount) {
      val ordinal = input.readUnsignedByte()
      require(ordinal in kinds.indices)
      val kind = kinds[ordinal]
      val maxChars = if (kind == SearchFieldKind.TEXT || kind == SearchFieldKind.TRANSCRIPT) remaining
        else minOf(NotebookSearchExtractor.MAX_SEGMENT_CHARS, remaining)
      val text = readUtf8(input, 3 * maxChars)
      require(text.length <= maxChars)
      remaining -= text.length
      val pageIndex = input.readInt().takeIf { it >= 0 }
      val pageId = readNullableUtf8(input, 256)
      val recId = readNullableUtf8(input, 256)
      val timeMs = input.readLong().takeIf { it >= 0L }
      val part = readPart(input, kind, text.length)
      segments += IndexedSegment(kind, text, pageIndex, pageId, recId, timeMs, part)
    }
    return segments
  }

  private fun persistIndexLocked() {
    try {
      if (!directory.exists()) directory.mkdirs()
      val boundedEntries = entries.values.asSequence().filterNot { it.unavailable }.take(MAX_INDEXED_DOCS).toList()
      writeAtomically(indexFile) { out ->
        out.writeInt(INDEX_MAGIC)
        out.writeInt(SCHEMA_VERSION)
        out.writeInt(boundedEntries.size)
        for (entry in boundedEntries) {
          val doc = entry.doc
          writeUtf8(out, doc.noteId)
          out.writeLong(doc.revision)
          writeUtf8(out, doc.folderId)
          out.writeLong(doc.updatedAt)
          writeUtf8(out, doc.documentKind)
          out.writeInt(doc.partialFields.fold(0) { flags, kind -> flags or (1 shl kind.ordinal) })
          val boundedAssets = doc.pdfAssets.take(MAX_ASSETS_PER_DOC)
          out.writeInt(boundedAssets.size)
          for (sha in boundedAssets) writeUtf8(out, sha)
          val boundedPageKeys = doc.pdfPageKeys.take(MAX_PDF_PAGES_PER_DOC)
          out.writeInt(boundedPageKeys.size)
          for (key in boundedPageKeys) writeUtf8(out, key)
          out.writeInt(doc.pendingPdfIds.size)
          for (pageId in doc.pendingPdfIds) writeUtf8(out, pageId)
          val keyIndices = boundedPageKeys.withIndex().associate { it.value to it.index }
          out.writeInt(doc.pdfSources.size)
          for (source in doc.pdfSources) {
            writeUtf8(out, source.pageId)
            out.writeInt(source.index)
            out.writeInt(keyIndices.getValue(source.key))
          }
          val archive = entry.archived
          if (archive == null) writeSegments(out, doc.segments)
          else spool.read(archive.raw) { input -> input.copyTo(out, 32 * 1024) }
        }
      }
      dirty = false
      contentDirty = false
      persistCount++
    } catch (_: IOException) {
      // L'indice è una cache derivata: un errore I/O non interrompe mai il salvataggio delle note.
    }
  }

  private fun persistPdfLocked() {
    try {
      if (!directory.exists()) directory.mkdirs()
      val bounded = pdfTextCache.keys.take(MAX_PDF_CACHE_ENTRIES)
      writeAtomically(pdfFile) { out ->
        out.writeInt(PDF_MAGIC)
        out.writeInt(PDF_SCHEMA_VERSION)
        out.writeInt(bounded.size)
        for (k in bounded) {
          val v = pdfTextCache[k] ?: throw IOException("Missing PDF search page")
          writeUtf8(out, k)
          writeUtf8(out, v)
          out.writeBoolean(k in clippedPdf)
        }
      }
      pdfDirty = false
    } catch (_: IOException) {
      // Cache ricostruibile alla prossima apertura.
    }
  }

  private fun loadIndexLocked() {
    // The app died while it was writing: what it was writing may hold words which must no longer be here.
    beside(indexFile).delete()
    beside(pdfFile).delete()
    if (!indexFile.isFile) return
    try {
      DataInputStream(BufferedInputStream(indexFile.inputStream(), 32_768)).use { input ->
        if (input.readInt() != INDEX_MAGIC || input.readInt() != SCHEMA_VERSION) {
          indexFile.delete()
          return
        }
        val count = input.readInt()
        require(count in 0..MAX_INDEXED_DOCS)
        val kinds = SearchFieldKind.entries
        repeat(count) {
          val noteId = readUtf8(input, 256)
          val revision = input.readLong()
          val folderId = readUtf8(input, 256)
          val updatedAt = input.readLong()
          val docKind = readUtf8(input, 64)
          val mask = input.readInt()
          require(mask in 0 until (1 shl kinds.size))
          val partial = kinds.filterTo(mutableSetOf()) { mask and (1 shl it.ordinal) != 0 }
          val assetCount = input.readInt()
          require(assetCount in 0..MAX_ASSETS_PER_DOC)
          val assets = LinkedHashSet<String>(assetCount)
          repeat(assetCount) { assets += readUtf8(input, 128) }
          val pageKeyCount = input.readInt()
          require(pageKeyCount in 0..MAX_PDF_PAGES_PER_DOC)
          val pageKeys = LinkedHashSet<String>(pageKeyCount)
          repeat(pageKeyCount) { pageKeys += readUtf8(input, 256) }
          val pendingCount = input.readInt()
          require(pendingCount in 0..MAX_PDF_PAGES_PER_DOC)
          val pending = mutableSetOf<String>()
          repeat(pendingCount) { pending += readUtf8(input, 256) }
          val sourceCount = input.readInt()
          require(sourceCount in 0..MAX_PDF_PAGES_PER_DOC)
          val keys = pageKeys.toList()
          val sources = List(sourceCount) {
            val page = readUtf8(input, 256)
            val index = input.readInt()
            val source = input.readInt()
            require(index >= 0 && source in keys.indices)
            IndexedPdfPage(page, index, keys[source])
          }
          val segments = readSegments(input)
          if (DocumentKind.isSupported(docKind)) {
            highestRevision[noteId] = maxOf(highestRevision[noteId] ?: -1L, revision)
            putLocked(IndexedDocument(noteId, revision, folderId, updatedAt, docKind, segments, assets, pageKeys, partial, pending, sources))
          }
        }
      }
    } catch (_: Exception) {
      entries.values.forEach(::retire)
      entries.clear()
      indexedBytes = 0L
      slotToId.clear()
      freeSlots.clear()
      postings.fill(null)
      highestRevision.clear()
      removedRevision.clear()
      indexFile.delete()
    }
  }

  private fun loadPdfCacheLocked() {
    if (!pdfFile.isFile) return
    try {
      DataInputStream(BufferedInputStream(pdfFile.inputStream(), 32_768)).use { input ->
        if (input.readInt() != PDF_MAGIC || input.readInt() != PDF_SCHEMA_VERSION) {
          pdfFile.delete()
          return
        }
        val count = input.readInt()
        require(count in 0..MAX_PDF_CACHE_ENTRIES)
        repeat(count) {
          val key = readUtf8(input, 256)
          val text = readUtf8(input, MAX_SEGMENT_BYTES)
          require(text.length <= MAX_PDF_PAGE_CHARS)
          if (!pdfTextCache.put(key, text)) throw IOException("PDF search cache unavailable")
          if (input.readBoolean()) clippedPdf += key
        }
      }
    } catch (_: Exception) {
      pdfTextCache.clear()
      clippedPdf.clear()
      pdfFile.delete()
    }
  }

  private fun writeAtomically(target: File, write: (DataOutputStream) -> Unit) {
    val next = beside(target)
    var moved = false
    try {
      FileOutputStream(next).use { fos ->
        val out = DataOutputStream(BufferedOutputStream(fos, 32_768))
        write(out)
        out.flush()
        fos.fd.sync()
      }
      try {
        Files.move(next.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
      } catch (_: IOException) {
        Files.move(next.toPath(), target.toPath(), REPLACE_EXISTING)
      }
      moved = true
    } finally {
      if (!moved) next.delete()
    }
  }

  private fun clipSafe(raw: String, maxChars: Int): String =
    if (raw.length <= maxChars) raw else raw.substring(0, raw.indexEnd(maxChars))

  private fun writeUtf8(out: DataOutputStream, value: String) {
    val bytes = value.toByteArray(Charsets.UTF_8)
    out.writeInt(bytes.size)
    out.write(bytes)
  }

  private fun writePart(out: DataOutputStream, part: IndexedPart?) {
    when (part) {
      null -> out.writeByte(0)
      is IndexedPart.Table -> {
        out.writeByte(1)
        writeUtf8(out, part.id)
        out.writeShort(part.cells.size)
        for (cell in part.cells) {
          out.writeByte(cell.row)
          out.writeByte(cell.column)
          out.writeInt(cell.start)
          out.writeShort(cell.end - cell.start)
        }
      }
      IndexedPart.RecordingTitle -> out.writeByte(2)
      is IndexedPart.Words -> {
        out.writeByte(5)
        out.writeInt(part.own)
      }
      is IndexedPart.Transcript -> {
        out.writeByte(3)
        writeUtf8(out, part.versionId)
      }
      is IndexedPart.Bookmark -> {
        out.writeByte(4)
        writeUtf8(out, part.id)
        writeUtf8(out, part.partId)
      }
    }
  }

  private fun readPart(input: DataInputStream, kind: SearchFieldKind, length: Int): IndexedPart? =
    when (input.readUnsignedByte()) {
      0 -> null
      1 -> {
        require(kind == SearchFieldKind.TEXT)
        val tableId = readUtf8(input, 256)
        val count = input.readUnsignedShort()
        require(count <= minOf(length, TextTable.MAX_ROWS * TextTable.MAX_COLS))
        var previous = -1
        var position = 0
        IndexedPart.Table(tableId, List(count) {
          val row = input.readUnsignedByte()
          val column = input.readUnsignedByte()
          val start = input.readInt()
          val size = input.readUnsignedShort()
          require(row < TextTable.MAX_ROWS && column < TextTable.MAX_COLS)
          val ordinal = row * TextTable.MAX_COLS + column
          require(ordinal > previous && size in 1..TextTable.MAX_CELL_CHARS && start in position..length - size)
          previous = ordinal
          position = start + size
          IndexedPart.Cell(row, column, start, position)
        })
      }
      2 -> {
        require(kind == SearchFieldKind.TRANSCRIPT)
        IndexedPart.RecordingTitle
      }
      3 -> {
        require(kind == SearchFieldKind.TRANSCRIPT)
        IndexedPart.Transcript(readUtf8(input, 256))
      }
      4 -> {
        require(kind == SearchFieldKind.BOOKMARK)
        IndexedPart.Bookmark(readUtf8(input, 256), readUtf8(input, 256))
      }
      5 -> {
        require(kind == SearchFieldKind.TEXT)
        IndexedPart.Words(input.readInt().also { require(it in 1 until length) })
      }
      else -> throw IOException("Unknown search entry")
    }

  private fun writeNullableUtf8(out: DataOutputStream, value: String?) {
    if (value == null) out.writeInt(-1) else writeUtf8(out, value)
  }

  private fun readUtf8(input: DataInputStream, maxBytes: Int): String {
    val len = input.readInt()
    require(len in 0..maxBytes)
    val bytes = ByteArray(len)
    input.readFully(bytes)
    return String(bytes, Charsets.UTF_8)
  }

  private fun readNullableUtf8(input: DataInputStream, maxBytes: Int): String? {
    val len = input.readInt()
    if (len == -1) return null
    require(len in 0..maxBytes)
    val bytes = ByteArray(len)
    input.readFully(bytes)
    return String(bytes, Charsets.UTF_8)
  }

  companion object {
    private const val TRIGRAM_BITS = 13
    private const val INDEX_FILE = "index-v2.bin"
    private const val PDF_FILE = "pdf-text-v2.bin"
    private const val INDEX_MAGIC = 0x504E5349 // "PNSI"
    private const val PDF_MAGIC = 0x504E5054   // "PNPT"
    // Keep the paths: an earlier derived cache must be retired on the next load, even at the
    // same PN revision. The reverse transition also rebuilds from the original documents.
    private const val SCHEMA_VERSION = 9
    // Joined words change the offsets in PDF text. The main index contains
    // page addresses, so other notes can remain searchable during the rebuild.
    private const val PDF_SCHEMA_VERSION = 5
    private const val MAX_PDF_PAGE_CHARS = 65_536
    private const val MAX_SEGMENT_BYTES = 262_144
    private const val MAX_INDEXED_DOCS = 20_000
    private const val MAX_ASSETS_PER_DOC = NotebookSearchExtractor.MAX_ASSETS_PER_DOC
    private const val MAX_PDF_PAGES_PER_DOC = NotebookSearchExtractor.MAX_PDF_PAGES_PER_DOC
    private const val MAX_SEGMENTS_PER_DOC = NotebookSearchExtractor.MAX_SEGMENTS_PER_DOC
    private const val MAX_PDF_CACHE_ENTRIES = 50_000
  }
}
