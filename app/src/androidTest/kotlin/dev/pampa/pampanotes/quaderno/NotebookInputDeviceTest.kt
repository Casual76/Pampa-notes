package dev.pampa.pampanotes.quaderno

import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.MotionEvent
import android.view.View.MeasureSpec
import android.view.inputmethod.EditorInfo
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.PhotoCursor
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.quaderno.text.layoutFigures
import dev.pampa.pampanotes.quaderno.text.NotebookTextView
import dev.pampa.pampanotes.quaderno.text.paperLayout
import dev.pampa.pampanotes.quaderno.text.textBottom
import dev.pampa.pampanotes.core.quaderno.model.TextFigure
import dev.pampa.pampanotes.core.quaderno.model.TextSpan
import dev.pampa.pampanotes.core.quaderno.model.TextStyle
import dev.pampa.pampanotes.quaderno.output.PrintText
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NotebookInputDeviceTest {
  private val runner = InstrumentationRegistry.getInstrumentation()
  private val context = runner.targetContext
  @get:Rule val folder = TemporaryFolder(context.cacheDir)

  private fun onMain(block: () -> Unit) {
    var failure: Throwable? = null
    runner.runOnMainSync { failure = runCatching(block).exceptionOrNull() }
    failure?.let { throw it }
  }

  private fun view(page: NotePage, tools: NotebookTools) = NotebookSheet(context).apply {
    bind(page, tools, dark = false, paginated = true)
    measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    layout(0, 0, 1080, 780)
  }

  @Test fun hardwareKeysAndLastImeBatchReachOnlyTheEditedPage() = runBlocking {
    assumeTrue(context.packageName == "dev.pampa.pampanotes.quaderno")
    val store = NotebookStore(folder.newFolder())
    val note = store.save(NotebookDocument(pages = listOf(NotePage(), NotePage(text = PageText("Altra"))), paginated = true))
    val session = NotebookSession(note, store::save)
    val tools = NotebookTools(selected = EditorTool.TEXT)
    val typed = "abcdefghijklmnopqrstuvwxyz0123456789"
    lateinit var sheet: NotebookSheet
    onMain {
      sheet = view(session.state.value.page, tools)
      sheet.commitPage = { before, edit -> session.editFrom(before, edit) }
    }
    val keyboard = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
    typed.chunked(4).forEach { group ->
      val keys = requireNotNull(keyboard.getEvents(group.toCharArray()))
      onMain {
        keys.forEach { sheet.editor.dispatchKeyEvent(it) }
        sheet.bind(session.state.value.page, tools, false, true)
      }
    }
    onMain {
      assertEquals(typed, sheet.editor.text.toString())
      val input = requireNotNull(sheet.editor.onCreateInputConnection(EditorInfo()))
      input.beginBatchEdit()
      input.commitText(" à", 1)
      session.showPage(1)
      sheet.bind(session.state.value.page, tools, false, true)
      input.endBatchEdit()
      assertEquals(0, sheet.editor.selectionEnd)
      assertEquals("Altra", sheet.editor.text.toString())
      input.closeConnection()
    }
    assertTrue(withTimeout(30_000) { session.flush() })
    val saved = store.load(note.info.id)
    assertEquals(listOf(typed + " à", "Altra"), saved.pages.map { it.text.value })
    assertTrue(session.finishIfSaved(saved.revision))
  }

  @Test fun inlinePictureSharesThePrintedLineAndCanBePinnedAfterMoreTyping() = runBlocking {
    assumeTrue(context.packageName == "dev.pampa.pampanotes.quaderno")
    val store = NotebookStore(folder.newFolder())
    val imageFile = folder.newFile()
    val bitmap = android.graphics.Bitmap.createBitmap(20, 10, android.graphics.Bitmap.Config.ARGB_8888)
    try {
      bitmap.eraseColor(android.graphics.Color.CYAN)
      imageFile.outputStream().use { assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }
    } finally { bitmap.recycle() }
    val page = NotePage(text = PageText("PrismaLuce"))
    val note = store.save(NotebookDocument(pages = listOf(page), paginated = true))
    val media = Asset(NotebookArchive.sha256(imageFile), imageFile.length(), "image/png")
    val photo = PageImage(asset = media, left = 340f, top = 0f, width = 400f, height = 200f)
    val session = NotebookSession(note, { content, paginated -> content.layoutFigures(context, paginated) }, store::save)
    val tools = NotebookTools(selected = EditorTool.TEXT)
    var finalTop = 0f
    onMain {
      val sheet = view(page, tools)
      sheet.commitPage = { before, edit -> session.editFrom(before, edit) }
      sheet.editor.setSelection(6)
      val input = requireNotNull(sheet.editor.onCreateInputConnection(EditorInfo()))
      input.beginBatchEdit()
      assertTrue(session.addTextPhoto(page.id, photo, imageFile, PhotoCursor(page.text.value, 6)))
      sheet.bind(session.state.value.page, tools, false, true)
      input.endBatchEdit()
      assertEquals("Prisma\nLuce", sheet.editor.pageText.value)
      assertEquals(7, sheet.editor.selectionStart)
      val pasted = sheet.page.images.single()
      input.setSelection(0, 0)
      input.commitText("Ottica\n", 1)
      val current = session.state.value.page
      val moved = current.images.single()
      assertTrue(moved.top > pasted.top)
      val printed = PrintText(context, current)
      assertEquals(moved.top + moved.height + 12, printed.lines[1].bottom, 1f)
      finalTop = moved.top
      assertTrue(session.reframePicture(current.id, moved, moved, pin = true))
      sheet.bind(session.state.value.page, tools, false, true)
      input.setSelection(0, 0)
      input.commitText("Fisica\n", 1)
      input.closeConnection()
    }
    assertTrue(withTimeout(30_000) { session.flush() })
    val saved = store.load(note.info.id)
    assertEquals(finalTop, saved.pages.single().images.single().top)
    assertEquals("Fisica\nOttica\nPrisma\nLuce", saved.pages.single().text.value)
    assertNull(saved.pages.single().text.figures.single().imageId)
    store.verifyAsset(note.info.id, media)
    assertTrue(session.finishIfSaved(saved.revision))
  }

  @Test fun syntheticStylusReleaseMovesTheWheelAndContactOnlyErases() {
    assumeTrue(context.packageName == "dev.pampa.pampanotes.quaderno")
    onMain {
      val sheet = view(NotePage(), NotebookTools())
      val wheels = mutableListOf<Double>()
      sheet.onWheel = { if (it != null) wheels.add(it.anchor.x) }
      fun send(action: Int, x: Float, down: Boolean = false) {
        val pen = MotionEvent.PointerProperties().apply {
          id = 4
          toolType = MotionEvent.TOOL_TYPE_STYLUS
        }
        val point = MotionEvent.PointerCoords().also {
          it.x = x
          it.y = 325f
          it.pressure = .54f
          it.setAxisValue(MotionEvent.AXIS_TILT, .3f)
        }
        val event = MotionEvent.obtain(100L, 114L, action, 1, arrayOf(pen), arrayOf(point), 0,
          if (down) MotionEvent.BUTTON_STYLUS_PRIMARY else 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
        try {
          if (action == MotionEvent.ACTION_HOVER_MOVE) sheet.dispatchGenericMotionEvent(event)
          else sheet.dispatchTouchEvent(event)
        } finally { event.recycle() }
      }
      send(MotionEvent.ACTION_HOVER_MOVE, 380f)
      repeat(30) { step ->
        val x = if (step % 2 == 0) 330f else 740f
        send(MotionEvent.ACTION_HOVER_MOVE, x, true)
        assertEquals(step, wheels.size)
        send(MotionEvent.ACTION_HOVER_MOVE, x)
        assertEquals(x.toDouble(), wheels.last(), 0.01)
        send(MotionEvent.ACTION_DOWN, x)
        send(MotionEvent.ACTION_UP, x)
        val normal = sheet.page.strokes.single()
        sheet.restore(SheetPoint(540.0, 390.0), 3.0)
        send(MotionEvent.ACTION_DOWN, 600f)
        send(MotionEvent.ACTION_UP, 600f)
        assertEquals(normal.width, sheet.page.strokes.last().width, 0f)
        send(MotionEvent.ACTION_HOVER_MOVE, 600f, true)
        send(MotionEvent.ACTION_DOWN, 600f, true)
        send(MotionEvent.ACTION_UP, 600f)
        send(MotionEvent.ACTION_HOVER_MOVE, 600f)
        assertEquals(listOf(normal), sheet.page.strokes)
        sheet.restore(SheetPoint(540.0, 390.0), 1.0)
        send(MotionEvent.ACTION_DOWN, x, true)
        send(MotionEvent.ACTION_UP, x)
        send(MotionEvent.ACTION_HOVER_MOVE, x)
        assertTrue(sheet.page.strokes.isEmpty())
        assertEquals(step + 1, wheels.size)
      }
    }
  }

  @Test fun nativeRichTextSelectionAndStalePhotoOfferStayOnTheOriginalSheet() {
    assumeTrue(context.packageName == "dev.pampa.pampanotes.quaderno")
    onMain {
      val typed = NotebookTools(selected = EditorTool.TEXT)
      val first = NotePage(text = PageText("x = "))
      val sheet = view(first, typed)
      val offered = mutableListOf<String>()
      sheet.onIncomingPhoto = { id, _, source ->
        offered.add(id)
        source.close()
        true
      }
      val info = EditorInfo()
      val connection = requireNotNull(sheet.editor.onCreateInputConnection(info))
      val text = PageText("mc2", listOf(dev.pampa.pampanotes.core.quaderno.model.TextSpan(2, 3,
        dev.pampa.pampanotes.core.quaderno.model.TextStyle(script = dev.pampa.pampanotes.core.quaderno.model.TextScript.SUPERSCRIPT))))
      val clip = dev.pampa.pampanotes.quaderno.text.TextClipboard.encode(text)
      sheet.editor.setSelection(4)
      assertTrue(sheet.editor.replaceSelection(dev.pampa.pampanotes.quaderno.text.TextClipboard.decode(clip)))
      assertEquals("x = mc2", sheet.page.text.value)
      assertEquals(6, sheet.page.text.spans.single().start)
      assertEquals(7, sheet.editor.selectionStart)
      val content = android.view.inputmethod.InputContentInfo(android.net.Uri.parse("content://demo/exercise"),
        android.content.ClipDescription("Exercise", arrayOf("image/png")), null)
      assertTrue(connection.commitContent(content, 0, null))
      val second = NotePage(text = PageText("2"))
      sheet.bind(second, typed, false, true)
      assertFalse(connection.commitContent(content, 0, null))
      assertEquals(listOf(first.id), offered)
      assertEquals(second, sheet.page)
      connection.closeConnection()
    }
  }

  @Test fun oldKeyboardCannotReadCutOrOverwriteTheNextPage() {
    assumeTrue(context.packageName == "dev.pampa.pampanotes.quaderno")
    onMain {
      val keyboard = NotebookTools(selected = EditorTool.TEXT)
      val sheet = view(NotePage(text = PageText("A")), keyboard)
      val old = requireNotNull(sheet.editor.onCreateInputConnection(EditorInfo()))
      val next = NotePage(text = PageText("Seconda"))
      sheet.bind(next, keyboard, false, true)
      sheet.editor.setSelection(0, 3)
      assertTrue(old.getSelectedText(0).isNullOrEmpty())
      old.performContextMenuAction(android.R.id.cut)
      old.deleteSurroundingText(0, 1)
      old.commitText("tardi", 1)
      old.closeConnection()
      assertEquals(next, sheet.page)
      assertEquals(3, sheet.editor.selectionEnd)
    }
  }

  @Test fun returningToThePenKeepsTheLastWordAndRetiresOnlyTheOldKeyboard() {
    assumeTrue(context.packageName == "dev.pampa.pampanotes.quaderno")
    onMain {
      val keyboard = NotebookTools(selected = EditorTool.TEXT)
      val sheet = view(NotePage(), keyboard)
      fun connect() = requireNotNull(sheet.editor.onCreateInputConnection(EditorInfo()))
      val stale = connect()
      assertTrue(stale.setComposingText("onde", 1))
      sheet.editor.finishEditing()
      sheet.editor.clearFocus()
      sheet.bind(sheet.page, NotebookTools(), false, true)
      stale.commitText("ritardo", 1)
      stale.deleteSurroundingText(1, 0)
      assertEquals("onde", sheet.page.text.value)
      assertEquals("onde", sheet.editor.text.toString())
      sheet.bind(sheet.page, keyboard, false, true)
      val fresh = connect()
      stale.commitText("X", 1)
      stale.closeConnection()
      assertTrue(fresh.commitText(" e lenti", 1))
      fresh.closeConnection()
      assertEquals("onde e lenti", sheet.page.text.value)
    }
  }

  @Test fun checklistUsesTheNativeParagraphDirectionOnEachLine() {
    assumeTrue(context.packageName == "dev.pampa.pampanotes.quaderno")
    onMain {
      val source = PageText("one\nאחד", anchors = listOf(dev.pampa.pampanotes.core.quaderno.model.TextAnchor(
        0, 7, dev.pampa.pampanotes.core.quaderno.model.AudioAnchor("part", 17))))
      val field = dev.pampa.pampanotes.quaderno.text.NotebookTextView(context)
      field.layoutParams = android.view.ViewGroup.LayoutParams(640, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
      field.bind(source, false)
      field.setSelection(7, 0)
      field.toggleList(dev.pampa.pampanotes.core.quaderno.model.ParagraphList.CHECKLIST)
      field.measure(MeasureSpec.makeMeasureSpec(640, MeasureSpec.EXACTLY), 0)
      field.layout(0, 0, field.measuredWidth, field.measuredHeight)
      val geometry = requireNotNull(field.layout)
      assertEquals(1, geometry.getParagraphDirection(0))
      assertEquals(-1, geometry.getParagraphDirection(1))
      fun tap(line: Int, x: Float) {
        val lines = requireNotNull(field.layout)
        val y = field.totalPaddingTop + (lines.getLineTop(line) + lines.getLineBottom(line)) / 2f
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
          val event = MotionEvent.obtain(0, 0, action, x, y, 0)
          try { assertTrue(field.onTouchEvent(event)) } finally { event.recycle() }
        }
      }
      tap(0, field.totalPaddingLeft + 20f)
      assertEquals(listOf(true, false), field.pageText.paragraphs.map { it.style.checked })
      tap(1, field.width - field.totalPaddingRight - 20f)
      assertEquals(listOf(true, true), field.pageText.paragraphs.map { it.style.checked })
      assertEquals(source.anchors, field.pageText.anchors)
      assertEquals(7, field.selectionStart)
      assertEquals(0, field.selectionEnd)
    }
  }

  @Test fun changingTheSpacingAroundAFigureKeepsTheSamePrintedAndEditableLines() {
    assumeTrue(context.packageName == "dev.pampa.pampanotes.quaderno")
    onMain {
      val first = "Luce sulle onde del lago ".repeat(5)
      val source = PageText(first + "\nאור על המים\nFine", spans = listOf(TextSpan(1, 8, TextStyle(fontSize = 44f))),
        figures = listOf(TextFigure(first.length, 177)))
      val view = NotebookTextView(context)
      view.layoutParams = android.view.ViewGroup.LayoutParams(600, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
      assertTrue(view.bind(source, false))
      view.setSelection(source.value.length, 0)
      view.toggleQuote()
      var compactHeight = Int.MAX_VALUE
      for (spacing in listOf(100, 150, 200, 115, 100)) {
        view.setLineSpacing(spacing)
        view.measure(MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY), 0)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val live = requireNotNull(view.layout)
        val print = view.pageText.paperLayout(context, 600f)
        if (spacing == 100) {
          if (compactHeight == Int.MAX_VALUE) compactHeight = live.height
          assertEquals(compactHeight, live.height)
        } else assertTrue(live.height > compactHeight)
        val pictureLine = live.getLineForOffset(first.length)
        assertTrue(pictureLine >= 2)
        assertEquals(-1, live.getParagraphDirection(pictureLine + 1))
        assertEquals(live.lineCount, print.lineCount)
        for (line in 0 until live.lineCount) {
          val label = "$spacing% line $line"
          assertEquals(label, print.getLineStart(line), live.getLineStart(line))
          assertEquals(label, print.getLineBaseline(line), live.getLineBaseline(line))
          assertEquals(label, print.getLineBottom(line), live.getLineBottom(line))
          assertEquals(label, if (line == pictureLine) 177 else 0, live.getLineBottom(line) - live.textBottom(line))
        }
      }
      assertEquals(source.value.length, view.selectionStart)
      assertEquals(0, view.selectionEnd)
    }
  }
}
