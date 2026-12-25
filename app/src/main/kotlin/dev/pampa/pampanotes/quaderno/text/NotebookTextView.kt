package dev.pampa.pampanotes.quaderno.text

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.method.MetaKeyKeyListener
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.core.graphics.withClip
import androidx.core.graphics.withSave
import androidx.core.graphics.withTranslation
import dev.antigravity.fluidengine.ui.R as EngineR
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.ParagraphAlignment
import dev.pampa.pampanotes.core.quaderno.model.ParagraphList
import dev.pampa.pampanotes.core.quaderno.model.TextFont
import dev.pampa.pampanotes.core.quaderno.model.TextScript
import dev.pampa.pampanotes.core.quaderno.model.TextTable
import dev.pampa.pampanotes.core.quaderno.text.BODY_SIZE
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.PendingTextEdits
import dev.pampa.pampanotes.core.quaderno.text.TextFormatting
import dev.pampa.pampanotes.core.quaderno.text.TextPreset
import dev.pampa.pampanotes.core.quaderno.text.visibleTextColor
import dev.pampa.pampanotes.quaderno.media.IncomingPhoto
import kotlin.math.roundToInt

/** Where a key would leave the text of a page. */
internal enum class TextEdge { ERASE_BEFORE, ERASE_AFTER, ABOVE, BELOW, BEFORE, AFTER }

@SuppressLint("AppCompatCustomView")
class NotebookTextView(context: Context) : EditText(context) {
  var recordingTime: () -> dev.pampa.pampanotes.core.quaderno.model.AudioAnchor? = { null }
  var onChange: (PageText) -> Unit = {}
  internal var onUnchangedTextMoved: (() -> Unit)? = null
  internal var inputBatch: PendingTextEdits.Batch? = null
    private set
  internal var onInput: () -> Unit = {}
  internal var onSettled: (() -> Unit)? = null
  var onFormattingChange: (TextFormatting) -> Unit = {}
  var onCursorChange: (Int, Int) -> Unit = { _, _ -> }
  var onUndo: () -> Unit = {}
  var onRedo: () -> Unit = {}
  internal var onIncomingPhoto: ((IncomingPhoto) -> Boolean)? = null
  internal var endTypingGroup: () -> Unit = {}
  internal var clipboardError: () -> Unit = {}
  internal var cutIncludesPhoto: () -> Unit = { clipboardError() }
  internal var tableTooTall: (Int) -> Unit = { clipboardError() }
  /** Why these tables cannot stay on the page with this text, as a string to show. */
  internal var tableProblem: (PageText, List<TextTable>) -> Int? = { _, _ -> null }
  /** H11 / D54 · Quando vero, segna il testo copiato negli appunti di sistema come sensibile (`EXTRA_IS_SENSITIVE`). */
  internal var sensitiveClipboard: Boolean = false
  internal var clipboardNoteId: String? = null
  internal var keptCut: CutShelf? = null
  internal var clipboardProtected: (() -> Boolean)? = null
  internal var clipboardAllowed: (() -> Boolean)? = null
  /** N6 · Invocato al tocco su un collegamento esterno sicuro (`https://`, `http://`, `mailto:`). */
  internal var onOpenLink: ((String) -> Unit)? = null
  /** N6 · Invocato al tocco su una tabella nel testo per aprire il foglio di modifica. */
  internal var onEditTable: ((TextTable) -> Unit)? = null
  internal var beyond: TextBeyond? = null
  private val across get() = beyond?.takeIf { it.visible }
  private val clipboard = NotebookClipboard(this)

  private var editor = PageTextEditor()
  private val edits = PendingTextEdits()
  private val afterBatch = ArrayDeque<PageTextEditor.() -> Unit>()
  private val regularFace = resources.getFont(EngineR.font.inter_regular)
  private val boldFace = resources.getFont(EngineR.font.inter_bold)
  private var ready = false
  private var updating = false
  private var changing = false
  private var batching = false
  private var dark = false
  private var paragraphWidth = Int.MAX_VALUE
  private var pressedCheckbox: Int? = null
  private var pressedTable: TextTable? = null
  private var pressedLink: String? = null
  private var pressX = 0f
  private var pressY = 0f
  private var pressDownTime = 0L
  private var pressMoved = false
  private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
  private var lastStart = -1
  private var lastEnd = -1
  private var lastFormatting: TextFormatting? = null

  val pageText: PageText get() = editor.page
  val formatting: TextFormatting get() = editor.formatting
  val isComposingText: Boolean get() = BaseInputConnection.getComposingSpanStart(text) >= 0

