package dev.pampa.pampanotes.bridge

import dev.antigravity.fluidengine.ai.tools.AiTool
import dev.antigravity.fluidengine.ai.tools.AiToolCategory
import dev.antigravity.fluidengine.ai.tools.AiToolGroup
import dev.antigravity.fluidengine.ai.tools.Args.int
import dev.antigravity.fluidengine.ai.tools.Args.str
import dev.antigravity.fluidengine.ai.tools.Schema
import dev.antigravity.fluidengine.ai.tools.ToolOutcome
import dev.antigravity.fluidengine.ai.tools.ToolOutput
import dev.antigravity.fluidengine.ai.tools.ToolPagination
import dev.antigravity.fluidengine.ai.tools.ToolRegistry
import dev.antigravity.fluidengine.ai.tools.ToolResultDetails
import dev.antigravity.fluidengine.ai.tools.ToolText
import dev.antigravity.fluidengine.foundation.FluidLanguage
import dev.antigravity.fluidengine.search.FluidSearchBridge
import dev.pampa.pampanotes.core.db.FolderDao
import dev.pampa.pampanotes.core.db.NoteDao
import dev.pampa.pampanotes.core.db.SegmentDao
import dev.pampa.pampanotes.core.db.SegmentEntity
import dev.pampa.pampanotes.core.db.SessionDao
import dev.pampa.pampanotes.core.db.SourceDao
import dev.pampa.pampanotes.core.db.TranscriptDao
import dev.pampa.pampanotes.core.db.TranscriptKind
import dev.pampa.pampanotes.core.repo.PersonalScope
import dev.pampa.pampanotes.core.repo.RawTranscripts
import dev.pampa.pampanotes.core.transcription.Chapters
import dev.pampa.pampanotes.core.transcription.TranscriptParagraphs
import dev.pampa.pampanotes.core.transcription.VoiceNames
import dev.pampa.pampanotes.search.PampaSearchEngine
import dev.pampa.pampanotes.ui.aria.AriaTime
import dev.pampa.pampanotes.ui.share.PampaLinks
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Contesto di sola lettura passato ai tool di Pampa Notes esposti sul ponte firmato
 * (`AiToolHostProvider`). Non richiede alcuna `Activity` ne' UI.
 *
 * Wave C · [segments] (facoltativo, in coda per non cambiare chi costruisce il contesto a nome) da' i tempi della
 * grezza a `leggi_trascrizione`: `[mm:ss]`, link `?at=` e capitoli. Senza, la trascrizione esce come testo, come prima.
 */
data class NotesToolContext(
  val language: String,
  val folders: FolderDao,
  val notes: NoteDao,
  val sessions: SessionDao,
  val transcripts: TranscriptDao,
  val sources: SourceDao,
  val segments: SegmentDao? = null,
)

/**
 * Wave C · Le parole dei tool del ponte, in italiano e in inglese: le risposte e gli errori seguono la lingua della
 * domanda (`RemoteCall.language`), le descrizioni del catalogo la lingua del telefono ([FluidLanguage.current]). I nomi
 * dei tool e dei parametri restano quelli di sempre (`elenca_materie`, `leggi_nota`, `da_carattere`…): sono chiavi.
 * F9.11: qui si parla di Aria come assistente, mai di PampAI.
 */
