package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.ink.InkEdits
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.ReadingPositions
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.playback.ListeningLead
import dev.pampa.pampanotes.quaderno.playback.ListeningRoute
import dev.pampa.pampanotes.quaderno.playback.LocalTrack
import dev.pampa.pampanotes.quaderno.playback.NotebookPlayer
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.io.FileDescriptor
import java.io.FileInputStream
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Use the actual sheet and playback worker with a deterministic test decoder. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1220dp-h780dp-land-mdpi")
class ListeningAfterUndoTest {
  @get:Rule val rule = createComposeRule()
  @get:Rule val files = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val store by lazy { NotebookStore(files.newFolder()) }
  private val clock = TestCoroutineScheduler()
  private val route = object : ListeningRoute {
    override fun acquire(listener: ListeningRoute.Listener) = ListeningRoute.Turn.NOW
    override fun release() = Unit
  }
  private val starts = mutableListOf<Pair<String, Long>>()
  private inner class Track : LocalTrack {
    override var positionMs = 0L
    override val durationMs = 120_000L
    override var speed = 1f
    private lateinit var source: String
    private lateinit var events: LocalTrack.Listener
    override fun prepare(fd: FileDescriptor, listener: LocalTrack.Listener) {
      source = FileInputStream(fd).use { it.readBytes().decodeToString() }
      events = listener
      listener.prepared()
    }
    override fun seek(positionMs: Long) {
      this.positionMs = positionMs
      events.sought()
    }
    override fun start() { starts += source to positionMs }
    override fun pause() = Unit
    override fun close() = Unit
  }
  private val player by lazy {
    NotebookPlayer(store, { files.root }, { StandardTestDispatcher(clock) }, StandardTestDispatcher(clock),
      { Track() }, {}, route)
  }

  @After fun close() {
    player.close()
    clock.runCurrent()
  }

  private fun ink(id: String, recording: String, at: Long, x: Float = 300f) =
    PenStroke(id = id, audio = AudioAnchor(recording, at, at + 100), points = InkPoints.Builder().apply {
      add(x, 280f, 0)
      add(x + 2, 295f, 100)
    }.build())

  private fun sheet(): NotebookSheet {
    fun find(view: View): NotebookSheet? {
      if (view is NotebookSheet) return view
      if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
      return null
    }
    val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single()
    return requireNotNull(find(activity.window.decorView))
  }

  private fun undoThenTap(page: NotePage, firstLink: Boolean = false, edit: (NotebookSession) -> Unit) {
    val audio = listOf("a", "c").map { id -> files.newFile(id).apply { writeText(id) } }
    val recordings = audio.map { file ->
      val asset = Asset(NotebookArchive.sha256(file), file.length(), "audio/wav")
      Recording(parts = listOf(RecordingPart(file.name, asset, 120_000L)))
    }
    val doc = store.save(NotebookDocument(pages = listOf(page), recordings = recordings), audio.associateBy(NotebookArchive::sha256))
    val session = NotebookSession(doc) { current, _ -> current }
    edit(session)
    ListeningLead(app).seconds = 2
    val reading = ReadingPositions(app.getSharedPreferences("aq", 0))
    val media = NotebookMedia(app, store)
    val voice = VoiceEditing()
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          NotebookEditor(session = session, reading = reading, media = media, player = player, voiceEdits = voice,
            onRecord = {}, onRecover = {}, onKeepLocal = {}, onBack = {}, onPaper = {}, onEditorInput = {},
            onAddPdf = {}, onImage = {}, onIncomingPhoto = { _, _, _ -> false }, onNotice = {},
            onExport = {}, onPrint = {}, onAria = {}, ariaVisible = false, onTranscribe = null)
          FluidGlassModalHost(state = host, backdrop = backdrop)
        }
      }
    }
    if (!firstLink) rule.waitUntil(15_000) { rule.runOnUiThread { sheet().listening.index != null } }
    rule.waitForIdle()
    rule.mainClock.autoAdvance = false
    rule.runOnUiThread { sheet().editor.onUndo.invoke() }
    if (firstLink) rule.mainClock.advanceTimeByFrame() else rule.mainClock.advanceTimeBy(64)
    val pos = rule.runOnUiThread {
      val drawn = sheet()
      assertEquals(page, drawn.page)
      drawn.pageToScreen(SheetPoint(301.0, 285.0))
    }
    val time = android.os.SystemClock.uptimeMillis()
    fun send(action: Int, after: Long) = rule.runOnUiThread {
      val event = MotionEvent.obtain(time, time + after, action, pos.x.toFloat(), pos.y.toFloat(), 0)
      try { sheet().dispatchTouchEvent(event) } finally { event.recycle() }
    }
    send(MotionEvent.ACTION_DOWN, 0)
    if (firstLink) repeat(6) { rule.mainClock.advanceTimeByFrame() }
    send(MotionEvent.ACTION_UP, if (firstLink) 96 else 32)
    clock.runCurrent()
    rule.mainClock.autoAdvance = true
    rule.waitForIdle()
  }

  @Test fun theFirstTapWorksWhileTheFirstAudioIndexIsBeingPrepared() {
    val page = NotePage(strokes = listOf(ink("one", "a", 31_000)))
    undoThenTap(page, firstLink = true) { session ->
      assertNotNull(session.editFrom(page, page.copy(strokes = emptyList())))
    }
    assertEquals(listOf("a" to 29_000L), starts)
  }

  @Test fun undoingAMoveUsesTheWordNowUnderTheFinger() {
    val page = NotePage(strokes = listOf(ink("one", "a", 15_000, 500f), ink("two", "a", 15_600, 500f),
      ink("three", "c", 55_000)))
    undoThenTap(page) { session ->
      val moved = InkEdits.move(page, setOf("one", "two", "three"), -200f, 0f)
      assertNotNull(session.editFrom(page, moved))
    }
    assertEquals(listOf("c" to 53_000L), starts)
  }

  @Test fun undoingATrimRestoresTheOriginalMomentImmediately() {
    undoThenTap(NotePage(strokes = listOf(ink("last", "a", 110_000)))) { session ->
      val first = session.state.value.document.recordings.first()
      assertTrue(session.trimRecordingPart(first.id, "a", 10_000L, 50_000L))
    }
    assertEquals(listOf("a" to 108_000L), starts)
  }
}
