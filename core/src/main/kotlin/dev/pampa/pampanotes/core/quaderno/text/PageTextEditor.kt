package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.ParagraphAlignment
import dev.pampa.pampanotes.core.quaderno.model.ParagraphList
import dev.pampa.pampanotes.core.quaderno.model.ParagraphSpan
import dev.pampa.pampanotes.core.quaderno.model.ParagraphStyle
import dev.pampa.pampanotes.core.quaderno.model.TextAnchor
import dev.pampa.pampanotes.core.quaderno.model.TextFigure
import dev.pampa.pampanotes.core.quaderno.model.TextFont
import dev.pampa.pampanotes.core.quaderno.model.TextScript
import dev.pampa.pampanotes.core.quaderno.model.TextSpan
import dev.pampa.pampanotes.core.quaderno.model.TextStyle
import dev.pampa.pampanotes.core.quaderno.model.TextTable
import dev.pampa.pampanotes.core.quaderno.model.newId
import java.text.BreakIterator
import java.util.Locale
import java.util.TreeMap

enum class TextAttribute(val read: (TextStyle) -> Any?) {
  BOLD(TextStyle::bold), ITALIC(TextStyle::italic), UNDERLINE(TextStyle::underline),
  STRIKE(TextStyle::strike), FONT_SIZE(TextStyle::fontSize), COLOR(TextStyle::color),
  HIGHLIGHT(TextStyle::highlight), SCRIPT(TextStyle::script), FONT(TextStyle::font),
}

const val BODY_SIZE = 28f

enum class TextPreset(val size: Float, val bold: Boolean) {
  TITLE(48f, true), SUBTITLE(36f, false), HEADING_3(32f, true), BODY(BODY_SIZE, false),
}

data class TextFormatting(
  val style: TextStyle,
  val mixed: Set<TextAttribute> = emptySet(),
  val paragraph: ParagraphStyle = ParagraphStyle(),
  val mixedParagraph: Set<ParagraphAttribute> = emptySet(),
) {
  val preset: TextPreset? get() {
    if (TextAttribute.FONT_SIZE in mixed || TextAttribute.BOLD in mixed) return null
    return TextPreset.entries.find { it.size == (style.fontSize ?: BODY_SIZE) && it.bold == style.bold }
  }
}

fun visibleTextColor(color: Int, dark: Boolean): Int {
  val rgb = color and 0xffffff
  return if (dark && (rgb == 0 || rgb == 0xffffff)) color xor 0xffffff else color
}

private val plain = TextStyle()
private val plainParagraph = ParagraphStyle()

class PageTextEditor(initial: PageText = PageText()) {
  // Cutting across a line break can join two surrounding paragraphs.
  // Remember just the right-hand formatting at this caret, never the text.
  private var joinedTail: ParagraphSpan? = null
  var page = initial
    private set(value) {
      joinedTail = null
      field = value
    }
  var runs = normalized(initial.spans)
    private set
  var selectionStart = 0
    private set
  var selectionEnd = 0
    private set
  private var typingStyle: TextStyle? = null
  /** [typingStyle] was not chosen: it is the one of a title which was just erased, for whoever writes it again there. */
  private var retyping = false
  internal val pendingTypingStyle get() = typingStyle

  /** The same words with the same caret and the same choices, to see what a change would do before doing it. */
  fun trial(): PageTextEditor {
    val from = this
    return PageTextEditor(page).apply {
      runs = from.runs
      selectionStart = from.selectionStart
      selectionEnd = from.selectionEnd
      typingStyle = from.typingStyle
      retyping = from.retyping
      joinedTail = from.joinedTail
    }
  }

  private val left get() = minOf(selectionStart, selectionEnd)
  private val right get() = maxOf(selectionStart, selectionEnd)

  val formatting: TextFormatting
    get() {
      val first = if (left == right) typingStyle ?: insertionStyle(left) else styleAt(left)
      val mixed = mutableSetOf<TextAttribute>()
      if (left != right) forEachStyle(left, right) { _, _, style ->
        if (style != first) TextAttribute.entries.filterTo(mixed) { it.read(style) != it.read(first) }
      }
      if (page.paragraphs.isEmpty()) return TextFormatting(first, mixed)
      val paragraph = page.paragraphAt(page.value.lineStart(left))?.style ?: ParagraphStyle()
      val varied = mutableSetOf<ParagraphAttribute>()
      if (left != right) page.forSelection(left, right) { _, span ->
        val style = span?.style ?: ParagraphStyle()
        if (style != paragraph) ParagraphAttribute.entries.filterTo(varied) { it.read(style) != it.read(paragraph) }
      }
      return TextFormatting(first, mixed, paragraph, varied)
    }