internal data class NotesToolWords(
  val categoryHint: String,
  val routerHint: String,
  val groupHint: String,
  val locked: String,
  val notReadyProcess: String,
  val notStarted: String,
  val noFolders: String,
  val noNotes: String,
  val noteNotFound: String,
  val sessionNotFound: String,
  val noTranscript: String,
  val needNote: String,
  val needSession: String,
  val kindLabel: String,
  val subject: String,
  val recordings: String,
  val notesCount: String,
  val updated: String,
  val sessions: String,
  val attachments: String,
  val title: String,
  val id: String,
  val folder: String,
  val address: String,
  val audioSessions: String,
  val transcribed: String,
  val notTranscribed: String,
  val session: String,
  val attachmentsHeader: String,
  val notesHeader: String,
  val emptyNotes: String,
  val endOfNotes: String,
  val continueNote: String,
  val note: String,
  val words: String,
  val charRange: String,
  val endOfTranscript: String,
  val continueTranscript: String,
  val chaptersHeader: String,
  val chapter: String,
  val moreChapters: String,
  val timedHint: String,
  val refinedHint: String,
  val silence: String,
  val voice: String,
  val descListFolders: String,
  val descListRecent: String,
  val paramSubject: String,
  val paramLimit: String,
  val descReadNote: String,
  val paramNoteId: String,
  val paramTitle: String,
  val paramFromChar: String,
  val descReadTranscript: String,
  val paramSessionId: String,
  val paramNoteForTranscript: String,
  val paramFromCharTranscript: String,
) {
  /** «da 0 a 4000 di 12000» con i numeri giusti. */
  fun range(from: Int, to: Int, total: Int): String = charRange.format(Locale.ROOT, from, to, total)

  companion object {
    val Italian = NotesToolWords(
      categoryHint = "materie, note di studio, trascrizioni di lezioni e allegati dell'utente",
      routerHint = "materie, note di studio, appunti Markdown, trascrizioni di lezioni e allegati dell'utente",
      groupHint = "elenca materie e note recenti, legge il contenuto di una nota o di una trascrizione",
      locked = "Pampa Notes è bloccata.",
      notReadyProcess = "Pampa Notes non è pronta in questo processo",
      notStarted = "Pampa Notes non è ancora avviata",
      noFolders = "Nessuna materia o cartella presente.",
      noNotes = "Nessuna nota trovata.",
      noteNotFound = "Nota non trovata.",
      sessionNotFound = "Sessione non trovata.",
      noTranscript = "Nessuna trascrizione disponibile per questa sessione.",
      needNote = "Indica nota_id oppure titolo.",
      needSession = "Indica sessione_id oppure nota_id.",
      kindLabel = "tipo",
      subject = "materia",
      recordings = "registrazioni",
      notesCount = "note",
      updated = "aggiornata",
      sessions = "sessioni",
      attachments = "allegati",
      title = "Titolo",
      id = "ID",
      folder = "Materia",
      address = "Indirizzo",
      audioSessions = "Sessioni audio:",
      transcribed = "trascritta",
      notTranscribed = "senza trascrizione",
      session = "Sessione",
      attachmentsHeader = "Allegati:",
      notesHeader = "Appunti",
      emptyNotes = "(nessun testo negli appunti)",
      endOfNotes = "Fine degli appunti raggiunta (lunghezza totale: %d caratteri).",
      continueNote = "Per continuare chiama leggi_nota con nota_id=%s e da_carattere=%d.",
      note = "Nota",
      words = "Parole",
      charRange = "caratteri %d..%d di %d",
      endOfTranscript = "Fine della trascrizione raggiunta (lunghezza totale: %d caratteri).",
      continueTranscript = "Per continuare chiama leggi_trascrizione con sessione_id=%s e da_carattere=%d.",
      chaptersHeader = "Capitoli:",
      chapter = "Capitolo",
      moreChapters = "… altri %d capitoli",
      timedHint = "Ogni paragrafo comincia col minuto [mm:ss] e finisce col link per riascoltarlo da li'.",
      refinedHint = "Versione ripulita senza tempi: i capitoli e i link vengono dalla grezza.",
      silence = "silenzio",
      voice = "Voce %d",
      descListFolders = "Elenca tutte le materie e le cartelle di Pampa Notes con il numero di note.",
      descListRecent = "Elenca le note piu' recenti di Pampa Notes, opzionalmente filtrate per nome materia o cartella.",
      paramSubject = "Nome o parte del nome della materia/cartella (opzionale).",
      paramLimit = "Numero massimo di note da restituire (1..30, predefinito 10).",
      descReadNote = "Legge titolo, materia, appunti, elenco allegati e sessioni audio di una nota tramite nota_id o titolo. Gli appunti lunghi arrivano a pagine: usa da_carattere col valore prossimo_da_carattere della risposta.",
      paramNoteId = "Identificativo esatto della nota (preferito).",
      paramTitle = "Titolo o parte del titolo della nota se nota_id non e' noto.",
      paramFromChar = "Da quale carattere degli appunti leggere (>= 0, predefinito 0): per le pagine successive di note lunghe.",
      descReadTranscript = "Legge la trascrizione attiva di una sessione (da sessione_id o nota_id): ogni paragrafo col minuto [mm:ss] e il link pampanotes://session/<id>?at=<ms>, piu' l'indice dei capitoli quando ci sono. Paginazione con da_carattere.",
      paramSessionId = "Identificativo della sessione audio.",
      paramNoteForTranscript = "Identificativo della nota (usa la sessione piu' recente con trascrizione se sessione_id manca).",
      paramFromCharTranscript = "Offset iniziale in caratteri per leggere parti successive di trascrizioni lunghe (predefinito 0).",
    )

    val English = NotesToolWords(
      categoryHint = "the user's subjects, study notes, lecture transcripts and attachments",
      routerHint = "the user's subjects, study notes, Markdown notes, lecture transcripts and attachments",
      groupHint = "lists subjects and recent notes, reads a note or a transcript",
      locked = "Pampa Notes is locked.",
      notReadyProcess = "Pampa Notes is not ready in this process",
      notStarted = "Pampa Notes has not started yet",
      noFolders = "No folders or subjects yet.",
      noNotes = "No matching notes found.",
      noteNotFound = "Note not found.",
      sessionNotFound = "Session not found.",
      noTranscript = "No transcript available for this session.",
      needNote = "Provide nota_id or titolo.",
      needSession = "Provide sessione_id or nota_id.",
      kindLabel = "type",
      subject = "subject",
      recordings = "recordings",
      notesCount = "notes",
      updated = "updated",
      sessions = "sessions",
      attachments = "attachments",
      title = "Title",
      id = "ID",
      folder = "Subject",
      address = "Address",
      audioSessions = "Audio sessions:",
      transcribed = "transcribed",
      notTranscribed = "no transcript",
      session = "Session",
      attachmentsHeader = "Attachments:",
      notesHeader = "Notes",
      emptyNotes = "(no text in the notes)",
      endOfNotes = "End of the notes reached (total length: %d characters).",
      continueNote = "To continue, call leggi_nota with nota_id=%s and da_carattere=%d.",
      note = "Note",
      words = "Words",
      charRange = "characters %d..%d of %d",
      endOfTranscript = "End of the transcript reached (total length: %d characters).",
      continueTranscript = "To continue, call leggi_trascrizione with sessione_id=%s and da_carattere=%d.",
      chaptersHeader = "Chapters:",
      chapter = "Chapter",
      moreChapters = "… %d more chapters",
      timedHint = "Each paragraph starts with its [mm:ss] time and ends with the link to replay it from there.",
      refinedHint = "Cleaned-up version without times: chapters and links come from the raw transcript.",
      silence = "silence",
      voice = "Voice %d",
      descListFolders = "Lists every subject and folder in Pampa Notes with its number of notes.",
      descListRecent = "Lists the most recent notes in Pampa Notes, optionally filtered by subject or folder name.",
      paramSubject = "Name or part of the name of the subject/folder (optional).",
      paramLimit = "Maximum number of notes to return (1..30, default 10).",
      descReadNote = "Reads the title, subject, notes text, attachments and audio sessions of a note by nota_id or titolo. Long notes come in pages: pass da_carattere with the prossimo_da_carattere value of the answer.",
      paramNoteId = "Exact note identifier (preferred).",
      paramTitle = "Title or part of the title of the note when nota_id is unknown.",
      paramFromChar = "Character of the notes to start from (>= 0, default 0): for the next pages of long notes.",
      descReadTranscript = "Reads the active transcript of a session (by sessione_id or nota_id): every paragraph with its [mm:ss] time and the pampanotes://session/<id>?at=<ms> link, plus the chapter index when there is one. Paginate with da_carattere.",
      paramSessionId = "Audio session identifier.",
      paramNoteForTranscript = "Note identifier (uses the latest transcribed session when sessione_id is missing).",
      paramFromCharTranscript = "Starting character offset to read later parts of long transcripts (default 0).",
    )

    fun of(language: String?): NotesToolWords =
      if (language?.lowercase(Locale.ROOT)?.startsWith("it") == true) Italian else English

    /** Le parole del catalogo: la lingua del telefono. */
    fun catalog(): NotesToolWords = FluidLanguage.current.pick(Italian, English)
  }
}

