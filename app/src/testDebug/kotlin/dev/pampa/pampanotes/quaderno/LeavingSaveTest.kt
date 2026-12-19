package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.TextAttribute
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.text.NotebookTextView
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LeavingSaveTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val store = NotebookStore(File(app.filesDir, "quaderno"))
  private val owner = ViewModelStore()
  private val failNextWrite = AtomicBoolean()
  private val failTitle = AtomicBoolean()

  @After fun close() { owner.clear() }

  private fun ready(model: QuadernoViewModel) {
    val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
    do {
      ShadowLooper.idleMainLooper()
      if (!model.busy) return
      Thread.sleep(2)
    } while (System.nanoTime() < end)
    fail("Notebook did not settle")
  }

  private fun open(): Pair<QuadernoViewModel, NotebookTextView> {
    store.save(NotebookDocument(info = NoteInfo(id = "a"), pages = listOf(NotePage(text = PageText("un ")))))
    val factory = viewModelFactory {
      initializer {
        QuadernoViewModel(app, SavedStateHandle(), saveNote = { document, files, _ ->
          if (failNextWrite.getAndSet(false) || document.info.title.isNotBlank() && failTitle.getAndSet(false)) {
            throw IOException("Synthetic failure")
          }
          store.save(document, files)
        })
      }
    }
    val model = ViewModelProvider(owner, factory)[QuadernoViewModel::class.java]
    ready(model)
    model.open("a")
    ready(model)
    val session = checkNotNull(model.session)
    val field = NotebookTextView(app)
    field.bind(session.state.value.page.text, false)
    field.onChange = { text ->
      val original = session.state.value.page
      session.editFrom(original, original.copy(text = text), field.inputBatch)
    }
    model.editorDrafts.attach(session, field)
    return model to field
  }

  @Test fun failedSaveDoesNotTurnAConfirmationIntoAnotherCopy() {
    val (model, field) = open()
    val input = checkNotNull(field.onCreateInputConnection(EditorInfo()))
    assertTrue(input.setSelection(3, 3))
    assertTrue(input.setComposingText("fiore", 1))
    failNextWrite.set(true)
    model.close()
    ready(model)
    val session = checkNotNull(model.session)
    assertEquals(SaveState.FAILED, session.state.value.save)
    assertEquals("un ", store.load("a").pages.single().text.value)
    assertEquals("un fiore", field.text.toString())
    session.retry()
    assertTrue(input.commitText("fiore", 1))
    model.close()
    ready(model)
    assertNull(model.session)
    assertEquals("un fiore", store.load("a").pages.single().text.value)
  }

  @Test fun aNewViewCanAttachBeforeThePreviousOneDetaches() {
    val (model, field) = open()
    val session = checkNotNull(model.session)
    val input = checkNotNull(field.onCreateInputConnection(EditorInfo()))
    assertTrue(input.setSelection(3, 3))
    assertTrue(input.setComposingText("fiore", 1))
    val replacement = NotebookTextView(app)
    model.editorDrafts.attach(session, replacement)
    input.commitText("tardi", 1)
    model.editorDrafts.detach(session, field)
    model.close()
    ready(model)
    assertNull(model.session)
    assertEquals("un fiore", store.load("a").pages.single().text.value)
  }

  @Test fun theNextWordCanUseTheAttributedKeyboardApi() {
    val (model, field) = open()
    val input = checkNotNull(field.onCreateInputConnection(EditorInfo()))
    assertTrue(input.setSelection(3, 3))
    assertTrue(input.setComposingText("fiore", 1))
    model.close()
    assertTrue(input.finishComposingText())
    assertTrue(input.commitText(" blu", 1, TextAttribute.Builder().build()))
    ready(model)
    assertNull(model.session)
    assertEquals("un fiore blu", store.load("a").pages.single().text.value)
  }

  @Test fun correctingTheWordAfterAFailedTitleWriteRecomputesTheSuggestion() {
    val (model, field) = open()
    val input = checkNotNull(field.onCreateInputConnection(EditorInfo()))
    assertTrue(input.setSelection(3, 3))
    assertTrue(input.setComposingText("fiore", 1))
    failTitle.set(true)
    model.close()
    ready(model)
    val session = checkNotNull(model.session)
    assertEquals(SaveState.FAILED, session.state.value.save)
    assertEquals("un fiore", session.state.value.document.info.title)
    assertTrue(input.setComposingText("fiori", 1))
    model.editorDrafts.retrySave(session)
    assertTrue(kotlinx.coroutines.runBlocking { session.flush() })
    val retried = store.load("a")
    assertEquals("un fiori", retried.pages.single().text.value)
    assertEquals("un fiori", retried.info.title)
    assertTrue(input.commitText("fiori", 1))
    model.close()
    ready(model)
    assertNull(model.session)
    val note = store.load("a")
    assertEquals("un fiori", note.pages.single().text.value)
    assertEquals("un fiori", note.info.title)
  }

  @Test fun aTitleEnteredAndClearedWhileLeavingStaysBlank() {
    val (model, field) = open()
    val input = checkNotNull(field.onCreateInputConnection(EditorInfo()))
    assertTrue(input.setSelection(3, 3))
    assertTrue(input.setComposingText("fiore", 1))
    model.close()
    val session = checkNotNull(model.session)
    session.rename("Manuale")
    session.rename("")
    assertTrue(input.setComposingText("fiori", 1))
    ready(model)
    assertNull(model.session)
    val note = store.load("a")
    assertEquals("un fiori", note.pages.single().text.value)
    assertEquals("", note.info.title)
  }
}
