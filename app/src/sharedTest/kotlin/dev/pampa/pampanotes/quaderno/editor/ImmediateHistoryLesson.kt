package dev.pampa.pampanotes.quaderno.editor

import android.content.Context
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View.MeasureSpec
import android.view.inputmethod.EditorInfo
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.timeline.ListeningIndex
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.core.quaderno.voice.WaveDrafts
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.io.File
import org.junit.Assert.*

/** Runs a complete pair of commands in one UI turn. PN I/O and replay can run off the UI thread. */
internal class ImmediateHistoryLesson(
  private val context: Context,
  private val directory: File,
  private val gesture: suspend (() -> Unit) -> Unit,
) {
  private val sheet by lazy { NotebookSheet(context) }
  private val editor get() = sheet.editor
  private val root = File(directory, "notes")
  private val store by lazy { NotebookStore(root) }
  private lateinit var session: NotebookSession
  private val state get() = session.state.value
  private var time = 1_000L
  private val wordTime = AudioAnchor("part", 100)
  private val body = PageText("a", anchors = listOf(TextAnchor(0, 1, wordTime)))
  private val line = PenStroke(
    id = "line", brush = Brush.MONOLINE, width = 4f, audio = AudioAnchor("part", 400, 800),
    points = InkPoints.Builder().apply { add(100f, 220f, 0); add(500f, 220f, 400) }.buildOwned(),
  )

  private suspend fun open(tool: EditorTool, initialText: String? = null) {
    val (part, wav) = lessonAudio(directory)
    val first = if (initialText == null) NotePage(id = "a", text = body, strokes = listOf(line))
      else NotePage(id = "a", text = PageText(initialText))
    val draft = NotebookDocument(
      info = NoteInfo(id = "lesson"),
      pages = listOf(first),
      recordings = if (initialText == null) listOf(Recording("voice", parts = listOf(part))) else emptyList(),
    )
    val saved = store.save(draft, if (initialText == null) mapOf(part.asset.sha256 to wav) else emptyMap())
    session = store.editSession(saved, { page, _ -> page }, {})
    gesture {
      sheet.noteId = saved.info.id
      sheet.commitPage = { old, next -> session.editFrom(old, next, editor.inputBatch, time) }
      editor.endTypingGroup = session::endTypingGroup
      editor.onUndo = { step(false) }
      editor.onRedo = { step(true) }
      sheet.wet.surfaceFactory = { _, _ -> null }
      sheet.bind(saved.pages, 0, NotebookTools(selected = tool, shapes = false, wholeStroke = false), false, false)
      sheet.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY),
        MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
      sheet.layout(0, 0, 1080, 780)
    }
  }

  private fun step(redo: Boolean) {
    sheet.settleInk()
    editor.finishEditing()
    sheet.clearSelection()
    assertTrue(sheet.stepHistory(session, redo))
  }

  private fun erase(x: Int) {
    val start = time
    for (y in intArrayOf(185, 255)) {
      val p = sheet.pageToScreen(SheetPoint(x.toDouble(), y.toDouble()))
      val action = if (y == 185) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_UP
      val pointer = MotionEvent.PointerProperties().apply { id = 2; toolType = MotionEvent.TOOL_TYPE_STYLUS }
      val pos = MotionEvent.PointerCoords().apply { this.x = p.x.toFloat(); this.y = p.y.toFloat(); pressure = .6f }
      val event = MotionEvent.obtain(start, time, action, 1, arrayOf(pointer), arrayOf(pos),
        0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
      try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
      time += 20
    }
  }

  private suspend fun reopen(): NotebookDocument {
    assertTrue(session.flush())
    val reader = NotebookStore(root)
    return reader.load(session.noteId).also { note ->
      assertEquals(state.document, note)
      note.validate()
      note.assets().forEach { reader.verifyAsset(session.noteId, it) }
    }
  }

  suspend fun typingAfterUndo(removeVoice: Boolean) {
    open(EditorTool.TEXT)
    try {
      gesture {
        val ime = requireNotNull(editor.onCreateInputConnection(EditorInfo()))
        if (removeVoice) {
          session.removeRecording("voice")
          sheet.bind(state.document.pages, state.index, sheet.tools, false, false)
        } else {
          ime.setSelection(0, 1)
          editor.toggleItalic()
        }
        ime.setSelection(1, 1)
        editor.onTextContextMenuItem(android.R.id.undo)
        assertEquals(body, state.page.text)
        ime.commitText("b", 1)
      }
      val disk = reopen()
      assertEquals(body.copy(value = "ab"), disk.pages.single().text)
      assertEquals(listOf(wordTime), ListeningIndex(disk).hit("a", 0f, 0f, 0f, 0))
      assertEquals(line, disk.pages.single().strokes.single())
      assertFalse(state.canRedo)
      gesture { step(false) }
      assertEquals(body, reopen().pages.single().text)
      gesture { step(true) }
      assertEquals(disk.pages, reopen().pages)
    } finally { session.releaseInk() }
  }

  suspend fun eraserAfterHistory(redo: Boolean) {
    open(EditorTool.ERASER)
    try {
      lateinit var before: NotePage
      gesture {
        erase(300)
        assertEquals(2, state.page.strokes.size)
        step(false)
        assertEquals(listOf(line), state.page.strokes)
        if (redo) {
          sheet.bind(state.document.pages, state.index, sheet.tools, false, false)
          step(true)
        }
        before = state.page
        erase(200)
      }
      val disk = reopen()
      val heard = ListeningIndex(disk)
      assertEquals(listOf(AudioAnchor("part", if (redo) 618L else 518L, 800)), heard.hit("a", 450f, 220f, 1f))
      assertEquals(if (redo) 3 else 2, disk.pages.single().strokes.size)
      if (redo) assertTrue(heard.hit("a", 300f, 220f, 1f).isEmpty())
      gesture { step(false) }
      assertEquals(before, reopen().pages.single())
      gesture { step(true) }
      assertEquals(disk.pages, reopen().pages)
    } finally { session.releaseInk() }
  }

  suspend fun finishAudioDuringCorrections(extra: Boolean = false, whole: Boolean = false) {
    open(EditorTool.TEXT, "ac")
    try {
      val (part, wav) = lessonAudio(File(directory, "recording"))
      assertTrue(session.reserveRecording(CaptureDraft(recordingId = "voice", partId = "part")))
      gesture {
        var stamp = 3_100L
        sheet.recordingTime = { if (state.document.draft != null) AudioAnchor("part", stamp) else null }
        val ime = requireNotNull(editor.onCreateInputConnection(EditorInfo()))
        ime.setSelection(1, 1)
        ime.commitText("b", 1)
        if (extra) {
          stamp = 3_400L
          ime.setSelection(3, 3)
          ime.commitText("d", 1)
        }
        step(false)
        step(true)
        assertEquals(3_100L, state.page.text.anchors.first().audio.startMs)
        ime.beginBatchEdit()
        if (whole) {
          ime.setSelection(0, 3)
          ime.commitText("AbC", 1)
        } else {
          ime.setSelection(2, 3)
          ime.commitText("C", 1)
          ime.setSelection(0, 1)
          ime.commitText(if (extra) "AA" else "A", 1)
        }
        assertTrue(session.finishRecording("part", part, wav))
        assertEquals(3_000L, state.page.text.anchors.single().audio.startMs)
        ime.endBatchEdit()
      }
      val page = reopen().pages.single()
      val start = if (extra) 2 else 1
      assertEquals(if (whole) "AbCd" else if (extra) "AAbCd" else "AbC", page.text.value)
      val anchor = TextAnchor(start, start + 1, AudioAnchor("part", 3_000L))
      assertEquals(if (whole) emptyList() else listOf(anchor), page.text.anchors)
    } finally { session.releaseInk() }
  }

  suspend fun resumeTypingAfterRedo() {
    open(EditorTool.TEXT, "")
    try {
      gesture {
        val ime = requireNotNull(editor.onCreateInputConnection(EditorInfo()))
        editor.toggleItalic()
        ime.commitText("a", 1)
        step(false)
        sheet.bind(state.document.pages, state.index, sheet.tools, false, false)
        step(true)
        ime.commitText("b", 1)
        ime.commitText("c", 1)
      }
      val text = reopen().pages.single().text
      assertEquals("abc", text.value)
      assertEquals(listOf(TextSpan(0, 3, TextStyle(italic = true))), text.spans)
    } finally { session.releaseInk() }
  }
}

internal fun lessonAudio(directory: File): Pair<RecordingPart, File> {
  val wave = WaveDrafts(File(directory, "voice").apply { check(mkdirs()) })
  val wav = wave.target("part")
  val bytes = ByteBuffer.allocate(96_044).order(ByteOrder.LITTLE_ENDIAN)
  bytes.put("RIFF".toByteArray()).putInt(96_036).put("WAVEfmt ".toByteArray()).putInt(16)
  bytes.putShort(1).putShort(1).putInt(16_000).putInt(32_000).putShort(2).putShort(16)
  bytes.put("data".toByteArray()).putInt(96_000)
  wav.writeBytes(bytes.array())
  val part = requireNotNull(wave.inspect("part"))
  return part to wav
}
