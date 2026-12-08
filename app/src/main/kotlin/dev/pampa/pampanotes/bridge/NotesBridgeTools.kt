package dev.pampa.pampanotes.bridge

import dev.antigravity.fluidengine.ai.tools.AiTool
import dev.antigravity.fluidengine.ai.tools.AiToolCategory
import dev.antigravity.fluidengine.ai.tools.AiToolGroup
import dev.antigravity.fluidengine.ai.tools.Args.int
import dev.antigravity.fluidengine.ai.tools.Args.str
import dev.antigravity.fluidengine.ai.tools.Schema
import dev.antigravity.fluidengine.ai.tools.ToolOutput
import dev.antigravity.fluidengine.ai.tools.ToolRegistry
import dev.antigravity.fluidengine.ai.tools.ToolText
import dev.antigravity.fluidengine.search.FluidSearchBridge
import dev.pampa.pampanotes.core.db.FolderDao
import dev.pampa.pampanotes.core.db.NoteDao
import dev.pampa.pampanotes.core.db.SessionDao
import dev.pampa.pampanotes.core.db.SourceDao
import dev.pampa.pampanotes.core.db.TranscriptDao
import dev.pampa.pampanotes.core.db.TranscriptKind
import dev.pampa.pampanotes.core.repo.PersonalScope
import dev.pampa.pampanotes.search.PampaSearchEngine
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.serialization.json.JsonObject

/**
 * Contesto di sola lettura passato ai tool di Pampa Notes esposti sul ponte firmato
 * (`AiToolHostProvider`). Non richiede alcuna `Activity` ne' UI.
 */
data class NotesToolContext(
  val language: String,
  val folders: FolderDao,
  val notes: NoteDao,
  val sessions: SessionDao,
  val transcripts: TranscriptDao,
  val sources: SourceDao,
)

object NotesToolCategory : AiToolCategory {
  override val id: String = "notes"
  override val label: String = "Pampa Notes"
  override val hint: String = "materie, note di studio, trascrizioni di lezioni e allegati dell'utente"
}

enum class NotesToolGroup(
  override val id: String,
  override val statusKey: String,
  override val hint: String,
  override val loadsWithCategory: Boolean = true,
) : AiToolGroup {
  READ(
    id = "read",
    statusKey = "notes_read",
    hint = "elenca materie e note recenti, legge il contenuto di una nota o di una trascrizione",
    loadsWithCategory = true,
  );

  override val category: AiToolCategory get() = NotesToolCategory
  override val toolTimeoutMillis: Long? get() = 15_000L
}

