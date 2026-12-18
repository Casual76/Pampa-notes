package dev.pampa.pampanotes.quaderno.text

import android.app.Application
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.InkRecoveryReport
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TypingSessionTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()

  @Test fun typingUndoAndReopeningKeepStylesAndTheOriginalAudioReferences() = runBlocking {
    val directory = folder.newFolder()
    val committed = folder.newFolder()
    val store = NotebookStore(directory)
    assertEquals(InkRecoveryReport(), store.recoverInk(committed) { true })
    val raw = folder.newFile().also { it.writeBytes(ByteArray(3200) { i -> i.toByte() }) }
    val audio = Asset(NotebookArchive.sha256(raw), raw.length(), "audio/wav")
    val part = RecordingPart(id = "voice", asset = audio, durationMs = 100L)
    val bold = TextStyle(bold = true)
    val italic = TextStyle(italic = true)
    val initial = PageText("ab", listOf(TextSpan(0, 1, bold), TextSpan(1, 2, italic)))
    val saved = store.save(NotebookDocument(pages = listOf(NotePage(text = initial)),
      recordings = listOf(Recording(parts = listOf(part)))), mapOf(audio.sha256 to raw))
    val session = store.editSession(saved, { p, _ -> p }, {})
    val view = NotebookTextView(ApplicationProvider.getApplicationContext())
    try {
      val input = checkNotNull(view.onCreateInputConnection(EditorInfo()))
      val id = saved.info.id
      view.bind(initial, false)
      var clock = 1_000L
      var updates = 0
      view.recordingTime = { AudioAnchor("voice", clock / 100, clock / 100 + 1) }
      view.onChange = { typed ->
        val before = session.state.value.page
        val accepted = requireNotNull(session.editFrom(before, before.copy(text = typed), clock))
        updates++
        assertTrue(view.bind(accepted.text, false))
      }
      input.beginBatchEdit()
      input.setSelection(0, 1)
      input.commitText("A", 1)
      input.setSelection(1, 2)
      input.commitText("B", 1)
      assertEquals(0, updates)
      assertTrue(session.flush())
      assertEquals(initial, store.load(id).pages.single().text)
      input.endBatchEdit()
      val first = view.pageText
      assertEquals(1, updates)
      assertEquals(initial.spans, first.spans)
      assertEquals(listOf(TextAnchor(0, 2, AudioAnchor("voice", 10, 11))), first.anchors)

      clock += 600
      input.setComposingText("zz", 1)
      assertEquals(1, updates)
      assertTrue(session.flush())
      assertEquals(first, store.load(id).pages.single().text)
      input.commitText("è", 1)
      val second = view.pageText
      assertEquals("ABè", second.value)
      assertEquals(2, updates)

      clock += 601
      input.setComposingText("📝", 1)
      view.finishEditing()
      assertEquals(3, updates)
      val third = view.pageText
      assertEquals("ABè📝", third.value)
      assertEquals(listOf(TextSpan(0, 1, bold), TextSpan(1, 5, italic)), third.spans)
      assertEquals(listOf(0 to 2, 2 to 3, 3 to 5), third.anchors.map { it.start to it.end })
      session.undo()
      assertEquals(second, session.state.value.page.text)
      session.undo()
      assertEquals(initial, session.state.value.page.text)
      session.redo()
      session.redo()
      assertEquals(third, session.state.value.page.text)
      assertTrue(session.flush())
      val reader = NotebookStore(directory)
      assertEquals(third, reader.load(id).pages.single().text)
      assertTrue(committed.walk().none { it.isFile })
    } finally { session.releaseInk() }
  }
}
