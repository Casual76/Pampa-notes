package dev.pampa.pampanotes.quaderno.output

import android.content.Context
import dev.pampa.pampanotes.BuildConfig
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.export.ExportLabels
import dev.pampa.pampanotes.core.export.ExportNote
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.output.AssistantPackage
import dev.pampa.pampanotes.core.quaderno.output.hasSomethingToSee
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.LockedNoteActionBlocked
import dev.pampa.pampanotes.quaderno.markdownLabels
import dev.pampa.pampanotes.quaderno.notebookFolders
import dev.pampa.pampanotes.quaderno.requireFolder
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Lotto CV · Some notes for Claude, ChatGPT or another assistant: the words in files it can look into, and the pages as they are seen in a PDF each. */
internal class AssistantExport(private val context: Context, private val store: NotebookStore, private val sheet: suspend (NotebookDocument, File) -> Unit) {
  private val writer = context.assistantPackage()

  suspend fun write(ids: List<String>, target: File) {
    val task = currentCoroutineContext()
    val sheets = Files.createTempDirectory(context.cacheDir.toPath(), "quaderno-assistant-").toFile()
    try {
      // One at a time: what is drawn on hundreds of pages does not stay in memory together.
      val notes = read(ids) { note ->
        if (note.pages.none { it.hasSomethingToSee() }) null
        else File(sheets, "${note.info.id}.pdf").also { sheet(note, it) }
      }
      target.outputStream().use { writer.write(notes, sheets, title(notes), System.currentTimeMillis(), it) { task.ensureActive() } }
    } finally {
      sheets.deleteRecursively()
    }
  }

  /** Only the words, to be pasted. */
  suspend fun text(ids: List<String>): String = read(ids) { null }.let { writer.text(it, title(it), System.currentTimeMillis()) }

  private suspend fun read(ids: List<String>, sheet: suspend (NotebookDocument) -> File?): List<ExportNote> {
    val folders = context.notebookFolders()
    return ids.map { id ->
      currentCoroutineContext().ensureActive()
      val note = store.load(id)
      if (note.info.locked) throw LockedNoteActionBlocked()
      folders.requireFolder(note.info.folderId)
      writer.entry(note, folders.pathTo(note.info.folderId).filter { it != NoteInfo.ROOT }.map { folders.folders.getValue(it).name }, sheet(note))
    }
  }

  /** The note, the folder which holds all of them, or just «Collection». */
  private fun title(notes: List<ExportNote>): String = notes.singleOrNull()?.note?.title?.ifBlank { context.getString(R.string.note_untitled) }
    ?: notes.map { it.folderPath }.distinct().singleOrNull()?.lastOrNull() ?: context.getString(R.string.qn_collection)
}

/** How much there is to read, for whoever has to choose how many notes to give. */
internal fun Context.assistantTokens(notes: List<NotebookDocument>): Long = assistantPackage().run {
  tokens(notes.map { entry(it, emptyList()) }, notes.sumOf { note -> note.pages.count { it.hasSomethingToSee() } })
}

private fun Context.assistantPackage() = AssistantPackage("Pampa Notes ${BuildConfig.VERSION_NAME}", assistantLabels(),
  markdownLabels(this).copy(sheet = { getString(R.string.qlottocv_sheet, it) }))

/** The words of the writers are the ones of the app which came before, except where there is one PDF and not many pictures. */
private fun Context.assistantLabels() = ExportLabels(
  notes = getString(R.string.export_label_notes),
  noNotes = getString(R.string.export_label_no_notes),
  session = getString(R.string.export_label_session),
  transcript = getString(R.string.export_label_transcript),
  transcriptRaw = getString(R.string.export_label_raw),
  transcriptRefined = getString(R.string.export_label_refined),
  noTranscript = getString(R.string.export_label_no_transcript),
  refinedHasNoTimings = getString(R.string.export_label_no_timings),
  part = getString(R.string.export_label_part),
  startsAt = getString(R.string.export_label_starts_at),
  sessions = getString(R.string.export_label_sessions),
  of = getString(R.string.export_label_of),
  previous = getString(R.string.export_label_previous),
  next = getString(R.string.export_label_next),
  machineText = getString(R.string.export_label_machine_text),
  notesAreIn = getString(R.string.export_label_notes_are_in),
  page = getString(R.string.export_label_page),
  pages = getString(R.string.export_label_pages),
  pageSingular = getString(R.string.export_label_page_singular),
  indexHowTo = getString(R.string.export_label_index_how_to),
  indexHowToPersonal = getString(R.string.export_label_index_how_to_personal),
  sources = getString(R.string.export_label_sources),
  index = getString(R.string.export_label_index),
  recording = getString(R.string.export_label_recording),
  recordings = getString(R.string.export_label_recordings),
  minutes = getString(R.string.export_label_minutes),
  hours = getString(R.string.session_silence_hours),
  silence = getString(R.string.session_silence),
  voice = getString(R.string.session_voice),
  chapters = getString(R.string.export_label_chapters),
  chapter = getString(R.string.export_label_chapter),
  chaptersDetail = getString(R.string.export_label_chapters_detail),
  speech = getString(R.string.export_label_speech),
  quote = getString(R.string.session_chapter_quote),
  words = getString(R.string.export_label_words),
  note = getString(R.string.export_label_note),
  notesPlural = getString(R.string.export_label_notes_plural),
  handwriting = getString(R.string.qlottocv_pages),
  handwritingDetail = getString(R.string.qlottocv_pages_detail),
)