  init {
    isSaveEnabled = false
    isSaveFromParentEnabled = false
    importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
    background = null
    gravity = Gravity.TOP or Gravity.START
    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
      InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
    imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
    setSingleLine(false)
    setHorizontallyScrolling(false)
    // Use the paper layout's first-strong rule. Numbers, formulae and empty
    // paragraphs have no strong letter and must not follow the window direction.
    textDirection = TEXT_DIRECTION_FIRST_STRONG_LTR
    isVerticalScrollBarEnabled = false
    minimumHeight = 0
    minimumWidth = 0
    setLineSpacing(0f, 1f)
    setPadding(MARGIN, MARGIN, MARGIN, MARGIN)
    // TextView clips glyphs at its padding, even when they extend beyond their
    // advance (e.g. italic f). Reserve the margin in its drawing clip. Clear
    // the paint's shadow so the native layout and caret still draw in one pass.
    setShadowLayer(MARGIN.toFloat(), 0f, 0f, Color.TRANSPARENT)
    paint.clearShadowLayer()
    // Keep the app's accessibility settings on controls. Document glyphs have fixed
    // coordinates like the handwriting beneath them, including in the printed copy.
    typeface = regularFace
    paint.typeface = regularFace
    if (Build.VERSION.SDK_INT >= 35) {
      isLocalePreferredLineHeightForMinimumUsed = false
      setUseBoundsForWidth(false)
    }
    setTextSize(TypedValue.COMPLEX_UNIT_PX, BASE_SIZE)
    setTextColor(Color.BLACK)
    setSelection(0)
    addTextChangedListener(object : TextWatcher {
      override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {
        if (!updating) onInput()
        changing = true
      }

      override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
        if (!updating) edits.record(start, before, count)
      }

      override fun afterTextChanged(s: Editable) {
        changing = false
        settle()
      }
    })
    ready = true
  }

  fun bind(page: PageText, dark: Boolean): Boolean {
    if (page != editor.page && page.copy(anchors = editor.page.anchors) == editor.page) {
      editor.updateAnchors(page.anchors)
    }
    val changed = page != editor.page
    if (changed && (changing || batching || edits.pending || isComposingText)) return false
    if (this.dark != dark) {
      this.dark = dark
      setTextColor(visibleTextColor(Color.BLACK, dark))
      text.getSpans(0, length(), RunSpan::class.java).forEach { it.dark = dark }
      text.getSpans(0, length(), LinkStyleSpan::class.java).forEach { it.dark = dark }
      invalidate()
    }
    if (changed) {
      val old = editor.page
      val newText = page.value != old.value
      // Prefix/suffix matching alone places the caret above a photo on an empty
      // paragraph, and can pick the wrong LF among consecutive empty lines.
      val insertion = if (page.value.length == old.value.length + 1 && page.figures.size == old.figures.size + 1) {
        val known = old.figures.mapNotNullTo(hashSetOf()) { it.imageId }
        page.figures.singleOrNull { it.imageId != null && it.imageId !in known }?.offset?.takeIf { at ->
          page.value.regionMatches(0, old.value, 0, at) &&
            page.value.regionMatches(at + 1, old.value, at, old.value.length - at)
        }
      } else null
      editor = PageTextEditor(page)
      render(newText, insertedAt = insertion)
    }
    settle()
    return true
  }

  fun toggleBold() = command(PageTextEditor::toggleBold)
  fun toggleItalic() = command(PageTextEditor::toggleItalic)
  fun toggleUnderline() = command(PageTextEditor::toggleUnderline)
  fun toggleStrike() = command(PageTextEditor::toggleStrike)
  fun setFontSize(size: Float?) = command { format { it.copy(fontSize = size) } }
  fun setInkColor(color: Int?) = command { format { it.copy(color = color) } }
  fun setHighlight(color: Int?) = command { format { it.copy(highlight = color) } }
  fun clearFormatting() = command(PageTextEditor::clearFormatting)
  fun applyPreset(preset: TextPreset) = command { applyPreset(preset) }
  fun setFont(font: TextFont) = command { setFont(font) }
  fun toggleScript(script: TextScript) = command { toggleScript(script) }
  fun setAlignment(alignment: ParagraphAlignment) = command { setAlignment(alignment) }
  fun setLineSpacing(percent: Int) = command { setLineSpacing(percent) }
  fun toggleQuote() = command(PageTextEditor::toggleQuote)
  fun changeIndent(delta: Int) = command { changeIndent(delta) }
  fun toggleList(list: ParagraphList) = command { toggleList(list) }
  fun toggleChecked() = command(PageTextEditor::toggleChecked)

  fun focusForTyping(showKeyboard: Boolean = true): Boolean {
    if (!isEnabled || !requestFocus()) return false
    if (showKeyboard) post {
      if (isFocused) context.getSystemService(InputMethodManager::class.java)?.showSoftInput(this, 0)
    }
    return true
  }

  fun cursorRect(): Rect? {
    val lines = layout ?: return null
    val offset = selectionEnd
    if (offset !in 0..lines.text.length) return null
    val line = lines.getLineForOffset(offset)
    val x = totalPaddingLeft + lines.caretHorizontal(offset).roundToInt() - scrollX
    val y = totalPaddingTop - scrollY
    return Rect(x, y + lines.getLineTop(line), x + 1, y + lines.textBottom(line))
  }

  /** Nothing is being written at this moment: no word which the keyboard still holds, no group of its changes. */
  internal val settled get() = !changing && !batching && !updating && !edits.pending && !isComposingText

  internal var publishingComposition = false
    private set

  // Save the visible word without ending Android's composition. A late commit still
  // replaces it. The editable, style at the caret and original edit ranges stay live.
  internal fun publishBeforeLeaving() {
    if (!isComposingText) {
      finishEditing()
      return
    }
    if (changing || updating || publishingComposition) return
    val visible = edits.preview(editor, text, recordingTime()) ?: return
    inputBatch = edits.batch(editor.page.value)
    publishingComposition = true
    try { onChange(visible) } finally {
      inputBatch = null
      publishingComposition = false
    }
  }

  fun finishEditing() {
    val composing = isComposingText
    val batch = batching
    if (composing) clearComposingText()
    batching = false
    edgesAfterBatch.clear()
    settle()
    if (batch) {
      while (afterBatch.isNotEmpty()) command(afterBatch.removeFirst())
    }
    if ((composing || batch) && isFocused) context.getSystemService(InputMethodManager::class.java)?.restartInput(this)
  }

  override fun onBeginBatchEdit() {
    super.onBeginBatchEdit()
    batching = true
  }

  override fun onEndBatchEdit() {
    super.onEndBatchEdit()
    batching = false
    settle()
    while (!batching && afterBatch.isNotEmpty()) command(afterBatch.removeFirst())
    if (batching || edgesAfterBatch.isEmpty()) return
    val edges = edgesAfterBatch.toList()
    edgesAfterBatch.clear()
    val writtenAfter = selectionEnd != 0 && selectionEnd != length()
    for ((i, edge) in edges.withIndex()) {
      if (i == 0 && writtenAfter && settled) onTextEdge?.invoke(edge)
      // The first one has taken away what was between the two pages: the others are in the middle of the text now.
      else if (!atEdge(edge) && settled && !writtenAfter) when (edge) {
        TextEdge.ERASE_BEFORE -> super.onKeyDown(KeyEvent.KEYCODE_DEL, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
        TextEdge.ERASE_AFTER -> super.onKeyDown(KeyEvent.KEYCODE_FORWARD_DEL, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_FORWARD_DEL))
        else -> Unit
      }
    }
  }

  override fun onSelectionChanged(selStart: Int, selEnd: Int) {
    super.onSelectionChanged(selStart, selEnd)
    settle()
  }

  override fun onConfigurationChanged(newConfig: Configuration) {
    super.onConfigurationChanged(newConfig)
    // TextView can reapply the new system bold setting to an already open editor.
    if (paint.typeface != regularFace) {
      paint.typeface = regularFace
      requestLayout()
      invalidate()
    }
  }

  override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
    super.onFocusChanged(focused, direction, previouslyFocusedRect)
    if (ready && !focused) {
      val retiring = edits.published
      finishEditing()
      if (retiring) invalidatePageInput()
    }
  }

  override fun onDetachedFromWindow() {
    finishEditing()
    invalidatePageInput()
    super.onDetachedFromWindow()
  }

  internal fun movePageInput() = clipboard.movePageInput()

  /** Who has chosen how to write goes on like that where the caret has gone, if there is no letter there which says it. */
  internal fun writeLike(style: dev.pampa.pampanotes.core.quaderno.model.TextStyle) {
    if (!settled || selectionStart != selectionEnd || editor.formatting.style == style) return
    editor.format { style }
    notifySelection()
  }

  internal fun invalidatePageInput() {
    editor.forgetErasedTitle()
    clipboard.invalidatePageInput()
  }

  override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
    if (!isEnabled) return null
    val input = super.onCreateInputConnection(outAttrs) ?: return null
    return clipboard.connection(outAttrs, input)
  }

  /** With the keys, while nobody is writing: words go where the first letter would go, a photo on the sheet. */
  internal fun pasteOnSheet(plain: Boolean) = reportClipboard(clipboard.paste(plain) { focusForTyping(false) })

  internal fun pastePhoto(): Boolean = clipboard.paste(imageOnly = true) == NotebookClipboard.Result.DONE

  private fun reportClipboard(result: NotebookClipboard.Result) {
    when (result) {
      NotebookClipboard.Result.DONE, NotebookClipboard.Result.TABLE -> Unit
      NotebookClipboard.Result.FAILED -> clipboardError()
      NotebookClipboard.Result.PHOTO -> cutIncludesPhoto()
    }
  }

  /** The tables of [clip] are tried on the page as it would be, with the words and the styles which they would meet there. */
  internal fun pasteProblem(clip: PageText, rejoin: Boolean): Int? {
    val next = editor.trial()
    if (!rejoin) next.forgetCut()
    // What cannot be pasted at all is refused by the paste itself.
    if (!next.pasteClipboard(clip)) return null
    val before = editor.page.tables.mapTo(HashSet()) { it.id }
    return tableProblem(next.page, next.page.tables.filter { it.id !in before })
  }

  /** As [pasteProblem], where [clip] takes the place of words which are on more pages. */
  internal fun pasteProblem(clip: PageText, words: TextBeyond): Int? {
    val next = words.after { pasteClipboard(clip) } ?: return null
    val before = words.whole()?.before?.tables.orEmpty().mapTo(HashSet()) { it.id }
    return tableProblem(next, next.tables.filter { it.id !in before })
  }

  internal fun replaceSelection(fragment: PageText?, rejoin: Boolean = false, moved: Boolean = false): Boolean {
    finishEditing()
    val previous = editor.page
    if (fragment != null) {
      if (!rejoin) editor.forgetCut()
      if (!(if (moved) editor.pasteMoved(fragment) else editor.pasteClipboard(fragment, recordingTime()))) return false
    } else {
      if (editor.selectionStart == editor.selectionEnd) return false
      editor.cutSelection()
    }
    render(true, editor.selectionEnd)
    if (editor.page != previous) {
      endTypingGroup()
      try { onChange(editor.page) } finally { endTypingGroup() }
    }
    notifySelection()
    return true
  }

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    val width = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
    if (ready && width != paragraphWidth && !changing && !edits.pending && !isComposingText) {
      paragraphWidth = width
      if (editor.page.paragraphs.isNotEmpty()) text.applyParagraphs(editor.page, width)
      if (editor.page.tables.isNotEmpty()) text.applyTables(editor.page.tables, width, regularFace, boldFace)
    }
    super.onMeasure(widthMeasureSpec, heightMeasureSpec)
  }

  private val drawClip = android.graphics.Rect()

  override fun onDraw(canvas: Canvas) {
    val lines = layout ?: return super.onDraw(canvas)
    val styled = editor.page.paragraphs.isNotEmpty()
    val hasTables = editor.page.tables.isNotEmpty()
    val selected = hasSelection()
    if (!selected && !styled && editor.page.figures.isEmpty() && !hasTables) return super.onDraw(canvas)
    canvas.withSave {
      if (editor.page.figures.isNotEmpty() || hasTables) lines.clipPhotoSpaces(canvas, totalPaddingTop)
      val atEnd = isFocused && isCursorVisible && selectionStart == lines.text.length && selectionEnd == selectionStart
      val shift = if (styled && atEnd) lines.caretHorizontal(selectionEnd) - lines.getPrimaryHorizontal(selectionEnd) else 0f
      canvas.getClipBounds(drawClip)
      val y = totalPaddingTop + lines.getLineTop(lines.lineCount - 1)
      if (selected) {
        // A trailing space can extend a native selection beyond the last glyph.
        // In the two margins draw only the glyphs, without the selection path.
        val left = totalPaddingLeft
        val right = width - totalPaddingRight
        canvas.withClip(left, drawClip.top, right, drawClip.bottom) { super.onDraw(canvas) }
        if (drawClip.left < left || drawClip.right > right) canvas.withSave {
          if (clipOutRect(left, drawClip.top, right, drawClip.bottom)) {
            translate(left.toFloat(), totalPaddingTop.toFloat())
            lines.draw(this)
          }
        }
      } else if (shift == 0f || y >= drawClip.bottom) {
        super.onDraw(canvas)
      } else {
        // Keep the native blinking caret on the empty list row. No sentinel
        // character is inserted into the text or exposed to the IME.
        canvas.withClip(drawClip.left, drawClip.top, drawClip.right, y) { super.onDraw(canvas) }
        canvas.withClip(drawClip.left, y, drawClip.right, drawClip.bottom) {
          translate(shift, 0f)
          super.onDraw(canvas)
        }
      }
      if (styled) canvas.withTranslation(totalPaddingLeft.toFloat(), totalPaddingTop.toFloat()) {
        lines.drawExtraMargins(canvas)
      }
    }
    if (hasTables) {
      val avail = paragraphWidth.takeIf { it < Int.MAX_VALUE } ?: (width - paddingLeft - paddingRight)
      lines.drawTables(
        canvas, editor.page.tables, avail, regularFace, boldFace, dark, totalPaddingLeft, totalPaddingTop, drawClip,
      )
    }
  }

  /**
   * N1 · La casella di una lista di controllo sotto un punto del foglio, con qualunque strumento: le coordinate del testo
   * sono quelle del foglio (il campo è largo quanto la pagina e la segue scalato dall'angolo).
   */
  fun checkboxAt(point: dev.pampa.pampanotes.core.quaderno.input.SheetPoint): Int? =
    checkboxAt(point.x.toFloat(), point.y.toFloat())

  private fun checkboxAt(x: Float, y: Float): Int? {
    if (isComposingText || edits.pending || batching || !isEnabled) return null
    val lines = layout ?: return null
    if (!x.isFinite() || !y.isFinite()) return null
    return text.checkboxAt(lines, x + scrollX - totalPaddingLeft, y.toInt() + scrollY - totalPaddingTop)
  }

  /** N1 · Spunta o toglie la spunta della casella di [offset], come il tocco nello strumento testo. */
  fun toggleCheckbox(offset: Int) = command { toggleCheckedAt(offset) }

  /** N6 · Trova un URL sicuro sotto [point] in coordinate foglio. */
  fun linkAt(point: dev.pampa.pampanotes.core.quaderno.input.SheetPoint): String? =
    linkAt(point.x.toFloat(), point.y.toFloat())

  private fun linkAt(x: Float, y: Float): String? {
    if (isComposingText || edits.pending || batching) return null
    val lines = layout ?: return null
    if (!x.isFinite() || !y.isFinite()) return null
    return text.linkAt(lines, x + scrollX - totalPaddingLeft, y.toInt() + scrollY - totalPaddingTop)
  }

  /** N6 · Trova una tabella nel testo sotto [point] in coordinate foglio. */
  fun tableAt(point: dev.pampa.pampanotes.core.quaderno.input.SheetPoint): TextTable? =
    tableAt(point.x.toFloat(), point.y.toFloat())

  private fun tableAt(x: Float, y: Float): TextTable? {
    if (editor.page.tables.isEmpty() || isComposingText || edits.pending || batching) return null
    val lines = layout ?: return null
    if (!x.isFinite() || !y.isFinite()) return null
    val avail = paragraphWidth.takeIf { it < Int.MAX_VALUE } ?: (width - paddingLeft - paddingRight)
    return lines.tableAt(editor.page.tables, avail, x + scrollX - totalPaddingLeft, y + scrollY - totalPaddingTop)
  }

  @SuppressLint("ClickableViewAccessibility")
  override fun onTouchEvent(event: MotionEvent): Boolean {
    fun checkbox(): Int? = checkboxAt(event.x, event.y)
    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        pressedCheckbox = checkbox()
        pressedTable = if (pressedCheckbox == null && onEditTable != null) tableAt(event.x, event.y) else null
        pressedLink = if (pressedCheckbox == null && pressedTable == null && onOpenLink != null) linkAt(event.x, event.y) else null
        pressX = event.x
        pressY = event.y
        pressDownTime = event.eventTime
        pressMoved = false
      }
      MotionEvent.ACTION_MOVE -> {
        if (!pressMoved && kotlin.math.hypot((event.x - pressX).toDouble(), (event.y - pressY).toDouble()) > touchSlop) {
          pressMoved = true
        }
      }
      MotionEvent.ACTION_CANCEL -> {
        pressedCheckbox = null
        pressedTable = null
        pressedLink = null
      }
    }
    val pressed = pressedCheckbox
    if (pressed != null) {
      if (event.actionMasked == MotionEvent.ACTION_UP) {
        pressedCheckbox = null
        if (checkbox() == pressed) command { toggleCheckedAt(pressed) }
      }
      return true
    }
    val table = pressedTable
    if (table != null) {
      if (event.actionMasked == MotionEvent.ACTION_UP) {
        pressedTable = null
        if (!pressMoved && event.eventTime - pressDownTime <= 350L && tableAt(event.x, event.y)?.id == table.id) {
          finishEditing()
          onEditTable?.invoke(table)
        }
      }
      return true
    }
    val handled = super.onTouchEvent(event)
    if (event.actionMasked == MotionEvent.ACTION_UP) {
      // Also where the words which are chosen on this page end: a touch there is not one end which moves.
      if (!pressMoved && selectionStart == selectionEnd) across?.clear()
      val url = pressedLink
      pressedLink = null
      if (url != null && !pressMoved && event.eventTime - pressDownTime <= 350L &&
        selectionStart == selectionEnd && linkAt(event.x, event.y) == url
      ) {
        onOpenLink?.invoke(url)
      }
    }
    return handled
  }

  override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
    if (shortcut(keyCode, event)) return true
    // Android writes in the text itself that Shift is held down, and another page is another text: it goes on choosing there too.
    val forgotten = event.isShiftPressed && keyCode in CARET_KEYS && MetaKeyKeyListener.getMetaState(text, KeyEvent.META_SHIFT_ON) == 0
    if (forgotten) keyListener?.onKeyDown(this, text, KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT))
    return super.onKeyDown(keyCode, event).also { if (forgotten) MetaKeyKeyListener.resetMetaState(text) }
  }

  override fun onKeyShortcut(keyCode: Int, event: KeyEvent): Boolean =
    shortcut(keyCode, event) || super.onKeyShortcut(keyCode, event)

  /** Backspace at the beginning of a line. True when there was a sign to take away, and the line does not join the one above yet. */
  internal fun eraseMarker(): Boolean {
    val at = selectionEnd
    if (!isEnabled || isComposingText || edits.pending || selectionStart != at || !editor.hasMarkerBefore(at)) return false
    // A keyboard can move the cursor in the same breath, before this is done.
    command { eraseMarker(at) }
    return true
  }

  /** D78 · A key at one of the two ends of the text, where it goes on in another page. True when it was for that page. */
  internal var onTextEdge: ((TextEdge) -> Boolean)? = null

  internal fun eraseBefore(): Boolean =
    // In the middle of a sentence there is no sign to take away, whatever its line looks like.
    if (selectionStart == 0 && selectionEnd == 0 && comesFromAbove()) atEdge(TextEdge.ERASE_BEFORE)
    else eraseMarker() || atEdge(TextEdge.ERASE_BEFORE)
  internal fun eraseAfter(): Boolean = atEdge(TextEdge.ERASE_AFTER)

  /** The return at the end of this text begins the next page: below it nothing can be seen. */
  internal var goesOn: () -> Boolean = { false }
  /** What was written here is still to be put where it has room, and with it who writes. */
  internal var goingOn: () -> Boolean = { false }
  /** The first line of this text began on the page before. */
  internal var comesFromAbove: () -> Boolean = { false }
  /** The end of what can be seen of the text. */
  internal val shownEnd get() = if (length() > 0 && text[length() - 1] == '\n' && goesOn()) length() - 1 else length()

  private val edgesAfterBatch = ArrayDeque<TextEdge>()
  /** Whether there is another page of this text on that side. */
  internal var hasTextBeyond: (TextEdge) -> Boolean = { false }

  private fun atEdge(edge: TextEdge): Boolean {
    val at = selectionEnd
    if (!isEnabled || selectionStart != at || at !in 0..length()) return false
    val there = when (edge) {
      TextEdge.ERASE_BEFORE, TextEdge.BEFORE -> at == 0
      // Before the return which nobody sees, Delete takes that away as any other letter.
      TextEdge.ERASE_AFTER -> at == length()
      TextEdge.AFTER -> at >= shownEnd
      TextEdge.ABOVE -> layout?.getLineForOffset(at) == 0
      TextEdge.BELOW -> layout?.let { it.getLineForOffset(at) >= it.getLineForOffset(shownEnd) } == true
    }
    if (!there || onTextEdge == null) return false
    if (batching && !changing && !updating && !edits.pending && !isComposingText) {
      if (!hasTextBeyond(edge)) return false
      // The keyboard is in the middle of its commands: this one is done when it has finished.
      edgesAfterBatch.addLast(edge)
      return true
    }
    return settled && onTextEdge?.invoke(edge) == true
  }

  /** Where Shift and an arrow would leave the page: the end which moves is the last one which was put. */
  private fun extends(keyCode: Int): Boolean {
    val at = selectionEnd
    val lines = layout ?: return false
    if (!isEnabled || at !in 0..length() || !settled) return false
    val edge = when (keyCode) {
      KeyEvent.KEYCODE_DPAD_UP -> TextEdge.ABOVE.takeIf { lines.getLineForOffset(at) == 0 }
      KeyEvent.KEYCODE_DPAD_DOWN -> TextEdge.BELOW.takeIf { lines.getLineForOffset(at) >= lines.getLineForOffset(shownEnd) }
      KeyEvent.KEYCODE_DPAD_LEFT -> TextEdge.BEFORE.takeIf { at == 0 }
      KeyEvent.KEYCODE_DPAD_RIGHT -> TextEdge.AFTER.takeIf { at >= shownEnd }
      else -> null
    } ?: return false
    return beyond?.extend(edge) == true
  }

  /** The words of more pages go away before a key, or the keyboard, writes something in their place. */
  internal fun eraseBeyond(): Boolean {
    val words = across ?: return false
    if (words.hasPhoto) cutIncludesPhoto() else if (!words.erase()) clipboardError()
    return true
  }

  /** The keyboard on the screen sees only this page. Where it is in the middle of its commands, and takes the caret to the end of the words chosen here, it is about to erase them. */
  internal fun aboutToErase(start: Int, end: Int) =
    across != null && batching && hasSelection() && start == end && end == maxOf(selectionStart, selectionEnd)

  /** The words which are chosen on this page, and with them the other ones. */
  internal fun choosesBeyond(start: Int, end: Int) = across != null && hasSelection() &&
    minOf(start, end) == minOf(selectionStart, selectionEnd) && maxOf(start, end) == maxOf(selectionStart, selectionEnd)

  private fun acrossPages(keyCode: Int, event: KeyEvent): Boolean {
    val alone = !event.isCtrlPressed && !event.isAltPressed && !event.isMetaPressed
    if (event.isShiftPressed) {
      if (keyCode in CARET_KEYS) across?.toMovingEnd()
      if (alone && extends(keyCode)) return true
    }
    val words = across ?: return false
    when (keyCode) {
      KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL -> if (event.repeatCount == 0) {
        if (keyCode == KeyEvent.KEYCODE_FORWARD_DEL && event.isShiftPressed) onTextContextMenuItem(android.R.id.cut) else eraseBeyond()
      }
      KeyEvent.KEYCODE_ESCAPE -> if (alone) words.clear() else return false
      // In more lines it moves them, and does not take their place.
      KeyEvent.KEYCODE_TAB -> if (alone) changeIndent(if (event.isShiftPressed) -1 else 1) else return false
      KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT -> {
        if (!alone || event.isShiftPressed) return false
        words.collapse(toStart = keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_LEFT)
      }
      else -> {
        // With the Alt on the right «@» and «€» are letters like the others.
        if (event.isCtrlPressed || event.isMetaPressed || event.unicodeChar == 0) return false
        eraseBeyond()
        // The key goes on, and writes where they were. A photo between them has stopped it.
        return across != null
      }
    }
    return true
  }

  private fun shortcut(keyCode: Int, event: KeyEvent): Boolean {
    if (acrossPages(keyCode, event)) return true
    if (event.hasNoModifiers()) {
      if (keyCode == KeyEvent.KEYCODE_DEL && eraseBefore()) return true
      val edge = when (keyCode) {
        KeyEvent.KEYCODE_FORWARD_DEL -> TextEdge.ERASE_AFTER
        KeyEvent.KEYCODE_DPAD_UP -> TextEdge.ABOVE
        KeyEvent.KEYCODE_DPAD_DOWN -> TextEdge.BELOW
        KeyEvent.KEYCODE_DPAD_LEFT -> TextEdge.BEFORE
        KeyEvent.KEYCODE_DPAD_RIGHT -> TextEdge.AFTER
        else -> null
      }
      if (edge != null && atEdge(edge)) return true
    }
    if (keyCode == KeyEvent.KEYCODE_TAB && !event.isAltPressed && !event.isCtrlPressed &&
      !event.isMetaPressed && !isComposingText && formatting.paragraph.list != ParagraphList.NONE) {
      changeIndent(if (event.isShiftPressed) -1 else 1)
      return true
    }
    if (!event.isCtrlPressed && !event.isMetaPressed) return false
    // Lotto E · Scorciatoie Book Cover Keyboard per titoli (Ctrl+Alt sinistra + 1/2/3/0, mai AltGr destro).
    if (event.isAltPressed && (event.metaState and KeyEvent.META_ALT_RIGHT_ON) == 0 && !event.isShiftPressed) {
      val preset = when (keyCode) {
        KeyEvent.KEYCODE_1 -> TextPreset.TITLE
        KeyEvent.KEYCODE_2 -> TextPreset.SUBTITLE
        KeyEvent.KEYCODE_3 -> TextPreset.HEADING_3
        KeyEvent.KEYCODE_0 -> TextPreset.BODY
        else -> return false
      }
      if (event.repeatCount == 0) applyPreset(preset)
      return true
    }
    if (event.isAltPressed) return false
    if (event.isShiftPressed) {
      when (keyCode) {
        KeyEvent.KEYCODE_X -> if (event.repeatCount == 0) toggleStrike()
        KeyEvent.KEYCODE_7 -> if (event.repeatCount == 0) toggleList(ParagraphList.NUMBERED)
        KeyEvent.KEYCODE_8 -> if (event.repeatCount == 0) toggleList(ParagraphList.BULLET)
        KeyEvent.KEYCODE_9 -> if (event.repeatCount == 0) toggleList(ParagraphList.CHECKLIST)
        KeyEvent.KEYCODE_V -> if (event.repeatCount == 0) onTextContextMenuItem(android.R.id.pasteAsPlainText)
        KeyEvent.KEYCODE_Z -> history(true)
        else -> return false
      }
      return true
    }
    when (keyCode) {
      KeyEvent.KEYCODE_A -> if (event.repeatCount == 0) onTextContextMenuItem(android.R.id.selectAll)
      KeyEvent.KEYCODE_C -> if (event.repeatCount == 0) onTextContextMenuItem(android.R.id.copy)
      KeyEvent.KEYCODE_X -> if (event.repeatCount == 0) onTextContextMenuItem(android.R.id.cut)
      KeyEvent.KEYCODE_V -> if (event.repeatCount == 0) onTextContextMenuItem(android.R.id.paste)
      // Held down, they would go on and off.
      KeyEvent.KEYCODE_B -> if (event.repeatCount == 0) toggleBold()
      KeyEvent.KEYCODE_I -> if (event.repeatCount == 0) toggleItalic()
      KeyEvent.KEYCODE_U -> if (event.repeatCount == 0) toggleUnderline()
      KeyEvent.KEYCODE_Z -> history(false)
      KeyEvent.KEYCODE_Y -> history(true)
      else -> return false
    }
    return true
  }

  override fun onTextContextMenuItem(id: Int): Boolean {
    if (!isEnabled) return false
    // Once it is the page, and the second time all the text which goes through it.
    if (id == android.R.id.selectAll && minOf(selectionStart, selectionEnd) == 0 && maxOf(selectionStart, selectionEnd) >= shownEnd &&
      beyond?.everything() == true) return true
    when {
      id == android.R.id.undo -> history(false)
      id == android.R.id.redo -> history(true)
      id == android.R.id.cut || id == android.R.id.copy ->
        reportClipboard(clipboard.copy(cut = id == android.R.id.cut))
      id == android.R.id.paste || id == android.R.id.pasteAsPlainText ->
        reportClipboard(clipboard.paste(plain = id == android.R.id.pasteAsPlainText))
      Build.VERSION.SDK_INT >= 34 && id == android.R.id.bold -> toggleBold()
      Build.VERSION.SDK_INT >= 34 && id == android.R.id.italic -> toggleItalic()
      Build.VERSION.SDK_INT >= 34 && id == android.R.id.underline -> toggleUnderline()
      else -> return super.onTextContextMenuItem(id)
    }
    return true
  }

  private fun history(redo: Boolean) {
    beyond?.clear()
    finishEditing()
    if (redo) onRedo() else onUndo()
  }

  private fun command(action: PageTextEditor.() -> Unit) {
    across?.let { words ->
      if (!words.change(action)) clipboardError()
      return
    }
    if (batching) {
      afterBatch.addLast(action)
      return
    }
    finishEditing()
    val before = editor.page
    editor.action()
    if (editor.page != before) {
      render(false)
      onChange(editor.page)
    }
    notifySelection()
  }

  private fun settle() {
    if (!ready || updating || changing || batching) return
    if (isComposingText) {
      composedSigns = composedSigns()
      notifyCursor()
      return
    }
    val signs = composedSigns
    composedSigns = null
    var typedOver: PageText? = null
    if (edits.pending) {
      val before = editor.page
      val links = edits.needsLinkScan(before.value, text)
      val batch = edits.batch(before.value)
      val valid = edits.commit(editor, text, recordingTime())
      render(!valid, refreshLinks = !valid || links)
      if (editor.page != before || batch?.reconciling == true ||
        (batch?.shiftsOffsets == true && onUnchangedTextMoved != null)) {
        inputBatch = batch
        try {
          if (editor.page != before || batch?.reconciling == true) onChange(editor.page)
          else onUnchangedTextMoved?.invoke()
        } finally { inputBatch = null }
        if (valid) typedOver = before
      }
    }
    notifySelection()
    typedOver?.let { before -> edits.inserted?.let { finishTypedLine(before, it, signs) } }
    onSettled?.let { complete ->
      onSettled = null
      complete()
    }
  }

  /** The signs of a list which begins, or the return which ends one. A change of its own: Undo gives back what was typed. */
  private fun finishTypedLine(before: PageText, written: PendingTextEdits.Insertion, signs: String?) {
    val end = written.start + written.count
    if (selectionStart != end || selectionEnd != end || end > editor.page.value.length) return
    // One key, or the space after signs which the keyboard was still holding. Pasted together they stay words.
    val typed = written.last == 1 ||
      signs != null && written.count == signs.length + 1 && editor.page.value.startsWith("$signs ", written.start)
    if (!typed || !editor.startTypedList() && !(written.count == 1 && editor.endEmptyItem(before, written.start))) return
    render(true, editor.selectionEnd)
    endTypingGroup()
    try { onChange(editor.page) } finally { endTypingGroup() }
    notifySelection()
  }

  private var composedSigns: String? = null
  private fun composedSigns(): String? {
    val start = BaseInputConnection.getComposingSpanStart(text)
    val end = BaseInputConnection.getComposingSpanEnd(text)
    return if (start in 0 until end && end - start <= 3) text.substring(start, end) else null
  }

  private fun notifySelection() {
    if (selectionStart == selectionEnd && selectionEnd == length() && shownEnd < length() && !goingOn()) {
      // Under the last line of a page there is only the return which begins the next one: a finger put there means that line.
      updating = true
      try { setSelection(shownEnd) } finally { updating = false }
    }
    val start = selectionStart
    val end = selectionEnd
    if (start !in 0..editor.page.value.length || end !in 0..editor.page.value.length) return
    beyond?.selectionMoved(start, end)
    editor.select(start, end)
    if (editor.selectionStart != start || editor.selectionEnd != end) {
      updating = true
      try { setSelection(editor.selectionStart, editor.selectionEnd) } finally { updating = false }
    }
    val current = editor.formatting
    if (current != lastFormatting) {
      lastFormatting = current
      onFormattingChange(current)
    }
    notifyCursor()
  }

  private fun notifyCursor() {
    val start = selectionStart
    val end = selectionEnd
    if (start < 0 || end < 0) return
    if (start != lastStart || end != lastEnd) {
      lastStart = start
      lastEnd = end
      onCursorChange(start, end)
    }
  }

  private fun render(
    replaceText: Boolean, caret: Int? = null, insertedAt: Int? = null, refreshLinks: Boolean = true,
  ) {
    updating = true
    try {
      if (replaceText) {
        val old = text.toString()
        val value = editor.page.value
        val prefix = old.commonPrefixWith(value).length
        val suffix = old.substring(prefix).commonSuffixWith(value.substring(prefix)).length
        val left = minOf(selectionStart, selectionEnd)
        fun position(offset: Int) = when {
          offset < 0 -> 0
          insertedAt != null -> if (offset > insertedAt || left == insertedAt) offset + 1 else offset
          old.isEmpty() -> 0
          offset >= old.length - suffix -> value.length - (old.length - offset)
          else -> minOf(offset, prefix)
        }.coerceIn(0, value.length)
        val start = caret ?: position(selectionStart)
        val end = caret ?: position(selectionEnd)
        setText(editor.page.value)
        editor.select(start, end)
        setSelection(editor.selectionStart, editor.selectionEnd)
      }
      val spanWidth = paragraphWidth.takeIf { it < Int.MAX_VALUE } ?: 952
      text.applyEditedPageSpans(editor, spanWidth, boldFace, dark, regularFace, refreshLinks)
    } finally {
      updating = false
    }
  }

  companion object {
    const val BASE_SIZE = BODY_SIZE
    const val MARGIN = 64
    private val CARET_KEYS = setOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
      KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN)
  }
}