  fun select(start: Int, end: Int = start) {
    val value = page.value
    require(start in 0..value.length && end in 0..value.length)
    if (start == selectionStart && end == selectionEnd) return
    val boundaries by lazy { BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(value) } }
    fun boundary(offset: Int, forward: Boolean): Int {
      if (offset == 0 || offset == value.length) return offset
      if (value[offset] < '\u0080' && value[offset - 1] != '\r') return offset
      if (boundaries.isBoundary(offset)) return offset
      return if (forward) boundaries.following(offset) else boundaries.preceding(offset)
    }
    val normalizedStart = boundary(start, start >= end)
    val normalizedEnd = if (start == end) normalizedStart else boundary(end, end > start)
    if (normalizedStart == selectionStart && normalizedEnd == selectionEnd) return
    joinedTail = null
    selectionStart = normalizedStart
    selectionEnd = normalizedEnd
    typingStyle = null
    retyping = false
  }

  /** The title erased on one page is not the one of the page which comes after it, even with the same words. */
  fun forgetErasedTitle() {
    if (!retyping) return
    typingStyle = null
    retyping = false
  }

  fun updateAnchors(anchors: List<TextAnchor>) {
    page = page.copy(anchors = anchors)
  }

  internal fun updateFigures(figures: List<TextFigure>) {
    if (figures != page.figures) page = page.copy(figures = figures)
  }

  internal fun updateTables(tables: List<TextTable>) {
    if (tables != page.tables) page = page.copy(tables = tables)
  }

  /** B2 · Aggiorna figure e tabelle in un unico `copy` così `PageText.init` non vede mai collisioni transitorie. */
  internal fun updateBlocks(figures: List<TextFigure>, tables: List<TextTable>) {
    if (figures != page.figures || tables != page.tables) {
      page = page.copy(figures = figures, tables = tables)
    }
  }

  internal fun updateParagraphs(paragraphs: List<ParagraphSpan>) {
    if (paragraphs != page.paragraphs) page = page.copy(paragraphs = paragraphs)
  }

  fun toggleBold() = toggle(TextAttribute.BOLD) { copy(bold = it) }
  fun toggleItalic() = toggle(TextAttribute.ITALIC) { copy(italic = it) }
  fun toggleUnderline() = toggle(TextAttribute.UNDERLINE) { copy(underline = it) }
  fun toggleStrike() = toggle(TextAttribute.STRIKE) { copy(strike = it) }

  fun applyPreset(preset: TextPreset) = format {
    it.copy(bold = preset.bold, fontSize = preset.size.takeUnless { preset == TextPreset.BODY })
  }

  fun setFont(font: TextFont) = format {
    it.copy(font = font.id)
  }

  fun toggleScript(script: TextScript) {
    val state = formatting
    val target = if (TextAttribute.SCRIPT !in state.mixed && state.style.script == script) TextScript.NORMAL else script
    format { it.copy(script = target) }
  }

  fun setAlignment(alignment: ParagraphAlignment) {
    page = page.formatParagraphs(left, right) { it.copy(alignment = alignment) }
  }

  fun setLineSpacing(percent: Int) {
    page = page.formatParagraphs(left, right) { it.copy(lineSpacing = percent) }
  }

  fun toggleQuote() {
    val selected = formatting
    val enabled = ParagraphAttribute.QUOTE in selected.mixedParagraph || !selected.paragraph.quote
    page = page.formatParagraphs(left, right) { it.copy(quote = enabled) }
  }

  fun changeIndent(delta: Int) {
    page = page.formatParagraphs(left, right) {
      it.copy(indent = (it.indent + delta).coerceIn(0, ParagraphStyle.MAX_INDENT))
    }
  }

  fun toggleList(list: ParagraphList) {
    val state = formatting
    val remove = ParagraphAttribute.LIST !in state.mixedParagraph && state.paragraph.list == list
    val target = if (remove) ParagraphList.NONE else list
    page = page.formatParagraphs(left, right) {
      it.copy(list = target, checked = it.checked && target == ParagraphList.CHECKLIST)
    }
  }

  /**
   * What is typed for a list where there are no buttons, «- », «1. » or «[] », becomes one as soon as its space arrives. It has to
   * have just been typed at the cursor: signs which were already there, or pasted, stay as they are.
   */
  fun startTypedList(): Boolean {
    val value = page.value
    val at = selectionEnd
    if (selectionStart != at || value.getOrNull(at - 1) != ' ') return false
    var start = at
    while (start > 0 && value[start - 1] != '\n') if (at - --start > 4) return false
    val list = listOfSigns(value.substring(start, at)) ?: return false
    val style = page.paragraphAt(start)?.style ?: ParagraphStyle()
    if (style.list != ParagraphList.NONE || style.quote) return false
    keepingStyle {
      replace(start, at, "")
      toggleList(list)
    }
    return true
  }

  /** A return typed at [at], on an item where nothing is written, ends the list instead of adding one more. One level at a time. */
  fun endEmptyItem(before: PageText, at: Int): Boolean {
    val old = before.value
    if (selectionStart != at + 1 || selectionEnd != at + 1 || page.value.getOrNull(at) != '\n') return false
    if (at > 0 && old[at - 1] != '\n' || at < old.length && old[at] != '\n') return false
    // The break of a photo or of a table stands alone on its line too, and it is not an item.
    for (text in listOf(before, page)) if (text.figures.any { it.offset == at } || text.tables.any { it.offset == at }) return false
    val style = before.paragraphAt(at)?.style ?: return false
    if (style.list == ParagraphList.NONE && !style.quote) return false
    keepingStyle {
      replace(at, at + 1, "")
      page = page.formatParagraphs(at, at) {
        if (style.indent > 0) style.copy(indent = style.indent - 1, checked = false)
        else style.copy(list = ParagraphList.NONE, checked = false, quote = false)
      }
    }
    return true
  }

  /** The style chosen for the next words is not on any of them yet, and it goes on after the signs have left. */
  private inline fun keepingStyle(change: () -> Unit) {
    val chosen = formatting.style
    change()
    if (formatting.style != chosen) format { chosen }
  }

  /** What a line has in front of its first word, for a backspace right there: the sign, then the bar, then the space. */
  fun hasMarkerBefore(offset: Int): Boolean = offset in 0..page.value.length && (offset == 0 || page.value[offset - 1] == '\n') &&
    page.paragraphAt(offset)?.takeUnless { it.continuation }?.style?.let { it.list != ParagraphList.NONE || it.quote || it.indent > 0 } == true

  /** Takes one of them away from the line which begins at [offset], wherever the cursor went in the meantime. */
  fun eraseMarker(offset: Int) {
    if (!hasMarkerBefore(offset)) return
    page = page.formatParagraphs(offset, offset) {
      when {
        it.list != ParagraphList.NONE -> it.copy(list = ParagraphList.NONE, checked = false)
        it.quote -> it.copy(quote = false)
        else -> it.copy(indent = it.indent - 1)
      }
    }
  }

  fun toggleChecked() {
    val state = formatting
    val check = ParagraphAttribute.CHECKED in state.mixedParagraph || !state.paragraph.checked
    page = page.formatParagraphs(left, right) {
      if (it.list == ParagraphList.CHECKLIST) it.copy(checked = check) else it
    }
  }

  fun toggleCheckedAt(offset: Int) {
    require(offset in 0..page.value.length)
    page = page.formatParagraphs(offset, offset) {
      if (it.list == ParagraphList.CHECKLIST) it.copy(checked = !it.checked) else it
    }
  }

  fun clearFormatting() {
    format { plain }
    page = page.formatParagraphs(left, right) { ParagraphStyle() }
  }

  /**
   * N6 · Inserisce una tabella [rows]×[cols] come blocco del testo al cursore corrente (inserendo un `\n` dedicato
   * così da non collidere mai con `TextFigure` o altre `TextTable`).
   */
  fun insertTable(rows: Int, cols: Int, headerRow: Boolean = true): TextTable {
    require(rows in 1..TextTable.MAX_ROWS && cols in 1..TextTable.MAX_COLS)
    require(page.tables.size < TextTable.MAX_TABLES_PER_PAGE)
    val anchorPos = right
    replace(anchorPos, anchorPos, "\n")
    val tableOffset = anchorPos
    val emptyRows = List(rows) { List(cols) { "" } }
    val created = TextTable(id = newId(), offset = tableOffset, rows = emptyRows, headerRow = headerRow)
    val merged = (page.tables + created).sortedBy { it.offset }
    page = page.copy(tables = merged)
    return created
  }

  /** N6 · Aggiorna celle e intestazione di una tabella esistente preservandone posizione e ordine. */
  fun updateTable(id: String, rows: List<List<String>>, headerRow: Boolean): Boolean {
    val index = page.tables.indexOfFirst { it.id == id }
    if (index < 0) return false
    val current = page.tables[index]
    val updated = current.copy(rows = rows, headerRow = headerRow)
    if (updated == current) return true
    val next = page.tables.toMutableList().apply { this[index] = updated }
    page = page.copy(tables = next)
    return true
  }

  /** N6 · Rimuove una tabella esistente dal testo. */
  fun deleteTable(id: String): Boolean {
    val next = page.tables.filterNot { it.id == id }
    if (next.size == page.tables.size) return false
    page = page.copy(tables = next)
    return true
  }

  private fun toggle(attribute: TextAttribute, set: TextStyle.(Boolean) -> TextStyle) {
    val state = formatting
    val enabled = attribute in state.mixed || attribute.read(state.style) != true
    format { it.set(enabled) }
  }

  fun format(transform: (TextStyle) -> TextStyle) {
    fun changed(style: TextStyle) = transform(style).also { result ->
      result.fontSize?.let { require(it in 1f..512f) }
      result.font?.let { require(TextFont.isValidId(it)) }
    }
    if (left == right) {
      typingStyle = changed(formatting.style)
      retyping = false
      return
    }
    rewrite(left, right, right - left) {
      forEachStyle(left, right) { start, end, style -> addRun(start, end, changed(style)) }
    }
    if (runs != page.spans) page = page.copy(spans = runs)
  }

  /** A different clipboard entry or another page cannot restore this caret's formatting. */
  fun forgetCut() { joinedTail = null }

  /** Called after Android has accepted the clipboard entry. */
  fun cutSelection() {
    val start = left
    val end = right
    if (start == end) return
    val last = page.value.lineStart(end)
    val joined = last > start && (end > last || start > 0 && page.value[start - 1] != '\n')
    val tail = if (joined) page.paragraphAt(last) ?: ParagraphSpan(last, plainParagraph) else null
    replace(start, end, "")
    joinedTail = tail
  }

  /** Structured clipboard transfers must never claim to move a picture as text. */
  fun pasteClipboard(clip: PageText, recordedAt: AudioAnchor? = null): Boolean =
    clip.figures.isEmpty() && paste(clip, recordedAt)

  /** Words of this same note, which only change place: they keep the minute in which they were written, or none at all. */
  fun pasteMoved(clip: PageText): Boolean = clip.figures.isEmpty() && paste(clip, null, moved = true)

  /** Explicit text replacement ignores foreign photo references, even at matching line breaks. */
  fun paste(clip: PageText, recordedAt: AudioAnchor? = null): Boolean = paste(clip, recordedAt, moved = false)

  private fun paste(clip: PageText, recordedAt: AudioAnchor?, moved: Boolean): Boolean {
    val inserted = clip.value
    if (inserted.isEmpty() || !inserted.isValidUtf16() || clip.spans.any {
        it.start !in 0 until it.end || it.end > inserted.length ||
          !inserted.isBoundary(it.start) || !inserted.isBoundary(it.end) ||
          it.style.fontSize?.let { size -> size !in 1f..512f } == true ||
          it.style.font?.let { font -> !TextFont.isValidId(font) } == true
      }) return false
    val start = left
    val end = right
    val cursor = start + inserted.length
    val tables = page.remapTables(start, end, inserted.length).let { remaining ->
      if (remaining.size + clip.tables.size > TextTable.MAX_TABLES_PER_PAGE) return false
      if (clip.tables.isEmpty()) remaining else {
        val added = clip.tables.map { it.copy(id = newId(), offset = start + it.offset) }
        (remaining + added).sortedBy { it.offset }
      }
    }
    val inherited = typingStyle?.takeUnless { retyping && inserted[0] == '\n' }
      ?: if (start < end) styleAt(start) else insertionStyle(start)
    val next = page.value.replaceRange(start, end, inserted)
    val below = below(end, inherited)
    val anchors = if (!moved || clip.anchors.isEmpty()) timedReplacement(start, end, inserted.length, recordedAt)
      else (remapAnchors(start, end, inserted.length) + clip.anchors.map { it.copy(start = start + it.start, end = start + it.end) }).sortedBy { it.start }
    val paragraphs = pastedParagraphs(clip, start, end)
    rewrite(start, end, inserted.length) {
      if (clip.spans.isEmpty() && clip.paragraphs.isEmpty() && clip.tables.isEmpty()) {
        addLines(next, start, cursor, below, inherited)
      }
      else for (span in normalized(clip.spans)) addRun(start + span.start, start + span.end, span.style)
    }
    val figures = page.remapFigures(start, end, inserted.length)
    page = PageText(next, runs, anchors, paragraphs, figures, tables)
    selectionStart = cursor
    selectionEnd = cursor
    typingStyle = null
    retyping = false
    return true
  }

  private fun ParagraphSpan.hasFormatting() =
    style != plainParagraph || rtl != null

  /** A pasted line adopts its source formatting only if it occupies the entire
   * paragraph. A word pasted in a sentence keeps the destination paragraph. */
  private fun pastedParagraphs(clip: PageText, start: Int, end: Int): List<ParagraphSpan> {
    val result = page.remapParagraphs(start, end, clip.value)
    if (clip.paragraphs.isEmpty() && clip.tables.isEmpty() && joinedTail == null) return result
    val value = clip.value
    val firstBreak = value.indexOf('\n')
    val lastBreak = value.lastIndexOf('\n')
    val first = when {
      page.value.isEmpty() -> 0
      (start == 0 || page.value[start - 1] == '\n') && clip.paragraphs.firstOrNull()?.start == 0 -> 0
      firstBreak >= 0 -> firstBreak + 1
      else -> return result
    }
    // A final LF normally leaves the following paragraph untouched. It can
    // also split a line back at the caret where two paragraphs were joined.
    val next = start + lastBreak + 1
    val tail = if (start == end && lastBreak >= 0) {
      joinedTail?.takeIf { it.start == next } ?: page.paragraphAt(end)?.takeIf { value.endsWith('\n') }
    } else null
    val last = when {
      tail != null -> lastBreak
      page.value.isEmpty() -> value.length
      !value.endsWith('\n') && (end == page.value.length || page.value[end] == '\n') &&
        clip.paragraphs.lastOrNull()?.start == lastBreak + 1 -> value.length
      else -> lastBreak
    }
    if (first > last && tail == null) return result
    // If the first numbered item joined an existing sentence, it cannot
    // display its marker. Seed the remaining list at the number it showed.
    val merged = clip.paragraphs.firstOrNull()?.takeIf {
      first > 0 && it.start == 0 && it.style.list == ParagraphList.NUMBERED
    }
    val seed = if (merged == null) null else clip.paragraphsForLayout().firstOrNull {
      it.start in first..last && it.style.indent == merged.style.indent
    }?.takeIf { it.number > 0 }
    return buildList {
      for (line in result) {
        if (line.start >= start + first) break
        add(line)
      }
      for (line in clip.paragraphs) if (line.start in first..last && line.hasFormatting()) {
        val number = if (seed != null && seed.start == line.start) seed.number else line.numberStart
        add(line.copy(start = start + line.start, numberStart = number))
      }
      if (tail != null && tail.hasFormatting()) add(tail.copy(start = next))
      val through = if (tail != null) next else start + last
      for (line in result) if (line.start > through) add(line)
    }
  }

  fun replace(start: Int, end: Int, inserted: String, recordedAt: AudioAnchor? = null) {
    replaceInternal(start, end, inserted, recordedAt, preserveAnchors = false)
  }

  /**
   * Q10 · Sostituzione controllata (Grammar Diff) che preserva sia gli stili `TextSpan` sia eventuali `TextAnchor`
   * audio che coprono la parola corretta, rifiutando modifiche che tocchino ancore `\n` di figure o tabelle.
   */
  fun replacePreservingAnchors(start: Int, end: Int, inserted: String): Boolean {
    val old = page.value
    if (start !in 0..end || end > old.length || !old.isBoundary(start) || !old.isBoundary(end) || !inserted.isValidUtf16()) {
      return false
    }
    if (page.figures.any { it.offset in start until end } || page.tables.any { it.offset in start until end }) {
      return false
    }
    replaceInternal(start, end, inserted, recordedAt = null, preserveAnchors = true)
    return true
  }

  internal fun replaceComposed(
    start: Int, end: Int, inserted: String, recordedAt: AudioAnchor?, format: ImeFormat,
  ) {
    replaceInternal(start, end, inserted, recordedAt, preserveAnchors = false, ime = format)
  }

  private fun replaceInternal(
    start: Int,
    end: Int,
    inserted: String,
    recordedAt: AudioAnchor?,
    preserveAnchors: Boolean,
    ime: ImeFormat? = null,
  ) {
    val old = page.value
    require(start in 0..end && end <= old.length && old.isBoundary(start) && old.isBoundary(end))
    require(inserted.isValidUtf16())
    if (start == end && inserted.isEmpty()) return
    val removed = old.substring(start, end)
    val cursor = start + inserted.length
    // The IME supplies the actual caret after the batch. An echo has no text effect and
    // must not move this cursor provisionally or discard a style chosen for the next key.
    if (ime != null && removed == inserted) return
    var continueTyping: TextStyle? = null
    if (removed != inserted) {
      var prefix = removed.commonPrefixWith(inserted).length
      if (prefix > 0 && removed[prefix - 1].isHighSurrogate()) prefix--
      var suffix = removed.substring(prefix).commonSuffixWith(inserted.substring(prefix)).length
      if (suffix > 0 && removed[removed.length - suffix].isLowSurrogate()) suffix--
      val from = start + prefix
      val to = end - suffix
      val count = inserted.length - prefix - suffix
      // Erased to write it again at once, a title is still that title until the caret goes elsewhere.
      val erased = if (count == 0 && from < to && cursor == from && (from == 0 || old[from - 1] == '\n') &&
        (to == old.length || old[to] == '\n') && old.indexOf('\n', from).let { it < 0 || it >= to }
      ) titleIn(from, to) else null
      val nextText = buildString(old.length - (end - start) + inserted.length) {
        append(old, 0, start)
        append(inserted)
        append(old, end, old.length)
      }
      val timing = if (ime != null && ime.boundaries.isNotEmpty() &&
        (recordedAt != null || page.anchors.isNotEmpty())) ImeTiming() else null
      if (ime == null || ime.boundaries.isEmpty()) {
        // An IME may replace a wider composing word, including its unchanged prefix.
        // Apply the chosen style to new typing at the caret, never to a corrected letter.
        val chosen = (if (ime == null) typingStyle?.takeIf { start == selectionStart }
          else ime.style?.takeIf { from == to && from == ime.caret || ime.refilled && start == ime.caret })
          // An Enter leaves the erased title there: the line stays empty, and the next one is not a title.
          ?.takeUnless { retyping && count > 0 && nextText[from] == '\n' }
        val style = chosen ?: if (from < to) styleAt(from) else insertionStyle(from)
        rewrite(from, to, count) {
          val below = below(to, style)
          if (ime == null) addLines(nextText, from, from + count, below, style)
          else if (addTyped(nextText, from, from + count, below, style) && cursor == from + count) continueTyping = chosen
        }
      } else {
        rewrite(start, end, inserted.length) {
          continueTyping = addCorrections(old, nextText, start, end, cursor, ime, timing)
        }
      }
      retyping = erased != null
      if (erased != null) {
        continueTyping = erased
        // The break which it leaves behind is not a title by itself.
        val left = styleAt(from)
        if (from < nextText.length && left.sameHeading(erased)) rewrite(from, from + 1, 1) { addRun(from, from + 1, left.asBody()) }
      }
      val timed = when {
        preserveAnchors -> remapAnchorsPreserving(from, to, count, nextText)
        timing != null && timing.useParts(inserted.length) -> timing.remap(page.anchors, start, end, cursor, recordedAt)
        else -> timedReplacement(from, to, count, recordedAt)
      }
      val paragraphs = page.remapParagraphs(from, to, inserted.substring(prefix, prefix + count))
      val figures = page.remapFigures(from, to, count)
      val tables = page.remapTables(from, to, count)
      page = PageText(nextText, runs, timed, paragraphs, figures, tables)
    }
    selectionStart = cursor
    selectionEnd = cursor
    typingStyle = continueTyping
  }

  /** Apply each correction's own inherited style, retaining its unchanged prefix and suffix.
   * Walk the old runs in order. The text, anchors, paragraphs and figures are updated once above. */
  private fun MutableList<TextSpan>.addCorrections(
    old: String, next: String, start: Int, end: Int, cursor: Int, format: ImeFormat, timing: ImeTiming?,
  ): TextStyle? {
    var continueTyping: TextStyle? = null
    // Chosen for the next word. What comes after it in the same go follows what was written, as one letter follows another.
    var choice = format.style
    val boundaries = format.boundaries
    var run = 0
    fun keep(left: Int, right: Int, at: Int) {
      timing?.keep(old, left, right, at)
      while (run < runs.size && runs[run].start < right) {
        val span = runs[run]
        if (span.end > left) {
          addRun(at + maxOf(left, span.start) - left, at + minOf(right, span.end) - left, span.style)
        }
        if (span.end > right) break
        run++
      }
    }

    var source = start
    var dest = start
    for (i in 0..boundaries.size) {
      val oldEnd = boundaries.getOrNull(i)?.old ?: end
      val newEnd = boundaries.getOrNull(i)?.next ?: cursor
      val width = minOf(oldEnd - source, newEnd - dest)
      var prefix = 0
      while (prefix < width && old[source + prefix] == next[dest + prefix]) prefix++
      if (prefix > 0 && old[source + prefix - 1].isHighSurrogate()) prefix--
      var suffix = 0
      while (suffix < width - prefix && old[oldEnd - suffix - 1] == next[newEnd - suffix - 1]) suffix++
      if (suffix > 0 && old[oldEnd - suffix].isLowSurrogate()) suffix--

      keep(source, source + prefix, dest)
      val change = source + prefix
      val join = boundaries.getOrNull(i - 1)
      val retyped = join?.refilled ?: format.refilled
      val offered = choice?.takeIf {
        change == oldEnd - suffix && change == format.caret || retyped && source == format.caret
      }
      val chosen = offered?.takeUnless { retyping && next.getOrNull(dest + prefix) == '\n' }
      val style = when {
        chosen != null -> chosen
        change < oldEnd - suffix -> styleAt(change)
        join?.keepOriginalLeft == true -> insertionStyle(change)
        // The character on the left may itself have been edited in the preceding part.
        else -> insertionStyle(next, dest + prefix, old.getOrNull(change), { styleAt(change) }) { at -> writtenStyle(at) }
      }
      if (addTyped(next, dest + prefix, newEnd - suffix, below(oldEnd - suffix, style), style)) {
        if (newEnd - suffix == cursor) continueTyping = chosen
      } else if (offered != null && newEnd - suffix > dest + prefix) choice = null
      keep(oldEnd - suffix, oldEnd, newEnd - suffix)
      source = oldEnd
      dest = newEnd
    }
    return continueTyping
  }

  /** The leading accent, modifier or joined emoji still belongs to the preceding character. */
  private fun MutableList<TextSpan>.addTyped(text: String, start: Int, end: Int, below: TextStyle?, style: TextStyle): Boolean {
    if (start >= end) return false
    var first = start
    if (start > 0) {
      val left = writtenStyle(start - 1)
      if (left != style) {
        while (first < end) {
          val c = text.codePointAt(first)
          if (text[first - 1] != '\u200d' && c != 0x200d && c !in 0x1f3fb..0x1f3ff &&
            Character.getType(c) !in Character.NON_SPACING_MARK.toInt()..Character.COMBINING_SPACING_MARK.toInt() &&
            !(c in 0x1f1e6..0x1f1ff && text.hasUnpairedRegionalIndicator(first))
          ) break
          first += Character.charCount(c)
        }
        addRun(start, first, left)
      }
    }
    addLines(text, first, end, below, style)
    return first == end
  }

  /**
   * A title is a line. The break typed at its end is already of the body, and so is all which comes after it: whether it
   * is typed, dictated or pasted, in one piece or in many. [below] is how those words are written, and it is null when the
   * title goes on after the caret: cut in two, it stays a title on both lines.
   */
  private fun MutableList<TextSpan>.addLines(text: String, start: Int, end: Int, below: TextStyle?, style: TextStyle) {
    var from = start
    if (style.isHeading()) {
      if (below != null) {
        for (at in start until end) if (text[at] == '\n' && at > 0 && text[at - 1] != '\n' &&
          (at > start || writtenStyle(at - 1).sameHeading(style))) {
          addRun(start, at, style)
          addRun(at, at + 1, style.asBody())
          return addRun(at + 1, end, below)
        }
      } else if (start == 0 || text[start - 1] == '\n') {
        // Pushed down from its beginning, a title leaves an empty line above it, and not a large one.
        while (from < end && text[from] == '\n') from++
        addRun(start, from, style.asBody())
      }
    }
    addRun(from, end, style)
  }

  /** The style under a title in [style] which stops at [offset], where its line ends or other words begin. Null if it goes on. */
  private fun below(offset: Int, style: TextStyle): TextStyle? {
    val next = page.value.getOrNull(offset)
    if (next == null || next == '\n') return style.asBody()
    return styleAt(offset).takeUnless { it.sameHeading(style) }
  }

  /** The title which these letters are, all of them: a large initial does not make one. The spaces after them say nothing. */
  private fun titleIn(start: Int, end: Int): TextStyle? {
    val first = styleAt(start).takeIf { it.isHeading() } ?: return null
    var last = end
    while (last > start && page.value[last - 1].isWhitespace()) last--
    if (last == start) return null
    forEachStyle(start, last) { _, _, style -> if (!style.sameHeading(first)) return null }
    return first
  }

  /** Of a character which is already in the list being written. */
  private fun List<TextSpan>.writtenStyle(at: Int): TextStyle {
    for (index in indices.reversed()) {
      val run = this[index]
      if (run.start <= at) return if (run.end > at) run.style else plain
    }
    return plain
  }

  private fun String.hasUnpairedRegionalIndicator(at: Int): Boolean {
    var odd = false
    var offset = at
    while (offset >= 2 && codePointBefore(offset) in 0x1f1e6..0x1f1ff) {
      odd = !odd
      offset -= 2
    }
    return odd
  }

  private fun insertionStyle(offset: Int) =
    insertionStyle(page.value, offset, page.value.getOrNull(offset), { styleAt(offset) }, ::styleAt)

  /** The style of what is typed at [at]: of the letter on its left, but a title and the words under it keep to their own line. */
  private inline fun insertionStyle(
    text: String, at: Int, follows: Char?, following: () -> TextStyle, styleOf: (Int) -> TextStyle,
  ): TextStyle {
    if (at == 0) return following()
    val before = styleOf(at - 1)
    if (text[at - 1] != '\n') return before
    val above = if (at > 1 && text[at - 2] != '\n') styleOf(at - 2) else null
    if (follows != null && follows != '\n') return following()
      .takeIf { before.isHeading() || it.isHeading() || above?.isHeading() == true } ?: before
    // In notes of before, the break which ends a title is a title too. A large line which is empty was made on purpose.
    return if (before.isHeading() && above?.sameHeading(before) == true) before.asBody() else before
  }

  internal fun styleAt(offset: Int): TextStyle {
    val index = runs.binarySearch {
      when {
        it.end <= offset -> -1
        it.start > offset -> 1
        else -> 0
      }
    }
    return runs.getOrNull(index)?.style ?: plain
  }

  private inline fun forEachStyle(start: Int, end: Int, visit: (Int, Int, TextStyle) -> Unit) {
    var cursor = start
    for (run in runs) {
      if (run.end <= start) continue
      if (run.start >= end) break
      if (cursor < run.start) visit(cursor, run.start, plain)
      cursor = minOf(end, run.end)
      visit(maxOf(start, run.start), cursor, run.style)
    }
    if (cursor < end) visit(cursor, end, plain)
  }

  private inline fun rewrite(start: Int, end: Int, count: Int, write: MutableList<TextSpan>.() -> Unit) {
    val delta = count - (end - start)
    runs = buildList {
      for (span in runs) {
        if (span.start >= start) break
        addRun(span.start, minOf(start, span.end), span.style)
      }
      write()
      for (span in runs) {
        if (span.end > end) addRun(maxOf(end, span.start) + delta, span.end + delta, span.style)
      }
    }
  }

  private fun timedReplacement(start: Int, end: Int, count: Int, recordedAt: AudioAnchor?): List<TextAnchor> {
    val anchors = remapAnchors(start, end, count)
    if (recordedAt == null || count == 0) return anchors
    val added = TextAnchor(start, start + count, recordedAt)
    val index = anchors.indexOfFirst { it.start >= start }
    return if (index == -1) anchors + added else anchors.toMutableList().apply { add(index, added) }
  }

  private fun remapAnchors(start: Int, end: Int, count: Int): List<TextAnchor> = buildList {
    val delta = count - (end - start)
    for (anchor in page.anchors) {
      when {
        anchor.end <= start -> add(anchor)
        anchor.start >= end -> add(anchor.copy(start = anchor.start + delta, end = anchor.end + delta))
        anchor.start < start && anchor.end > end && count == 0 -> add(anchor.copy(end = anchor.end + delta))
        else -> {
          if (anchor.start < start) add(anchor.copy(end = start))
          if (anchor.end > end) add(anchor.copy(start = start + count, end = anchor.end + delta))
        }
      }
    }
  }

  private fun remapAnchorsPreserving(start: Int, end: Int, count: Int, nextText: String): List<TextAnchor> = buildList {
    val newLength = nextText.length
    val delta = count - (end - start)
    var prevEnd = 0
    fun snapStart(pos: Int): Int {
      var p = pos.coerceIn(prevEnd, newLength)
      if (p < newLength && nextText[p].isLowSurrogate()) p = (p + 1).coerceAtMost(newLength)
      return p
    }
    fun snapEnd(pos: Int, minStart: Int): Int {
      var p = pos.coerceIn(minStart, newLength)
      if (p < newLength && nextText[p].isLowSurrogate()) {
        p = if (p + 1 <= newLength) p + 1 else (p - 1).coerceAtLeast(minStart)
      }
      return p
    }
    for (anchor in page.anchors) {
      val mappedStart: Int
      val mappedEnd: Int
      when {
        anchor.end <= start -> {
          mappedStart = anchor.start
          mappedEnd = anchor.end
        }
        anchor.start >= end -> {
          mappedStart = anchor.start + delta
          mappedEnd = anchor.end + delta
        }
        anchor.start <= start && anchor.end >= end -> {
          // L'ancora contiene l'intera modifica (es. parola corretta): la conserva riadattando la fine.
          mappedStart = anchor.start
          mappedEnd = anchor.end + delta
        }
        anchor.start < start -> {
          // Inizia prima della modifica e finisce dentro: conserva il tratto prima della modifica.
          mappedStart = anchor.start
          mappedEnd = start
        }
        anchor.end > end -> {
          // Inizia dentro e prosegue dopo la modifica: conserva il tratto dopo la modifica.
          mappedStart = start + count
          mappedEnd = anchor.end + delta
        }
        else -> {
          // Completamente interna al tratto sostituito: preserva solo se il testo è stato sostituito (count > 0)
          // mappando proporzionalmente dentro [start, start + count) senza allargare sul resto.
          if (count <= 0) continue
          val oldSpan = (end - start).coerceAtLeast(1)
          val relStart = ((anchor.start - start).toLong() * count / oldSpan).toInt()
          val relEnd = (((anchor.end - start).toLong() * count + oldSpan - 1) / oldSpan).toInt().coerceAtLeast(relStart + 1)
          mappedStart = (start + relStart).coerceAtMost(start + count)
          mappedEnd = (start + relEnd).coerceAtMost(start + count)
        }
      }
      val safeStart = snapStart(mappedStart)
      val safeEnd = snapEnd(mappedEnd, safeStart)
      if (safeEnd > safeStart) {
        add(anchor.copy(start = safeStart, end = safeEnd))
        prevEnd = safeEnd
      }
    }
  }
}

