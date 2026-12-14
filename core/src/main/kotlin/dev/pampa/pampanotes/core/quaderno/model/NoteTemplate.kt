package dev.pampa.pampanotes.core.quaderno.model

import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.TextPreset

/**
 * NUCLEO §1.10 · Modelli pronti di nota (costruiti sopra il normale contratto PN v2 senza nuovi campi di schema).
 */
enum class NoteTemplateId {
  LECTURE_CORNELL,
  MEETING,
  CHECKLIST,
  STUDY_SHEET,
  MUSIC_STAFF,
  ISOMETRIC_SKETCH,
}

/**
 * Testi localizzati usati per costruire una nota da modello senza introdurre dipendenze Android in `:core`.
 */
data class NoteTemplateCopy(
  val noteTitle: String,
  val primaryHeading: String = "",
  val secondaryHeading: String = "",
  val tertiaryHeading: String = "",
  val tableHeaders: List<String> = emptyList(),
  val placeholderItems: List<String> = emptyList(),
)

/**
 * Costruisce un [NotebookDocument] valido e subito modificabile a partire da [templateId].
 * Tutte le strutture prodotte usano [PageTextEditor] e le API PN v2 standard (carta, tinte, modelli carta,
 * stili testo, elenchi/checklist e tabelle) e superano [NotebookDocument.validate].
 */
fun buildTemplateNote(
  templateId: NoteTemplateId,
  folderId: String,
  copy: NoteTemplateCopy,
  spacing: Int = PaperSpacing.DEFAULT,
  now: Long = System.currentTimeMillis(),
): NotebookDocument {
  val safeTitle = sanitizeUtf16(copy.noteTitle).trim().take(2000).trimEnd { it.isHighSurrogate() }
  val safeSpacing = if (spacing in PaperSpacing.STEPS) spacing else PaperSpacing.DEFAULT
  val page = when (templateId) {
    NoteTemplateId.LECTURE_CORNELL -> buildCornellPage(copy, safeSpacing)
    NoteTemplateId.MEETING -> buildMeetingPage(copy, safeSpacing)
    NoteTemplateId.CHECKLIST -> buildChecklistPage(copy)
    NoteTemplateId.STUDY_SHEET -> buildStudySheetPage(copy, safeSpacing)
    NoteTemplateId.MUSIC_STAFF -> buildStaffPage(copy)
    NoteTemplateId.ISOMETRIC_SKETCH -> buildIsometricPage(copy)
  }
  val paginated = templateId == NoteTemplateId.MUSIC_STAFF || templateId == NoteTemplateId.ISOMETRIC_SKETCH
  return NotebookDocument(
    info = NoteInfo(
      title = safeTitle,
      folderId = folderId,
      createdAt = now,
      updatedAt = now,
    ),
    pages = listOf(page),
    paginated = paginated,
  ).also { it.validate() }
}

private fun buildCornellPage(copy: NoteTemplateCopy, spacing: Int): NotePage {
  val editor = PageTextEditor()
  editor.appendPresetLine(copy.noteTitle, TextPreset.TITLE)
  if (copy.primaryHeading.isNotBlank()) editor.appendPresetLine(copy.primaryHeading, TextPreset.SUBTITLE)
  editor.appendPlainBlankLine()
  if (copy.secondaryHeading.isNotBlank()) editor.appendPresetLine(copy.secondaryHeading, TextPreset.HEADING_3)
  val bullets = copy.placeholderItems.ifEmpty { listOf("", "") }
  for (item in bullets) editor.appendListLine(item, ParagraphList.BULLET)
  editor.appendPlainBlankLine()
  if (copy.tertiaryHeading.isNotBlank()) editor.appendPresetLine(copy.tertiaryHeading, TextPreset.HEADING_3)
  return NotePage(paper = Paper.RULED, text = editor.page)
    .withPaperSpacing(spacing)
    .withPaperTemplate(PaperTemplate.CORNELL)
}

private fun buildMeetingPage(copy: NoteTemplateCopy, spacing: Int): NotePage {
  val editor = PageTextEditor()
  editor.appendPresetLine(copy.noteTitle, TextPreset.TITLE)
  if (copy.primaryHeading.isNotBlank()) editor.appendPresetLine(copy.primaryHeading, TextPreset.SUBTITLE)
  val headers = copy.tableHeaders.take(TextTable.MAX_COLS).ifEmpty { listOf("1", "2", "3") }
  editor.appendTableBlock(headers)
  editor.appendPlainBlankLine()
  if (copy.secondaryHeading.isNotBlank()) editor.appendPresetLine(copy.secondaryHeading, TextPreset.HEADING_3)
  val tasks = copy.placeholderItems.ifEmpty { listOf("", "", "") }
  for (item in tasks) editor.appendListLine(item, ParagraphList.CHECKLIST)
  return NotePage(paper = Paper.RULED, text = editor.page).withPaperSpacing(spacing)
}

