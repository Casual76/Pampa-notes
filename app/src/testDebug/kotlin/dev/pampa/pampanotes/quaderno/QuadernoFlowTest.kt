package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.quaderno.library.LibraryAction
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.quaderno.media.NotebookPdf
import kotlinx.coroutines.runBlocking
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w840dp-h665dp-mdpi")
class QuadernoFlowTest {
  @get:Rule val rule = createComposeRule()
  private val application = ApplicationProvider.getApplicationContext<Application>()
  private val saved = SavedStateHandle()
  private lateinit var model: QuadernoViewModel

  private fun launch(large: Boolean = false, writer: (suspend (NotebookDocument, File) -> Unit)? = null) {
    rule.runOnUiThread { model = QuadernoViewModel(application, saved, writer) }
    rule.setContent {
      if (large) {
        CompositionLocalProvider(LocalDensity provides Density(1f, 2f), LocalLayoutDirection provides LayoutDirection.Rtl) {
          QuadernoApp(model)
        }
      } else QuadernoApp(model)
    }
    await()
  }

  private fun await(expectedMessage: String? = null) {
    rule.waitUntil(10_000L) {
      org.robolectric.shadows.ShadowLooper.idleMainLooper()
      !model.busy && model.session?.state?.value?.save != SaveState.SAVING
    }
    rule.waitForIdle()
    assertEquals(expectedMessage, model.message)
  }

  private fun create() {
    rule.runOnIdle { model.create(NoteInfo.ROOT, Paper.DOTS) }
    await()
    rule.onNodeWithContentDescription(application.getString(R.string.qn_title)).assertIsDisplayed()
  }

  @Test fun writeSaveReopenAndExportWithoutTheLibraryDatabase() {
    launch()
    create()
    val current = requireNotNull(model.session)
    val id = current.state.value.document.info.id
    rule.onNodeWithContentDescription(application.getString(R.string.qn_title)).performTextInput("Onde")
    rule.runOnIdle {
      val stroke = PenStroke(points = InkPoints.Builder().apply {
        add(55f, 120f, 0, .61f, .4f, -.3f)
        add(60f, 122f, 4, .64f, .3f, -.22f)
      }.build())
      current.edit(current.state.value.page.copy(text = PageText("Energia"), strokes = listOf(stroke)))
    }
    await()
    rule.runOnIdle { model.close() }
    await()
    assertNull(model.session)
    assertEquals("Onde", model.catalog.notes.single().title)
    rule.onNodeWithText("Onde").performClick()
    await()
    assertEquals(id, model.session!!.state.value.document.info.id)
    assertEquals(current.state.value.page, model.session!!.state.value.page)
    val output = File(application.cacheDir, "current.pn")
    model.store.export(listOf(id), output)
    assertEquals(current.state.value.page, NotebookArchive.readCurrent(output).single().pages.single())
    rule.runOnIdle { model.close() }
    await()
    rule.runOnIdle { model.choose(Uri.fromFile(output)) }
    await()
    assertEquals(2, model.catalog.notes.size)
    assertNotEquals(id, model.session!!.state.value.document.info.id)
    assertEquals(Paper.DOTS, model.session!!.state.value.page.paper)
  }

  @Test fun waitingForTheMissingPdfDoesNotPreventTypingInTheOpenNote() {
    launch()
    val asset = Asset("a".repeat(64), 1000, "application/pdf")
    val background = PdfBackground(asset, 1)
    val saved = model.store.save(NotebookDocument(pages = listOf(NotePage(pdf = background)),
      paginated = true, missingMedia = setOf(asset.sha256)))
    rule.runOnIdle { model.open(saved.info.id) }
    await()
    rule.onNodeWithText(application.getString(R.string.qn_waiting_pdf)).assertIsDisplayed()
    rule.onNodeWithText(application.getString(R.string.qn_media_error)).assertDoesNotExist()
    rule.onNodeWithContentDescription(application.getString(R.string.qtools_keyboard)).performClick()
    rule.runOnIdle { bodyEditor().text.append("Quando torna lo sfondo") }
    await()
    val current = model.store.load(saved.info.id)
    assertEquals("Quando torna lo sfondo", current.pages.single().text.value)
    assertEquals(background, current.pages.single().pdf)
    assertEquals(setOf(asset.sha256), current.missingMedia)
    rule.onNodeWithText(application.getString(R.string.qn_media_error)).assertDoesNotExist()
  }

  @Test fun wheelAndFormattingCanBeOpenedAtDoubleSizeInRtl() {
    launch(large = true)
    create()
    rule.onNodeWithContentDescription(application.getString(R.string.qtools_wheel)).performClick()
    rule.waitForIdle()
    rule.onNodeWithContentDescription(application.getString(R.string.qtools_keyboard)).performScrollTo().performClick()
    rule.waitForIdle()
    rule.onNodeWithContentDescription(application.getString(R.string.qn_bold)).assertExists()
  }

  @Test fun pickerResultIsNotLostDuringInitialRestoration() {
    val source = File(application.cacheDir, "copy.pn")
    val incoming = dev.pampa.pampanotes.core.quaderno.storage.NotebookStore(
      File(application.cacheDir, "incoming"))
    val doc = incoming.save(NotebookDocument(info = NoteInfo(title = "Ritorno")))
    incoming.export(listOf(doc.info.id), source)
    rule.runOnUiThread {
      model = QuadernoViewModel(application, saved)
      model.choose(Uri.fromFile(source))
    }
    await()
    assertEquals("Ritorno", model.session?.state?.value?.document?.info?.title)
    assertEquals(1, model.catalog.notes.size)
  }

  @Test fun exportFormatsAreSelectableAndOnlyPnAndPdfAllowJoining() {
    launch()
    create()
    val note = model.session!!.state.value.document.info.id
    rule.runOnIdle { model.startExport(listOf(note)) }
    await()
    listOf(R.string.qn_format_pn, R.string.qn_format_pdf, R.string.qn_format_word).forEach {
      rule.onNodeWithText(application.getString(it)).assertExists()
    }
    rule.onNodeWithText(application.getString(R.string.qn_cancel)).performClick()
    rule.waitForIdle()
    assertNull(model.savingIds)
    assertThrows(IllegalArgumentException::class.java) {
      ExportRequest(listOf("one", "two"), separate = false, format = NotebookFormat.WORD)
    }
    assertThrows(IllegalArgumentException::class.java) { ExportRequest(emptyList(), false, NotebookFormat.PN) }
  }

  @Test fun anInterruptedCaptureCanBeRecoveredAndOpenedFromTheSheet() {
    val directory = File(application.filesDir, "quaderno")
    val incoming = dev.pampa.pampanotes.core.quaderno.storage.NotebookStore(directory)
    val partId = "active"
    val draft = dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft(
      partId = partId, title = "Audio sintetico")
    val body = PageText("Scrittura", anchors = listOf(TextAnchor(0, 9, AudioAnchor(partId, 20))))
    val note = incoming.save(NotebookDocument(pages = listOf(NotePage(text = body)), draft = draft))
    val target = dev.pampa.pampanotes.core.quaderno.voice.WaveDrafts(
      File(application.filesDir, "voice-drafts")).target(partId)
    val header = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
      .put("RIFF".encodeToByteArray()).putInt(36).put("WAVEfmt ".encodeToByteArray())
      .putInt(16).putShort(1).putShort(1).putInt(16000).putInt(32000).putShort(2).putShort(16)
      .put("data".encodeToByteArray()).putInt(0)
    target.writeBytes(header.array() + ByteArray(32000))
    saved["note"] = note.info.id
    rule.runOnUiThread { model = QuadernoViewModel(application, saved) }
    rule.waitUntil(10_000) {
      org.robolectric.shadows.ShadowLooper.idleMainLooper()
      !model.busy
    }
    assertEquals(application.getString(R.string.qn_record_recovered), model.message)
    assertFalse(target.exists())
    val restored = incoming.load(note.info.id)
    assertNull(restored.draft)
    assertEquals(1000L, restored.recordings.single().parts.single().durationMs)
    assertEquals(body, restored.pages.single().text)
    assertTrue(incoming.catalog().recordingDrafts.isEmpty())
    rule.runOnUiThread { model.dismissMessage() }
    rule.setContent { QuadernoApp(model) }
    await()
    rule.onNodeWithContentDescription(application.getString(R.string.qn_voice)).performClick()
    rule.waitForIdle()
    rule.onNodeWithText("Audio sintetico").assertExists()
    rule.onNodeWithText(application.getString(R.string.qn_listen_points)).performClick()
    rule.waitForIdle()
    rule.onNodeWithText("Scrittura").assertExists()
    rule.onNodeWithContentDescription(application.getString(R.string.qn_listen_here)).assertExists()
    assertEquals(1, incoming.load(note.info.id).recordings.size)
  }