object NotesToolCategory : AiToolCategory {
  override val id: String = "notes"
  override val label: String = "Pampa Notes"
  override val hint: String get() = NotesToolWords.catalog().categoryHint
}

enum class NotesToolGroup(
  override val id: String,
  override val statusKey: String,
  override val loadsWithCategory: Boolean = true,
) : AiToolGroup {
  READ(
    id = "read",
    statusKey = "notes_read",
    loadsWithCategory = true,
  );

  override val hint: String get() = NotesToolWords.catalog().groupHint
  override val category: AiToolCategory get() = NotesToolCategory
  override val toolTimeoutMillis: Long? get() = 15_000L
}

/**
 * Wave C · La pagina di un testo lungo: da dove a dove, quanto in tutto, e da dove ripartire. Pura, provata in JVM.
 *
 * Il taglio cade a fine riga o fra due parole nell'ultimo 30% della pagina (mai a meta' parola quando si puo'), e mai fra
 * le due meta' di un carattere fuori dal piano base; ogni pagina avanza di almeno un carattere.
 */
object ToolPaging {
  data class Page(val from: Int, val to: Int, val total: Int) {
    val truncated: Boolean get() = to < total
    val next: Int? get() = if (truncated) to else null
  }

  fun page(text: String, requestedFrom: Int, size: Int): Page {
    val total = text.length
    val from = requestedFrom.coerceIn(0, total)
    return Page(from, end(text, from, size), total)
  }

