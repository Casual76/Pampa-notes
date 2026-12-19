package dev.pampa.pampanotes.quaderno.editor

import android.content.Context
import android.graphics.Bitmap
import android.view.View.MeasureSpec
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import dev.pampa.pampanotes.core.quaderno.editing.PhotoCursor
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import java.io.File
import org.junit.Assert.*

/** Deliver an image while the input connection is changing both ends of a word. */
internal enum class PhotoTiming { BATCH, BEFORE_SAVE, AFTER_SAVE, GROW_BEFORE_SAVE, GROW_AFTER_SECOND_SAVE }

internal suspend fun photoTypingLesson(
  context: Context, directory: File, timing: PhotoTiming = PhotoTiming.BATCH, main: suspend (() -> Unit) -> Unit,
) {
  val (part, wav) = lessonAudio(directory)
  val png = File(directory, "photo.png")
  val bitmap = Bitmap.createBitmap(40, 10, Bitmap.Config.ARGB_8888)
  try {
    bitmap.eraseColor(android.graphics.Color.BLUE)
    png.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
  } finally { bitmap.recycle() }
  val picture = Asset(NotebookArchive.sha256(png), png.length(), "image/png")
  val image = PageImage("photo", picture, 35f, 5f, 300f, 100f)
  val root = File(directory, "library")
  val store = NotebookStore(root)
  val heard = AudioAnchor("part", 100)
  val page = NotePage(id = "a", text = PageText("alpha",
    spans = listOf(TextSpan(1, 3, TextStyle(italic = true))),
    anchors = listOf(TextAnchor(1, 3, heard))))
  val note = store.save(NotebookDocument(info = NoteInfo(id = "lesson"), pages = listOf(page),
    recordings = listOf(Recording("voice", parts = listOf(part)))), mapOf(part.asset.sha256 to wav))
  val session = store.editSession(note, { current, _ -> current }, {})
  lateinit var sheet: NotebookSheet
  suspend fun reopen(): NotePage {
    assertTrue(session.flush())
    val disk = NotebookStore(root)
    val document = disk.load(note.info.id)
    assertEquals(session.state.value.document, document)
    for (asset in listOf(part.asset, picture)) disk.verifyAsset(note.info.id, asset)
    return document.pages.single()
  }
  try {
    lateinit var input: InputConnection
    main {
      sheet = NotebookSheet(context).apply {
        wet.surfaceFactory = { _, _ -> null }
        noteId = note.info.id
        commitPage = { old, next -> session.editFrom(old, next, editor.inputBatch) }
        bind(note.pages, 0, NotebookTools(selected = EditorTool.TEXT), false, false)
        measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY),
          MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
        layout(0, 0, 1080, 780)
      }
      input = requireNotNull(sheet.editor.onCreateInputConnection(EditorInfo()))
    }
    if (timing == PhotoTiming.GROW_BEFORE_SAVE || timing == PhotoTiming.GROW_AFTER_SECOND_SAVE) {
      // The IME restores the initial word, but the photo arrives at an offset inside it.
      // Grow the page through the same callback that a line wrapping at the bottom uses.
      val twice = timing == PhotoTiming.GROW_AFTER_SECOND_SAVE
      val height = page.height + 540f
      main {
        assertTrue(input.setSelection(0, 5))
        assertTrue(input.setComposingText("fiore", 1))
        if (twice) sheet.editor.publishBeforeLeaving()
      }
      if (twice) assertTrue(session.flush())
      main {
        assertTrue(session.addTextPhoto("a", image, png, PhotoCursor("alpha", 2)))
        sheet.displayState(session.state.value, null)
        if (twice) assertTrue(input.setComposingText("fiorellino", 1))
        else sheet.change(sheet.page.copy(height = height))
        sheet.editor.publishBeforeLeaving()
      }
      val projected = reopen()
      assertEquals(if (twice) "fiorellino\n" else "fiore\n", projected.text.value)
      assertEquals("photo", projected.text.figures.single().imageId)
      main {
        if (twice) sheet.change(sheet.page.copy(height = height))
        sheet.displayState(session.state.value, null)
        assertTrue(input.commitText("alpha", 1))
        sheet.editor.finishEditing()
      }
      val restored = reopen()
      assertEquals("al\npha", restored.text.value)
      main { assertEquals(restored.text.value, sheet.editor.text.toString()) }
      assertEquals(2, restored.text.figures.single().offset)
      assertEquals(listOf(TextSpan(1, 4, TextStyle(italic = true))), restored.text.spans)
      assertEquals(listOf(TextAnchor(1, 2, heard), TextAnchor(3, 4, heard)), restored.text.anchors)
      assertEquals(height, restored.height, .001f)
      return
    }
    if (timing != PhotoTiming.BATCH) {
      main {
        assertTrue(input.setSelection(3, 5))
        assertTrue(input.setComposingText("fiore", 1))
        if (timing == PhotoTiming.AFTER_SAVE) sheet.editor.publishBeforeLeaving()
      }
      if (timing == PhotoTiming.AFTER_SAVE) assertTrue(session.flush())
      main {
        assertTrue(session.addTextPhoto("a", image, png, PhotoCursor("alpha", 2)))
        sheet.displayState(session.state.value, null)
        if (timing == PhotoTiming.BEFORE_SAVE) sheet.editor.publishBeforeLeaving()
      }
      assertEquals("al\npfiore", reopen().text.value)
      main {
        assertTrue(input.commitText("fiori", 1))
        sheet.editor.finishEditing()
      }
      val revised = reopen()
      assertEquals("al\npfiori", revised.text.value)
      assertEquals(2, revised.text.figures.single().offset)
      assertEquals(listOf(TextSpan(1, 4, TextStyle(italic = true))), revised.text.spans)
      assertEquals(listOf(TextAnchor(1, 2, heard), TextAnchor(3, 4, heard)), revised.text.anchors)
      return
    }
    main {
      assertTrue(input.beginBatchEdit())
      input.setSelection(0, 1)
      assertTrue(input.commitText("A", 1))
      input.setSelection(4, 5)
      assertTrue(input.commitText("A", 1))
      assertTrue(session.addTextPhoto("a", image, png, PhotoCursor("alpha", 2)))
      sheet.displayState(session.state.value, null)
      assertEquals("al\npha", session.state.value.page.text.value)
      input.endBatchEdit()
      assertEquals("Al\nphA", sheet.editor.text.toString())
    }
    val edited = reopen()
    assertEquals("Al\nphA", edited.text.value)
    assertEquals(2, edited.text.figures.single().offset)
    assertEquals(listOf(TextSpan(1, 4, TextStyle(italic = true))), edited.text.spans)
    assertEquals(listOf(TextAnchor(1, 2, heard), TextAnchor(3, 4, heard)), edited.text.anchors)
    main { assertTrue(sheet.stepHistory(session, redo = false)) }
    assertEquals("al\npha", reopen().text.value)
    main { assertTrue(sheet.stepHistory(session, redo = true)) }
    assertEquals(edited, reopen())
  } finally { session.releaseInk() }
}
