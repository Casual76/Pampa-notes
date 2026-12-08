package dev.pampa.pampanotes.search

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.antigravity.fluidengine.ai.tools.AiTool
import dev.antigravity.fluidengine.ai.tools.DelegatingAiTool
import dev.antigravity.fluidengine.ai.tools.ToolExecution
import dev.antigravity.fluidengine.ai.tools.ToolOutput
import dev.antigravity.fluidengine.search.FluidSearchBridge
import dev.antigravity.fluidengine.search.FluidSearchChanges
import dev.antigravity.fluidengine.search.FluidSearchDocument
import dev.antigravity.fluidengine.search.FluidSearchExposure
import dev.antigravity.fluidengine.search.FluidSearchField
import dev.antigravity.fluidengine.search.FluidSearchHit
import dev.antigravity.fluidengine.search.FluidSearchIndex
import dev.antigravity.fluidengine.search.FluidSearchIndexPolicy
import dev.antigravity.fluidengine.search.FluidSearchIndexer
import dev.antigravity.fluidengine.search.FluidSearchJob
import dev.antigravity.fluidengine.search.FluidSearchProgress
import dev.antigravity.fluidengine.search.FluidSearchQuery
import dev.antigravity.fluidengine.search.FluidSearchResults
import dev.antigravity.fluidengine.search.FluidSearchSchema
import dev.antigravity.fluidengine.search.FluidSearchSource
import dev.antigravity.fluidengine.search.FluidSearchWork
import dev.pampa.pampanotes.core.db.FolderDao
import dev.pampa.pampanotes.core.db.FolderEntity
import dev.pampa.pampanotes.core.db.FolderSearchMeta
import dev.pampa.pampanotes.core.db.NoteDao
import dev.pampa.pampanotes.core.db.NoteEntity
import dev.pampa.pampanotes.core.db.NoteSearchMeta
import dev.pampa.pampanotes.core.db.SessionDao
import dev.pampa.pampanotes.core.db.SessionEntity
import dev.pampa.pampanotes.core.db.SourceDao
import dev.pampa.pampanotes.core.db.SourceSearchMeta
import dev.pampa.pampanotes.core.db.TranscriptDao
import dev.pampa.pampanotes.core.db.TranscriptEntity
import dev.pampa.pampanotes.core.db.TranscriptKind
import dev.pampa.pampanotes.core.db.TranscriptSearchMeta
import dev.pampa.pampanotes.core.repo.SearchResult
import dev.pampa.pampanotes.core.repo.TranscriptSnippet
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject

/**
 * Risultato della ricerca locale di Pampa Notes basata su `engine-search` (solo testo FTS4, D-04):
 * risultati raggruppati per nota (preservando il salto al minuto audio), piu' l'eventuale parola
 * corretta per errori di battitura (`corrected`).
 */
data class PampaSearchOutcome(
  val results: List<SearchResult>,
  val corrected: String? = null,
  val totalHits: Int = results.size,
)

/**
 * Indice locale di ricerca (`engine-search`, SQLite FTS4 italiano con accenti, apostrofi, plurali
 * e correzione errori di battitura) e ponte verso «Cerca in Pampa».
 *
 * Scelta esplicita D-04: solo testo — nessun `engine-search-semantic`, nessun `remoteEmbedder`.
 */