private fun buildChecklistPage(copy: NoteTemplateCopy): NotePage {
  val editor = PageTextEditor()
  editor.appendPresetLine(copy.noteTitle, TextPreset.TITLE)
  if (copy.primaryHeading.isNotBlank()) editor.appendPresetLine(copy.primaryHeading, TextPreset.HEADING_3)
  val items = copy.placeholderItems.ifEmpty { listOf("", "", "") }
  for (item in items) editor.appendListLine(item, ParagraphList.CHECKLIST)
  editor.appendPlainBlankLine()
  if (copy.secondaryHeading.isNotBlank()) editor.appendPresetLine(copy.secondaryHeading, TextPreset.HEADING_3)
  editor.appendListLine("", ParagraphList.CHECKLIST)
  editor.appendListLine("", ParagraphList.CHECKLIST)
  return NotePage(paper = Paper.PLAIN, text = editor.page).withPaperTint(PaperTint.CREAM)
}

private fun buildStudySheetPage(copy: NoteTemplateCopy, spacing: Int): NotePage {
  val editor = PageTextEditor()
  editor.appendPresetLine(copy.noteTitle, TextPreset.TITLE)
  if (copy.primaryHeading.isNotBlank()) editor.appendPresetLine(copy.primaryHeading, TextPreset.SUBTITLE)
  val headers = copy.tableHeaders.take(TextTable.MAX_COLS).ifEmpty { listOf("1", "2") }
  editor.appendTableBlock(headers)
  editor.appendPlainBlankLine()
  if (copy.secondaryHeading.isNotBlank()) editor.appendPresetLine(copy.secondaryHeading, TextPreset.HEADING_3)
  val prompts = copy.placeholderItems.ifEmpty { listOf("", "") }
  for (item in prompts) editor.appendListLine(item, ParagraphList.NUMBERED)
  return NotePage(paper = Paper.RULED, text = editor.page)
    .withPaperSpacing(spacing)
    .withPaperTint(PaperTint.CREAM)
    .withPaperTemplate(PaperTemplate.WIDE_MARGIN)
}

private fun buildStaffPage(copy: NoteTemplateCopy): NotePage {
  val size = pageSize(PageFormat.A4, PageOrientation.PORTRAIT)
  val editor = PageTextEditor()
  if (copy.noteTitle.isNotBlank()) editor.appendPresetLine(copy.noteTitle, TextPreset.TITLE)
  return NotePage(width = size.width, height = size.height, paper = Paper.PLAIN, text = editor.page)
    .withShortSideRuling()
    .withPaperTemplate(PaperTemplate.STAFF)
}

private fun buildIsometricPage(copy: NoteTemplateCopy): NotePage {
  val size = pageSize(PageFormat.A4, PageOrientation.LANDSCAPE)
  val editor = PageTextEditor()
  if (copy.noteTitle.isNotBlank()) editor.appendPresetLine(copy.noteTitle, TextPreset.HEADING_3)
  return NotePage(width = size.width, height = size.height, paper = Paper.PLAIN, text = editor.page)
    .withShortSideRuling()
    .withPaperTemplate(PaperTemplate.ISOMETRIC)
}

private fun PageTextEditor.ensurePlainParagraphAt(offset: Int) {
  select(offset)
  val current = formatting.paragraph.list
  if (current != ParagraphList.NONE) toggleList(current)
}

private fun sanitizeUtf16(value: String): String {
  var out: StringBuilder? = null
  var i = 0
  while (i < value.length) {
    val c = value[i]
    if (c.isHighSurrogate() && value.getOrNull(i + 1)?.isLowSurrogate() == true) {
      i += 2
      continue
    }
    if (c.isSurrogate()) {
      if (out == null) out = StringBuilder(value)
      out[i] = '\uFFFD'
    }
    i++
  }
  return out?.toString() ?: value
}

private fun PageTextEditor.appendPresetLine(line: String, preset: TextPreset) {
  val clean = sanitizeUtf16(line).replace('\n', ' ').replace('\r', ' ').trim()
  if (clean.isEmpty()) return
  val start = page.value.length
  ensurePlainParagraphAt(start)
  replace(start, start, "$clean\n")
  select(start, start + clean.length)
  applyPreset(preset)
  ensurePlainParagraphAt(page.value.length)
}

private fun PageTextEditor.appendListLine(line: String, list: ParagraphList) {
  val clean = sanitizeUtf16(line).replace('\n', ' ').replace('\r', ' ').trim()
  val start = page.value.length
  select(start)
  replace(start, start, "$clean\n")
  select(start)
  if (formatting.paragraph.list != list) toggleList(list)
  select(page.value.length)
}

private fun PageTextEditor.appendPlainBlankLine() {
  val start = page.value.length
  ensurePlainParagraphAt(start)
  replace(start, start, "\n")
  ensurePlainParagraphAt(page.value.length)
}

private fun PageTextEditor.appendTableBlock(headers: List<String>) {
  val end = page.value.length
  ensurePlainParagraphAt(end)
  val safeHeaders = headers.map {
    sanitizeUtf16(it).replace('\n', ' ').replace('\r', ' ').trim()
      .take(TextTable.MAX_CELL_CHARS)
      .trimEnd { ch -> ch.isHighSurrogate() }
  }
  val table = insertTable(rows = 2, cols = safeHeaders.size, headerRow = true)
  updateTable(table.id, listOf(safeHeaders, List(safeHeaders.size) { "" }), headerRow = true)
  ensurePlainParagraphAt(page.value.length)
}