  @Test fun theUserCanCorrectWordsThenRenameOneSpeakerAndUndoTheTwoSteps() {
    val store = dev.pampa.pampanotes.core.quaderno.storage.NotebookStore(File(application.filesDir, "quaderno"))
    val wave = File(application.cacheDir, "lesson.wav").apply { writeBytes(voiceSecond()) }
    val asset = Asset(NotebookArchive.sha256(wave), wave.length(), "audio/wav")
    val part = RecordingPart(asset = asset, durationMs = 1000)
    val moment = AudioAnchor(part.id, 100, 800)
    val initial = RecordingVersion(text = "Luce verde", model = "Locale",
      anchors = listOf(TextAnchor(0, 10, moment)), voices = listOf(VoiceSpan(0, 10, part.id, "Voce 1")))
    val voice = Recording(parts = listOf(part), versions = listOf(initial), currentVersion = initial.id)
    val loaded = store.save(NotebookDocument(recordings = listOf(voice)), mapOf(asset.sha256 to wave))
    saved["note"] = loaded.info.id
    launch()
    val session = requireNotNull(model.session)
    fun displayed(text: String) {
      rule.waitUntil(10_000) {
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
      }
    }
    fun press(id: Int) {
      val label = application.getString(id)
      displayed(label)
      rule.onNodeWithText(label).performScrollTo().assertIsEnabled().performClick()
      rule.waitForIdle()
    }
    fun save(count: Int): Recording {
      press(R.string.qn_transcript_save)
      rule.waitUntil(10_000) {
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        session.state.value.document.recordings.single().versions.size == count
      }
      await()
      return store.load(session.noteId).recordings.single()
    }
    rule.onNodeWithContentDescription(application.getString(R.string.qn_voice)).performClick()
    press(R.string.qn_voice_options)
    press(R.string.qn_transcript_edit)
    displayed(initial.text)
    rule.onNodeWithText(initial.text).performClick()
    rule.onNode(hasSetTextAction() and hasText(initial.text)).performTextReplacement("Luce gialla")
    val corrected = save(2)
    val version = corrected.versions.last()
    assertEquals("Luce gialla", version.text)
    assertEquals(moment, version.anchors.single().audio)
    assertTrue(corrected.manuallySelected)
    press(R.string.qn_transcript_edit)
    displayed(application.getString(R.string.qn_transcript_rename))
    rule.onNodeWithText(application.getString(R.string.qn_transcript_rename)).performClick()
    displayed("Voce 1")
    rule.onNodeWithText("Voce 1").performClick()
    rule.onNode(hasSetTextAction() and hasText("Voce 1")).performTextReplacement("Docente")
    val named = save(3)
    assertEquals("Docente", named.versions.last().voices.single().label)
    assertEquals(initial, named.versions.first())
    assertEquals(voice.parts, named.parts)
    rule.runOnIdle { session.undo() }
    await()
    assertEquals(corrected, store.load(session.noteId).recordings.single())
    rule.runOnIdle { session.undo() }
    await()
    assertEquals(voice, store.load(session.noteId).recordings.single())
  }

  @Test fun paginatedNotesCanBeMovedDuplicatedAndRestoredWithoutMixingTheirContents() {
    launch()
    rule.runOnIdle { model.createPaged(NoteInfo.ROOT, Paper.RULED) }
    await()
    val note = requireNotNull(model.session)
    assertTrue(note.state.value.document.paginated)
    val id = note.state.value.document.info.id
    rule.runOnIdle {
      note.rename("Prima")
      note.edit(note.state.value.page.copy(text = PageText("Contenuto")))
      model.close()
    }
    await()
    fun manage(action: LibraryAction) {
      rule.runOnIdle { model.manage(listOf(id), action) }
      await()
    }
    manage(LibraryAction.Pin(true))
    assertTrue(model.catalog.notes.single().pinned)
    manage(LibraryAction.Duplicate)
    assertEquals(2, model.catalog.notes.size)
    val copy = model.catalog.notes.single { it.id != id }
    assertFalse(copy.pinned)
    assertEquals("Contenuto", model.store.load(copy.id).pages.first().text.value)
    manage(LibraryAction.Trash)
    assertEquals(setOf(copy.id), model.store.search("Contenuto"))
    manage(LibraryAction.Restore)
    assertEquals(setOf(copy.id, id), model.store.search("Contenuto"))
    runBlocking { application.libraryPreferences.updateData { it.put("course", LibraryFolder("Corso")) } }
    manage(LibraryAction.Move("course"))
    assertEquals("course", model.store.load(id).info.folderId)
    assertEquals(NoteInfo.ROOT, model.store.load(copy.id).info.folderId)
  }

  @Test fun reopeningTheSameNoteRestoresThePageIdentityAfterReordering() {
    launch()
    rule.runOnIdle { model.createPaged(NoteInfo.ROOT, Paper.PLAIN) }
    await()
    val current = model.session!!
    rule.runOnIdle {
      current.insertPage()
      current.insertPage()
      current.showPage(1)
      current.movePage(2)
    }
    await()
    val selected = current.state.value.page.id
    rule.waitUntil(5_000) {
      org.robolectric.shadows.ShadowLooper.idleMainLooper()
      saved.get<String>("page") == selected
    }
    rule.runOnUiThread { model = QuadernoViewModel(application, saved) }
    await()
    assertEquals(2, model.session!!.state.value.index)
    assertEquals(selected, model.session!!.state.value.page.id)
  }

  @Test fun addingAPdfFromAContinuousNoteCreatesANewDocumentInTheSameFolder() {
    val pdf = File(application.cacheDir, "Lenti.pdf").apply { writeText("%PDF-1.6\n%%EOF") }
    runBlocking { application.libraryPreferences.updateData { it.put("course", LibraryFolder("Corso")) } }
    var closes = 0
    rule.runOnUiThread {
      model = QuadernoViewModel(application, saved, openPdf = { _, file ->
        assertArrayEquals(pdf.readBytes(), file.readBytes())
        object : NotebookPdf {
          override val count = 2
          override val locked = false
          override suspend fun size(index: Int) = androidx.compose.ui.unit.IntSize(620, 800)
          override suspend fun render(index: Int, target: androidx.compose.ui.unit.IntSize) =
            androidx.compose.ui.graphics.ImageBitmap(target.width, target.height)
          override fun close() { closes++ }
        }
      })
    }
    rule.setContent { QuadernoApp(model) }
    await()
    rule.runOnIdle { model.create("course", Paper.GRID) }
    await()
    val source = requireNotNull(model.session)
    rule.runOnIdle {
      source.rename("Ottica")
      source.edit(source.state.value.page.copy(text = PageText("Appunti sopra il PDF")))
      assertTrue(runBlocking { model.expectPdf() })
      assertEquals("Appunti sopra il PDF", model.store.load(source.noteId).pages.single().text.value)
      model.addPdf(Uri.fromFile(pdf))
    }
    await()
    val incoming = requireNotNull(model.session)
    assertNotSame(source, incoming)
    val original = model.store.load(source.noteId)
    assertEquals("Appunti sopra il PDF", original.pages.single().text.value)
    assertFalse(original.paginated)
    assertNull(original.pages.single().pdf)
    val opened = model.store.load(incoming.noteId)
    assertTrue(opened.paginated)
    assertEquals("course", opened.info.folderId)
    assertEquals(listOf(0, 1), opened.pages.map { it.pdf!!.index })
    assertEquals("Lenti", opened.info.title)
    assertEquals(2, model.catalog.notes.size)
    assertTrue(closes > 0)
    rule.runOnIdle { model.addPdf(Uri.fromFile(pdf)) }
    await()
    assertEquals(2, model.catalog.notes.size)
  }

