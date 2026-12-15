package dev.pampa.pampanotes.core.quaderno.search

import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.DocumentKind
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.storage.IncompleteSearch
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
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
class NotebookSearchIndex(
  private val directory: File,
  private val extractor: DocumentSearchExtractor<NotebookDocument> = NotebookSearchExtractor,
) : Closeable {

  private class CompiledSegment(
    val segment: IndexedSegment,
    val normalized: SearchText.Normalized,
  )

  private class Entry(
    val doc: IndexedDocument,
    val compiled: List<CompiledSegment>,
    val trigrams: LongArray,
    val slot: Int,
  )

  private val lock = Any()
  private val entries = HashMap<String, Entry>()
  private val slotToId = ArrayList<String?>()
  private val freeSlots = ArrayDeque<Int>()
  private val postings = HashMap<Long, BitSet>()
  private val pdfTextCache = HashMap<String, String>()
  private val lastMutationGen = HashMap<String, Long>()
  /** H1 · Revisione più alta osservata per nota (impedisce a revisioni stantie di sovrascrivere o resuscitare note bloccate D54). */
  private val highestRevision = HashMap<String, Long>()
  /** H1 · Revisione fino alla quale la nota è stata rimossa/bloccata/cestinata (esclude ogni upsert <= di questa revisione). */
  private val removedRevision = HashMap<String, Long>()
  private var mutationGen = 0L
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
        if (value.isNotBlank() && pdfTextCache.size < MAX_PDF_CACHE_ENTRIES) {
          val clean = clipSafe(value, MAX_PDF_PAGE_CHARS)
          if (pdfTextCache[key] != clean) {
            pdfTextCache[key] = clean
            pdfChanged = true
          }
        }
      }
      val extracted = extractor.extract(document, pdfTextCache)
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
      if (existing != null && !pdfChanged && sameSearchContent(existing.doc, extracted)) {
        if (existing.doc.revision != extracted.revision || existing.doc.updatedAt != extracted.updatedAt) {
          entries[id] = Entry(extracted, existing.compiled, existing.trigrams, existing.slot)
          dirty = true
        }
        // L2 · Se c'era già un vero cambio di contenuto/PDF pendente (da `persist = false`) e qui `persist = true`, non saltarlo.
        if (persist && (contentDirty || pdfDirty)) persistIfDirtyLocked()
        return
      }
      putLocked(extracted)
      dirty = true
      contentDirty = true
      if (pdfChanged || pruneUnusedPdfLocked()) pdfDirty = true
      if (persist) persistIfDirtyLocked()
    }
  }

  private fun sameSearchContent(a: IndexedDocument, b: IndexedDocument): Boolean =
    a.folderId == b.folderId &&
      a.documentKind == b.documentKind &&
      a.segments == b.segments &&
      a.pdfAssets == b.pdfAssets &&
      a.pdfPageKeys == b.pdfPageKeys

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
    if (current.doc.revision != expectedRevision || key !in current.doc.pdfPageKeys) return@synchronized false
    val clean = clipSafe(text, MAX_PDF_PAGE_CHARS)
    val prevCache = pdfTextCache[key]
    if (prevCache == null && pdfTextCache.size >= MAX_PDF_CACHE_ENTRIES) return@synchronized false
    pdfTextCache[key] = clean
    if (prevCache != clean) pdfDirty = true
    val existingSeg = current.doc.segments.firstOrNull {
      it.kind == SearchFieldKind.PDF && it.pageId == pageId
    }
    if (existingSeg != null && existingSeg.text == clean) {
      if (persist) persistIfDirtyLocked()
      return@synchronized false
    }
    val retained = current.doc.segments.filterNot { it.kind == SearchFieldKind.PDF && it.pageId == pageId }
    val nextSegments = retained.toMutableList()
    if (clean.isNotBlank() && nextSegments.size < MAX_SEGMENTS_PER_DOC) {
      val usedChars = nextSegments.sumOf { it.text.length }
      val remainingBudget = (NotebookSearchExtractor.MAX_DOC_CHARS - usedChars).coerceAtLeast(0)
      val bounded = clipSafe(clean, remainingBudget)
      if (bounded.isNotBlank()) {
        nextSegments += IndexedSegment(SearchFieldKind.PDF, bounded, pageIndex = pageIndex, pageId = pageId)
      }
    }
    putLocked(current.doc.copy(segments = nextSegments))
    dirty = true
    contentDirty = true
    if (persist) persistIfDirtyLocked()
    true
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
    synchronized(lock) {
      if (closed) return SyncReport(0, 0, emptyList(), emptySet())
      ensureLoadedLocked()
      startGen = mutationGen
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
      if (closed) return SyncReport(catalog.unreadable, 0, emptyList(), emptySet())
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
      staleIds = eligible.values.mapNotNull { info ->
        if ((lastMutationGen[info.id] ?: 0L) > startGen) return@mapNotNull null
        val rev = catalog.revisions[info.id] ?: -1L
        val existing = entries[info.id]
        // M6 · Controllo esatto O(1) sulle chiavi pagina PDF anziché `startsWith` su tutta la cache.
        val missingPdfCache = existing != null && existing.doc.pdfPageKeys.any { it !in pdfTextCache }
        if (existing != null && existing.doc.revision == rev && existing.doc.folderId == info.folderId && !missingPdfCache) null
        else info.id
      }
    }

    var unreadable = catalog.unreadable
    val loadedDocs = ArrayList<NotebookDocument>(staleIds.size)
    val candidatePdfs = ArrayList<PendingPdfPage>()
    for (id in staleIds) {
      checkCancelled()
      try {
        val doc = store.loadSearchable(id, allowed, checkCancelled)
        if (doc != null) {
          loadedDocs += doc
          synchronized(lock) {
            doc.pages.forEachIndexed { idx, page ->
              val pdf = page.pdf
              if (pdf != null && pdf.asset.sha256 !in doc.missingMedia) {
                val key = pdfCacheKey(pdf.asset.sha256, pdf.index)
                if (key !in pdfTextCache) {
                  candidatePdfs += PendingPdfPage(doc.info.id, doc.revision, idx, page.id, pdf.asset, pdf.index)
                }
              }
            }
          }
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
      if (closed) return SyncReport(unreadable, 0, emptyList(), emptySet())
      var changed = removedAny
      for (doc in loadedDocs) {
        // H4 · Mai resuscitare una nota mutata (es. bloccata, eliminata o salvata a revisione più alta) dopo `startGen`.
        if ((lastMutationGen[doc.info.id] ?: 0L) > startGen) continue
        val current = entries[doc.info.id]
        if (current != null && current.doc.revision > doc.revision) continue
        val extracted = extractor.extract(doc, pdfTextCache)
        if (extracted != null) {
          removedRevision.remove(doc.info.id)
          highestRevision[doc.info.id] = maxOf(highestRevision[doc.info.id] ?: -1L, doc.revision)
          putLocked(extracted)
          changed = true
        } else if (removeLocked(doc.info.id)) {
          changed = true
        }
      }
      if (changed) {
        dirty = true
        if (pruneUnusedPdfLocked()) pdfDirty = true
      }
      persistIfDirtyLocked()
      count = entries.size
      // H4 · Filtra i PDF pendenti contro le sole note ancora indicizzate alla stessa revisione.
      confirmedPdfs = candidatePdfs.filter { p ->
        val current = entries[p.noteId]
        current != null && current.doc.revision == p.revision && p.cacheKey in current.doc.pdfPageKeys && p.cacheKey !in pdfTextCache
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
    val normQuery = SearchText.normalizeQuery(query)
    if (normQuery.isEmpty()) return SearchResponse(incomplete = incomplete)
    if (fields != null && fields.isEmpty()) return SearchResponse(incomplete = incomplete)
    val words = SearchText.queryWords(normQuery)
    val rawCandidates = synchronized(lock) {
      if (closed) return SearchResponse(incomplete = incomplete)
      ensureLoadedLocked()
      candidateEntriesLocked(words, folderScope)
    }
    // M8 · Filtro `allowedNote` eseguito fuori dal monitor dell'indice.
    val candidates = rawCandidates.filter { allowedNote(it.doc.noteId) }

    val noteHits = ArrayList<SearchHit>()
    val transcriptHits = ArrayList<SearchHit>()
    for (entry in candidates) {
      checkCancelled()
      var bestWritten: SearchHit? = null
      var bestVoice: SearchHit? = null

      // 1. Ricerca esatta della frase (priorità massima).
      for (cs in entry.compiled) {
        val seg = cs.segment
        if (writtenOnly && seg.kind.isVoice) continue
        if (fields != null && seg.kind !in fields) continue
        val range = SearchText.findRange(cs.normalized, normQuery) ?: continue
        val hit = buildHit(entry.doc, seg, range, exactPhrase = true)
        if (seg.kind.isVoice) {
          if (bestVoice == null || hit.score > bestVoice.score) bestVoice = hit
        } else {
          if (bestWritten == null || hit.score > bestWritten.score) bestWritten = hit
        }
      }

      // 2. Se la query ha più parole e non c'è corrispondenza esatta di frase, verifica AND tra le parole nella nota.
      if (words.size > 1 && (bestWritten == null || (!writtenOnly && bestVoice == null))) {
        if (bestWritten == null) {
          bestWritten = matchAllWords(entry.doc, entry.compiled, words, voice = false, fields = fields)
        }
        if (!writtenOnly && bestVoice == null) {
          bestVoice = matchAllWords(entry.doc, entry.compiled, words, voice = true, fields = fields)
        }
      }

      bestWritten?.let { noteHits += it }
      bestVoice?.let { transcriptHits += it }
    }

    val comparator = compareByDescending<SearchHit> { it.score }
      .thenByDescending { it.updatedAt }
      .thenBy { it.noteId }
    noteHits.sortWith(comparator)
    transcriptHits.sortWith(comparator)
    return SearchResponse(
      noteHits = if (noteHits.size > limit) noteHits.subList(0, limit) else noteHits,
      transcriptHits = if (transcriptHits.size > limit) transcriptHits.subList(0, limit) else transcriptHits,
      incomplete = incomplete,
    )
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
      lastMutationGen.clear()
      highestRevision.clear()
      removedRevision.clear()
      entries.clear()
      slotToId.clear()
      freeSlots.clear()
      postings.clear()
      pdfTextCache.clear()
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
      slotToId.clear()
      freeSlots.clear()
      postings.clear()
      pdfTextCache.clear()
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
        val set = postings[tri] ?: return emptyList()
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

  private fun matchAllWords(
    doc: IndexedDocument,
    compiled: List<CompiledSegment>,
    words: List<String>,
    voice: Boolean,
    fields: Set<SearchFieldKind>? = null,
  ): SearchHit? {
    val relevant = compiled.filter { it.segment.kind.isVoice == voice && (fields == null || it.segment.kind in fields) }
    if (relevant.isEmpty()) return null
    val foundWords = HashSet<String>(words.size)
    var bestSeg: CompiledSegment? = null
    var bestRange: IntRange? = null
    var bestWeight = -1
    for (cs in relevant) {
      var segMatches = 0
      var firstRange: IntRange? = null
      for (word in words) {
        val r = SearchText.findRange(cs.normalized, word)
        if (r != null) {
          foundWords += word
          segMatches++
          if (firstRange == null || r.first < firstRange.first) firstRange = r
        }
      }
      if (segMatches > 0 && firstRange != null) {
        val w = segMatches * 100 + fieldPriority(cs.segment.kind)
        if (w > bestWeight) {
          bestWeight = w
          bestSeg = cs
          bestRange = firstRange
        }
      }
    }
    if (foundWords.size < words.size || bestSeg == null || bestRange == null) return null
    return buildHit(doc, bestSeg.segment, bestRange, exactPhrase = false)
  }

  private fun buildHit(
    doc: IndexedDocument,
    seg: IndexedSegment,
    range: IntRange,
    exactPhrase: Boolean,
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
      matchStart = if (seg.kind == SearchFieldKind.TEXT || seg.kind == SearchFieldKind.PDF) start else null,
      matchEnd = if (seg.kind == SearchFieldKind.TEXT || seg.kind == SearchFieldKind.PDF) end else null,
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

  private fun putLocked(doc: IndexedDocument) {
    val existing = entries[doc.noteId]
    val slot = if (existing != null) {
      clearPostingsLocked(existing)
      existing.slot
    } else if (freeSlots.isNotEmpty()) {
      freeSlots.removeFirst().also { slotToId[it] = doc.noteId }
    } else {
      slotToId.size.also { slotToId.add(doc.noteId) }
    }
    val compiled = doc.segments.map { seg -> CompiledSegment(seg, SearchText.normalizeWithMap(seg.text)) }
    val trigramSet = HashSet<Long>()
    for (cs in compiled) {
      val tris = SearchText.trigrams(cs.normalized.value)
      for (t in tris) trigramSet.add(t)
    }
    val trigrams = LongArray(trigramSet.size)
    var i = 0
    for (t in trigramSet) {
      trigrams[i++] = t
      postings.getOrPut(t) { BitSet() }.set(slot)
    }
    entries[doc.noteId] = Entry(doc, compiled, trigrams, slot)
  }

  private fun removeLocked(noteId: String): Boolean {
    val existing = entries.remove(noteId) ?: return false
    clearPostingsLocked(existing)
    slotToId[existing.slot] = null
    freeSlots.addLast(existing.slot)
    return true
  }

  private fun clearPostingsLocked(entry: Entry) {
    for (t in entry.trigrams) {
      val set = postings[t] ?: continue
      set.clear(entry.slot)
      if (set.isEmpty) postings.remove(t)
    }
  }

  /** D54 · Elimina dalla cache PDF qualsiasi estratto non più referenziato da una nota attiva e non bloccata. */
  private fun pruneUnusedPdfLocked(): Boolean {
    if (pdfTextCache.isEmpty()) return false
    val activeKeys = HashSet<String>()
    for (entry in entries.values) activeKeys.addAll(entry.doc.pdfPageKeys)
    val before = pdfTextCache.size
    val iter = pdfTextCache.keys.iterator()
    while (iter.hasNext()) {
      if (iter.next() !in activeKeys) iter.remove()
    }
    return pdfTextCache.size != before
  }

  /** L4 · Persiste `indexFile` e `pdfFile` in blocchi try/catch indipendenti così un guasto sull'uno non lascia mai vecchi PDF su disco. */
  private fun persistIfDirtyLocked() {
    if (dirty) persistIndexLocked()
    if (pdfDirty) persistPdfLocked()
  }

  private fun persistIndexLocked() {
    try {
      if (!directory.exists()) directory.mkdirs()
      val boundedEntries = entries.values.take(MAX_INDEXED_DOCS)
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
          val boundedAssets = doc.pdfAssets.take(MAX_ASSETS_PER_DOC)
          out.writeInt(boundedAssets.size)
          for (sha in boundedAssets) writeUtf8(out, sha)
          val boundedPageKeys = doc.pdfPageKeys.take(MAX_PDF_PAGES_PER_DOC)
          out.writeInt(boundedPageKeys.size)
          for (key in boundedPageKeys) writeUtf8(out, key)
          val boundedSegs = doc.segments.take(MAX_SEGMENTS_PER_DOC)
          out.writeInt(boundedSegs.size)
          for (seg in boundedSegs) {
            out.writeByte(seg.kind.ordinal)
            writeUtf8(out, seg.text)
            out.writeInt(seg.pageIndex ?: -1)
            writeNullableUtf8(out, seg.pageId)
            writeNullableUtf8(out, seg.recordingId)
            out.writeLong(seg.timeMs ?: -1L)
          }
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
      val bounded = pdfTextCache.entries.take(MAX_PDF_CACHE_ENTRIES)
      writeAtomically(pdfFile) { out ->
        out.writeInt(PDF_MAGIC)
        out.writeInt(SCHEMA_VERSION)
        out.writeInt(bounded.size)
        for ((k, v) in bounded) {
          writeUtf8(out, k)
          writeUtf8(out, v)
        }
      }
      pdfDirty = false
    } catch (_: IOException) {
      // Cache ricostruibile alla prossima apertura.
    }
  }

  private fun loadIndexLocked() {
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
          val assetCount = input.readInt()
          require(assetCount in 0..MAX_ASSETS_PER_DOC)
          val assets = LinkedHashSet<String>(assetCount)
          repeat(assetCount) { assets += readUtf8(input, 128) }
          val pageKeyCount = input.readInt()
          require(pageKeyCount in 0..MAX_PDF_PAGES_PER_DOC)
          val pageKeys = LinkedHashSet<String>(pageKeyCount)
          repeat(pageKeyCount) { pageKeys += readUtf8(input, 256) }
          val segCount = input.readInt()
          require(segCount in 0..MAX_SEGMENTS_PER_DOC)
          val segments = ArrayList<IndexedSegment>(segCount)
          repeat(segCount) {
            val ordinal = input.readUnsignedByte()
            require(ordinal in kinds.indices)
            val text = readUtf8(input, MAX_SEGMENT_BYTES)
            val pageIndex = input.readInt().takeIf { it >= 0 }
            val pageId = readNullableUtf8(input, 256)
            val recId = readNullableUtf8(input, 256)
            val timeMs = input.readLong().takeIf { it >= 0L }
            segments += IndexedSegment(kinds[ordinal], text, pageIndex, pageId, recId, timeMs)
          }
          if (DocumentKind.isSupported(docKind)) {
            highestRevision[noteId] = maxOf(highestRevision[noteId] ?: -1L, revision)
            putLocked(IndexedDocument(noteId, revision, folderId, updatedAt, docKind, segments, assets, pageKeys))
          }
        }
      }
    } catch (_: Exception) {
      entries.clear()
      slotToId.clear()
      freeSlots.clear()
      postings.clear()
      highestRevision.clear()
      removedRevision.clear()
      indexFile.delete()
    }
  }

  private fun loadPdfCacheLocked() {
    if (!pdfFile.isFile) return
    try {
      DataInputStream(BufferedInputStream(pdfFile.inputStream(), 32_768)).use { input ->
        if (input.readInt() != PDF_MAGIC || input.readInt() != SCHEMA_VERSION) {
          pdfFile.delete()
          return
        }
        val count = input.readInt()
        require(count in 0..MAX_PDF_CACHE_ENTRIES)
        repeat(count) {
          val key = readUtf8(input, 256)
          val text = readUtf8(input, MAX_SEGMENT_BYTES)
          pdfTextCache[key] = text
        }
      }
    } catch (_: Exception) {
      pdfTextCache.clear()
      pdfFile.delete()
    }
  }

  private fun writeAtomically(target: File, write: (DataOutputStream) -> Unit) {
    val next = File(target.parentFile, "${target.name}.next")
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
    if (raw.length <= maxChars) raw else raw.substring(0, maxChars).trimEnd { it.isHighSurrogate() }

  private fun writeUtf8(out: DataOutputStream, value: String) {
    val bytes = value.toByteArray(Charsets.UTF_8)
    out.writeInt(bytes.size)
    out.write(bytes)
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
    private const val INDEX_FILE = "index-v2.bin"
    private const val PDF_FILE = "pdf-text-v2.bin"
    private const val INDEX_MAGIC = 0x504E5349 // "PNSI"
    private const val PDF_MAGIC = 0x504E5054   // "PNPT"
    private const val SCHEMA_VERSION = 2
    private const val MAX_PDF_PAGE_CHARS = 65_536
    private const val MAX_SEGMENT_BYTES = 262_144
    private const val MAX_INDEXED_DOCS = 20_000
    private const val MAX_ASSETS_PER_DOC = NotebookSearchExtractor.MAX_ASSETS_PER_DOC
    private const val MAX_PDF_PAGES_PER_DOC = NotebookSearchExtractor.MAX_PDF_PAGES_PER_DOC
    private const val MAX_SEGMENTS_PER_DOC = NotebookSearchExtractor.MAX_SEGMENTS_PER_DOC
    private const val MAX_PDF_CACHE_ENTRIES = 50_000
  }
}
