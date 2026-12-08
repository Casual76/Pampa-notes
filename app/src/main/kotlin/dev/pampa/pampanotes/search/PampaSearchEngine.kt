package dev.pampa.pampanotes.search

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.antigravity.fluidengine.ai.tools.AiTool
import dev.antigravity.fluidengine.ai.tools.DelegatingAiTool
import dev.antigravity.fluidengine.ai.tools.ToolExecution
import dev.antigravity.fluidengine.ai.tools.ToolOutcome
import dev.antigravity.fluidengine.ai.tools.ToolOutput
import dev.antigravity.fluidengine.ai.tools.ToolResultDetails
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
import dev.pampa.pampanotes.core.db.SegmentDao
import dev.pampa.pampanotes.core.db.SegmentEntity
import dev.pampa.pampanotes.core.db.SessionDao
import dev.pampa.pampanotes.core.db.SessionEntity
import dev.pampa.pampanotes.core.db.SourceDao
import dev.pampa.pampanotes.core.db.SourceSearchMeta
import dev.pampa.pampanotes.core.db.TranscriptDao
import dev.pampa.pampanotes.core.db.TranscriptEntity
import dev.pampa.pampanotes.core.db.TranscriptKind
import dev.pampa.pampanotes.core.db.TranscriptSearchMeta
import dev.pampa.pampanotes.core.repo.PersonalScope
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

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
  private val segments: SegmentDao?,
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
    segments: SegmentDao,
  ) : this(
    appContext = context,
    folders = folders,
    notes = notes,
    sessions = sessions,
    transcripts = transcripts,
    sources = sources,
    segments = segments,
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
    segments: SegmentDao? = null,
  ) : this(
    appContext = null,
    folders = folders,
    notes = notes,
    sessions = sessions,
    transcripts = transcripts,
    sources = sources,
    segments = segments,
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
    segments = segments,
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
    val allFolders = folders.all()
    val personalIds = PersonalScope.folderIds(allFolders)
    val folderHash = allFolders.fold(17) { acc, f ->
      31 * acc + f.id.hashCode() + 7 * f.parentId.orEmpty().hashCode() + 13 * f.name.hashCode() +
        if (f.id in personalIds) 29 else 0
    }
    val n = notes.searchSummary()
    val s = sessions.searchSummary()
    val t = transcripts.searchSummary()
    val src = sources.searchSummary()
    "f:${allFolders.size}:${personalIds.size}:$folderHash|" +
      "n:${n.count}:${n.maxTs}:${n.metricA}:${n.metricB}|" +
      "s:${s.count}:${s.maxTs}:${s.metricA}:${s.metricB}|" +
      "t:${t.count}:${t.maxTs}:${t.metricA}:${t.metricB}|" +
      "src:${src.count}:${src.maxTs}:${src.metricA}:${src.metricB}"
  }

  /**
   * Ricerca raggruppata per nota: usa l'analisi italiana e BM25F di `engine-search`, preservando
   * i `TranscriptSnippet` per «La ricerca che salta al minuto» (`SearchRepository.momentOf`).
   */
  suspend fun searchGrouped(
    query: String,
    limit: Int = 60,
    excludePersonal: Boolean = false,
  ): PampaSearchOutcome = withContext(Dispatchers.IO) {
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
        kinds = if (excludePersonal) SCHOOL_KINDS else emptySet(),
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

    val folderList = folders.all()
    val allFolders = folderList.associateBy { it.id }
    val personalIds = if (excludePersonal) PersonalScope.folderIds(folderList) else emptySet()
    val noteHits = LinkedHashMap<String, FluidSearchHit>()
    val transcriptHitsByNote = LinkedHashMap<String, MutableList<FluidSearchHit>>()
    val attachmentHitsByNote = LinkedHashMap<String, MutableList<FluidSearchHit>>()
    val orderedNoteIds = LinkedHashSet<String>()

    for (hit in raw.hits) {
      val noteId = hit.attributes[ATTR_NOTE_ID]?.firstOrNull()
        ?: hit.id.removePrefix(PREFIX_NOTE).substringBefore('#').takeIf { hit.kind == KIND_NOTE || hit.kind == KIND_PERSONAL_NOTE }
        ?: continue
      orderedNoteIds.add(noteId)
      when (hit.kind) {
        KIND_NOTE, KIND_PERSONAL_NOTE -> noteHits.putIfAbsent(noteId, hit)
        KIND_TRANSCRIPT, KIND_PERSONAL_TRANSCRIPT -> transcriptHitsByNote.getOrPut(noteId) { mutableListOf() }.add(hit)
        KIND_ATTACHMENT, KIND_PERSONAL_ATTACHMENT -> attachmentHitsByNote.getOrPut(noteId) { mutableListOf() }.add(hit)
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
      if (excludePersonal && note.folderId in personalIds) return@mapNotNull null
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
    recordingsLocked: () -> Boolean = { false },
    kindLabels: Map<String, String> = DEFAULT_KIND_LABELS,
  ): AiTool<C> {
    val idx = indexBlocking()
    val allTool = FluidSearchBridge.searchTool<C>(
      index = idx,
      exposure = FluidSearchExposure(
        kinds = EXPOSED_KINDS,
        kindLabels = kindLabels,
        snippets = true,
        locked = locked,
        maxHits = 20,
        embedder = null, // D-04: solo testo, nessun embedder semantico.
      ),
    )
    val schoolOnlyTool = FluidSearchBridge.searchTool<C>(
      index = idx,
      exposure = FluidSearchExposure(
        kinds = SCHOOL_KINDS,
        kindLabels = kindLabels,
        snippets = true,
        locked = locked,
        maxHits = 20,
        embedder = null,
      ),
    )
    return object : DelegatingAiTool<C>(allTool) {
      private suspend fun executeGuarded(
        args: JsonObject,
        runTool: suspend (AiTool<C>) -> ToolOutput,
      ): ToolOutput {
        if (locked()) return lockedBridgeOutput(args)
        withTimeoutOrNull(BRIDGE_REFRESH_TIMEOUT_MS) {
          runCatching { refreshForeground() }.onFailure { if (it is CancellationException) throw it }
        }
        if (locked()) return lockedBridgeOutput(args)
        val hidePersonalBefore = recordingsLocked()
        var output = runTool(if (hidePersonalBefore) schoolOnlyTool else allTool)
        if (locked()) return lockedBridgeOutput(args)
        val hidePersonalNow = recordingsLocked()
        if (!hidePersonalBefore && hidePersonalNow) {
          output = runTool(schoolOnlyTool)
          if (locked()) return lockedBridgeOutput(args)
        }
        return if (hidePersonalNow) {
          verifyBridgeOutputAgainstRoom(output, args, kindLabels, locked)
        } else {
          if (locked()) lockedBridgeOutput(args) else output
        }
      }

      override suspend fun run(args: JsonObject, ctx: C): ToolOutput =
        executeGuarded(args) { tool -> tool.run(args, ctx) }

      override suspend fun run(args: JsonObject, ctx: C, execution: ToolExecution): ToolOutput =
        executeGuarded(args) { tool -> tool.run(args, ctx, execution) }
    }
  }

  /**
   * Difesa in profondita' per `cerca_in_pampa` quando Registrazioni e' bloccata: verifica ogni
   * risultato contro l'appartenenza corrente in Room (cosi' una nota appena spostata in
   * Registrazioni non trapela mai nemmeno se il refresh incrementale dell'indice FTS e' incompleto).
   */
  private suspend fun verifyBridgeOutputAgainstRoom(
    output: ToolOutput,
    args: JsonObject,
    kindLabels: Map<String, String>,
    locked: () -> Boolean,
  ): ToolOutput = withContext(Dispatchers.IO) {
    if (locked()) return@withContext lockedBridgeOutput(args)
    val data = output.result?.data ?: return@withContext output
    val hits = data["hits"] as? JsonArray ?: return@withContext output
    if (hits.isEmpty()) return@withContext output

    val personalFolderIds = PersonalScope.folderIds(folders.all())

    val noteIds = LinkedHashSet<String>()
    val sessionIds = LinkedHashSet<String>()
    val sourceIds = LinkedHashSet<String>()
    for (el in hits) {
      val id = (el.jsonObject["id"] as? JsonPrimitive)?.contentOrNull ?: continue
      when {
        id.startsWith(PREFIX_NOTE) -> noteIds.add(id.removePrefix(PREFIX_NOTE).substringBefore('#'))
        id.startsWith(PREFIX_TRANSCRIPT) -> sessionIds.add(id.removePrefix(PREFIX_TRANSCRIPT).substringBefore('#'))
        id.startsWith(PREFIX_ATTACHMENT) -> sourceIds.add(id.removePrefix(PREFIX_ATTACHMENT).substringBefore('#'))
      }
    }

    val sessionById = if (sessionIds.isEmpty()) emptyMap() else sessions.getAll(sessionIds.toList()).associateBy { it.id }
    val sourceById = HashMap<String, dev.pampa.pampanotes.core.db.SourceEntity>(sourceIds.size)
    for (sid in sourceIds) {
      sources.get(sid)?.let { sourceById[sid] = it }
    }
    for (s in sessionById.values) noteIds.add(s.noteId)
    for (src in sourceById.values) noteIds.add(src.noteId)
    val noteById = if (noteIds.isEmpty()) emptyMap() else notes.getAll(noteIds.toList()).associateBy { it.id }

    if (locked()) return@withContext lockedBridgeOutput(args)

    val safeHits = hits.filter { el ->
      val obj = el.jsonObject
      val id = (obj["id"] as? JsonPrimitive)?.contentOrNull ?: return@filter false
      val kind = (obj["kind"] as? JsonPrimitive)?.contentOrNull.orEmpty()
      if (kind == KIND_PERSONAL_NOTE || kind == KIND_PERSONAL_TRANSCRIPT || kind == KIND_PERSONAL_ATTACHMENT) {
        return@filter false
      }
      val resolvedNoteId = when {
        id.startsWith(PREFIX_NOTE) -> id.removePrefix(PREFIX_NOTE).substringBefore('#')
        id.startsWith(PREFIX_TRANSCRIPT) -> sessionById[id.removePrefix(PREFIX_TRANSCRIPT).substringBefore('#')]?.noteId
        id.startsWith(PREFIX_ATTACHMENT) -> sourceById[id.removePrefix(PREFIX_ATTACHMENT).substringBefore('#')]?.noteId
        else -> null
      } ?: return@filter false
      val note = noteById[resolvedNoteId] ?: return@filter false
      note.folderId !in personalFolderIds
    }

    if (safeHits.size == hits.size) return@withContext output

    val queryText = (args["query"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    val filteredData = buildJsonObject {
      for ((k, v) in data) {
        when (k) {
          "hits" -> put("hits", buildJsonArray { safeHits.forEach(::add) })
          "total" -> put("total", safeHits.size)
          else -> put(k, v)
        }
      }
    }
    val text = if (safeHits.isEmpty()) {
      "nessun risultato per: $queryText"
    } else {
      buildString {
        append("risultati: ").append(safeHits.size).append('\n')
        for (el in safeHits) {
          val obj = el.jsonObject
          val title = (obj["title"] as? JsonPrimitive)?.contentOrNull
            ?: (obj["id"] as? JsonPrimitive)?.contentOrNull.orEmpty()
          val kind = (obj["kind"] as? JsonPrimitive)?.contentOrNull.orEmpty()
          val snippet = (obj["snippet"] as? JsonPrimitive)?.contentOrNull
          append("- ").append(title)
          kindLabels[kind]?.let { append(" (").append(it).append(')') }
          if (!snippet.isNullOrBlank()) append(": ").append(snippet)
          append('\n')
        }
      }.trimEnd()
    }
    ToolOutput(text, result = ToolResultDetails(ToolOutcome.COMPLETED, data = filteredData))
  }

  private fun lockedBridgeOutput(args: JsonObject): ToolOutput {
    val queryText = (args["query"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    val data = buildJsonObject {
      put("query", queryText)
      put("locked", true)
      put("total", 0)
      put("meaning", false)
      put("hits", buildJsonArray {})
    }
    return ToolOutput(
      "l'app e' bloccata: va aperta e sbloccata dalla persona",
      result = ToolResultDetails(ToolOutcome.COMPLETED, data = data),
    )
  }

  companion object {
    const val KIND_NOTE = "nota"
    const val KIND_TRANSCRIPT = "trascrizione"
    const val KIND_ATTACHMENT = "allegato"
    const val KIND_PERSONAL_NOTE = "nota_privata"
    const val KIND_PERSONAL_TRANSCRIPT = "trascrizione_privata"
    const val KIND_PERSONAL_ATTACHMENT = "allegato_privato"

    const val PREFIX_NOTE = "note:"
    const val PREFIX_TRANSCRIPT = "tx:"
    const val PREFIX_ATTACHMENT = "src:"

    const val ATTR_NOTE_ID = "noteId"
    const val ATTR_FOLDER_ID = "folderId"
    const val ATTR_SESSION_ID = "sessionId"
    const val ATTR_TRANSCRIPT_ID = "transcriptId"

    /**
     * B5 · La versione dei documenti di trascrizione nell'indice. Sale quando cambia **come** si scrive un
     * documento senza che cambino i dati da cui nasce: con la 2 ogni pezzo porta il link `?at=` al suo minuto.
     * Le trascrizioni gia' indicizzate hanno lo stamp della versione di prima, e il primo giro incrementale
     * dopo l'aggiornamento le riscrive tutte.
     */
    const val TRANSCRIPT_STAMP_VERSION = 2

    /** Lo stamp di un documento di trascrizione: cambia se cambia qualcosa che il documento mostra, o la versione. */
    internal fun transcriptStampOf(
      transcriptId: String,
      sessionUpdatedAt: Long,
      sessionTitle: String,
      sessionDate: String,
      wordCount: Int,
      textLen: Int,
      noteTitle: String,
      folderPath: String,
      personal: Boolean,
    ): String =
      "t$TRANSCRIPT_STAMP_VERSION:$transcriptId:$sessionUpdatedAt:${sessionTitle.hashCode()}:${sessionDate.hashCode()}:" +
        "$wordCount:$textLen:${noteTitle.hashCode()}:${folderPath.hashCode()}:$personal"

    private const val LOCAL_SEARCH_REFRESH_TIMEOUT_MS = 300L
    private const val BRIDGE_REFRESH_TIMEOUT_MS = 800L

    val SCHOOL_KINDS: Set<String> = setOf(KIND_NOTE, KIND_TRANSCRIPT, KIND_ATTACHMENT)
    val EXPOSED_KINDS: Set<String> = setOf(
      KIND_NOTE,
      KIND_TRANSCRIPT,
      KIND_ATTACHMENT,
      KIND_PERSONAL_NOTE,
      KIND_PERSONAL_TRANSCRIPT,
      KIND_PERSONAL_ATTACHMENT,
    )

    /**
     * B5 · Le etichette dei tipi che Aria e «Cerca in Pampa» leggono accanto ai risultati, nella lingua del
     * telefono: italiano solo con il telefono in italiano, inglese altrimenti.
     */
    val DEFAULT_KIND_LABELS: Map<String, String>
      get() = kindLabels(english = !java.util.Locale.getDefault().language.equals("it", ignoreCase = true))

    fun kindLabels(english: Boolean): Map<String, String> {
      val note = if (english) "Notes" else "Note"
      val transcript = if (english) "Transcripts" else "Trascrizioni"
      val attachment = if (english) "Attachments" else "Allegati"
      return mapOf(
        KIND_NOTE to note,
        KIND_TRANSCRIPT to transcript,
        KIND_ATTACHMENT to attachment,
        KIND_PERSONAL_NOTE to note,
        KIND_PERSONAL_TRANSCRIPT to transcript,
        KIND_PERSONAL_ATTACHMENT to attachment,
      )
    }

    /**
     * B5 · Il link di un blocco di trascrizione: col minuto della sessione in cui il blocco comincia, quando
     * si sa (`pampanotes://session/<id>?at=<ms>`), altrimenti la sessione dall'inizio.
     */
    fun sessionLink(sessionId: String, startMs: Long?): String =
      if (startMs != null && startMs > 0L) "pampanotes://session/$sessionId?at=$startMs" else "pampanotes://session/$sessionId"

    /**
     * B5 · Dove comincia, nel tempo della sessione, ciascun blocco di [chunks] (pezzi consecutivi di [text]): il
     * segmento che contiene l'inizio del blocco. Il primo blocco e' l'inizio della sessione (null: nessun salto);
     * un blocco che non si ritrova fra i segmenti resta null. I segmenti si cercano nel testo in ordine, coi primi
     * caratteri: la grezza e' fatta dei loro testi.
     */
    internal fun chunkStartTimes(text: String, chunks: List<String>, segments: List<SegmentEntity>): List<Long?> {
      if (chunks.size <= 1 || segments.isEmpty()) return List(chunks.size) { null }
      val anchors = ArrayList<Pair<Int, Long>>(segments.size)
      var segCursor = 0
      for (segment in segments.sortedBy { it.sessionStartMs }) {
        val probe = segment.text.trim().take(48)
        if (probe.isEmpty()) continue
        val at = text.indexOf(probe, segCursor)
        if (at < 0) continue
        anchors.add(at to segment.sessionStartMs)
        segCursor = at + 1
      }
      if (anchors.isEmpty()) return List(chunks.size) { null }
      var chunkCursor = 0
      return chunks.mapIndexed { index, chunk ->
        val probe = chunk.trimStart().take(64)
        val offset = if (probe.isEmpty()) -1 else text.indexOf(probe, chunkCursor)
        if (offset >= 0) chunkCursor = offset + probe.length
        if (index == 0 || offset < 0) null
        else anchors.lastOrNull { it.first <= offset }?.second
      }
    }

    val Schema: FluidSearchSchema = FluidSearchSchema(
      name = "pampa_notes_search",
      version = 3,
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
  /** B5 · Per il minuto di ogni blocco di una trascrizione lunga; null: i blocchi aprono la sessione dall'inizio. */
  private val segments: SegmentDao? = null,
) : FluidSearchSource {

  override val id: String = "pampa-notes-room"

  private data class CursorEntry(val stamp: String, val chunks: Int)

  private sealed interface PendingEntity {
    val entityKey: String
    val stamp: String

    data class Note(
      val meta: NoteSearchMeta,
      val folderPath: String,
      val personal: Boolean,
      override val stamp: String,
    ) : PendingEntity {
      override val entityKey: String = "${PampaSearchEngine.PREFIX_NOTE}${meta.id}"
    }

    data class Transcript(
      val session: SessionEntity,
      val transcriptMeta: TranscriptSearchMeta,
      val noteMeta: NoteSearchMeta,
      val folderPath: String,
      val personal: Boolean,
      override val stamp: String,
    ) : PendingEntity {
      override val entityKey: String = "${PampaSearchEngine.PREFIX_TRANSCRIPT}${session.id}"
    }

    data class Attachment(
      val meta: SourceSearchMeta,
      val noteMeta: NoteSearchMeta,
      val folderPath: String,
      val personal: Boolean,
      override val stamp: String,
    ) : PendingEntity {
      override val entityKey: String = "${PampaSearchEngine.PREFIX_ATTACHMENT}${meta.id}"
    }
  }

  override suspend fun changes(cursor: String?, limit: Int): FluidSearchChanges = withContext(Dispatchers.IO) {
    val stepLimit = limit.coerceAtLeast(1)
    val previous = decodeCursor(cursor)

    val allFolders = folders.all()
    val personalIds = PersonalScope.folderIds(allFolders)
    val folderMetas = allFolders.associate { it.id to FolderSearchMeta(it.id, it.parentId, it.name) }
    val noteMetas = notes.searchMetas()
    val notesById = noteMetas.associateBy { it.id }
    val allSessions = sessions.all()
    val transcriptMetas = transcripts.searchMetas()
    val sourceMetas = sources.searchMetas()

    val currentEntities = LinkedHashMap<String, PendingEntity>(noteMetas.size + allSessions.size + sourceMetas.size)

    for (noteMeta in noteMetas) {
      val folderPath = PampaSearchEngine.buildFolderPathFromMetas(noteMeta.folderId, folderMetas)
      val personal = noteMeta.folderId in personalIds
      val stamp = noteStamp(noteMeta, folderPath, personal)
      val item = PendingEntity.Note(noteMeta, folderPath, personal, stamp)
      currentEntities[item.entityKey] = item
    }

    val transcriptsById = transcriptMetas.associateBy { it.id }
    val transcriptsBySession = transcriptMetas.groupBy { it.sessionId }
    for (session in allSessions) {
      val noteMeta = notesById[session.noteId] ?: continue
      val txMeta = activeTranscriptMetaOf(session, transcriptsById, transcriptsBySession) ?: continue
      if (txMeta.textLen <= 0) continue
      val folderPath = PampaSearchEngine.buildFolderPathFromMetas(noteMeta.folderId, folderMetas)
      val personal = noteMeta.folderId in personalIds
      val stamp = transcriptStamp(session, txMeta, noteMeta, folderPath, personal)
      val item = PendingEntity.Transcript(session, txMeta, noteMeta, folderPath, personal, stamp)
      currentEntities[item.entityKey] = item
    }

    for (sourceMeta in sourceMetas) {
      val noteMeta = notesById[sourceMeta.noteId] ?: continue
      val folderPath = PampaSearchEngine.buildFolderPathFromMetas(noteMeta.folderId, folderMetas)
      val personal = noteMeta.folderId in personalIds
      val stamp = sourceStamp(sourceMeta, noteMeta, folderPath, personal)
      val item = PendingEntity.Attachment(sourceMeta, noteMeta, folderPath, personal, stamp)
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
      noteDocuments(note, entity.folderPath, entity.personal)
    }
    is PendingEntity.Transcript -> {
      val transcript = transcripts.get(entity.transcriptMeta.id) ?: return emptyList()
      if (transcript.text.isBlank()) emptyList()
      else transcriptDocuments(entity.session, transcript, entity.noteMeta, entity.folderPath, entity.personal)
    }
    is PendingEntity.Attachment -> listOf(sourceDocument(entity.meta, entity.noteMeta, entity.folderPath, entity.personal))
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

  private fun noteStamp(meta: NoteSearchMeta, folderPath: String, personal: Boolean): String =
    "n:${meta.updatedAt}:${meta.pinned}:${meta.title.hashCode()}:${meta.bodyLen}:${folderPath.hashCode()}:$personal"

  private fun transcriptStamp(
    session: SessionEntity,
    transcript: TranscriptSearchMeta,
    note: NoteSearchMeta,
    folderPath: String,
    personal: Boolean,
  ): String = PampaSearchEngine.transcriptStampOf(
    transcriptId = transcript.id,
    sessionUpdatedAt = session.updatedAt,
    sessionTitle = session.title,
    sessionDate = session.date,
    wordCount = transcript.wordCount,
    textLen = transcript.textLen,
    noteTitle = note.title,
    folderPath = folderPath,
    personal = personal,
  )

  private fun sourceStamp(source: SourceSearchMeta, note: NoteSearchMeta, folderPath: String, personal: Boolean): String =
    "s:${source.importedAt}:${source.originalName.hashCode()}:${source.detail.orEmpty().hashCode()}:" +
      "${source.sizeBytes}:${note.title.hashCode()}:${folderPath.hashCode()}:$personal"

  private fun noteDocuments(note: NoteEntity, folderPath: String, personal: Boolean): List<FluidSearchDocument> {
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
        kind = if (personal) PampaSearchEngine.KIND_PERSONAL_NOTE else PampaSearchEngine.KIND_NOTE,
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

  private suspend fun transcriptDocuments(
    session: SessionEntity,
    transcript: TranscriptEntity,
    note: NoteSearchMeta,
    folderPath: String,
    personal: Boolean,
  ): List<FluidSearchDocument> {
    val entityKey = "${PampaSearchEngine.PREFIX_TRANSCRIPT}${session.id}"
    val heading = listOf(session.title.trim(), session.date.trim()).filter { it.isNotEmpty() }.joinToString(" · ")
      .ifEmpty { note.title }
    val contextLabel = listOf(folderPath, note.title).filter { it.isNotBlank() }.joinToString(" · ")
    val chunks = splitIntoParagraphChunks(transcript.text)
    // B5 · Solo le trascrizioni lunghe hanno piu' blocchi: per loro (e solo per loro) si leggono i segmenti, senza
    // le parole, e ogni blocco apre la registrazione al suo minuto. Un errore lascia i link di prima.
    val startTimes: List<Long?> = if (chunks.size > 1 && segments != null) {
      try {
        PampaSearchEngine.chunkStartTimes(transcript.text, chunks, segments.byTranscriptWithoutWords(transcript.id))
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        List(chunks.size) { null }
      }
    } else {
      List(chunks.size) { null }
    }
    return chunks.mapIndexed { index, chunk ->
      FluidSearchDocument(
        id = docIdFor(entityKey, index, chunks.size),
        fields = mapOf(
          "title" to heading,
          "folder" to contextLabel,
          "body" to chunk,
        ),
        kind = if (personal) PampaSearchEngine.KIND_PERSONAL_TRANSCRIPT else PampaSearchEngine.KIND_TRANSCRIPT,
        timestamp = session.updatedAt,
        boost = 1f,
        link = PampaSearchEngine.sessionLink(session.id, startTimes.getOrNull(index)),
        size = transcript.text.length.toLong(),
        attributes = mapOf(
          PampaSearchEngine.ATTR_NOTE_ID to setOf(session.noteId),
          PampaSearchEngine.ATTR_SESSION_ID to setOf(session.id),
          PampaSearchEngine.ATTR_TRANSCRIPT_ID to setOf(transcript.id),
        ),
      )
    }
  }

  private fun sourceDocument(source: SourceSearchMeta, note: NoteSearchMeta, folderPath: String, personal: Boolean): FluidSearchDocument {
    val detail = listOfNotNull(note.title.takeIf { it.isNotBlank() }, source.detail?.takeIf { it.isNotBlank() })
      .joinToString(" · ")
    return FluidSearchDocument(
      id = "${PampaSearchEngine.PREFIX_ATTACHMENT}${source.id}",
      fields = mapOf(
        "title" to source.originalName,
        "folder" to folderPath,
        "body" to detail,
      ),
      kind = if (personal) PampaSearchEngine.KIND_PERSONAL_ATTACHMENT else PampaSearchEngine.KIND_ATTACHMENT,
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
    const val CURSOR_HEADER = "v3"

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