  private fun whileAddingPdf(withSpeech: Boolean = false, edit: () -> Unit) {
    val started = kotlinx.coroutines.CompletableDeferred<Unit>()
    val ready = kotlinx.coroutines.CompletableDeferred<Unit>()
    val pdf = File(application.cacheDir, "Lento.pdf").apply { writeText("%PDF-1.6\n%%EOF") }
    rule.runOnUiThread {
      model = QuadernoViewModel(application, saved, openPdf = { _, _ ->
        started.complete(Unit)
        ready.await()
        object : NotebookPdf {
          override val count = 1
          override val locked = false
          override suspend fun size(index: Int) = androidx.compose.ui.unit.IntSize(620, 800)
          override suspend fun render(index: Int, target: androidx.compose.ui.unit.IntSize) =
            androidx.compose.ui.graphics.ImageBitmap(target.width, target.height)
          override fun close() = Unit
        }
      })
    }
    rule.setContent { QuadernoApp(model) }
    await()
    if (withSpeech) {
      val note = storeTranscript()
      rule.runOnIdle { model.open(note.info.id) }
      await()
    } else create()
    val original = requireNotNull(model.session)
    rule.runOnIdle {
      assertTrue(runBlocking { model.expectPdf() })
      model.addPdf(Uri.fromFile(pdf))
    }
    rule.waitUntil(10_000) {
      org.robolectric.shadows.ShadowLooper.idleMainLooper()
      started.isCompleted
    }
    try { edit() } finally { ready.complete(Unit) }
    rule.waitUntil(10_000) {
      org.robolectric.shadows.ShadowLooper.idleMainLooper()
      !model.busy
    }
    assertSame(original, model.session)
    assertEquals(2, model.catalog.notes.size)
    assertEquals("Lento", model.catalog.notes.single { it.id != original.noteId }.title)
    rule.runOnUiThread { model.dismissMessage() }
  }

  @Test fun anUncommittedWordKeepsTheOriginalOpenDuringASlowPdfImport() {
    whileAddingPdf {
      rule.onNodeWithContentDescription(application.getString(R.string.qtools_keyboard)).performClick()
      rule.runOnIdle {
        val text = bodyEditor()
        val input = requireNotNull(text.onCreateInputConnection(android.view.inputmethod.EditorInfo()))
        assertTrue(input.setComposingText("Ottica", 1))
        assertTrue(text.isComposingText)
      }
    }
    rule.runOnIdle { bodyEditor().finishEditing() }
    await()
    val note = requireNotNull(model.session)
    assertEquals("Ottica", model.store.load(note.noteId).pages.single().text.value)
  }

  private fun storeTranscript(): NotebookDocument {
    val version = RecordingVersion(text = "Luce verde", model = "Locale")
    val voice = Recording(parts = emptyList(), versions = listOf(version), currentVersion = version.id)
    return model.store.save(NotebookDocument(recordings = listOf(voice)))
  }

  private fun typeCorrection() {
    rule.onNodeWithContentDescription(application.getString(R.string.qn_voice)).performClick()
    rule.onNodeWithText(application.getString(R.string.qn_voice_options)).performScrollTo().performClick()
    rule.onNodeWithText(application.getString(R.string.qn_transcript_edit)).performScrollTo().performClick()
    rule.waitUntil(5000) { rule.onAllNodesWithText("Luce verde").fetchSemanticsNodes().isNotEmpty() }
    rule.onNodeWithText("Luce verde").performClick()
    val field = rule.onNode(hasSetTextAction() and hasText("Luce verde"))
    field.performTextReplacement("Luce gialla")
    rule.onNode(hasSetTextAction() and hasText("Luce gialla")).performTextInputSelection(
      androidx.compose.ui.text.TextRange(1, 3))
  }

  @Test fun aSlowPdfImportKeepsTheDraftCorrectionAndTheOriginalInView() {
    whileAddingPdf(withSpeech = true) { typeCorrection() }
    rule.onNode(hasSetTextAction() and hasText("Luce gialla")).assertExists()
  }

  @Test fun recreatingTheWholeViewKeepsTheCorrectionAndDoesNotSaveItToTheDocument() {
    val epoch = androidx.compose.runtime.mutableIntStateOf(0)
    rule.runOnUiThread { model = QuadernoViewModel(application, saved) }
    rule.setContent { androidx.compose.runtime.key(epoch.intValue) { QuadernoApp(model) } }
    await()
    val note = storeTranscript()
    rule.runOnIdle { model.open(note.info.id) }
    await()
    typeCorrection()
    rule.runOnUiThread { epoch.intValue++ }
    rule.waitForIdle()
    val field = rule.onNode(hasSetTextAction() and hasText("Luce gialla"))
    field.assertExists().assert(SemanticsMatcher.expectValue(
      androidx.compose.ui.semantics.SemanticsProperties.TextSelectionRange, androidx.compose.ui.text.TextRange(1, 3)))
    assertEquals(note, model.store.load(note.info.id))
    rule.onNodeWithText(application.getString(R.string.qn_transcript_back)).performScrollTo().performClick()
    rule.onNodeWithText(application.getString(R.string.qn_transcript_discard)).assertExists()
  }

  @Test fun aDraftUnderCompositionCannotBecomeATranscriptVersion() {
    launch()
    val note = storeTranscript()
    rule.runOnIdle { model.open(note.info.id) }
    await()
    typeCorrection()
    fun type(text: String, composing: Boolean) = rule.runOnIdle {
      val draft = requireNotNull(model.voiceEdits.memory.editing)
      draft.value = androidx.compose.ui.text.input.TextFieldValue(text,
        selection = androidx.compose.ui.text.TextRange(text.length),
        composition = if (composing) androidx.compose.ui.text.TextRange(0, text.length) else null)
    }
    type("とうきょう", true)
    val save = rule.onNodeWithText(application.getString(R.string.qn_transcript_save))
    save.performScrollTo().assertIsNotEnabled()
    assertEquals(note, model.store.load(note.info.id))
    type("東京", false)
    save.performScrollTo().assertIsEnabled().performClick()
    rule.waitUntil(10_000) {
      org.robolectric.shadows.ShadowLooper.idleMainLooper()
      model.session!!.state.value.document.recordings.single().versions.size == 2
    }
    await()
    val result = model.store.load(note.info.id).recordings.single()
    assertEquals(listOf("Luce verde", "東京"), result.versions.map { it.text })
  }

  @Test fun pendingRecordingPermissionKeepsTheOriginalOpenDuringASlowPdfImport() {
    whileAddingPdf { rule.runOnIdle { model.requestRecordingPermission() } }
    assertEquals(model.session?.noteId, saved.get<String>("micNote"))
    rule.runOnIdle { model.permissionResult(false) }
    assertEquals(application.getString(R.string.qn_permission_mic), model.message)
  }

  @Test fun aStrokeStartedWhileOpeningThePdfFinishesOnTheOriginal() {
    val start = android.os.SystemClock.uptimeMillis()
    fun stylus(action: Int, x: Float) {
      val sheet = bodyEditor().parent as dev.pampa.pampanotes.quaderno.editor.NotebookSheet
      val tool = android.view.MotionEvent.PointerProperties().apply {
        id = 1
        toolType = android.view.MotionEvent.TOOL_TYPE_STYLUS
      }
      val point = android.view.MotionEvent.PointerCoords().apply {
        this.x = x
        y = 110f
        pressure = .5f
      }
      val event = android.view.MotionEvent.obtain(start, android.os.SystemClock.uptimeMillis(), action, 1,
        arrayOf(tool), arrayOf(point), 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_STYLUS, 0)
      try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
    }
    whileAddingPdf {
      rule.runOnIdle {
        stylus(android.view.MotionEvent.ACTION_DOWN, 225f)
        stylus(android.view.MotionEvent.ACTION_MOVE, 275f)
      }
    }
    rule.runOnIdle { stylus(android.view.MotionEvent.ACTION_UP, 325f) }
    await()
    val note = requireNotNull(model.session)
    assertEquals(3, model.store.load(note.noteId).pages.single().strokes.single().points.size)
  }