  fun end(text: String, from: Int, size: Int): Int {
    val total = text.length
    if (from >= total) return total
    val hard = (from + size.coerceAtLeast(1)).coerceAtMost(total)
    if (hard >= total) return total
    val floor = from + (size * 7 / 10)
    val newline = text.lastIndexOf('\n', hard - 1)
    val space = text.lastIndexOf(' ', hard - 1)
    var cut = when {
      newline >= floor -> newline + 1
      space >= floor -> space + 1
      else -> hard
    }
    if (cut > from + 1 && Character.isHighSurrogate(text[cut - 1])) cut -= 1
    return cut.coerceAtLeast(from + 1)
  }

  /** I metadati della pagina nel risultato tipizzato: le chiavi sono quelle che Aria rimanda (`da_carattere`). */
  fun data(page: Page, extra: JsonObjectBuilder.() -> Unit = {}): JsonObject = buildJsonObject {
    put("da_carattere", page.from)
    put("caratteri_totali", page.total)
    put("troncato", page.truncated)
    val next = page.next
    if (next != null) put("prossimo_da_carattere", next) else put("prossimo_da_carattere", JsonNull)
    extra()
  }

  fun pagination(page: Page): ToolPagination =
    ToolPagination(nextCursor = page.next?.toString(), hasMore = page.truncated, total = page.total.toLong())

  /** La riga leggibile della pagina, con le stesse chiavi del risultato tipizzato. */
  fun line(page: Page): String =
    "da_carattere=${page.from} · caratteri_totali=${page.total} · troncato=${page.truncated}" +
      (page.next?.let { " · prossimo_da_carattere=$it" } ?: "")
}

/**
 * Wave C · La trascrizione come la legge Aria: un paragrafo per riga, col minuto `[mm:ss]` (`[h:mm:ss]` oltre l'ora) e il
 * link per riascoltarlo (`pampanotes://session/<id>?at=<ms>`), le voci se separate, i silenzi lunghi come riga a se'.
 * Le regole dei paragrafi sono quelle dell'export (`TranscriptParagraphs.split`, 8 frasi al piu'). Pura.
 */
object TimedTranscript {

  /** I segmenti con tempi veri: una grezza senza tempi (o con un segmento senza durata) resta testo semplice. */
  fun timed(segments: List<SegmentEntity>): Boolean = segments.isNotEmpty() && segments.all { it.partEndMs > it.partStartMs }

  internal fun render(sessionId: String, segments: List<SegmentEntity>, voiceNames: Map<String, String>, words: NotesToolWords): String {
    val paragraphs = TranscriptParagraphs.split(segments, TranscriptParagraphs.MAX_SEGMENTS_IN_DOCUMENT)
    return buildString {
      for (paragraph in paragraphs) {
        paragraph.silenceBeforeMs?.let { silence ->
          append("[— ").append(TranscriptParagraphs.silenceDuration(silence)).append(' ').append(words.silence).append(" —]\n")
        }
        append(AriaTime.bracket(paragraph.startMs)).append(' ')
        VoiceNames.display(voiceNames, paragraph.voiceKey, paragraph.voice) { n -> words.voice.format(Locale.ROOT, n) }
          ?.let { append(it).append(": ") }
        append(paragraph.text.trim())
        append(" — ").append(PampaLinks.session(sessionId, paragraph.startMs)).append('\n')
      }
    }.trimEnd()
  }

  /** Le righe dei capitoli: numero, tratto, prime parole e link; al piu' [max], poi «altri N». */
  internal fun chapterLines(sessionId: String, chapters: List<Chapters.Chapter>, words: NotesToolWords, max: Int = MAX_CHAPTER_LINES): List<String> {
    if (chapters.isEmpty()) return emptyList()
    val shown = chapters.take(max).map { chapter ->
      val quote = chapter.quote.takeIf { it.isNotBlank() }?.let { " · “${it.take(QUOTE_CHARS)}”" }.orEmpty()
      "- ${words.chapter} ${chapter.number} · ${AriaTime.bracket(chapter.startMs)}–${AriaTime.stamp(chapter.endMs)}$quote · " +
        PampaLinks.session(sessionId, chapter.startMs)
    }
    val rest = chapters.size - shown.size
    return if (rest > 0) shown + words.moreChapters.format(Locale.ROOT, rest) else shown
  }

