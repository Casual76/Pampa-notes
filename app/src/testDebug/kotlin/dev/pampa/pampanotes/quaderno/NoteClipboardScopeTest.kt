package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.quaderno.editor.NotebookTags
import dev.pampa.pampanotes.quaderno.editor.SensitiveSelectionContainer
import dev.pampa.pampanotes.ui.theme.PampaTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "it-w360dp-h720dp-mdpi")
class NoteClipboardScopeTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val system = requireNotNull(app.getSystemService(ClipboardManager::class.java))
  private val id = "note-id"
  private val secret = "Alfa riservata"

  @After fun reset() {
    NoteTextClipboard.onCopied = {}
  }

  private fun copyField() {
    rule.onNode(hasSetTextAction()).performTextInputSelection(TextRange(0, secret.length))
    rule.onNode(hasSetTextAction()).performSemanticsAction(SemanticsActions.CopyText)
    rule.runOnIdle {
      val clip = requireNotNull(system.primaryClip)
      assertEquals(secret, clip.getItemAt(0).text.toString())
      assertTrue(clip.description.extras!!.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))
      NoteTextClipboard.revoke(app, id)
      assertFalse(system.hasPrimaryClip())
    }
  }

  @Test fun titleChecksTheCurrentLockEvenBeforeRecomposition() {
    var locked = false
    rule.setContent {
      NoteClipboardScope(id, { locked }) {
        var title by remember { mutableStateOf(TextFieldValue(secret)) }
        BasicTextField(title, { title = it })
      }
    }
    rule.onNode(hasSetTextAction()).performClick()
    locked = true
    copyField()
  }

  @Test fun tagsKeepTheOwnerWhenTheSheetIsComposedOutsideTheEditor() {
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            NoteClipboardScope(id, { true }) {
              NotebookTags(emptySet(), {}, {}, {})
            }
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.onNode(hasSetTextAction()).performTextReplacement(secret)
    copyField()
  }

  @Test fun stopRejectsQueuedSelectionsAndButtonsBeforeDisposal() {
    lateinit var selection: Clipboard
    lateinit var copy: (String) -> Boolean
    var allowed = true
    rule.setContent {
      NoteClipboardScope(id, { true }, allowed = { allowed }) {
        selection = LocalClipboard.current
        copy = noteTextCopy(id, sensitive = true)
      }
    }
    rule.runOnIdle {
      val other = ClipData.newPlainText("", "successiva")
      system.setPrimaryClip(other)
      allowed = false
      runBlocking {
        selection.setClipEntry(ClipEntry(ClipData.newPlainText("", secret)))
        assertNull(selection.getClipEntry())
      }
      assertFalse(copy(secret))
      assertSame(other, system.primaryClip)
    }
  }

  @Test fun aDisposedEditorCannotPublishALateSelectionOverANewerCopy() {
    lateinit var stale: Clipboard
    var open by mutableStateOf(true)
    rule.setContent {
      if (open) NoteClipboardScope(id, { true }) { stale = LocalClipboard.current }
    }
    rule.runOnIdle { open = false }
    rule.runOnIdle {
      val other = ClipData.newPlainText("", "successiva")
      system.setPrimaryClip(other)
      runBlocking { stale.setClipEntry(ClipEntry(ClipData.newPlainText("", secret))) }
      assertSame(other, system.primaryClip)
    }
  }

  @Test fun transcriptIsSensitiveAndNestedEditorsPublishOnceWithoutSourceMetadata() {
    lateinit var selection: Clipboard
    var copies = 0
    NoteTextClipboard.onCopied = { copies++ }
    rule.setContent {
      NoteClipboardScope("other", { false }) {
        NoteClipboardScope(id, { false }) {
          SensitiveSelectionContainer(sensitive = true) {
            selection = LocalClipboard.current
          }
        }
      }
    }
    rule.runOnIdle {
      val data = ClipData.newPlainText(secret, secret)
      data.description.extras = PersistableBundle().apply { putString("title", secret) }
      runBlocking { selection.setClipEntry(ClipEntry(data)) }
      val description = requireNotNull(system.primaryClipDescription)
      assertTrue(description.label.isNullOrEmpty())
      assertFalse(description.extras!!.containsKey("title"))
      assertTrue(description.extras!!.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))
      assertEquals(1, copies)
      NoteTextClipboard.revoke(app, "other")
      assertTrue(system.hasPrimaryClip())
      NoteTextClipboard.revoke(app, id)
      assertFalse(system.hasPrimaryClip())
    }
  }
}