@Singleton
class PampaSearchEngine private constructor(
  private val appContext: Context?,
  private val folders: FolderDao,
  private val notes: NoteDao,
  private val sessions: SessionDao,
  private val transcripts: TranscriptDao,
  private val sources: SourceDao,
  private val openIndex: suspend () -> FluidSearchIndex,
  private val scheduleHeavyWork: () -> Unit,
) {

  @Inject
  constructor(
    @ApplicationContext context: Context,
    folders: FolderDao,
    notes: NoteDao,
    sessions: SessionDao,
    transcripts: TranscriptDao,
    sources: SourceDao,
  ) : this(
    appContext = context,
    folders = folders,
    notes = notes,
    sessions = sessions,
    transcripts = transcripts,
    sources = sources,
    openIndex = { FluidSearchIndex.open(context, PampaSearchEngine.Schema) },
    scheduleHeavyWork = {
      try {
        FluidSearchWork.schedule(context)
      } catch (_: Throwable) {
      }
    },
  )

  internal constructor(
    folders: FolderDao,
    notes: NoteDao,
    sessions: SessionDao,
    transcripts: TranscriptDao,
    sources: SourceDao,
    index: FluidSearchIndex,
    scheduleHeavyWork: () -> Unit = {},
  ) : this(
    appContext = null,
    folders = folders,
    notes = notes,
    sessions = sessions,
    transcripts = transcripts,
    sources = sources,
    openIndex = { index },
    scheduleHeavyWork = scheduleHeavyWork,
  ) {
    cachedIndex = index
  }

  private val indexMutex = Mutex()
  private val refreshMutex = Mutex()

  @Volatile
  private var cachedIndex: FluidSearchIndex? = null

  /** Impronta leggera dell'ultimo stato Room completamente allineato: evita scansioni inutili a ogni tasto. */
  @Volatile
  private var lastCleanFingerprint: String? = null

  /** Contatore monotono che sale a ogni completamento del lavoro pesante d'indicizzazione. */
  private val _indexVersion = MutableStateFlow(0L)
  val indexVersion: StateFlow<Long> = _indexVersion.asStateFlow()

  private val source: FluidSearchSource = PampaNotesSearchSource(
    folders = folders,
    notes = notes,
    sessions = sessions,
    transcripts = transcripts,
    sources = sources,
  )

  suspend fun index(): FluidSearchIndex {
    cachedIndex?.let { return it }
    return indexMutex.withLock {
      cachedIndex ?: openIndex().also { cachedIndex = it }
    }
  }

  /** Accesso sincrono per `AiToolHostProvider.registry()` (gira gia' su un thread Binder). */
  fun indexBlocking(): FluidSearchIndex = cachedIndex ?: runBlocking(Dispatchers.IO) { index() }

  /** Forza il prossimo refresh a rieseguire il diff su Room anche a parita' di impronta. */
  fun invalidate() {
    lastCleanFingerprint = null
  }

  /**
   * Aggiornamento leggero in primo piano (fino a `foregroundDocs`).
   *
   * Prima verifica una breve impronta aggregata di Room (senza leggere testi ne' trascrizioni):
   * se il database non e' cambiato dall'ultimo allineamento completo, esce subito in < 1 ms.
   * Se restano modifiche da indicizzare, accoda il lavoro pesante in carica tramite `FluidSearchWork`.
   */
  suspend fun refreshForeground(): FluidSearchProgress = refreshMutex.withLock {
    val beforeFingerprint = computeDbFingerprint()
    if (beforeFingerprint == lastCleanFingerprint && cachedIndex != null) {
      return@withLock FluidSearchProgress(indexed = 0, hasMore = false)
    }
    val idx = index()
    val progress = FluidSearchIndexer(idx, source, Policy).update(heavy = false)
    if (progress.hasMore) {
      lastCleanFingerprint = null
      scheduleHeavyWork()
    } else if (progress.error == null) {
      val afterFingerprint = computeDbFingerprint()
      lastCleanFingerprint = if (afterFingerprint == beforeFingerprint) beforeFingerprint else null
    }
    progress
  }

  /**
   * Lavoro pesante per `FluidSearchHost.fluidSearchJobs()` su `PampaNotesApp`, serializzato con
   * [refreshMutex] per non correre mai contro [refreshForeground].
   */
  suspend fun heavyJob(): FluidSearchJob {
    val delegate = FluidSearchIndexer(index(), source, Policy)
    return object : FluidSearchJob {
      override suspend fun runHeavy(deadlineMillis: Long, stop: () -> Boolean): Boolean =
        refreshMutex.withLock {
          val beforeFingerprint = runCatching { computeDbFingerprint() }.getOrNull()
          val hasMore = delegate.runHeavy(deadlineMillis, stop)
          _indexVersion.value += 1L
          if (!hasMore && beforeFingerprint != null) {
            val afterFingerprint = runCatching { computeDbFingerprint() }.getOrNull()
            lastCleanFingerprint = if (afterFingerprint == beforeFingerprint) beforeFingerprint else null
          } else {
            lastCleanFingerprint = null
          }
          hasMore
        }
    }
  }

  private suspend fun computeDbFingerprint(): String = withContext(Dispatchers.IO) {
    val folderMetas = folders.searchMetas()
    val folderHash = folderMetas.fold(17) { acc, f ->
      31 * acc + f.id.hashCode() + 7 * f.parentId.orEmpty().hashCode() + 13 * f.name.hashCode()
    }
    val n = notes.searchSummary()
    val s = sessions.searchSummary()
    val t = transcripts.searchSummary()
    val src = sources.searchSummary()
    "f:${folderMetas.size}:$folderHash|" +
      "n:${n.count}:${n.maxTs}:${n.metricA}:${n.metricB}|" +
      "s:${s.count}:${s.maxTs}:${s.metricA}:${s.metricB}|" +
      "t:${t.count}:${t.maxTs}:${t.metricA}:${t.metricB}|" +
      "src:${src.count}:${src.maxTs}:${src.metricA}:${src.metricB}"
  }

  /**
   * Ricerca raggruppata per nota: usa l'analisi italiana e BM25F di `engine-search`, preservando
   * i `TranscriptSnippet` per «La ricerca che salta al minuto» (`SearchRepository.momentOf`).
   */
  suspend fun searchGrouped(query: String, limit: Int = 60): PampaSearchOutcome = withContext(Dispatchers.IO) {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return@withContext PampaSearchOutcome(emptyList())

    // Tetto di attesa (300 ms): se il lavoro pesante in carica sta tenendo `refreshMutex`,
    // la ricerca risponde subito sull'indice gia' pronto senza bloccare la UI fino a 8 minuti.
    withTimeoutOrNull(LOCAL_SEARCH_REFRESH_TIMEOUT_MS) {
      runCatching { refreshForeground() }.onFailure { if (it is CancellationException) throw it }
    }
    val idx = index()
    val raw: FluidSearchResults = idx.search(
      FluidSearchQuery(
        text = trimmed,
        limit = limit.coerceIn(1, FluidSearchQuery.MaxLimit),
        typos = true,
      ),
    )
    if (raw.hits.isEmpty()) {
      return@withContext PampaSearchOutcome(
        results = emptyList(),
        corrected = raw.corrected,
        totalHits = 0,
      )
    }

    val allFolders = folders.all().associateBy { it.id }
    val noteHits = LinkedHashMap<String, FluidSearchHit>()
    val transcriptHitsByNote = LinkedHashMap<String, MutableList<FluidSearchHit>>()
    val attachmentHitsByNote = LinkedHashMap<String, MutableList<FluidSearchHit>>()
    val orderedNoteIds = LinkedHashSet<String>()

    for (hit in raw.hits) {
      val noteId = hit.attributes[ATTR_NOTE_ID]?.firstOrNull()
        ?: hit.id.removePrefix(PREFIX_NOTE).substringBefore('#').takeIf { hit.kind == KIND_NOTE }
        ?: continue
      orderedNoteIds.add(noteId)
      when (hit.kind) {
        KIND_NOTE -> noteHits.putIfAbsent(noteId, hit)
        KIND_TRANSCRIPT -> transcriptHitsByNote.getOrPut(noteId) { mutableListOf() }.add(hit)
        KIND_ATTACHMENT -> attachmentHitsByNote.getOrPut(noteId) { mutableListOf() }.add(hit)
      }
    }

    val loadedNotes = if (orderedNoteIds.isEmpty()) emptyMap()
    else notes.getAll(orderedNoteIds.toList()).associateBy { it.id }

    val sessionIds = transcriptHitsByNote.values.flatten()
      .mapNotNull { hit ->
        hit.attributes[ATTR_SESSION_ID]?.firstOrNull()
          ?: hit.id.removePrefix(PREFIX_TRANSCRIPT).substringBefore('#').takeIf { it.isNotBlank() }
      }
      .distinct()
    val loadedSessions = if (sessionIds.isEmpty()) emptyMap() else sessions.getAll(sessionIds).associateBy { it.id }

    val results = orderedNoteIds.mapNotNull { noteId ->
      val note = loadedNotes[noteId] ?: return@mapNotNull null
      val folderPath = buildFolderPath(note.folderId, allFolders)
      val noteHit = noteHits[noteId]
      val attachmentHit = attachmentHitsByNote[noteId]?.firstOrNull()
      val noteSnippet = noteHit?.snippet?.text?.takeIf { it.isNotBlank() }
        ?: attachmentHit?.title?.text?.takeIf { it.isNotBlank() }?.let { name ->
          val detail = attachmentHit.snippet?.text?.takeIf { it.isNotBlank() }
          if (detail != null) "$name · $detail" else name
        }
      val txHits = transcriptHitsByNote[noteId].orEmpty()
        .distinctBy { hit ->
          hit.attributes[ATTR_SESSION_ID]?.firstOrNull()
            ?: hit.id.removePrefix(PREFIX_TRANSCRIPT).substringBefore('#')
        }
        .take(3)
        .mapNotNull { hit ->
          val sessionId = hit.attributes[ATTR_SESSION_ID]?.firstOrNull()
            ?: hit.id.removePrefix(PREFIX_TRANSCRIPT).substringBefore('#').takeIf { it.isNotBlank() }
            ?: return@mapNotNull null
          val transcriptId = hit.attributes[ATTR_TRANSCRIPT_ID]?.firstOrNull().orEmpty()
          val session = loadedSessions[sessionId]
          TranscriptSnippet(
            transcriptId = transcriptId,
            sessionId = sessionId,
            snippet = hit.snippet?.text?.takeIf { it.isNotBlank() } ?: hit.title?.text.orEmpty(),
            sessionTitle = session?.title.orEmpty(),
            sessionDate = session?.date.orEmpty(),
          )
        }
      SearchResult(
        note = note,
        folderPath = folderPath,
        noteSnippet = noteSnippet,
        transcriptHits = txHits,
      )
    }

    PampaSearchOutcome(
      results = results,
      corrected = raw.corrected,
      totalHits = raw.total,
    )
  }

  /**
   * Tool `cerca_in_pampa` esposto da `NotesToolHostProvider` sia a PampAI sia a «Cerca in Pampa».
   * Esegue un breve aggiornamento incrementale (al piu' 800 ms) prima di interrogare l'indice,
   * cosi' le note appena modificate compaiono subito anche da fuori.
   */
  fun <C> searchTool(
    locked: () -> Boolean = { false },
    kindLabels: Map<String, String> = DEFAULT_KIND_LABELS,
  ): AiTool<C> {
    val base = FluidSearchBridge.searchTool<C>(
      index = indexBlocking(),
      exposure = FluidSearchExposure(
        kinds = EXPOSED_KINDS,
        kindLabels = kindLabels,
        snippets = true,
        locked = locked,
        maxHits = 20,
        embedder = null, // D-04: solo testo, nessun embedder semantico.
      ),
    )
    return object : DelegatingAiTool<C>(base) {
      override suspend fun run(args: JsonObject, ctx: C): ToolOutput {
        if (!locked()) {
          withTimeoutOrNull(BRIDGE_REFRESH_TIMEOUT_MS) {
            runCatching { refreshForeground() }.onFailure { if (it is CancellationException) throw it }
          }
        }
        return wrapped.run(args, ctx)
      }

      override suspend fun run(args: JsonObject, ctx: C, execution: ToolExecution): ToolOutput {
        if (!locked()) {
          withTimeoutOrNull(BRIDGE_REFRESH_TIMEOUT_MS) {
            runCatching { refreshForeground() }.onFailure { if (it is CancellationException) throw it }
          }
        }
        return wrapped.run(args, ctx, execution)
      }
    }
  }

  companion object {
    const val KIND_NOTE = "nota"
    const val KIND_TRANSCRIPT = "trascrizione"
    const val KIND_ATTACHMENT = "allegato"

    const val PREFIX_NOTE = "note:"
    const val PREFIX_TRANSCRIPT = "tx:"
    const val PREFIX_ATTACHMENT = "src:"

    const val ATTR_NOTE_ID = "noteId"
    const val ATTR_FOLDER_ID = "folderId"
    const val ATTR_SESSION_ID = "sessionId"
    const val ATTR_TRANSCRIPT_ID = "transcriptId"

    private const val LOCAL_SEARCH_REFRESH_TIMEOUT_MS = 300L
    private const val BRIDGE_REFRESH_TIMEOUT_MS = 800L

    val EXPOSED_KINDS: Set<String> = setOf(KIND_NOTE, KIND_TRANSCRIPT, KIND_ATTACHMENT)

    val DEFAULT_KIND_LABELS: Map<String, String> = mapOf(
      KIND_NOTE to "Note",
      KIND_TRANSCRIPT to "Trascrizioni",
      KIND_ATTACHMENT to "Allegati",
    )

    val Schema: FluidSearchSchema = FluidSearchSchema(
      name = "pampa_notes_search",
      version = 2,
      fields = listOf(
        FluidSearchField("title", weight = 3f),
        FluidSearchField("folder", weight = 1.5f),
        FluidSearchField("body", weight = 1f),
      ),
      title = "title",
      snippets = listOf("body"),
    )

    val Policy: FluidSearchIndexPolicy = FluidSearchIndexPolicy(
      chunk = 100,
      foregroundDocs = 300,
      heavyNeedsCharging = true,
      heavyNeedsWifi = false,
    )

    internal fun buildFolderPath(folderId: String, foldersById: Map<String, FolderEntity>): String {
      val chain = ArrayList<String>(4)
      val seen = HashSet<String>(4)
      var current: String? = folderId
      while (current != null && seen.add(current)) {
        val folder = foldersById[current] ?: break
        chain.add(folder.name)
        current = folder.parentId
      }
      return chain.asReversed().joinToString(" / ")
    }

    internal fun buildFolderPathFromMetas(folderId: String, foldersById: Map<String, FolderSearchMeta>): String {
      val chain = ArrayList<String>(4)
      val seen = HashSet<String>(4)
      var current: String? = folderId
      while (current != null && seen.add(current)) {
        val folder = foldersById[current] ?: break
        chain.add(folder.name)
        current = folder.parentId
      }
      return chain.asReversed().joinToString(" / ")
    }
  }
}