  const val MAX_CHAPTER_LINES = 20
  private const val QUOTE_CHARS = 60
}

/**
 * Catalogo di sola lettura esposto da Pampa Notes ad Aria (PampAI) e a «Cerca in Pampa».
 *
 * Tutti i tool sono puramente di lettura (`isAction = false`, `needsConfirmation = false`). Con Registrazioni bloccata
 * le note, le cartelle e le sessioni personali non esistono per il ponte (`PersonalScope`), riletto dopo ogni lettura.
 */
object NotesBridgeTools {

  fun buildRegistry(
    searchEngine: PampaSearchEngine,
    locked: () -> Boolean = { false },
    recordingsLocked: () -> Boolean = { false },
  ): ToolRegistry<NotesToolContext> {
    val searchTool: AiTool<NotesToolContext> = searchEngine.searchTool(
      locked = locked,
      recordingsLocked = recordingsLocked,
    )
    return ToolRegistry(
      tools = readTools(locked = locked, recordingsLocked = recordingsLocked) + searchTool,
      groups = listOf(NotesToolGroup.READ, FluidSearchBridge.Group),
    )
  }

  internal fun readTools(
    locked: () -> Boolean = { false },
    recordingsLocked: () -> Boolean = { false },
  ): List<AiTool<NotesToolContext>> = listOf(
    listFoldersTool(locked, recordingsLocked),
    listRecentNotesTool(locked, recordingsLocked),
    readNoteTool(locked, recordingsLocked),
    readTranscriptTool(locked, recordingsLocked),
  )

  /** Quanti caratteri di appunti per pagina di `leggi_nota`. */
  const val NOTE_PAGE_CHARS = 4_000

  /** Quanti caratteri di trascrizione per pagina di `leggi_trascrizione`. */
  const val TRANSCRIPT_PAGE_CHARS = 5_000

  /** La prima pagina con l'indice dei capitoli lascia loro un po' di posto. */
  const val TRANSCRIPT_FIRST_PAGE_WITH_CHAPTERS = 3_200

  private fun words(language: String): NotesToolWords = NotesToolWords.of(language)

  private fun lockedError(language: String): ToolOutput = ToolOutput.error(words(language).locked)

  private fun listFoldersTool(
    locked: () -> Boolean,
    recordingsLocked: () -> Boolean,
  ): AiTool<NotesToolContext> = object : AiTool<NotesToolContext> {
    override val name = "elenca_materie"
    override val group = NotesToolGroup.READ
    override val description: String get() = NotesToolWords.catalog().descListFolders
    override val parameters = Schema.obj(emptyMap())

    override suspend fun run(args: JsonObject, ctx: NotesToolContext): ToolOutput {
      val w = words(ctx.language)
      if (locked()) return lockedError(ctx.language)
      val hidePersonal = recordingsLocked()
      val allFolders = ctx.folders.all()
      val personalIds = if (hidePersonal) PersonalScope.folderIds(allFolders) else emptySet()
      val visibleFolders = if (hidePersonal) allFolders.filterNot { it.id in personalIds } else allFolders
      if (locked() || (!hidePersonal && recordingsLocked())) {
        if (locked()) return lockedError(ctx.language)
        return run(args, ctx)
      }
      if (visibleFolders.isEmpty()) return ToolOutput(w.noFolders)
      val byId = allFolders.associateBy { it.id }
      val noteCounts = ctx.notes.all().groupingBy { it.folderId }.eachCount()
      val sorted = visibleFolders.sortedBy { PampaSearchEngine.buildFolderPath(it.id, byId).lowercase(Locale.ROOT) }
      if (locked()) return lockedError(ctx.language)
      if (!hidePersonal && recordingsLocked()) return run(args, ctx)
      return ToolText.output {
        for (folder in sorted) {
          val path = PampaSearchEngine.buildFolderPath(folder.id, byId)
          val count = noteCounts[folder.id] ?: 0
          val kind = if (folder.isPersonal) w.recordings else w.subject
          line("- $path [id=${folder.id}, ${w.kindLabel}=$kind, ${w.notesCount}=$count]")
        }
      }
    }
  }