  @Test fun aLateReaderCanRetryTheSelectedFileWithoutCreatingTwoPdfNotes() {
    val pdf = File(application.cacheDir, "Lenti.pdf").apply { writeText("%PDF-1.6\n%%EOF") }
    var attempts = 0
    rule.runOnUiThread {
      model = QuadernoViewModel(application, saved, openPdf = { _, _ ->
        if (++attempts <= 2) throw dev.antigravity.fluidengine.viewer.FluidViewerException(
          dev.antigravity.fluidengine.viewer.FluidViewerFailure.Unsupported, "service")
        object : NotebookPdf {
          override val count = 1
          override val locked = false
          override suspend fun size(index: Int) = androidx.compose.ui.unit.IntSize(620, 800)
          override suspend fun render(index: Int, target: androidx.compose.ui.unit.IntSize) =
            androidx.compose.ui.graphics.ImageBitmap(target.width, target.height)
          override fun close() = Unit
        }
      })
    }
    rule.setContent { QuadernoApp(model) }
    await()
    create()
    val original = requireNotNull(model.session)
    rule.runOnIdle {
      assertTrue(runBlocking { model.expectPdf() })
      model.addPdf(Uri.fromFile(pdf))
    }
    rule.waitUntil(10_000) {
      org.robolectric.shadows.ShadowLooper.idleMainLooper()
      !model.busy
    }
    assertSame(original, model.session)
    assertEquals(1, model.store.catalog().notes.size)
    rule.onNodeWithText(application.getString(R.string.qn_pdf_service_wait)).assertExists()
    rule.onNodeWithText(application.getString(R.string.qn_retry)).performClick()
    await()
    assertEquals("Lenti", model.session!!.state.value.document.info.title)
    assertFalse(model.canRetryPdf)
    rule.runOnIdle { model.retryPdf() }
    assertEquals(2, model.store.catalog().notes.size)
    assertTrue(application.cacheDir.listFiles().orEmpty().none { it.name.startsWith("qn-pdf-import-") })
  }

  @Test fun anUnclassifiedNoteCannotBeRestoredOpenedSearchedOrOfferedForExport() {
    launch()
    val foreign = model.store.save(NotebookDocument(info = NoteInfo(folderId = "unknown", title = "Titolo privato"),
      pages = listOf(NotePage(text = PageText("Nel testo privato")))))
    assertEquals(emptySet<String>(), runBlocking { model.search("privato") })
    fun hidden(action: () -> Unit) {
      rule.runOnIdle { action() }
      rule.waitUntil(5_000) {
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        !model.busy
      }
      assertNull(model.session)
      assertNull(model.savingIds)
      assertEquals(application.getString(R.string.qlibrary_unclassified), model.message)
      rule.runOnUiThread { model.dismissMessage() }
    }
    hidden { model.open(foreign.info.id) }
    hidden { model.startExport(listOf(foreign.info.id)) }
    assertEquals(foreign, model.store.load(foreign.info.id))
    runBlocking { application.libraryPreferences.updateData { it.put("unknown", LibraryFolder("Recuperata")) } }
    rule.runOnIdle { model.open(foreign.info.id) }
    await()
    assertEquals(foreign.info.id, model.session!!.noteId)
  }

  @Test fun orderOfACollectionIsAdjustableBeforeOpeningTheFilePicker() {
    launch()
    val notes = listOf("A", "B", "C").map { label ->
      model.store.save(NotebookDocument(info = NoteInfo(title = label)))
    }
    val ids = notes.map { it.info.id }
    rule.runOnIdle { model.startExport(ids) }
    await()
    rule.onNodeWithText(application.getString(R.string.qn_format_pdf)).performClick()
    rule.waitForIdle()
    rule.onNodeWithText(application.getString(R.string.qn_join)).performClick()
    rule.waitForIdle()
    rule.onNodeWithText(application.getString(R.string.qn_merge_order)).assertExists()
    val ordered = listOf(ids[2], ids[0], ids[1])
    rule.runOnIdle {
      assertThrows(IllegalArgumentException::class.java) { model.orderExport(listOf(ids[0], ids[0], ids[1])) }
      model.orderExport(ordered)
      assertTrue(model.prepareExport(NotebookFormat.PDF, false)!!.endsWith(".pdf"))
    }
    assertEquals(ordered, saved.get<ArrayList<String>>("export"))
  }

  @Test fun duplicatingFromThePageListAndReopeningRestoresThePageAndItsOwnPosition() {
    launch()
    rule.runOnIdle { model.createPaged(NoteInfo.ROOT, Paper.GRID) }
    await()
    val session = requireNotNull(model.session)
    val original = session.state.value.page
    rule.runOnIdle {
      session.edit(original.copy(text = PageText("Velocità")))
      session.rename("Moto")
    }
    await()
    rule.onNodeWithText(application.getString(R.string.qn_page, 1, 1)).performClick()
    // N2a · Dalla griglia: si sceglie la pagina e la si duplica; la copia segue l'originale.
    rule.onNodeWithContentDescription(application.getString(R.string.qpage_select)).performClick()
    rule.onNodeWithContentDescription(application.getString(R.string.qpage_duplicate)).performClick()
    rule.waitUntil(5_000) {
      org.robolectric.shadows.ShadowLooper.idleMainLooper()
      session.state.value.document.pages.size == 2
    }
    await()
    // D64 · Duplicare dalla griglia apre la copia: il foglio delle pagine si chiude sulla copia.
    rule.onNodeWithContentDescription(application.getString(R.string.qpage_duplicate)).assertDoesNotExist()
    assertEquals(1, session.state.value.index)
    val duplicate = session.state.value.page
    assertNotEquals(original.id, duplicate.id)
    assertEquals("Velocità", duplicate.text.value)
    assertEquals(Paper.GRID, duplicate.paper)
    rule.runOnIdle {
      val sheet = bodyEditor().parent as dev.pampa.pampanotes.quaderno.editor.NotebookSheet
      sheet.restore(dev.pampa.pampanotes.core.quaderno.input.SheetPoint(320.0, 770.0), 2.0)
      model.close()
    }
    await()
    assertNull(model.session)
    rule.onNodeWithText("Moto").performClick()
    await()
    val reopened = requireNotNull(model.session)
    assertEquals(duplicate.id, reopened.state.value.page.id)
    rule.runOnIdle {
      val sheet = bodyEditor().parent as dev.pampa.pampanotes.quaderno.editor.NotebookSheet
      val view = requireNotNull(sheet.transform)
      assertEquals(2.0, view.zoom, .001)
      assertEquals(770.0, sheet.activeSlot().toPage(view.readingPoint).y, .01)
      reopened.showPage(0)
    }
    rule.runOnIdle {
      val sheet = bodyEditor().parent as dev.pampa.pampanotes.quaderno.editor.NotebookSheet
      assertEquals(0, sheet.activeIndex)
      assertEquals(0.0, sheet.pageOrigin(sheet.strip.slot(0)).y, 1.0)
      assertEquals(2.0, requireNotNull(sheet.transform).zoom, .001)
    }
  }