/**
 * Sorgente incrementale leggera basata su Room:
 * - legge solo proiezioni di metadati (mai `note.body` ne' `transcript.text`) per calcolare il diff;
 * - carica i testi dal database SOLO per i documenti effettivamente modificati nel blocco corrente;
 * - spezza note e trascrizioni lunghe su confini di paragrafo senza mai troncare (anche lezioni di 19 ore).
 */
internal class PampaNotesSearchSource(
  private val folders: FolderDao,
  private val notes: NoteDao,
  private val sessions: SessionDao,
  private val transcripts: TranscriptDao,
  private val sources: SourceDao,
) : FluidSearchSource {

  override val id: String = "pampa-notes-room"

  private data class CursorEntry(val stamp: String, val chunks: Int)

  private sealed interface PendingEntity {
    val entityKey: String
    val stamp: String

    data class Note(val meta: NoteSearchMeta, val folderPath: String, override val stamp: String) : PendingEntity {
      override val entityKey: String = "${PampaSearchEngine.PREFIX_NOTE}${meta.id}"
    }

    data class Transcript(
      val session: SessionEntity,
      val transcriptMeta: TranscriptSearchMeta,
      val noteMeta: NoteSearchMeta,
      val folderPath: String,
      override val stamp: String,
    ) : PendingEntity {
      override val entityKey: String = "${PampaSearchEngine.PREFIX_TRANSCRIPT}${session.id}"
    }

    data class Attachment(
      val meta: SourceSearchMeta,
      val noteMeta: NoteSearchMeta,
      val folderPath: String,
      override val stamp: String,
    ) : PendingEntity {
      override val entityKey: String = "${PampaSearchEngine.PREFIX_ATTACHMENT}${meta.id}"
    }
  }

  override suspend fun changes(cursor: String?, limit: Int): FluidSearchChanges = withContext(Dispatchers.IO) {
    val stepLimit = limit.coerceAtLeast(1)
    val previous = decodeCursor(cursor)

    val folderMetas = folders.searchMetas().associateBy { it.id }
    val noteMetas = notes.searchMetas()
    val notesById = noteMetas.associateBy { it.id }
    val allSessions = sessions.all()
    val transcriptMetas = transcripts.searchMetas()
    val sourceMetas = sources.searchMetas()

    val currentEntities = LinkedHashMap<String, PendingEntity>(noteMetas.size + allSessions.size + sourceMetas.size)

    for (noteMeta in noteMetas) {
      val folderPath = PampaSearchEngine.buildFolderPathFromMetas(noteMeta.folderId, folderMetas)
      val stamp = noteStamp(noteMeta, folderPath)
      val item = PendingEntity.Note(noteMeta, folderPath, stamp)
      currentEntities[item.entityKey] = item
    }

    val transcriptsById = transcriptMetas.associateBy { it.id }
    val transcriptsBySession = transcriptMetas.groupBy { it.sessionId }
    for (session in allSessions) {
      val noteMeta = notesById[session.noteId] ?: continue
      val txMeta = activeTranscriptMetaOf(session, transcriptsById, transcriptsBySession) ?: continue
      if (txMeta.textLen <= 0) continue
      val folderPath = PampaSearchEngine.buildFolderPathFromMetas(noteMeta.folderId, folderMetas)
      val stamp = transcriptStamp(session, txMeta, noteMeta, folderPath)
      val item = PendingEntity.Transcript(session, txMeta, noteMeta, folderPath, stamp)
      currentEntities[item.entityKey] = item
    }

    for (sourceMeta in sourceMetas) {
      val noteMeta = notesById[sourceMeta.noteId] ?: continue
      val folderPath = PampaSearchEngine.buildFolderPathFromMetas(noteMeta.folderId, folderMetas)
      val stamp = sourceStamp(sourceMeta, noteMeta, folderPath)
      val item = PendingEntity.Attachment(sourceMeta, noteMeta, folderPath, stamp)
      currentEntities[item.entityKey] = item
    }

    val dirtyEntities = currentEntities.values.filter { entity ->
      previous[entity.entityKey]?.stamp != entity.stamp
    }
    val removedKeys = previous.keys.filter { it !in currentEntities }

    if (dirtyEntities.isEmpty() && removedKeys.isEmpty()) {
      return@withContext FluidSearchChanges(
        upserts = emptyList(),
        deletes = emptyList(),
        cursor = cursor ?: encodeCursor(previous),
        hasMore = false,
      )
    }

    val nextCursorMap = LinkedHashMap(previous)
    val upserts = ArrayList<FluidSearchDocument>()
    val deletes = ArrayList<String>()

    var processedEntities = 0
    var docBudget = stepLimit

    for (entity in dirtyEntities) {
      if (processedEntities > 0 && docBudget <= 0) break
      val oldCount = previous[entity.entityKey]?.chunks ?: 0
      val builtDocs = buildDocuments(entity)
      val newCount = builtDocs.size
      val oldIds = docIdsFor(entity.entityKey, oldCount)
      val newIds = builtDocs.mapTo(HashSet(builtDocs.size)) { it.id }
      for (oldId in oldIds) {
        if (oldId !in newIds) deletes.add(oldId)
      }
      upserts.addAll(builtDocs)
      if (newCount > 0) {
        nextCursorMap[entity.entityKey] = CursorEntry(entity.stamp, newCount)
      } else {
        nextCursorMap.remove(entity.entityKey)
      }
      processedEntities++
      docBudget -= (builtDocs.size.coerceAtLeast(1))
    }

    for (removedKey in removedKeys) {
      if (processedEntities > 0 && docBudget <= 0) break
      val oldCount = previous[removedKey]?.chunks ?: 1
      val oldIds = docIdsFor(removedKey, oldCount)
      deletes.addAll(oldIds)
      nextCursorMap.remove(removedKey)
      processedEntities++
      docBudget -= oldIds.size.coerceAtLeast(1)
    }

    val totalPendingEntities = dirtyEntities.size + removedKeys.size
    FluidSearchChanges(
      upserts = upserts,
      deletes = deletes,
      cursor = encodeCursor(nextCursorMap),
      hasMore = processedEntities < totalPendingEntities,
    )
  }

  private suspend fun buildDocuments(entity: PendingEntity): List<FluidSearchDocument> = when (entity) {
    is PendingEntity.Note -> {
      val note = notes.get(entity.meta.id) ?: return emptyList()
      noteDocuments(note, entity.folderPath)
    }
    is PendingEntity.Transcript -> {
      val transcript = transcripts.get(entity.transcriptMeta.id) ?: return emptyList()
      if (transcript.text.isBlank()) emptyList()
      else transcriptDocuments(entity.session, transcript, entity.noteMeta, entity.folderPath)
    }
    is PendingEntity.Attachment -> listOf(sourceDocument(entity.meta, entity.noteMeta, entity.folderPath))
  }

  private fun activeTranscriptMetaOf(
    session: SessionEntity,
    byId: Map<String, TranscriptSearchMeta>,
    bySession: Map<String, List<TranscriptSearchMeta>>,
  ): TranscriptSearchMeta? {
    session.activeTranscriptId?.let { id -> byId[id]?.let { return it } }
    val candidates = bySession[session.id].orEmpty()
    return candidates.lastOrNull { it.kind == TranscriptKind.RAW } ?: candidates.lastOrNull()
  }

  private fun noteStamp(meta: NoteSearchMeta, folderPath: String): String =
    "n:${meta.updatedAt}:${meta.pinned}:${meta.title.hashCode()}:${meta.bodyLen}:${folderPath.hashCode()}"

  private fun transcriptStamp(
    session: SessionEntity,
    transcript: TranscriptSearchMeta,
    note: NoteSearchMeta,
    folderPath: String,
  ): String =
    "t:${transcript.id}:${session.updatedAt}:${session.title.hashCode()}:${session.date.hashCode()}:" +
      "${transcript.wordCount}:${transcript.textLen}:${note.title.hashCode()}:${folderPath.hashCode()}"

  private fun sourceStamp(source: SourceSearchMeta, note: NoteSearchMeta, folderPath: String): String =
    "s:${source.importedAt}:${source.originalName.hashCode()}:${source.detail.orEmpty().hashCode()}:" +
      "${source.sizeBytes}:${note.title.hashCode()}:${folderPath.hashCode()}"

  private fun noteDocuments(note: NoteEntity, folderPath: String): List<FluidSearchDocument> {
    val entityKey = "${PampaSearchEngine.PREFIX_NOTE}${note.id}"
    val chunks = splitIntoParagraphChunks(note.body)
    return chunks.mapIndexed { index, chunk ->
      FluidSearchDocument(
        id = docIdFor(entityKey, index, chunks.size),
        fields = mapOf(
          "title" to note.title,
          "folder" to folderPath,
          "body" to chunk,
        ),
        kind = PampaSearchEngine.KIND_NOTE,
        timestamp = note.updatedAt,
        boost = if (note.pinned) 1.2f else 1f,
        link = "pampanotes://note/${note.id}",
        size = note.body.length.toLong(),
        attributes = mapOf(
          PampaSearchEngine.ATTR_NOTE_ID to setOf(note.id),
          PampaSearchEngine.ATTR_FOLDER_ID to setOf(note.folderId),
        ),
      )
    }
  }

  private fun transcriptDocuments(
    session: SessionEntity,
    transcript: TranscriptEntity,
    note: NoteSearchMeta,
    folderPath: String,
  ): List<FluidSearchDocument> {
    val entityKey = "${PampaSearchEngine.PREFIX_TRANSCRIPT}${session.id}"
    val heading = listOf(session.title.trim(), session.date.trim()).filter { it.isNotEmpty() }.joinToString(" · ")
      .ifEmpty { note.title }
    val contextLabel = listOf(folderPath, note.title).filter { it.isNotBlank() }.joinToString(" · ")
    val chunks = splitIntoParagraphChunks(transcript.text)
    return chunks.mapIndexed { index, chunk ->
      FluidSearchDocument(
        id = docIdFor(entityKey, index, chunks.size),
        fields = mapOf(
          "title" to heading,
          "folder" to contextLabel,
          "body" to chunk,
        ),
        kind = PampaSearchEngine.KIND_TRANSCRIPT,
        timestamp = session.updatedAt,
        boost = 1f,
        link = "pampanotes://session/${session.id}",
        size = transcript.text.length.toLong(),
        attributes = mapOf(
          PampaSearchEngine.ATTR_NOTE_ID to setOf(session.noteId),
          PampaSearchEngine.ATTR_SESSION_ID to setOf(session.id),
          PampaSearchEngine.ATTR_TRANSCRIPT_ID to setOf(transcript.id),
        ),
      )
    }
  }

  private fun sourceDocument(source: SourceSearchMeta, note: NoteSearchMeta, folderPath: String): FluidSearchDocument {
    val detail = listOfNotNull(note.title.takeIf { it.isNotBlank() }, source.detail?.takeIf { it.isNotBlank() })
      .joinToString(" · ")
    return FluidSearchDocument(
      id = "${PampaSearchEngine.PREFIX_ATTACHMENT}${source.id}",
      fields = mapOf(
        "title" to source.originalName,
        "folder" to folderPath,
        "body" to detail,
      ),
      kind = PampaSearchEngine.KIND_ATTACHMENT,
      timestamp = source.importedAt,
      boost = 0.9f,
      link = "pampanotes://note/${source.noteId}?tab=fonti",
      size = source.sizeBytes,
      attributes = mapOf(
        PampaSearchEngine.ATTR_NOTE_ID to setOf(source.noteId),
      ),
    )
  }

  private companion object {
    /** Spezza testi molto lunghi in blocchi per paragrafo senza mai perdere testo in fondo. */
    const val CHUNK_MAX_CHARS = 24_000
    const val CURSOR_HEADER = "v2"

    fun docIdFor(entityKey: String, index: Int, total: Int): String =
      if (total <= 1) entityKey else "$entityKey#$index"

    fun docIdsFor(entityKey: String, count: Int): List<String> = when {
      count <= 0 -> emptyList()
      count == 1 -> listOf(entityKey)
      else -> (0 until count).map { "$entityKey#$it" }
    }

    /**
     * Divide [text] in blocchi di al piu' [CHUNK_MAX_CHARS] caratteri preferendo interruzioni di
     * paragrafo (`\n\n`), poi fine riga (`\n`), poi spazi. Mantiene sempre il 100% del testo.
     */
    fun splitIntoParagraphChunks(text: String): List<String> {
      if (text.length <= CHUNK_MAX_CHARS) return listOf(text)
      val out = ArrayList<String>((text.length / CHUNK_MAX_CHARS) + 1)
      var start = 0
      while (start < text.length) {
        val maxEnd = (start + CHUNK_MAX_CHARS).coerceAtMost(text.length)
        if (maxEnd == text.length) {
          out.add(text.substring(start, maxEnd))
          break
        }
        val minPreferred = start + (CHUNK_MAX_CHARS / 2)
        val paraBreak = text.lastIndexOf("\n\n", startIndex = maxEnd).takeIf { it >= minPreferred }
        val lineBreak = if (paraBreak == null) text.lastIndexOf('\n', startIndex = maxEnd).takeIf { it >= minPreferred } else null
        val spaceBreak = if (paraBreak == null && lineBreak == null) {
          text.lastIndexOf(' ', startIndex = maxEnd).takeIf { it >= minPreferred }
        } else {
          null
        }
        val cut = when {
          paraBreak != null -> paraBreak + 2
          lineBreak != null -> lineBreak + 1
          spaceBreak != null -> spaceBreak + 1
          else -> maxEnd
        }.coerceIn(start + 1, text.length)
        out.add(text.substring(start, cut).trimEnd())
        start = cut
      }
      return out.ifEmpty { listOf("") }
    }

    fun decodeCursor(cursor: String?): Map<String, CursorEntry> {
      if (cursor.isNullOrBlank()) return emptyMap()
      val lines = cursor.lineSequence().iterator()
      if (!lines.hasNext() || lines.next() != CURSOR_HEADER) return emptyMap()
      val map = LinkedHashMap<String, CursorEntry>()
      while (lines.hasNext()) {
        val line = lines.next()
        val tab = line.indexOf('\t')
        if (tab <= 0 || tab >= line.lastIndex) continue
        val key = line.substring(0, tab)
        val value = line.substring(tab + 1)
        val pipe = value.lastIndexOf('|')
        if (pipe > 0 && pipe < value.lastIndex) {
          val count = value.substring(pipe + 1).toIntOrNull() ?: 1
          map[key] = CursorEntry(stamp = value.substring(0, pipe), chunks = count.coerceAtLeast(1))
        } else {
          map[key] = CursorEntry(stamp = value, chunks = 1)
        }
      }
      return map
    }

    fun encodeCursor(map: Map<String, CursorEntry>): String = buildString {
      append(CURSOR_HEADER)
      for ((k, v) in map) {
        append('\n').append(k).append('\t').append(v.stamp).append('|').append(v.chunks)
      }
    }
  }
}