/**
 * Catalogo di sola lettura esposto da Pampa Notes ad Aria (PampAI) e a «Cerca in Pampa».
 *
 * Tutti i tool sono puramente di lettura (`isAction = false`, `needsConfirmation = false`).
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

  private fun lockedError(language: String): ToolOutput =
    ToolOutput.error(if (isEnglish(language)) "Pampa Notes is locked." else "Pampa Notes è bloccata.")

  private fun listFoldersTool(
    locked: () -> Boolean,
    recordingsLocked: () -> Boolean,
  ): AiTool<NotesToolContext> = object : AiTool<NotesToolContext> {
    override val name = "elenca_materie"
    override val group = NotesToolGroup.READ
    override val description = "Elenca tutte le materie e le cartelle di Pampa Notes con il numero di note."
    override val parameters = Schema.obj(emptyMap())

    override suspend fun run(args: JsonObject, ctx: NotesToolContext): ToolOutput {
      if (locked()) return lockedError(ctx.language)
      val hidePersonal = recordingsLocked()
      val allFolders = ctx.folders.all()
      val personalIds = if (hidePersonal) PersonalScope.folderIds(allFolders) else emptySet()
      val visibleFolders = if (hidePersonal) allFolders.filterNot { it.id in personalIds } else allFolders
      if (locked() || (!hidePersonal && recordingsLocked())) {
        if (locked()) return lockedError(ctx.language)
        return run(args, ctx)
      }
      if (visibleFolders.isEmpty()) {
        return ToolOutput(if (isEnglish(ctx.language)) "No folders or subjects yet." else "Nessuna materia o cartella presente.")
      }
      val byId = allFolders.associateBy { it.id }
      val noteCounts = ctx.notes.all().groupingBy { it.folderId }.eachCount()
      val sorted = visibleFolders.sortedBy { PampaSearchEngine.buildFolderPath(it.id, byId).lowercase(Locale.ROOT) }
      if (locked()) return lockedError(ctx.language)
      if (!hidePersonal && recordingsLocked()) return run(args, ctx)
      return ToolText.output {
        for (folder in sorted) {
          val path = PampaSearchEngine.buildFolderPath(folder.id, byId)
          val count = noteCounts[folder.id] ?: 0
          val kind = if (folder.isPersonal) "registrazioni" else "materia"
          line("- $path [id=${folder.id}, tipo=$kind, note=$count]")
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
    override val description = "Elenca le note piu' recenti di Pampa Notes, opzionalmente filtrate per nome materia o cartella."
    override val parameters = Schema.obj(
      properties = mapOf(
        "materia" to Schema.str("Nome o parte del nome della materia/cartella (opzionale)."),
        "limite" to Schema.int("Numero massimo di note da restituire (1..30, predefinito 10).", minimum = 1, maximum = 30),
      ),
    )

    override suspend fun run(args: JsonObject, ctx: NotesToolContext): ToolOutput {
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
      if (filtered.isEmpty()) {
        return ToolOutput(if (isEnglish(ctx.language)) "No matching notes found." else "Nessuna nota trovata.")
      }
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
          line("- ${note.title} [id=${note.id}] · $path · aggiornata=$updated · sessioni=$sessCount · allegati=$srcCount")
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
    override val description = "Legge titolo, materia, appunti, elenco allegati e sessioni audio di una nota tramite nota_id o titolo."
    override val parameters = Schema.obj(
      properties = mapOf(
        "nota_id" to Schema.str("Identificativo esatto della nota (preferito)."),
        "titolo" to Schema.str("Titolo o parte del titolo della nota se nota_id non e' noto."),
      ),
    )

    override suspend fun run(args: JsonObject, ctx: NotesToolContext): ToolOutput {
      if (locked()) return lockedError(ctx.language)
      val id = args.str("nota_id")?.trim().orEmpty()
      val titleQuery = args.str("titolo")?.trim().orEmpty()
      if (id.isEmpty() && titleQuery.isEmpty()) {
        return ToolOutput.error("Indica nota_id oppure titolo.")
      }
      val allFolders = ctx.folders.all()
      val personalIds = PersonalScope.folderIds(allFolders)
      val hidePersonal = recordingsLocked()
      val note = if (id.isNotEmpty()) {
        ctx.notes.get(id)?.takeUnless { hidePersonal && it.folderId in personalIds }
      } else {
        ctx.notes.byExactTitle(titleQuery).firstOrNull { !hidePersonal || it.folderId !in personalIds }
          ?: ctx.notes.byTitle(titleQuery, 20).firstOrNull { !hidePersonal || it.folderId !in personalIds }
      } ?: return ToolOutput.error("Nota non trovata.")

      val foldersById = allFolders.associateBy { it.id }
      val path = PampaSearchEngine.buildFolderPath(note.folderId, foldersById)
      val sessions = ctx.sessions.plainByNote(note.id)
      val sources = ctx.sources.byNote(note.id).filter { it.derivedFromId == null }
      if (locked()) return lockedError(ctx.language)
      if (recordingsLocked() && note.folderId in personalIds) {
        return ToolOutput.error("Nota non trovata.")
      }

      return ToolText.output(maxChars = 6_000) {
        line("Titolo", note.title)
        line("ID", note.id)
        if (path.isNotBlank()) line("Materia", path)
        line("Aggiornata", formatDate(note.updatedAt))
        if (sessions.isNotEmpty()) {
          blank()
          line("Sessioni audio:")
          for (s in sessions) {
            val label = listOf(s.title, s.date).filter { it.isNotBlank() }.joinToString(" · ").ifEmpty { "Sessione ${s.position + 1}" }
            val hasTx = if (s.activeTranscriptId != null) "trascritta" else "senza trascrizione"
            line("- $label [sessione_id=${s.id}, $hasTx]")
          }
        }
        if (sources.isNotEmpty()) {
          blank()
          line("Allegati:")
          for (src in sources.take(15)) {
            line("- ${src.originalName} (${src.kind.name})")
          }
        }
        blank()
        line("Appunti:")
        if (note.body.isBlank()) {
          line("(nessun testo negli appunti)")
        } else {
          line(note.body)
        }
      }
    }
  }

  private fun readTranscriptTool(
    locked: () -> Boolean,
    recordingsLocked: () -> Boolean,
  ): AiTool<NotesToolContext> = object : AiTool<NotesToolContext> {
    override val name = "leggi_trascrizione"
    override val group = NotesToolGroup.READ
    override val description = "Legge il testo della trascrizione attiva di una sessione (da sessione_id o nota_id), con paginazione opzionale da_carattere."
    override val parameters = Schema.obj(
      properties = mapOf(
        "sessione_id" to Schema.str("Identificativo della sessione audio."),
        "nota_id" to Schema.str("Identificativo della nota (usa la sessione piu' recente con trascrizione se sessione_id manca)."),
        "da_carattere" to Schema.int("Offset iniziale in caratteri per leggere parti successive di trascrizioni lunghe (predefinito 0).", minimum = 0),
      ),
    )

    override suspend fun run(args: JsonObject, ctx: NotesToolContext): ToolOutput {
      if (locked()) return lockedError(ctx.language)
      val sessionId = args.str("sessione_id")?.trim().orEmpty()
      val noteId = args.str("nota_id")?.trim().orEmpty()
      val offset = (args.int("da_carattere") ?: 0).coerceAtLeast(0)
      if (sessionId.isEmpty() && noteId.isEmpty()) {
        return ToolOutput.error("Indica sessione_id oppure nota_id.")
      }

      val session = when {
        sessionId.isNotEmpty() -> ctx.sessions.get(sessionId)
        else -> ctx.sessions.plainByNote(noteId).lastOrNull { it.activeTranscriptId != null }
          ?: ctx.sessions.plainByNote(noteId).lastOrNull()
      } ?: return ToolOutput.error("Sessione non trovata.")

      val note = ctx.notes.get(session.noteId)
      val personalIds = PersonalScope.folderIds(ctx.folders.all())
      if (recordingsLocked() && note != null && note.folderId in personalIds) {
        return ToolOutput.error("Sessione non trovata.")
      }

      val allForSession = ctx.transcripts.bySession(session.id)
      val transcript = session.activeTranscriptId?.let { activeId -> allForSession.firstOrNull { it.id == activeId } }
        ?: allForSession.lastOrNull { it.kind == TranscriptKind.RAW }
        ?: allForSession.lastOrNull()
        ?: return ToolOutput.error("Nessuna trascrizione disponibile per questa sessione.")

      if (locked()) return lockedError(ctx.language)
      if (recordingsLocked() && note != null && note.folderId in personalIds) {
        return ToolOutput.error("Sessione non trovata.")
      }

      val fullText = transcript.text
      if (offset >= fullText.length) {
        return ToolOutput("Fine della trascrizione raggiunta (lunghezza totale: ${fullText.length} caratteri).")
      }
      val sliceEnd = (offset + TRANSCRIPT_PAGE_CHARS).coerceAtMost(fullText.length)
      val slice = fullText.substring(offset, sliceEnd)

      return ToolText.output(maxChars = TRANSCRIPT_PAGE_CHARS + 600) {
        note?.let { line("Nota", it.title) }
        val label = listOf(session.title, session.date).filter { it.isNotBlank() }.joinToString(" · ")
        if (label.isNotBlank()) line("Sessione", label)
        line("Parole", transcript.wordCount)
        line("Intervallo caratteri", "$offset..$sliceEnd di ${fullText.length}")
        blank()
        line(slice)
        if (sliceEnd < fullText.length) {
          blank()
          line("Per continuare chiama leggi_trascrizione con sessione_id=${session.id} e da_carattere=$sliceEnd.")
        }
      }
    }
  }

  private const val TRANSCRIPT_PAGE_CHARS = 5_000

  private fun isEnglish(language: String): Boolean = !language.lowercase(Locale.ROOT).startsWith("it")

  private fun formatDate(epochMs: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(Date(epochMs))
}