  private fun bodyEditor(): dev.pampa.pampanotes.quaderno.text.NotebookTextView {
    fun find(view: android.view.View): dev.pampa.pampanotes.quaderno.text.NotebookTextView? {
      if (view is dev.pampa.pampanotes.quaderno.text.NotebookTextView) return view
      if (view is android.view.ViewGroup) {
        for (index in 0 until view.childCount) find(view.getChildAt(index))?.let { return it }
      }
      return null
    }
    val current = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
      .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).single()
    return requireNotNull(find(current.window.decorView))
  }

  @Test fun returnToPenEndsTypingBeforeTheToolChangeIsRendered() {
    launch()
    create()
    val session = requireNotNull(model.session)
    val keyboard = application.getString(R.string.qtools_keyboard)
    rule.onNodeWithContentDescription(keyboard).performClick()
    val pen = rule.onNodeWithContentDescription(application.getString(R.string.qn_use_pen))
      .fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.OnClick]
    rule.runOnIdle {
      val editor = bodyEditor()
      val old = requireNotNull(editor.onCreateInputConnection(android.view.inputmethod.EditorInfo()))
      assertTrue(old.setComposingText("Ottica", 1))
      assertTrue(requireNotNull(pen.action).invoke())
      // The old IME sends one last command before AndroidView receives the new tool.
      old.commitText("X", 1)
      assertEquals("Ottica", editor.text.toString())
      old.closeConnection()
    }
    await()
    rule.onNodeWithContentDescription(keyboard).performClick()
    rule.runOnIdle {
      val fresh = requireNotNull(bodyEditor().onCreateInputConnection(android.view.inputmethod.EditorInfo()))
      assertTrue(fresh.commitText(" geometrica", 1))
      fresh.closeConnection()
    }
    await()
    assertEquals("Ottica geometrica", model.store.load(session.noteId).pages.single().text.value)
  }

  @Test fun rapidHardwareInputKeepsTheEntireBodyAcrossAutosaves() {
    launch()
    create()
    val note = requireNotNull(model.session)
    rule.onNodeWithContentDescription(application.getString(R.string.qtools_keyboard)).performClick()
    rule.waitForIdle()
    val expected = "Energia e lavoro\nE=mc2\nabcdefghijklmnopqrstuvwxyz0123456789"
    rule.runOnUiThread {
      val text = bodyEditor()
      expected.forEach { text.text.append(it) }
      text.finishEditing()
    }
    await()
    assertEquals(expected, note.state.value.page.text.value)
    assertEquals(expected, model.store.load(note.state.value.document.info.id).pages.single().text.value)
    rule.onNodeWithContentDescription(application.getString(R.string.qn_options)).performClick()
    rule.waitForIdle()
    rule.onNodeWithText(application.getString(R.string.qn_find)).performClick()
    rule.waitForIdle()
    rule.onNodeWithText(application.getString(R.string.qn_find_term), useUnmergedTree = true).assertExists()
  }

  @Test fun conflictOffersASafeCopyAndLeavesBothNotesInTheFolder() {
    launch()
    create()
    val current = requireNotNull(model.session)
    val first = current.state.value.document
    val newer = model.store.save(first.copy(info = first.info.copy(title = "Resta su disco")))
    rule.runOnUiThread { current.rename("Nel foglio") }
    await()
    assertEquals(SaveState.CONFLICT, current.state.value.save)
    rule.runOnIdle {
      assertFalse(runBlocking { model.expectPdf() })
      assertNull(saved.get<String>("pdfNote"))
      model.dismissMessage()
    }
    rule.onNodeWithText(application.getString(R.string.qn_keep_local)).performClick()
    await()
    assertNull(model.session)
    assertEquals(2, model.catalog.notes.size)
    assertEquals(newer, model.store.load(first.info.id))
    val kept = model.catalog.notes.single { it.id != first.info.id }
    assertTrue(kept.title.contains("Nel foglio"))
  }

  @Test fun historyShortcutsFromTitleIncludeTheInkAndTypedBody() {
    launch()
    create()
    val current = requireNotNull(model.session)
    val field = rule.onNodeWithContentDescription(application.getString(R.string.qn_title))
    field.performClick().performTextInput("Onde")
    val stroke = PenStroke(points = InkPoints.Builder().apply { add(100f, 90f, 0) }.build())
    rule.runOnIdle { current.edit(current.state.value.page.copy(strokes = listOf(stroke))) }
    await()
    val keys = androidx.compose.ui.input.key.Key
    field.performKeyInput { withKeyDown(keys.CtrlLeft) { pressKey(keys.Z) } }
    await()
    assertEquals("Onde", current.state.value.document.info.title)
    assertTrue(current.state.value.page.strokes.isEmpty())
    field.performKeyInput { withKeyDown(keys.CtrlLeft) { pressKey(keys.Y) } }
    await()
    assertEquals(listOf(stroke), current.state.value.page.strokes)
  }

  @Test fun startupCleansOnlyAnExactAudioPartThatAlreadyReachedThePrivateArchive() {
    val directory = File(application.filesDir, "quaderno")
    val store = dev.pampa.pampanotes.core.quaderno.storage.NotebookStore(directory)
    val drafts = dev.pampa.pampanotes.core.quaderno.voice.WaveDrafts(File(application.filesDir, "voice-drafts"))
    val first = drafts.target("final")
    val second = drafts.target("changed")
    val unknown = drafts.target("unknown")
    first.writeBytes(ByteArray(32000) { it.toByte() })
    first.copyTo(second)
    first.copyTo(unknown)
    val audio = Asset(NotebookArchive.sha256(first), first.length(), "audio/wav")
    val recording = Recording(parts = listOf(RecordingPart("final", audio, 1000), RecordingPart("changed", audio, 1000)))
    val saved = store.save(NotebookDocument(recordings = listOf(recording)), mapOf(audio.sha256 to first))
    second.writeBytes(ByteArray(32000))
    launch()
    assertFalse(first.exists())
    assertTrue(second.exists())
    assertTrue(unknown.exists())
    assertEquals(saved, store.load(saved.info.id))
  }

  @Test fun printCommandStagesTheCurrentRevisionAndReleasesThePrivateCopy() {
    var staged: NotebookDocument? = null
    launch { note, destination ->
      staged = note
      destination.outputStream().use { out ->
        val pdf = dev.pampa.pampanotes.core.quaderno.output.RasterPdf(out, 1)
        pdf.page(595, 842, 2, 2) { _, row -> row.fill(android.graphics.Color.WHITE) }
        pdf.finish()
      }
    }
    create()
    val session = requireNotNull(model.session)
    rule.runOnUiThread { session.edit(session.state.value.page.copy(text = PageText("Pagine da stampare"))) }
    await()
    rule.onNodeWithContentDescription(application.getString(R.string.qn_options)).performClick()
    rule.waitForIdle()
    rule.onNodeWithText(application.getString(R.string.qn_print)).performScrollTo().assertIsDisplayed().performClick()
    await()
    val preview = requireNotNull(model.printPreview)
    assertEquals(session.state.value.document, staged)
    assertTrue(preview.file.inputStream().use { it.readNBytes(5).decodeToString() == "%PDF-" })
    assertTrue(preview.accepts(session))
    rule.runOnIdle { session.rename("Modificato durante la preparazione") }
    assertFalse(preview.accepts(session))
    await()
    rule.runOnIdle { model.printFinished(preview) }
    assertNull(model.printPreview)
    rule.waitUntil(5000L) { !preview.file.exists() }
    assertTrue(model.store.load(session.state.value.document.info.id).pages.single().text.value.isNotEmpty())
  }

  @Test fun selectingSeveralFilesPreparesOneReviewAndPublishesOnlyAfterConfirmation() {
    launch()
    val sources = dev.pampa.pampanotes.core.quaderno.storage.NotebookStore(File(application.cacheDir, "many"))
    val files = listOf("Fisica", "Storia").map { title ->
      val note = sources.save(NotebookDocument(info = NoteInfo(title = title)))
      File(application.cacheDir, title + ".pn").also { sources.export(listOf(note.info.id), it) }
    }
    val broken = File(application.cacheDir, "Non valido.pn").apply { writeText("broken") }
    val items = (files + broken).map(Uri::fromFile)
    rule.runOnIdle { model.chooseMany(items) }
    await()
    val batch = requireNotNull(model.batch)
    assertEquals(2, batch.revisions.size)
    assertEquals(1, batch.failures.size)
    assertTrue(model.store.list().isEmpty())
    rule.onNodeWithText(application.getString(R.string.qn_batch_title)).assertExists()
    rule.runOnIdle { model.cancelBatch() }
    await()
    assertNull(model.batch)
    assertTrue(model.store.list().isEmpty())
    rule.runOnIdle { model.chooseMany(items) }
    await()
    rule.onNodeWithText(application.getString(R.string.qn_batch_confirm, 2)).performScrollTo().performClick()
    await()
    assertEquals(setOf("Fisica", "Storia"), model.catalog.notes.map { it.title }.toSet())
    assertNull(model.session)
    assertNull(model.batch)
    assertTrue(broken.isFile && files.all { it.isFile })
  }

  @Test fun anAuthorizedImportRequiresTheBatchSwitchAndManualTranscriptionIsStillAvailable() {
    val ledger = dev.pampa.pampanotes.core.quaderno.transcription.TranscriptionLedger(
      File(application.noBackupFilesDir, "local-orders"),
      dev.pampa.pampanotes.core.quaderno.transcription.TranscriptionOwner("sample", "device"))
    val policy = dev.pampa.pampanotes.core.quaderno.storage.NotebookTranscriptions(ledger,
      { dev.pampa.pampanotes.core.quaderno.storage.TranscriptionPreferences(paired = true) }, { true })
    rule.runOnUiThread { model = QuadernoViewModel(application, saved, transcriptions = policy) }
    rule.setContent { QuadernoApp(model) }
    await()
    val staged = dev.pampa.pampanotes.core.quaderno.storage.NotebookStore(File(application.cacheDir, "originals"))
    val audio = File(application.cacheDir, "audio").also { it.writeBytes(voiceSecond()) }
    val asset = Asset(NotebookArchive.sha256(audio), audio.length(), "audio/wav")
    val uris = List(2) { index ->
      val recording = Recording(parts = listOf(RecordingPart(asset = asset, durationMs = 1000)))
      val note = staged.save(NotebookDocument(info = NoteInfo(title = "Esercizi $index"),
        recordings = listOf(recording)), mapOf(asset.sha256 to audio))
      val target = File(application.cacheDir, "lezione-$index.pn")
      staged.export(listOf(note.info.id), target, audio = { _, file, out ->
        file.copyTo(out, overwrite = true)
        "audio/wav"
      })
      Uri.fromFile(target)
    }
    rule.runOnIdle { model.chooseMany(uris) }
    await()
    assertTrue(ledger.read().jobs.isEmpty())
    rule.onNodeWithText(application.getString(R.string.qn_batch_transcribe)).assertExists()
    rule.runOnIdle { model.confirmBatch(false) }
    await()
    assertTrue(ledger.read().jobs.isEmpty())
    rule.runOnIdle { model.open(model.catalog.notes.first().id) }
    await()
    rule.onNodeWithContentDescription(application.getString(R.string.qn_voice)).performClick()
    rule.waitForIdle()
    rule.onNodeWithText(application.getString(R.string.qn_transcribe_all)).performScrollTo().performClick()
    await()
    assertTrue(ledger.read().jobs.isEmpty())
    rule.onNodeWithText(application.getString(R.string.qn_orders_start, 1)).performScrollTo().performClick()
    await()
    assertEquals(1, ledger.read().jobs.size)
    rule.runOnIdle { model.dismissTranscription(); model.close() }
    await()
    rule.runOnIdle { model.chooseMany(uris) }
    await()
    rule.runOnIdle { model.confirmBatch(true) }
    await()
    assertEquals(3, ledger.read().jobs.size)
  }

  @Test fun printPreviewMustMatchTheFileOnDiskAfterReturningToTheActivity() {
    launch { _, destination -> destination.writeText("%PDF-1.4 synthetic") }
    create()
    val current = requireNotNull(model.session)
    val version = current.state.value.document
    rule.runOnIdle { model.preparePrint() }
    await()
    val preview = requireNotNull(model.printPreview)
    assertTrue(preview.accepts(current))
    model.store.save(version.copy(info = version.info.copy(title = "Other version")))
    assertFalse(kotlinx.coroutines.runBlocking { preview.confirmedBy(model.store) })
    rule.runOnIdle { model.printFinished(preview) }
  }

  @Test fun aConvertedPortableCopyDoesNotClaimToContainThePrivateSource() {
    val source = dev.pampa.pampanotes.core.quaderno.storage.NotebookStore(
      File(application.filesDir, "quaderno"))
    val notice = ConversionNotice(missingImages = 3)
    val note = source.save(NotebookDocument(info = NoteInfo(conversion = notice)))
    saved["note"] = note.info.id
    launch()
    rule.onNodeWithContentDescription(application.getString(R.string.qn_converted)).performClick()
    rule.waitForIdle()
    rule.onNodeWithText(application.getString(R.string.qn_uncertain), substring = true).assertDoesNotExist()
    rule.onNodeWithText(application.getString(R.string.qn_conversion_without_source), substring = true).assertExists()
  }

  @Test fun ariaOpensOnlyOnDemandAndDoesNotMutateTheCurrentPage() {
    launch()
    val key = application.getString(R.string.qn_aria_open)
    assertNull(model.aria.state.value)
    rule.onNodeWithContentDescription(key).performClick()
    rule.waitForIdle()
    assertEquals(dev.pampa.pampanotes.quaderno.aria.AriaAction.SEARCH, model.aria.state.value!!.action)
    rule.runOnIdle { model.aria.dismiss() }
    rule.waitForIdle()
    create()
    val session = requireNotNull(model.session)
    rule.runOnIdle { session.edit(session.state.value.page.copy(text = PageText("Ottica e onde"))) }
    await()
    val expected = session.state.value.document
    rule.onNodeWithContentDescription(key).performClick()
    rule.waitUntil(10_000) {
      org.robolectric.shadows.ShadowLooper.idleMainLooper()
      model.aria.state.value?.busy == false
    }
    assertEquals(1, model.aria.state.value!!.notes)
    rule.runOnIdle { model.aria.select(dev.pampa.pampanotes.quaderno.aria.AriaAction.SUMMARY) }
    rule.waitUntil(10_000) {
      org.robolectric.shadows.ShadowLooper.idleMainLooper()
      model.aria.state.value?.busy == false
    }
    assertEquals("Ottica e onde", model.aria.state.value!!.excerpt)
    rule.runOnIdle { model.aria.dismiss() }
    assertEquals(expected, session.state.value.document)
    assertEquals(expected, model.store.load(expected.info.id))
  }

  @Config(sdk = [34])
  @Test fun pastingAtTheKeyboardCursorReservesARealLineUntilThePhotoIsPinned() {
    launch()
    create()
    val session = requireNotNull(model.session)
    val ink = PenStroke(points = InkPoints.Builder().apply { add(130f, 190f, 0) }.build())
    rule.runOnIdle { session.edit(session.state.value.page.copy(strokes = listOf(ink))) }
    val uri = Uri.parse("content://example.quaderno/exercise/4321")
    val bytes = java.io.ByteArrayOutputStream()
    val bitmap = android.graphics.Bitmap.createBitmap(40, 10, android.graphics.Bitmap.Config.ARGB_8888)
    bitmap.eraseColor(android.graphics.Color.BLUE)
    assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, bytes))
    bitmap.recycle()
    org.robolectric.Shadows.shadowOf(application.contentResolver).registerInputStreamSupplier(uri) {
      bytes.toByteArray().inputStream()
    }
    rule.onNodeWithContentDescription(application.getString(R.string.qtools_keyboard)).performClick()
    rule.runOnIdle {
      val text = bodyEditor()
      text.text.append("PrimaDopo")
      text.setSelection(5)
      val keyboard = requireNotNull(text.onCreateInputConnection(android.view.inputmethod.EditorInfo()))
      val description = android.content.ClipDescription("Foto", arrayOf("image/png"))
      assertTrue(keyboard.commitContent(android.view.inputmethod.InputContentInfo(uri, description, null), 0, null))
    }
    await()
    val pasted = session.state.value.page
    assertEquals("Prima\nDopo", pasted.text.value)
    assertEquals(5, pasted.text.figures.single().offset)
    val photo = pasted.images.single()
    assertEquals(photo.id, pasted.text.figures.single().imageId)
    rule.runOnIdle {
      val text = bodyEditor()
      assertEquals(6, text.selectionStart)
      val lines = requireNotNull(text.layout)
      assertTrue(text.totalPaddingTop + lines.getLineTop(1) >= photo.top + photo.height)
      text.text.insert(0, "Inizio\n")
    }
    await()
    val moved = session.state.value.page
    assertEquals(ink, moved.strokes.single())
    val newTop = moved.images.single().top
    assertTrue(newTop > photo.top)
    assertEquals(moved, model.store.load(session.noteId).pages.single())
    rule.onNodeWithContentDescription(application.getString(R.string.qn_options)).performClick()
    rule.onNodeWithText(application.getString(R.string.qn_manage_photos)).assertIsDisplayed().performClick()
    rule.waitUntil(5_000) {
      rule.onAllNodesWithText(application.getString(R.string.qn_pin_photo)).fetchSemanticsNodes().isNotEmpty()
    }
    rule.onNodeWithText(application.getString(R.string.qn_pin_photo)).performScrollTo().performClick()
    await()
    val pinned = session.state.value.page
    assertNull(pinned.text.figures.single().imageId)
    assertEquals(newTop, pinned.images.single().top)
    rule.runOnIdle { bodyEditor().text.insert(0, "Ancora\n") }
    await()
    val current = model.store.load(session.noteId).pages.single()
    assertEquals(ink, current.strokes.single())
    assertEquals(newTop, current.images.single().top)
    rule.runOnIdle { session.undo(); session.undo() }
    await()
    assertEquals(moved, session.state.value.page)
    val target = File(application.cacheDir, "photo-current.pn")
    runBlocking(kotlinx.coroutines.Dispatchers.IO) {
      model.files.export(ExportRequest(listOf(session.noteId), false, NotebookFormat.PN), Uri.fromFile(target))
    }
    val received = NotebookArchive.readCurrent(target).single().pages.single()
    assertEquals(moved.text, received.text)
    assertEquals(newTop, received.images.single().top)
    assertEquals(received.images.single().id, received.text.figures.single().imageId)
    target.delete()
  }

  @Config(sdk = [34]) // The Robolectric ImageDecoder file binding is available in this SDK.
  @Test fun pastedImageHasALocalCopyEvenWhenItsGrantExpiresAndUndoCanRestoreIt() {
    launch()
    create()
    val uri = Uri.parse("content://example.quaderno/exercise/91")
    val png = java.io.ByteArrayOutputStream()
    val bitmap = android.graphics.Bitmap.createBitmap(20, 10, android.graphics.Bitmap.Config.ARGB_8888)
    bitmap.eraseColor(android.graphics.Color.CYAN)
    assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, png))
    bitmap.recycle()
    var released = 0
    val resolver = org.robolectric.Shadows.shadowOf(application.contentResolver)
    resolver.registerInputStreamSupplier(uri) {
      check(released == 0)
      png.toByteArray().inputStream()
    }
    val session = requireNotNull(model.session)
    val before = session.state.value.page
    val entry = dev.pampa.pampanotes.quaderno.media.IncomingPhoto(uri) { released++ }
    val at = dev.pampa.pampanotes.core.quaderno.input.SheetPoint(540.0, 580.0)
    rule.runOnIdle {
      assertTrue(entry.offer { model.receivePhoto(before.id, at, it) })
    }
    await()
    assertEquals(1, released)
    val inserted = session.state.value.page.images.single()
    assertEquals(540f, inserted.left + inserted.width / 2, 0.1f)
    assertEquals(580f, inserted.top + inserted.height / 2, 0.1f)
    model.store.verifyAsset(session.noteId, inserted.asset)
    assertTrue(application.cacheDir.listFiles()!!.none { it.name.startsWith("qn-image-") })
    rule.runOnIdle { session.undo() }
    await()
    assertEquals(before, session.state.value.page)
    rule.runOnIdle { session.redo() }
    await()
    assertEquals(inserted, session.state.value.page.images.single())
    rule.runOnIdle { model.close() }
    await()
    assertEquals(inserted, model.store.load(session.noteId).pages.single().images.single())
    assertEquals(1, released)
  }

  @Config(sdk = [34])
  @Test fun placementDuringAPageChangeKeepsTheTargetAndReleasesTheGrantOnce() =
    delayedPhoto(fromClipboard = false)

  @Config(sdk = [34])
  @Test fun clipboardPhotoCannotChangeThePageWeLeft() = delayedPhoto(fromClipboard = true)

  @Config(sdk = [34])
  @Test fun clipboardPhotoCannotModifyAReadOnlyPage() = delayedPhoto(fromClipboard = true, readOnly = true)

  private fun delayedPhoto(fromClipboard: Boolean, readOnly: Boolean = false) {
    launch()
    rule.runOnIdle { model.createPaged(NoteInfo.ROOT, Paper.PLAIN) }
    await()
    val session = requireNotNull(model.session)
    val first = session.state.value.page
    rule.runOnIdle { session.insertPage(); session.showPage(0) }
    await()
    val second = session.state.value.document.pages[1]
    val uri = Uri.parse("content://example.quaderno/exercise/96")
    val png = java.io.ByteArrayOutputStream()
    val bitmap = android.graphics.Bitmap.createBitmap(21, 21, android.graphics.Bitmap.Config.ARGB_8888)
    bitmap.eraseColor(android.graphics.Color.RED)
    try { assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, png)) } finally { bitmap.recycle() }
    val start = java.util.concurrent.CountDownLatch(1)
    val finish = java.util.concurrent.CountDownLatch(1)
    var released = 0
    org.robolectric.Shadows.shadowOf(application.contentResolver).registerInputStreamSupplier(uri) {
      start.countDown()
      check(finish.await(10, java.util.concurrent.TimeUnit.SECONDS))
      png.toByteArray().inputStream()
    }
    var editable = true
    val entry = if (fromClipboard) {
      requireNotNull(dev.pampa.pampanotes.quaderno.media.IncomingPhoto.fromClip(
        android.content.ClipData("foto", arrayOf("image/png"), android.content.ClipData.Item(uri)),
      )).apply { destinationAvailable = { editable } }
    } else dev.pampa.pampanotes.quaderno.media.IncomingPhoto(uri) { released++ }
    val position = dev.pampa.pampanotes.core.quaderno.input.SheetPoint(500.0, 550.0)
    try {
      rule.runOnIdle { assertTrue(entry.offer { model.receivePhoto(first.id, position, it) }) }
      assertTrue(start.await(5, java.util.concurrent.TimeUnit.SECONDS))
      rule.runOnUiThread { if (readOnly) editable = false else session.showPage(1) }
      assertEquals(0, released)
    } finally { finish.countDown() }
    await(if (fromClipboard) application.getString(R.string.qn_photo_retry) else null)
    if (!fromClipboard) assertEquals(1, released)
    assertEquals(if (readOnly) first else second, session.state.value.page)
    assertEquals(if (fromClipboard) 0 else 1, model.store.load(session.noteId).pages[0].images.size)
    if (fromClipboard) {
      assertTrue(application.cacheDir.listFiles()!!.none { it.name.startsWith("qn-image-") })
    }
    assertTrue(session.state.value.page.images.isEmpty())
  }

  @Test fun anIndividualPnWithVoiceWaitsForItsOwnConsentAndCanBeCancelled() {
    val ledger = dev.pampa.pampanotes.core.quaderno.transcription.TranscriptionLedger(
      File(application.noBackupFilesDir, "single-orders"),
      dev.pampa.pampanotes.core.quaderno.transcription.TranscriptionOwner("school", "tablet"))
    val policy = dev.pampa.pampanotes.core.quaderno.storage.NotebookTranscriptions(ledger,
      { dev.pampa.pampanotes.core.quaderno.storage.TranscriptionPreferences(paired = true) }, { true })
    rule.runOnUiThread { model = QuadernoViewModel(application, saved, transcriptions = policy) }
    rule.setContent { QuadernoApp(model) }
    await()
    val staged = dev.pampa.pampanotes.core.quaderno.storage.NotebookStore(File(application.cacheDir, "fixture"))
    val original = File(application.cacheDir, "component").also { it.writeBytes(voiceSecond()) }
    val wave = Asset(NotebookArchive.sha256(original), original.length(), "audio/wav")
    val recording = Recording(parts = listOf(RecordingPart(asset = wave, durationMs = 1000)))
    val source = staged.save(NotebookDocument(recordings = listOf(recording)), mapOf(wave.sha256 to original))
    val target = File(application.cacheDir, "lezione.pn")
    staged.export(listOf(source.info.id), target, audio = { _, file, out ->
      file.copyTo(out, overwrite = true)
      "audio/wav"
    })
    fun prepare() {
      rule.runOnIdle { model.choose(Uri.fromFile(target)) }
      await()
      assertNull(model.session)
      assertNotNull(model.preview)
      assertTrue(ledger.read().jobs.isEmpty())
      rule.onNodeWithText(application.getString(R.string.qn_batch_transcribe)).assertExists()
    }
    prepare()
    assertTrue(model.store.list().isEmpty())
    rule.runOnIdle { model.cancelImport() }
    await()
    assertTrue(model.store.list().isEmpty())
    prepare()
    rule.runOnIdle { model.confirmImport(false) }
    await()
    assertTrue(ledger.read().jobs.isEmpty())
    rule.runOnIdle { model.close() }
    await()
    prepare()
    rule.runOnIdle { model.confirmImport(true) }
    await()
    val order = ledger.read().jobs.values.single()
    assertEquals(dev.pampa.pampanotes.core.quaderno.transcription.Origin.IMPORT, order.pending.order.origin)
    assertEquals(model.session!!.state.value.document.recordings.single().id, order.pending.recordingId)
    assertEquals(2, model.store.list().size)
  }

  @Test fun aStandaloneWaveAndAnOrdinaryDocumentUseTheSameBatchDecision() {
    val ledger = dev.pampa.pampanotes.core.quaderno.transcription.TranscriptionLedger(
      File(application.noBackupFilesDir, "external-orders"),
      dev.pampa.pampanotes.core.quaderno.transcription.TranscriptionOwner("school", "tablet"))
    val policy = dev.pampa.pampanotes.core.quaderno.storage.NotebookTranscriptions(ledger,
      { dev.pampa.pampanotes.core.quaderno.storage.TranscriptionPreferences(paired = true) }, { true })
    rule.runOnUiThread { model = QuadernoViewModel(application, saved, transcriptions = policy) }
    rule.setContent { QuadernoApp(model) }
    await()
    val wave = File(application.cacheDir, "Lezione.wav").also { it.writeBytes(voiceSecond()) }
    rule.runOnIdle { model.choose(Uri.fromFile(wave)) }
    await()
    assertTrue(ledger.read().jobs.isEmpty())
    assertNotNull(model.preview)
    rule.runOnIdle { model.confirmImport(false) }
    await()
    assertEquals("Lezione", model.session!!.state.value.document.info.title)
    assertEquals(1000L, model.session!!.state.value.document.recordings.single().parts.single().durationMs)
    rule.runOnIdle { model.close() }
    await()
    assertTrue(ledger.read().jobs.isEmpty())
    val staged = dev.pampa.pampanotes.core.quaderno.storage.NotebookStore(File(application.cacheDir, "templates"))
    val note = staged.save(NotebookDocument())
    val pn = File(application.cacheDir, "theory.pn")
    staged.export(listOf(note.info.id), pn)
    rule.runOnIdle { model.chooseMany(listOf(Uri.fromFile(wave), Uri.fromFile(pn))) }
    await()
    assertEquals(1, model.batch!!.recordingCount)
    assertTrue(model.batch!!.failures.isEmpty())
    assertEquals(2, model.batch!!.notes.size)
    rule.runOnIdle { model.confirmBatch(true) }
    await()
    val order = ledger.read().jobs.values.single()
    assertEquals(dev.pampa.pampanotes.core.quaderno.transcription.Origin.IMPORT, order.pending.order.origin)
    assertEquals(3, model.store.list().size)
  }

  @Test fun aSecondChoiceCannotDisplaceAPendingImportOrKeepAnExtraFile() {
    launch()
    val source = File(application.cacheDir, "Initial.wav").also { it.writeBytes(voiceSecond()) }
    val other = File(application.cacheDir, "Other.wav").also { it.writeBytes(voiceSecond()) }
    rule.runOnIdle {
      model.choose(Uri.fromFile(source))
      model.choose(Uri.fromFile(other))
    }
    await()
    val pending = requireNotNull(model.preview)
    assertEquals("Initial", pending.documents.single().info.title)
    assertTrue(model.store.list().isEmpty())
    assertEquals(1, application.cacheDir.listFiles()!!.count { it.name.startsWith("quaderno-import-") })
    rule.runOnIdle { model.cancelImport() }
    rule.waitUntil(5_000) { !pending.directory.exists() }
    assertTrue(application.cacheDir.listFiles()!!.none { it.name.startsWith("quaderno-import-") })
  }

  private fun voiceSecond(): ByteArray {
    val bytes = java.nio.ByteBuffer.allocate(32044).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    bytes.put("RIFF".encodeToByteArray()).putInt(32036).put("WAVEfmt ".encodeToByteArray())
      .putInt(16).putShort(1).putShort(1).putInt(16000).putInt(32000).putShort(2).putShort(16)
      .put("data".encodeToByteArray()).putInt(32000)
    return bytes.array()
  }

  @Test fun aMismatchBetweenTheVoiceAndDeclaredDurationIsVisibleBeforeImportAndAfterReopening() {
    launch()
    val staged = dev.pampa.pampanotes.core.quaderno.storage.NotebookStore(File(application.cacheDir, "mixed"))
    val audio = File(application.cacheDir, "wav").also { it.writeBytes(voiceSecond()) }
    val wave = Asset(NotebookArchive.sha256(audio), audio.length(), "audio/wav")
    val time = RecordingPart(asset = wave, durationMs = 60_000)
    val recording = Recording(parts = listOf(time))
    val note = staged.save(NotebookDocument(pages = listOf(NotePage(text = PageText("Appunti utili"))),
      recordings = listOf(recording)), mapOf(wave.sha256 to audio))
    val pn = File(application.cacheDir, "mismatch.pn")
    staged.export(listOf(note.info.id), pn, audio = { _, file, target ->
      file.copyTo(target, overwrite = true)
      "audio/wav"
    })
    rule.runOnIdle { model.choose(Uri.fromFile(pn)) }
    await()
    val unverified = requireNotNull(model.preview)
    assertTrue(unverified.documents.single().recordings.single().parts.single().needsReview)
    assertTrue(model.store.list().isEmpty())
    rule.runOnIdle { model.confirmImport() }
    await()
    val savedNote = model.store.load(model.session!!.noteId)
    assertTrue(savedNote.recordings.single().parts.single().needsReview)
    assertEquals("Appunti utili", savedNote.pages.single().text.value)
    model.store.verifyAsset(savedNote.info.id, wave)
  }

  @Test fun tagsAddedFromNoteOptionsAreSearchableAndUndoWithTheSheet() {
    launch()
    create()
    val note = requireNotNull(model.session)
    val options = application.getString(R.string.qn_options)
    rule.onNodeWithContentDescription(options).performClick()
    rule.onNodeWithText("Tag").performClick()
    rule.onNode(hasSetTextAction() and isFocused()).performTextInput("Elettricità")
    rule.onNodeWithText("Aggiungi").performScrollTo().performClick()
    await()
    rule.onNodeWithContentDescription("Rimuovi il tag Elettricità").assertExists()
    rule.onNodeWithText("Chiudi").performClick()
    await()
    assertEquals(setOf("Elettricità"), model.store.load(note.noteId).info.tags)
    rule.runOnIdle { note.undo() }
    await()
    assertTrue(model.store.load(note.noteId).info.tags.isEmpty())
    rule.runOnIdle { note.redo() }
    await()
    rule.runOnIdle { model.close() }
    await()
    assertEquals(setOf(note.noteId), runBlocking { model.search("elettricita") })
    rule.onNodeWithText("Elettricità").assertExists()
    rule.runOnIdle { model.open(note.noteId) }
    await()
    rule.onNodeWithContentDescription(options).performClick()
    rule.onNodeWithText("Tag").performClick()
    rule.onNodeWithContentDescription("Rimuovi il tag Elettricità").performClick()
    await()
    assertTrue(model.store.load(note.noteId).info.tags.isEmpty())
  }

  @Test fun uncoveringAnswersDoesNotDirtyTheNoteAndClearingTapeIsOneConfirmedUndo() {
    launch()
    create()
    val current = requireNotNull(model.session)
    val pen = PenStroke(points = InkPoints.Builder().apply { add(72f, 82f, 0) }.build())
    val strip = pen.copy(id = "strip", brush = Brush.TAPE, width = 64f, color = 0x003366cc)
    val page = current.state.value.page.copy(text = PageText("Risposta"),
      strokes = listOf(pen, strip, strip.copy(id = "two", points = pen.points.translated(0f, 111f))))
    rule.runOnIdle { current.edit(page) }
    await()
    val written = current.state.value.document
    fun action(label: Int) = rule.onNodeWithContentDescription(application.getString(label))
      .performScrollTo().performClick()
    fun row(label: Int) = rule.onNodeWithText(application.getString(label)).performScrollTo().performClick()
    action(R.string.qtools_tape)
    action(R.string.qtools_tape)
    row(R.string.qtools_tape_show_all)
    rule.runOnIdle {
      val view = bodyEditor().parent as dev.pampa.pampanotes.quaderno.editor.NotebookSheet
      assertEquals(setOf("strip", "two"), view.study.revealed)
      assertEquals(written, current.state.value.document)
    }
    action(R.string.qtools_tape)
    row(R.string.qtools_tape_cover_all)
    action(R.string.qtools_eraser)
    action(R.string.qtools_eraser)
    row(R.string.qtools_tape_only)
    row(R.string.qtools_clear_tape)
    rule.onNodeWithText(application.getString(R.string.qn_cancel)).performClick()
    rule.runOnIdle { assertEquals(written, current.state.value.document) }
    action(R.string.qtools_eraser)
    row(R.string.qtools_clear_tape)
    rule.onNodeWithText(application.getString(R.string.qtools_clear_now)).performClick()
    rule.waitUntil(10_000) { current.state.value.page.strokes.size == 1 }
    await()
    assertEquals(page.copy(strokes = listOf(pen)), current.state.value.page)
    action(R.string.qtools_undo)
    await()
    assertEquals(page, current.state.value.page)
    assertEquals(page, model.store.load(written.info.id).pages.single())
  }

  @Test fun eraserDoesNotOfferANoOpClearThatWouldUndoThePreviousLine() {
    launch()
    create()
    val current = requireNotNull(model.session)
    val pen = PenStroke(points = InkPoints.Builder().apply { add(72f, 92f, 0) }.build())
    rule.runOnIdle { current.edit(current.state.value.page.copy(strokes = listOf(pen))) }
    await()
    repeat(2) {
      rule.onNodeWithContentDescription(application.getString(R.string.qtools_eraser)).performScrollTo().performClick()
    }
    rule.onNodeWithText(application.getString(R.string.qtools_clear_ink)).assertExists()
    rule.onNodeWithText(application.getString(R.string.qtools_tape_only)).performScrollTo().performClick()
    rule.onNodeWithText(application.getString(R.string.qtools_clear_tape)).assertDoesNotExist()
    rule.runOnIdle { assertEquals(listOf(pen), current.state.value.page.strokes) }
  }
}