  private fun listRecentNotesTool(
    locked: () -> Boolean,
    recordingsLocked: () -> Boolean,
  ): AiTool<NotesToolContext> = object : AiTool<NotesToolContext> {
    override val name = "elenca_note_recenti"
    override val group = NotesToolGroup.READ
    override val description: String get() = NotesToolWords.catalog().descListRecent
    override val parameters: JsonObject
      get() = NotesToolWords.catalog().let { w ->
        Schema.obj(
          properties = mapOf(
            "materia" to Schema.str(w.paramSubject),
            "limite" to Schema.int(w.paramLimit, minimum = 1, maximum = 30),
          ),
        )
      }

    override suspend fun run(args: JsonObject, ctx: NotesToolContext): ToolOutput {
      val w = words(ctx.language)
      if (locked()) return lockedError(ctx.language)
      val hidePersonal = recordingsLocked()
      val filter = args.str("materia")?.trim()?.lowercase(Locale.ROOT).orEmpty()
      val limit = (args.int("limite") ?: 10).coerceIn(1, 30)
      val allFolders = ctx.folders.all()
      val personalIds = if (hidePersonal) PersonalScope.folderIds(allFolders) else emptySet()
      val foldersById = allFolders.associateBy { it.id }
      val allNotes = ctx.notes.all().let { list ->
        if (hidePersonal) list.filterNot { it.folderId in personalIds } else list
      }
      val filtered = if (filter.isEmpty()) {
        allNotes
      } else {
        allNotes.filter { note ->
          val path = PampaSearchEngine.buildFolderPath(note.folderId, foldersById).lowercase(Locale.ROOT)
          path.contains(filter)
        }
      }.take(limit)

      if (locked() || (!hidePersonal && recordingsLocked())) {
        if (locked()) return lockedError(ctx.language)
        return run(args, ctx)
      }
      if (filtered.isEmpty()) return ToolOutput(w.noNotes)
      val sessionsByNote = ctx.sessions.all().groupBy { it.noteId }
      val sourcesByNote = ctx.sources.all().filter { it.derivedFromId == null }.groupBy { it.noteId }
      if (locked()) return lockedError(ctx.language)
      if (!hidePersonal && recordingsLocked()) return run(args, ctx)
      return ToolText.output {
        for (note in filtered) {
          val path = PampaSearchEngine.buildFolderPath(note.folderId, foldersById)
          val sessCount = sessionsByNote[note.id]?.size ?: 0
          val srcCount = sourcesByNote[note.id]?.size ?: 0
          val updated = formatDate(note.updatedAt)
          line("- ${note.title} [id=${note.id}] · $path · ${w.updated}=$updated · ${w.sessions}=$sessCount · ${w.attachments}=$srcCount")
        }
      }
    }
  }