private fun TextStyle.isHeading() = TextPreset.entries.any { it != TextPreset.BODY && it.size == fontSize && it.bold == bold }

/** A word of a title can be of another colour, or underlined, and it is still that title. */
private fun TextStyle.sameHeading(other: TextStyle) = fontSize == other.fontSize && bold == other.bold

private fun TextStyle.asBody() = copy(bold = false, fontSize = null)

private fun String.isBoundary(offset: Int) = offset == length || !this[offset].isLowSurrogate()

internal fun CharSequence.isValidUtf16(start: Int = 0, end: Int = length): Boolean {
  for (index in start until end) {
    val char = this[index]
    if (char.isHighSurrogate() && getOrNull(index + 1)?.isLowSurrogate() != true) return false
    if (char.isLowSurrogate() && (index == 0 || !this[index - 1].isHighSurrogate())) return false
  }
  return true
}

internal fun MutableList<TextSpan>.addRun(start: Int, end: Int, style: TextStyle) {
  if (start >= end || style == plain) return
  val previous = lastOrNull()
  if (previous != null && previous.end == start && previous.style == style) {
    this[lastIndex] = previous.copy(end = end)
  } else {
    add(TextSpan(start, end, style))
  }
}

private fun normalized(spans: List<TextSpan>): List<TextSpan> {
  if ((1 until spans.size).all { spans[it - 1].end <= spans[it].start }) return spans
  val events = TreeMap<Int, MutableList<Int>>()
  spans.forEachIndexed { index, span ->
    events.getOrPut(span.start) { mutableListOf() }.add(index)
    events.getOrPut(span.end) { mutableListOf() }.add(index)
  }
  val active = TreeMap<Int, TextStyle>()
  return buildList {
    var start = 0
    for ((end, indices) in events) {
      val style = active.values.fold(plain) { a, b ->
        TextStyle(a.bold || b.bold, a.italic || b.italic, a.underline || b.underline, a.strike || b.strike,
          b.fontSize ?: a.fontSize, b.color ?: a.color, b.highlight ?: a.highlight,
          if (b.script == TextScript.NORMAL) a.script else b.script,
          b.font ?: a.font)
      }
      addRun(start, end, style)
      for (index in indices) {
        if (spans[index].start == end) active[index] = spans[index].style else active.remove(index)
      }
      start = end
    }
  }
}
