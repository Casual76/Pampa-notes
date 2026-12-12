package dev.pampa.pampanotes.quaderno.text

import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputContentInfo
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.media.IncomingPhoto
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NotebookClipboardTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val clipboard = requireNotNull(app.getSystemService(ClipboardManager::class.java))
  private val view = NotebookTextView(app)
  private val uri = Uri.parse("content://example.quaderno/photo/123")
  private val labels = ClipDescription("image", arrayOf("image/png"))
  private val clip get() = ClipData(labels, ClipData.Item(uri))
  private val screenshots = mutableListOf<Uri>()
  private val changes = mutableListOf<PageText>()

  init {
    view.onChange = { changes.add(it) }
    view.onIncomingPhoto = { photo ->
      screenshots.add(photo.uri)
      photo.close()
      true
    }
    view.bind(PageText("uno tre"), dark = false)
    view.setSelection(4)
  }

  private fun shortcut(key: Int, shift: Boolean = false): Boolean {
    val event = KeyEvent(1L, 3L, KeyEvent.ACTION_DOWN, key, 0,
      KeyEvent.META_CTRL_ON or if (shift) KeyEvent.META_SHIFT_ON else 0)
    return view.onKeyDown(key, event)
  }

  @Test fun styledPasteAndPlainPasteHaveOneChangeEachAndUseTheCurrentRecordingOnly() {
    val fragment = SpannableString("due ").apply {
      setSpan(StyleSpan(Typeface.BOLD), 0, 3, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    val audio = AudioAnchor("recording", 370)
    view.recordingTime = { audio }
    clipboard.setPrimaryClip(ClipData.newPlainText("test", fragment))
    assertTrue(shortcut(KeyEvent.KEYCODE_V))
    assertEquals("uno due tre", view.text.toString())
    assertEquals(8, view.selectionStart)
    assertEquals(8, view.selectionEnd)
    assertEquals(listOf(TextSpan(4, 7, TextStyle(bold = true))), changes.single().spans)
    assertEquals(listOf(TextAnchor(4, 8, audio)), changes.single().anchors)
    assertTrue(shortcut(KeyEvent.KEYCODE_V, shift = true))
    assertEquals("uno due due tre", view.text.toString())
    assertEquals(2, changes.size)
    assertEquals(1, view.pageText.spans.size)
    assertEquals(12, view.selectionEnd)
  }

  @Test fun copyAndCutIncludeOnlyTheSelectionWithItsLightColoursWithoutAnySourceMetadata() {
    val selected = TextStyle(color = android.graphics.Color.BLACK, underline = true)
    view.bind(PageText("a😀c", listOf(TextSpan(1, 3, selected)), listOf(TextAnchor(0, 4, AudioAnchor("part", 90)))), true)
    view.setSelection(3, 1)
    assertTrue(view.onTextContextMenuItem(android.R.id.copy))
    assertTrue(changes.isEmpty())
    val item = requireNotNull(clipboard.primaryClip).getItemAt(0)
    assertNull(item.uri)
    assertNull(item.intent)
    assertEquals(PageText("😀", listOf(TextSpan(0, 2, selected))), TextClipboard.decode(requireNotNull(item.text)))
    assertTrue(shortcut(KeyEvent.KEYCODE_X))
    assertEquals("ac", changes.single().value)
    assertEquals(1, view.selectionEnd)
    assertTrue(shortcut(KeyEvent.KEYCODE_V))
    assertEquals("a😀c", view.pageText.value)
    assertEquals(3, view.selectionEnd)
    assertTrue(view.pageText.anchors.none { it.start < 3 && it.end > 1 })
  }

  @Test fun photoPasteKeepsTheSelectedTextAndNeverWritesAUriInTheNote() {
    clipboard.setPrimaryClip(clip)
    view.setSelection(0, 3)
    assertTrue(view.onTextContextMenuItem(android.R.id.paste))
    assertEquals(listOf(uri), screenshots)
    assertEquals(0, view.selectionStart)
    assertEquals(3, view.selectionEnd)
    assertTrue(changes.isEmpty())
    assertEquals("uno tre", view.text.toString())
  }

  @Test fun invalidSourcesAreRejectedWithoutResolvingThemOrInsertingAnything() {
    val unsupported = listOf(
      ClipData(labels, ClipData.Item(Uri.parse("file:///private/example"))),
      ClipData(labels, ClipData.Item(Uri.parse("https://example.invalid/a.png"))),
      ClipData.newIntent("none", Intent(Intent.ACTION_VIEW, uri)),
      clip.also { it.addItem(ClipData.Item(uri)) },
      ClipData.newPlainText("empty", ""),
    )
    view.setSelection(0, 3)
    for (item in unsupported) {
      clipboard.setPrimaryClip(item)
      view.onTextContextMenuItem(android.R.id.paste)
      assertEquals("uno tre", view.text.toString())
    }
    assertTrue(changes.isEmpty())
    assertTrue(screenshots.isEmpty())
  }

  @Test fun keyboardContentAcceptedOnlyByTheSamePageAndOnlyForImages() {
    val info = EditorInfo()
    val connection = requireNotNull(view.onCreateInputConnection(info))
    assertTrue(info.contentMimeTypes?.contains("image/*") == true)
    val photo = InputContentInfo(uri, labels, null)
    val sound = InputContentInfo(uri, ClipDescription("voice", arrayOf("audio/wav")), null)
    assertFalse(connection.commitContent(sound, 0, null))
    assertTrue(connection.commitContent(photo, 0, null))
    view.invalidatePageInput()
    assertFalse(connection.commitContent(photo, 0, null))
    assertEquals(listOf(uri), screenshots)
    assertTrue(changes.isEmpty())
  }

  @Test fun failedHandoffReleasesTheTemporaryReadPermissionExactlyOnce() {
    var count = 0
    val image = IncomingPhoto(uri) { count++ }
    assertFalse(image.offer { false })
    image.close()
    assertEquals(1, count)
    val next = IncomingPhoto(uri) { count++ }
    assertTrue(next.offer { true })
    assertEquals(1, count)
    next.close()
    assertEquals(2, count)
    assertFalse(next.offer { true })
  }

  @Test fun pasteEndsAComposingWordBeforeTheSeparateClipboardChange() {
    val connection = requireNotNull(view.onCreateInputConnection(EditorInfo()))
    connection.setComposingText("caffè", 1)
    clipboard.setPrimaryClip(ClipData.newPlainText("letters", " e "))
    assertTrue(shortcut(KeyEvent.KEYCODE_V))
    assertFalse(view.isComposingText)
    assertEquals("uno caffè e tre", view.pageText.value)
    assertEquals(2, changes.size)
    assertEquals("uno caffètre", changes.first().value)
  }

  @Test fun cutDoesNotRemoveTextWhenTheSelectedStylesCannotTravel() {
    val value = "a".repeat(513)
    val spans = value.indices.map { index ->
      TextSpan(index, index + 1, TextStyle(bold = true, color = if (index % 2 == 0) -1 else -2))
    }
    val original = PageText(value, spans)
    view.bind(original, false)
    view.setSelection(0, value.length)
    clipboard.setPrimaryClip(ClipData.newPlainText("test", "good"))
    var warnings = 0
    view.clipboardError = { warnings++ }
    assertTrue(shortcut(KeyEvent.KEYCODE_X))
    assertEquals(1, warnings)
    assertEquals(original, view.pageText)
    assertTrue(changes.isEmpty())
    assertEquals("good", clipboard.primaryClip!!.getItemAt(0).text.toString())
  }
}