  private fun readNoteTool(
    locked: () -> Boolean,
    recordingsLocked: () -> Boolean,
  ): AiTool<NotesToolContext> = object : AiTool<NotesToolContext> {
    override val name = "leggi_nota"
    override val group = NotesToolGroup.READ
    override val description: String get() = NotesToolWords.catalog().descReadNote
    override val parameters: JsonObject
      get() = NotesToolWords.catalog().let { w ->
        Schema.obj(
          properties = mapOf(
            "nota_id" to Schema.str(w.paramNoteId),
            "titolo" to Schema.str(w.paramTitle),
            "da_carattere" to Schema.int(w.paramFromChar, minimum = 0),
          ),
        )
      }

    override suspend fun run(args: JsonObject, ctx: NotesToolContext): ToolOutput {
      val w = words(ctx.language)
      if (locked()) return lockedError(ctx.language)
      val id = args.str("nota_id")?.trim().orEmpty()
      val titleQuery = args.str("titolo")?.trim().orEmpty()
      val requestedFrom = (args.int("da_carattere") ?: 0).coerceAtLeast(0)
      if (id.isEmpty() && titleQuery.isEmpty()) return ToolOutput.error(w.needNote)
      val allFolders = ctx.folders.all()
      val personalIds = PersonalScope.folderIds(allFolders)
      val hidePersonal = recordingsLocked()
      val note = if (id.isNotEmpty()) {
        ctx.notes.get(id)?.takeUnless { hidePersonal && it.folderId in personalIds }
      } else {
        ctx.notes.byExactTitle(titleQuery).firstOrNull { !hidePersonal || it.folderId !in personalIds }
          ?: ctx.notes.byTitle(titleQuery, 20).firstOrNull { !hidePersonal || it.folderId !in personalIds }
      } ?: return ToolOutput.error(w.noteNotFound)

      val foldersById = allFolders.associateBy { it.id }
      val path = PampaSearchEngine.buildFolderPath(note.folderId, foldersById)
      val sessions = ctx.sessions.plainByNote(note.id)
      val sources = ctx.sources.byNote(note.id).filter { it.derivedFromId == null }
      if (locked()) return lockedError(ctx.language)
      if (recordingsLocked() && note.folderId in personalIds) return ToolOutput.error(w.noteNotFound)

      val page = ToolPaging.page(note.body, requestedFrom, NOTE_PAGE_CHARS)
      val sessionLines = if (page.from == 0) {
        sessions.take(MAX_LISTED).map { s ->
          val label = listOf(s.title, s.date).filter { it.isNotBlank() }.joinToString(" · ").ifEmpty { "${w.session} ${s.position + 1}" }
          val hasTx = if (s.activeTranscriptId != null) w.transcribed else w.notTranscribed
          "- $label [sessione_id=${s.id}, $hasTx]"
        }
      } else {
        emptyList()
      }
      val sourceLines = if (page.from == 0) {
        sources.take(15).map { src -> "- ${src.originalName} (${src.kind.name})" }
      } else {
        emptyList()
      }
      val bodySlice = if (note.body.isNotBlank() && page.from < page.total) note.body.substring(page.from, page.to) else ""
      // Dimensiona maxChars in modo dinamico su intestazione + fetta + footer: evita troncamenti silenziosi
      // che desincronizzerebbero il corpo emesso da `prossimo_da_carattere`.
      val dynamicBudget = NOTE_HEADER_CHARS +
        sessionLines.sumOf { it.length + 1 } +
        sourceLines.sumOf { it.length + 1 } +
        bodySlice.length +
        512
      val text = ToolText.build(maxChars = maxOf(NOTE_PAGE_CHARS + NOTE_HEADER_CHARS, dynamicBudget)) {
        line(w.title, note.title)
        line(w.id, note.id)
        if (path.isNotBlank()) line(w.folder, path)
        line(w.updated.replaceFirstChar { it.titlecase(Locale.ROOT) }, formatDate(note.updatedAt))
        line(w.address, PampaLinks.note(note.id))
        if (sessionLines.isNotEmpty()) {
          blank()
          line(w.audioSessions)
          sessionLines.forEach { line(it) }
        }
        if (sourceLines.isNotEmpty()) {
          blank()
          line(w.attachmentsHeader)
          sourceLines.forEach { line(it) }
        }
        blank()
        when {
          note.body.isBlank() -> {
            line("${w.notesHeader}:")
            line(w.emptyNotes)
          }
          page.from >= page.total -> line(w.endOfNotes.format(Locale.ROOT, page.total))
          else -> {
            line("${w.notesHeader} (${w.range(page.from, page.to, page.total)}):")
            line(bodySlice)
          }
        }
        blank()
        line(ToolPaging.line(page))
        page.next?.let { line(w.continueNote.format(Locale.ROOT, note.id, it)) }
      }
      return ToolOutput(
        text = text,
        result = ToolResultDetails(
          outcome = ToolOutcome.COMPLETED,
          data = ToolPaging.data(page) {
            put("nota_id", note.id)
            put("indirizzo", PampaLinks.note(note.id))
          },
          pagination = ToolPaging.pagination(page),
        ),
      )
    }
  }

  private fun readTranscriptTool(
    locked: () -> Boolean,
    recordingsLocked: () -> Boolean,
  ): AiTool<NotesToolContext> = object : AiTool<NotesToolContext> {
    override val name = "leggi_trascrizione"
    override val group = NotesToolGroup.READ
    override val description: String get() = NotesToolWords.catalog().descReadTranscript
    override val parameters: JsonObject
      get() = NotesToolWords.catalog().let { w ->
        Schema.obj(
          properties = mapOf(
            "sessione_id" to Schema.str(w.paramSessionId),
            "nota_id" to Schema.str(w.paramNoteForTranscript),
            "da_carattere" to Schema.int(w.paramFromCharTranscript, minimum = 0),
          ),
        )
      }

    override suspend fun run(args: JsonObject, ctx: NotesToolContext): ToolOutput {
      val w = words(ctx.language)
      if (locked()) return lockedError(ctx.language)
      val sessionId = args.str("sessione_id")?.trim().orEmpty()
      val noteId = args.str("nota_id")?.trim().orEmpty()
      val requestedFrom = (args.int("da_carattere") ?: 0).coerceAtLeast(0)
      if (sessionId.isEmpty() && noteId.isEmpty()) return ToolOutput.error(w.needSession)

      val session = when {
        sessionId.isNotEmpty() -> ctx.sessions.get(sessionId)
        else -> ctx.sessions.plainByNote(noteId).lastOrNull { it.activeTranscriptId != null }
          ?: ctx.sessions.plainByNote(noteId).lastOrNull()
      } ?: return ToolOutput.error(w.sessionNotFound)

      val note = ctx.notes.get(session.noteId)
      val personalIds = PersonalScope.folderIds(ctx.folders.all())
      // Fail-closed: con Registrazioni bloccata una sessione senza nota madre risolta non viene esposta.
      if (recordingsLocked() && (note == null || note.folderId in personalIds)) return ToolOutput.error(w.sessionNotFound)

      val allForSession = ctx.transcripts.bySession(session.id)
      val transcript = session.activeTranscriptId?.let { activeId -> allForSession.firstOrNull { it.id == activeId } }
        ?: allForSession.lastOrNull { it.kind == TranscriptKind.RAW }
        ?: allForSession.lastOrNull()
        ?: return ToolOutput.error(w.noTranscript)

      // I tempi vengono sempre dalla grezza della versione scelta (o dal genitore di una ripulita), come a schermo.
      val raw = if (transcript.kind == TranscriptKind.RAW) transcript else RawTranscripts.forSelection(allForSession, transcript.id)
      val segments = raw?.let { ctx.segments?.byTranscriptWithoutWords(it.id) }.orEmpty()
      val timed = TimedTranscript.timed(segments)
      val chapters = if (timed) Chapters.index(segments) else emptyList()

      if (locked()) return lockedError(ctx.language)
      if (recordingsLocked() && (note == null || note.folderId in personalIds)) return ToolOutput.error(w.sessionNotFound)

      val showTimes = timed && transcript.kind == TranscriptKind.RAW
      val document = if (showTimes) {
        TimedTranscript.render(session.id, segments, VoiceNames.decode(session.voiceNames), w)
      } else {
        transcript.text
      }
      val chapterLines = if (requestedFrom == 0) TimedTranscript.chapterLines(session.id, chapters, w) else emptyList()
      val pageSize = if (chapterLines.isNotEmpty()) TRANSCRIPT_FIRST_PAGE_WITH_CHAPTERS else TRANSCRIPT_PAGE_CHARS
      val page = ToolPaging.page(document, requestedFrom, pageSize)
      if (page.from >= page.total) {
        return ToolOutput(
          text = w.endOfTranscript.format(Locale.ROOT, page.total),
          result = ToolResultDetails(
            outcome = ToolOutcome.COMPLETED,
            data = ToolPaging.data(page) {
              put("sessione_id", session.id)
              put("indirizzo", PampaLinks.session(session.id))
              put("con_tempi", showTimes)
              put("capitoli", chapters.size)
            },
            pagination = ToolPaging.pagination(page),
          ),
        )
      }

      val text = ToolText.build(maxChars = pageSize + TRANSCRIPT_HEADER_CHARS + chapterLines.sumOf { it.length + 1 }) {
        note?.let { line(w.note, it.title) }
        val label = listOf(session.title, session.date).filter { it.isNotBlank() }.joinToString(" · ")
        if (label.isNotBlank()) line(w.session, label)
        line(w.words, transcript.wordCount)
        line(w.address, PampaLinks.session(session.id))
        if (chapterLines.isNotEmpty()) {
          blank()
          line(w.chaptersHeader)
          chapterLines.forEach { line(it) }
        }
        blank()
        if (showTimes) line(w.timedHint) else if (chapterLines.isNotEmpty()) line(w.refinedHint)
        line(w.range(page.from, page.to, page.total).replaceFirstChar { it.titlecase(Locale.ROOT) })
        blank()
        line(document.substring(page.from, page.to))
        blank()
        line(ToolPaging.line(page))
        page.next?.let { line(w.continueTranscript.format(Locale.ROOT, session.id, it)) }
      }
      return ToolOutput(
        text = text,
        result = ToolResultDetails(
          outcome = ToolOutcome.COMPLETED,
          data = ToolPaging.data(page) {
            put("sessione_id", session.id)
            put("indirizzo", PampaLinks.session(session.id))
            put("con_tempi", showTimes)
            put("capitoli", chapters.size)
          },
          pagination = ToolPaging.pagination(page),
        ),
      )
    }
  }

  /** Quanto spazio lasciano titolo, sessioni e allegati sopra gli appunti di `leggi_nota`. */
  private const val NOTE_HEADER_CHARS = 2_800

  /** Quanto spazio lasciano nota, sessione e righe di servizio sopra la trascrizione. */
  private const val TRANSCRIPT_HEADER_CHARS = 900

  /** Quante sessioni elenca `leggi_nota`. */
  private const val MAX_LISTED = 20

  private fun formatDate(epochMs: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(Date(epochMs))
}
