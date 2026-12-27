package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.*
import dev.pampa.pampanotes.quaderno.editor.PendingJump
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.playback.*
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.label
import dev.pampa.pampanotes.ui.theme.PampaTheme
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Lotto DN · Regression tests for all 12 findings from revisione-1.md. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [32], application = Application::class, qualifiers = "it-w360dp-h720dp-mdpi")
class LottoDNRevisionTest {
  @get:Rule val rule = createComposeRule()
  @get:Rule val temp = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val readingPrefs = app.getSharedPreferences("quaderno.reading", Context.MODE_PRIVATE)
  private val listeningPrefs = app.getSharedPreferences("quaderno.listening", Context.MODE_PRIVATE)
  private val toolsPrefs = app.getSharedPreferences("quaderno.tools", Context.MODE_PRIVATE)
  private val sound by lazy { File(app.cacheDir, "dn-rev.m4a").apply { writeText("voce-dn-rev") } }
  private val asset by lazy { Asset(NotebookArchive.sha256(sound), sound.length(), "audio/mp4") }

  @Before fun setup() {
    Shadows.shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
    clean()
  }

  @After fun clean() {
    readingPrefs.edit().clear().commit()
    listeningPrefs.edit().clear().commit()
    toolsPrefs.edit().clear().commit()
    Shadows.shadowOf(app.getSystemService(AccessibilityManager::class.java)).setTouchExplorationEnabled(false)
  }

  private fun mockPlayer(flow: MutableStateFlow<Playback>): NotebookPlayer = mockk(relaxed = true) {
    every { state } returns flow
  }

  private fun findSheet(): NotebookSheet {
    fun walk(v: View): NotebookSheet? {
      if (v is NotebookSheet) return v
      if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))?.let { return it }
      return null
    }
    val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single()
    return requireNotNull(walk(activity.window.decorView))
  }

  private fun textLayoutOf(text: String): TextLayoutResult {
    val out = mutableListOf<TextLayoutResult>()
    rule.onNodeWithText(text, useUnmergedTree = true)
      .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(out) }
    return out.single()
  }

  private fun drawFrame() {
    rule.runOnUiThread {
      val view = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single().window.decorView
      val picture = Bitmap.createBitmap(view.width.coerceAtLeast(1), view.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
      view.draw(Canvas(picture))
      picture.recycle()
    }
  }

  private fun assertOffsetVisible(text: String, offset: Int) {
    val layout = textLayoutOf(text)
    val node = rule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
    val box = layout.getBoundingBox(offset).translate(node.positionInRoot)
    val clip = node.boundsInRoot
    assertTrue("offset $offset box $box outside clip $clip", box.top >= clip.top - 2f && box.bottom <= clip.bottom + 2f)
  }

  private class MutableTrack(override val durationMs: Long = 120_000L) : LocalTrack {
    override var positionMs = 0L
    override var speed = 1f
    private lateinit var events: LocalTrack.Listener
    override fun prepare(fd: FileDescriptor, listener: LocalTrack.Listener) {
      events = listener
      FileInputStream(fd).readBytes()
      listener.prepared()
    }
    override fun seek(positionMs: Long) {
      this.positionMs = positionMs
      events.sought()
    }
    override fun start() = Unit
    override fun pause() = Unit
    override fun close() = Unit
    fun end() { positionMs = durationMs; events.completed() }
  }

  private val immediateRoute = object : ListeningRoute {
    override fun acquire(listener: ListeningRoute.Listener) = ListeningRoute.Turn.NOW
    override fun release() = Unit
  }

  private fun multiPageEditorFixture(
    locked: Boolean = false,
    paginated: Boolean = true,
    pageHeight: Float = 1600f,
    monoClock: () -> Long = { SystemClock.elapsedRealtime() },
    leadProvider: () -> Int = { ListeningLead(app).seconds },
  ): Triple<NotebookDocument, NotebookPlayer, Pair<TestCoroutineScheduler, MutableList<MutableTrack>>> {
    val store = NotebookStore(temp.newFolder())
    val audio = temp.newFile("audio-${System.nanoTime()}").apply { writeText("audio-data") }
    val audioAsset = Asset(NotebookArchive.sha256(audio), audio.length(), "audio/wav")
    val part = RecordingPart("a", audioAsset, 120_000)
    val rec = Recording("r1", "Lezione", listOf(part))
    val s0 = PenStroke(id = "s0", audio = AudioAnchor("a", 5_000, 6_000), points = InkPoints.Builder().apply {
      add(200f, 180f, 0); add(240f, 180f, 50)
    }.build())
    val s1 = PenStroke(id = "s1", audio = AudioAnchor("a", 20_000, 21_000), points = InkPoints.Builder().apply {
      add(200f, pageHeight - 160f, 0); add(240f, pageHeight - 160f, 50)
    }.build())
    val s2 = PenStroke(id = "s2", audio = AudioAnchor("a", 30_000, 31_000), points = InkPoints.Builder().apply {
      add(200f, 180f, 0); add(240f, 180f, 50)
    }.build())
    val pages = if (paginated) listOf(
      NotePage(id = "p0", height = pageHeight, strokes = listOf(s0)),
      NotePage(id = "p1", height = pageHeight, strokes = listOf(s1, s2)),
    ) else listOf(
      NotePage(id = "p0", height = pageHeight, strokes = listOf(s0, s1, s2)),
    )
    val note = store.save(
      NotebookDocument(NoteInfo("n-${System.nanoTime()}", "Appunti", locked = locked), paginated = paginated, pages = pages, recordings = listOf(rec)),
      mapOf(audioAsset.sha256 to audio),
    )
    val clock = TestCoroutineScheduler()
    val tracks = mutableListOf<MutableTrack>()
    val player = NotebookPlayer(
      store, { temp.root }, { StandardTestDispatcher(clock) }, StandardTestDispatcher(clock),
      { MutableTrack().also(tracks::add) }, {}, immediateRoute,
      leadSeconds = leadProvider, monotonicMs = monoClock,
    )
    return Triple(note, player, clock to tracks)
  }

  private fun mountEditor(
    note: NotebookDocument,
    player: NotebookPlayer,
    store: NotebookStore = NotebookStore(temp.newFolder()),
  ): NotebookSession {
    val session = NotebookSession(note) { d, _ -> d }
    val reading = ReadingPositions(app.getSharedPreferences("dn-rev-reading-${System.nanoTime()}", 0))
    val media = NotebookMedia(app, store)
    val voice = VoiceEditing()
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          NotebookEditor(
            session = session, reading = reading, media = media, player = player, voiceEdits = voice,
            onRecord = {}, onRecover = {}, onKeepLocal = {}, onBack = {}, onPaper = {}, onEditorInput = {},
            onAddPdf = {}, onImage = {}, onIncomingPhoto = { _, _, _ -> false }, onNotice = {},
            onExport = {}, onPrint = {}, onAria = {}, ariaVisible = false, onTranscribe = null,
          )
          FluidGlassModalHost(state = host, backdrop = backdrop)
        }
      }
    }
    rule.waitForIdle()
    return session
  }

  private fun stylusEvent(
    downTime: Long,
    eventTime: Long,
    action: Int,
    x: Float,
    y: Float,
    tool: Int = MotionEvent.TOOL_TYPE_STYLUS,
    id: Int = 0,
    buttons: Int = 0,
  ): MotionEvent {
    val props = arrayOf(MotionEvent.PointerProperties().apply { this.id = id; toolType = tool })
    val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.7f })
    return MotionEvent.obtain(downTime, eventTime, action, 1, props, coords, 0, buttons, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
  }

  // ---- POINT 1 (part A): on-screen keyboard, physical keyboard, new page, insert vertical space ----
  @Test @Config(qualifiers = "it-w1220dp-h780dp-land-mdpi")
  fun point1_followNeverMovesSheetOnKeyboardPhysicalKeyNewPageAndSpace() {
    ListeningLead(app).followSheet = true
    val (note, player, schedTracks) = multiPageEditorFixture(paginated = true, pageHeight = 1600f)
    val (clock, tracks) = schedTracks
    val session = mountEditor(note, player)
    val followDesc = app.getString(R.string.qn_listen_follow)
    val freeDesc = app.getString(R.string.qn_listen_free)
    fun tickTo(ms: Long) {
      rule.runOnUiThread {
        tracks.last().positionMs = ms
        clock.advanceTimeBy(300)
        clock.runCurrent()
      }
      rule.waitForIdle()
    }
    fun enableFollow() {
      rule.onNodeWithContentDescription(followDesc).assertExists().performClick()
      rule.waitForIdle()
      rule.onNodeWithContentDescription(freeDesc).assertExists()
    }
    try {
      // Auto-follow turns ON because followSheet == true and user hasn't started writing.
      rule.runOnUiThread { player.play(note, "a", 5_000) }
      clock.runCurrent()
      rule.waitForIdle()
      rule.onNodeWithContentDescription(freeDesc).assertExists()
      // Sanity check: follow actually switches to page 1 when playback moves to 20_500.
      tickTo(20_500)
      assertEquals("p1", session.state.value.page.id)

      // 1) On-screen keyboard button pauses follow; playback jumping to page 0 must NOT move page or view.
      rule.onNodeWithContentDescription(app.getString(EditorTool.TEXT.label)).performClick()
      rule.waitForIdle()
      val viewAfterKeyboard = findSheet().transform!!.origin
      rule.onNodeWithContentDescription(followDesc).assertExists()
      tickTo(5_500)
      assertEquals("on-screen keyboard keeps current page", "p1", session.state.value.page.id)
      assertEquals("on-screen keyboard keeps current view", viewAfterKeyboard, findSheet().transform!!.origin)

      // 2) Switch back to Pen, re-enable follow (moves to page 0), then physical keyboard key pauses follow.
      rule.onAllNodesWithContentDescription(app.getString(R.string.qtools_pressure), substring = true).onFirst().performClick()
      rule.waitForIdle()
      enableFollow()
      tickTo(5_600)
      assertEquals("p0", session.state.value.page.id)
      val viewBeforePhysicalKey = findSheet().transform!!.origin
      rule.runOnUiThread {
        findSheet().dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A))
      }
      rule.waitForIdle()
      rule.onNodeWithContentDescription(followDesc).assertExists()
      tickTo(20_500)
      assertEquals("physical keyboard keeps page", "p0", session.state.value.page.id)
      assertEquals("physical keyboard keeps view", viewBeforePhysicalKey, findSheet().transform!!.origin)

      // 3) Re-enable follow, then add a new blank page -> stays on the new page, follow paused.
      enableFollow()
      rule.runOnUiThread {
        assertTrue(session.insertPage())
      }
      rule.waitForIdle()
      val newPageId = session.state.value.page.id
      assertNotEquals("p0", newPageId)
      assertNotEquals("p1", newPageId)
      val viewOnNewPage = findSheet().transform!!.origin
      rule.onNodeWithContentDescription(followDesc).assertExists()
      tickTo(5_500)
      tickTo(20_500)
      assertEquals("new page must not be yanked back", newPageId, session.state.value.page.id)
      assertEquals("new page view must not move", viewOnNewPage, findSheet().transform!!.origin)

      // 4) Re-enable follow on page 0, then insert vertical space -> pauses follow and keeps page & view.
      enableFollow()
      tickTo(5_500)
      assertEquals("p0", session.state.value.page.id)
      rule.runOnUiThread {
        assertTrue(session.insertVerticalSpace(session.state.value.index, 100f, 240f))
      }
      rule.waitForIdle()
      val viewAfterSpace = findSheet().transform!!.origin
      rule.onNodeWithContentDescription(followDesc).assertExists()
      tickTo(20_500)
      assertEquals("insert vertical space keeps page", "p0", session.state.value.page.id)
      assertEquals("insert vertical space keeps view", viewAfterSpace, findSheet().transform!!.origin)
    } finally {
      player.close()
      clock.runCurrent()
    }
  }

  // ---- POINT 1 (part B): ruler, wheel eraser, pen placed before voice starts, hover busy guard ----
  @Test @Config(qualifiers = "it-w1220dp-h780dp-land-mdpi")
  fun point1_followNeverMovesSheetOnRulerWheelEraserPenBeforeVoiceAndHoverGuard() {
    ListeningLead(app).followSheet = true
    val (note, player, schedTracks) = multiPageEditorFixture(paginated = true, pageHeight = 1600f)
    val (clock, tracks) = schedTracks
    val session = mountEditor(note, player)
    val followDesc = app.getString(R.string.qn_listen_follow)
    val freeDesc = app.getString(R.string.qn_listen_free)
    fun tickTo(ms: Long) {
      rule.runOnUiThread {
        tracks.last().positionMs = ms
        clock.advanceTimeBy(300)
        clock.runCurrent()
      }
      rule.waitForIdle()
    }
    fun enableFollow() {
      rule.onNodeWithContentDescription(followDesc).assertExists().performClick()
      rule.waitForIdle()
      rule.onNodeWithContentDescription(freeDesc).assertExists()
    }
    try {
      // 1) Pen placed BEFORE playback starts (async window between play() and listening == true):
      // a touch as recent as this is work in progress, even with no stroke committed, so follow never turns on!
      val pageBeforePen = session.state.value.page.id
      val viewBeforePen = findSheet().transform!!.origin
      rule.runOnUiThread {
        player.play(note, "a", 20_500) // queued on worker; listening is STILL false!
        val t = SystemClock.uptimeMillis()
        val down = stylusEvent(t, t, MotionEvent.ACTION_DOWN, 220f, 220f)
        try {
          findSheet().dispatchTouchEvent(down)
        } finally {
          down.recycle()
        }
        clock.runCurrent() // NOW playback starts on page 1 (20_500) while pen is down!
        val cancel = MotionEvent.obtain(t, t + 20, MotionEvent.ACTION_CANCEL, 220f, 220f, 0)
        try { findSheet().dispatchTouchEvent(cancel) } finally { cancel.recycle() }
      }
      rule.waitForIdle()
      tickTo(20_600)
      rule.onNodeWithContentDescription(followDesc).assertExists()
      assertEquals("pen before playback must keep page 0", pageBeforePen, session.state.value.page.id)
      assertEquals("pen before playback must keep view", viewBeforePen, findSheet().transform!!.origin)

      // 2) Ruler: finger holds ruler and S Pen draws along edge -> follow pauses, page & view stay put.
      enableFollow()
      tickTo(5_500)
      assertEquals("p0", session.state.value.page.id)
      rule.onNodeWithContentDescription(app.getString(R.string.qlotto4_ruler)).performClick()
      rule.waitForIdle()
      val viewBeforeRuler = findSheet().transform!!.origin
      rule.runOnUiThread {
        val sheet = findSheet()
        val r = requireNotNull(sheet.effectiveRuler)
        val t = SystemClock.uptimeMillis()
        val fingerProps = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
        val fingerCoords = MotionEvent.PointerCoords().apply { x = r.cx.toFloat(); y = r.cy.toFloat() }
        val fingerDown = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 1, arrayOf(fingerProps), arrayOf(fingerCoords),
          0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        val penProps = MotionEvent.PointerProperties().apply { id = 1; toolType = MotionEvent.TOOL_TYPE_STYLUS }
        val penCoords = MotionEvent.PointerCoords().apply { x = r.cx.toFloat(); y = (r.cy - r.halfWidth - 6.0).toFloat(); pressure = 0.7f }
        val penDown = MotionEvent.obtain(t, t + 16, MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
          2, arrayOf(fingerProps, penProps), arrayOf(fingerCoords, penCoords), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
        try {
          sheet.dispatchTouchEvent(fingerDown)
          sheet.dispatchTouchEvent(penDown)
          assertTrue("ruler contact marks sheet busy", sheet.isBusyWriting())
        } finally {
          fingerDown.recycle()
          penDown.recycle()
        }
      }
      rule.waitForIdle()
      rule.onNodeWithContentDescription(followDesc).assertExists()
      tickTo(20_500)
      assertEquals("ruler writing must keep page 0", "p0", session.state.value.page.id)
      assertEquals("ruler writing must keep view", viewBeforeRuler, findSheet().transform!!.origin)
      // Clean up active ruler gesture and hide ruler.
      rule.runOnUiThread {
        val t = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(t, t, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        try { findSheet().dispatchTouchEvent(cancel) } finally { cancel.recycle() }
      }
      rule.onNodeWithContentDescription(app.getString(R.string.qlotto4_ruler_hide)).performClick()
      rule.waitForIdle()

      // 3) Wheel eraser (`wheelPenOnPaper`): pauses follow immediately and keeps page & view.
      enableFollow()
      tickTo(5_500)
      assertEquals("p0", session.state.value.page.id)
      val viewBeforeWheel = findSheet().transform!!.origin
      rule.runOnUiThread {
        val sheet = findSheet()
        sheet.showWheel()
      }
      rule.waitForIdle()
      rule.runOnUiThread {
        val sheet = findSheet()
        if (!sheet.hasWindowFocus()) {
          ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
            .single().window.decorView.dispatchWindowFocusChanged(true)
        }
        val t = SystemClock.uptimeMillis()
        val fingerProps = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
        val fingerCoords = MotionEvent.PointerCoords().apply { x = 100f; y = 100f }
        val penProps = MotionEvent.PointerProperties().apply { id = 1; toolType = MotionEvent.TOOL_TYPE_ERASER }
        val penCoords = MotionEvent.PointerCoords().apply { x = 220f; y = 220f; pressure = 0.7f }
        val fDown = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 1, arrayOf(fingerProps), arrayOf(fingerCoords),
          0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        val pDown = MotionEvent.obtain(t, t + 16, MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
          2, arrayOf(fingerProps, penProps), arrayOf(fingerCoords, penCoords), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
        val cancel = MotionEvent.obtain(t, t + 32, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        try {
          sheet.wheelHover(fDown)
          sheet.wheelHover(pDown)
          sheet.wheelPenOnPaper(pDown)
          assertTrue("wheel eraser marks sheet busy", sheet.isBusyWriting())
          sheet.dispatchTouchEvent(cancel)
        } finally {
          fDown.recycle()
          pDown.recycle()
          cancel.recycle()
        }
      }
      rule.waitForIdle()
      rule.onNodeWithContentDescription(followDesc).assertExists()
      tickTo(20_500)
      assertEquals("wheel eraser must keep page 0", "p0", session.state.value.page.id)
      assertEquals("wheel eraser must keep view", viewBeforeWheel, findSheet().transform!!.origin)

      // 4) Rule 1(a) guard: hovering pen (pen recently seen) prevents active follow from moving page or view!
      enableFollow()
      tickTo(5_500)
      assertEquals("p0", session.state.value.page.id)
      val viewBeforeHover = findSheet().transform!!.origin
      rule.runOnUiThread {
        val t = SystemClock.uptimeMillis()
        val hover = stylusEvent(t, t, MotionEvent.ACTION_HOVER_ENTER, 240f, 240f)
        try { findSheet().dispatchGenericMotionEvent(hover) } finally { hover.recycle() }
      }
      tickTo(20_500)
      assertEquals("hovering pen blocks follow page switch", "p0", session.state.value.page.id)
      assertEquals("hovering pen blocks follow pan", viewBeforeHover, findSheet().transform!!.origin)
    } finally {
      player.close()
      clock.runCurrent()
    }
  }

  // ---- POINT 2: tap word in another section & multi-choice overlap ----
  @Test fun point2_tappingWordInAnotherSectionAndOverlappingWordStaysAndResumesOnlyOnArrival() {
    val part = RecordingPart("p1", asset, 120_000)
    // 65 anchored words -> splits across 2 sections (max 64 links per section).
    val sec1Words = "alfa ".repeat(64)
    val sec2Single = "seconda"
    val sec2Multi = "doppia"
    val fullText = "$sec1Words$sec2Single $sec2Multi"
    val anchors = buildList {
      for (i in 0 until 64) {
        val s = i * 5
        add(TextAnchor(s, s + 4, AudioAnchor(part.id, 1_000L + i * 200L, 1_000L + (i + 1) * 200L)))
      }
      val singleStart = fullText.indexOf(sec2Single)
      add(TextAnchor(singleStart, singleStart + sec2Single.length, AudioAnchor(part.id, 50_000, 52_000)))
      val multiStart = fullText.indexOf(sec2Multi)
      add(TextAnchor(multiStart, multiStart + sec2Multi.length, AudioAnchor(part.id, 70_000, 72_000)))
      add(TextAnchor(multiStart, multiStart + sec2Multi.length, AudioAnchor(part.id, 90_000, 92_000)))
    }
    val version = RecordingVersion("v1", fullText, "Locale", anchors)
    val rec = Recording("r1", "Lezione", listOf(part), listOf(version), version.id)
    val note = NotebookDocument(NoteInfo("n1", "Appunti"), recordings = listOf(rec))
    val session = NotebookSession(note) { d, _ -> d }
    val playback = MutableStateFlow(
      Playback(part.id, 1_100, 120_000, playing = true, wanted = true, trimEndMs = 120_000, noteId = note.info.id),
    )
    val player = mockPlayer(playback)
    val played = mutableListOf<AudioAnchor>()
    val observer = TranscriptObserver()

    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(
          LocalFluidGlassModalHostState provides host,
          LocalTranscriptObserver provides observer,
        ) {
          Box(Modifier.fillMaxSize()) {
            VoicePanel(note, session, player, visible = true, onDismiss = {}, onRecord = {},
              play = {}, onTranscribe = null, playLinked = { played.add(it) })
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.onNodeWithText("Trascrizione").performScrollTo().performClick()
    rule.waitUntil(10_000) {
      rule.onAllNodesWithText(app.getString(R.string.qn_transcript_section, 1, 2)).fetchSemanticsNodes().isNotEmpty()
    }
    // Go to Section 2 while playback is still on Section 1.
    rule.onNodeWithContentDescription(app.getString(R.string.qn_transcript_next)).performScrollTo().performClick()
    rule.waitForIdle()
    rule.onNodeWithText(app.getString(R.string.qn_transcript_section, 2, 2)).assertExists()

    // Tap single-anchor word in Section 2: must start it and STAY on Section 2 (not yank back to Section 1!).
    val sec2Text = "$sec2Single $sec2Multi"
    val sec2Node = rule.onNodeWithText(sec2Text, useUnmergedTree = true).performScrollTo()
    val layout2 = textLayoutOf(sec2Text)
    sec2Node.performTouchInput { click(layout2.getBoundingBox(2).center) }
    rule.waitUntil(5_000) { played.isNotEmpty() }
    assertEquals(AudioAnchor(part.id, 50_000, 52_000), played.single())
    rule.onNodeWithText(app.getString(R.string.qn_transcript_section, 2, 2)).assertExists()

    // Stale tick still in Section 1 AND lead tick before 50_000 must NOT pull back to Section 1!
    playback.value = playback.value.copy(positionMs = 1_300)
    rule.waitForIdle()
    rule.onNodeWithText(app.getString(R.string.qn_transcript_section, 2, 2)).assertExists()
    playback.value = playback.value.copy(positionMs = 48_500, followFromMs = 50_000)
    rule.waitForIdle()
    rule.onNodeWithText(app.getString(R.string.qn_transcript_section, 2, 2)).assertExists()

    // Once playback actually arrives at 50_500, following resumes (subsequent tick in Section 1 switches back!).
    playback.value = playback.value.copy(positionMs = 50_500, followFromMs = 50_000)
    rule.waitForIdle()
    assertEquals(0 until sec2Single.length, observer.activeRanges[sec2Text])
    playback.value = playback.value.copy(positionMs = 1_500, followFromMs = 0)
    rule.waitUntil(5_000) {
      rule.onAllNodesWithText(app.getString(R.string.qn_transcript_section, 1, 2)).fetchSemanticsNodes().isNotEmpty()
    }

    // Now test multi-choice word on Section 2 while playback is on Section 1:
    rule.onNodeWithContentDescription(app.getString(R.string.qn_transcript_next)).performScrollTo().performClick()
    rule.waitForIdle()
    val multiOffset = sec2Text.indexOf(sec2Multi) + 2
    rule.onNodeWithText(sec2Text, useUnmergedTree = true).performScrollTo()
      .performTouchInput { click(textLayoutOf(sec2Text).getBoundingBox(multiOffset).center) }
    rule.waitUntil(5_000) {
      rule.onAllNodesWithText("01:30", substring = true).fetchSemanticsNodes().isNotEmpty()
    }
    // Must stay on Section 2 while JumpToAudio is open; dismissing without choice keeps following paused!
    rule.onNodeWithText(app.getString(R.string.qn_transcript_section, 2, 2)).assertExists()
    assertEquals(1, played.size)
    rule.runOnUiThread {
      (ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single() as androidx.activity.ComponentActivity)
        .onBackPressedDispatcher.onBackPressed()
    }
    rule.waitForIdle()
    assertEquals(1, played.size)
    rule.onNodeWithText(app.getString(R.string.qn_transcript_section, 2, 2)).assertExists()

    // Tap multi-choice word again and pick 01:30 (90_000): plays 90_000, stays on Section 2 until arrival!
    rule.onNodeWithText(sec2Text, useUnmergedTree = true).performScrollTo()
      .performTouchInput { click(textLayoutOf(sec2Text).getBoundingBox(multiOffset).center) }
    rule.waitUntil(5_000) {
      rule.onAllNodesWithText("01:30", substring = true).fetchSemanticsNodes().isNotEmpty()
    }
    rule.onNodeWithText("01:30", substring = true).performClick()
    rule.waitUntil(5_000) { played.size == 2 }
    assertEquals(AudioAnchor(part.id, 90_000, 92_000), played.last())
    rule.onNodeWithText(app.getString(R.string.qn_transcript_section, 2, 2)).assertExists()
    playback.value = playback.value.copy(positionMs = 1_700)
    rule.waitForIdle()
    rule.onNodeWithText(app.getString(R.string.qn_transcript_section, 2, 2)).assertExists()
    playback.value = playback.value.copy(positionMs = 90_500)
    rule.waitForIdle()
    val expectedMulti = sec2Text.indexOf(sec2Multi) until (sec2Text.indexOf(sec2Multi) + sec2Multi.length)
    assertEquals(expectedMulti, observer.activeRanges[sec2Text])
  }

  // ---- POINT 3: VoiceDetails does not auto-scroll on open, highlights word & offers Follow Voice ----
  @Test fun point3_voiceDetailsDoesNotAutoScrollOnOpenButHighlightsAndOffersFollowVoice() {
    val lines = List(55) { i -> "Riga $i della registrazione lunga" }
    val text = lines.joinToString("\n")
    val part = RecordingPart("p1", asset, 120_000)
    val anchors = lines.indices.map { i ->
      val s = text.indexOf(lines[i])
      TextAnchor(s, s + lines[i].length, AudioAnchor(part.id, i * 1_000L + 100L, i * 1_000L + 900L))
    }
    val version = RecordingVersion("v1", text, "Locale", anchors)
    val rec = Recording("r1", "Lezione Fisica", listOf(part), listOf(version), version.id)
    val note = NotebookDocument(NoteInfo("n1", "Fisica"), recordings = listOf(rec))
    val session = NotebookSession(note) { d, _ -> d }
    val playback = MutableStateFlow(
      Playback(part.id, 50_500, 120_000, playing = true, wanted = true, trimEndMs = 120_000, noteId = note.info.id),
    )
    val player = mockPlayer(playback)
    val edits = VoiceEditing().apply { visible = true; recordingId = rec.id }
    val observer = TranscriptObserver()

    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(
          LocalFluidGlassModalHostState provides host,
          LocalTranscriptObserver provides observer,
        ) {
          Box(Modifier.fillMaxSize()) {
            VoicePanel(note, session, player, visible = true, onDismiss = {}, onRecord = {},
              play = {}, onTranscribe = null, correction = edits)
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.waitUntil(10_000) {
      rule.onAllNodesWithText(lines[0], substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }
    rule.waitForIdle()

    // Title field at the top of Settings must remain visible (no auto-scroll down to transcript!).
    val titleField = rule.onNodeWithText("Lezione Fisica")
    titleField.assertIsDisplayed()
    val titleTopBefore = titleField.fetchSemanticsNode().boundsInRoot.top
    // Playback ticks continue without dragging Settings down.
    playback.value = playback.value.copy(positionMs = 52_500)
    rule.waitForIdle()
    assertEquals("VoiceDetails must stay at top on playback ticks", titleTopBefore, titleField.fetchSemanticsNode().boundsInRoot.top, 2f)

    // Active word is highlighted AND «Segui la voce» is offered in the footer.
    val expectedLine52Start = text.indexOf(lines[52])
    assertEquals(expectedLine52Start until (expectedLine52Start + lines[52].length), observer.activeRanges[text])
    val followButton = rule.onNodeWithTag("qvoice:follow-voice")
    followButton.assertIsDisplayed()

    // Tapping «Segui la voce» explicitly scrolls down to line 52 and draws the highlight.
    followButton.performClick()
    rule.waitForIdle()
    drawFrame()
    assertOffsetVisible(text, expectedLine52Start)
    assertEquals(expectedLine52Start until (expectedLine52Start + lines[52].length), observer.drawnRanges[text])
  }

  // ---- POINT 4: scrollbar, mouse wheel, PageUp/PageDown, TalkBack scroll, and zoom pause Follow ----
  @Test @Config(qualifiers = "it-w1220dp-h780dp-land-mdpi")
  fun point4_scrollbarWheelPageKeysTalkBackAndZoomPauseFollowOnSheet() {
    ListeningLead(app).followSheet = true
    // Continuous very tall sheet (4+ viewports) so scrollbar thumb is available and scrolling moves view.
    val (note, player, schedTracks) = multiPageEditorFixture(paginated = false, pageHeight = 4000f)
    val (clock, tracks) = schedTracks
    mountEditor(note, player)
    val followDesc = app.getString(R.string.qn_listen_follow)
    val freeDesc = app.getString(R.string.qn_listen_free)
    fun reEnableFollow() {
      rule.onNodeWithContentDescription(followDesc).assertExists().performClick()
      rule.waitForIdle()
      rule.onNodeWithContentDescription(freeDesc).assertExists()
    }
    fun assertFollowPausedAndStaysPut(label: String) {
      rule.waitForIdle()
      rule.onNodeWithContentDescription(followDesc).assertExists()
      assertTrue("$label must keep followSheet preference", ListeningLead(app).followSheet)
      val originAfter = findSheet().transform!!.origin
      rule.runOnUiThread {
        tracks.last().positionMs = 20_500
        clock.advanceTimeBy(300)
        clock.runCurrent()
      }
      rule.waitForIdle()
      assertEquals("$label: playback tick must not pull sheet back", originAfter, findSheet().transform!!.origin)
    }
    try {
      rule.runOnUiThread { player.play(note, "a", 5_000) }
      clock.runCurrent()
      rule.waitForIdle()
      rule.onNodeWithContentDescription(freeDesc).assertExists()

      // 1) Scrollbar thumb drag (`SheetScroll.touch`)
      rule.runOnUiThread {
        val sheet = findSheet()
        sheet.scroll.shown()
        val thumb = requireNotNull(sheet.scroll.thumb()) { "scrollbar thumb expected on tall sheet" }
        val t = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, thumb.centerX(), thumb.centerY(), 0)
        val move = MotionEvent.obtain(t, t + 16, MotionEvent.ACTION_MOVE, thumb.centerX(), thumb.centerY() + 180f, 0)
        val up = MotionEvent.obtain(t, t + 32, MotionEvent.ACTION_UP, thumb.centerX(), thumb.centerY() + 180f, 0)
        try {
          sheet.dispatchTouchEvent(down)
          sheet.dispatchTouchEvent(move)
          sheet.dispatchTouchEvent(up)
        } finally {
          down.recycle(); move.recycle(); up.recycle()
        }
      }
      assertFollowPausedAndStaysPut("scrollbar")

      // 2) Mouse wheel (`SheetScroll.wheel`)
      reEnableFollow()
      rule.runOnUiThread {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { x = 400f; y = 300f; setAxisValue(MotionEvent.AXIS_VSCROLL, -3f) })
        val wheel = MotionEvent.obtain(100, 100, MotionEvent.ACTION_SCROLL, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
        try { findSheet().dispatchGenericMotionEvent(wheel) } finally { wheel.recycle() }
      }
      assertFollowPausedAndStaysPut("mouse wheel")

      // 3) PageDown / PageUp (`SheetScroll.key`)
      reEnableFollow()
      rule.runOnUiThread {
        findSheet().dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PAGE_DOWN))
      }
      assertFollowPausedAndStaysPut("PageDown")

      // 4) TalkBack scroll (`ACTION_SCROLL_BACKWARD` from bottom / `ACTION_SCROLL_FORWARD` from top)
      reEnableFollow()
      rule.runOnUiThread {
        val sheet = findSheet()
        val action = if (sheet.scroll.canScroll(true)) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
          else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        assertTrue(sheet.performAccessibilityAction(action, null))
      }
      assertFollowPausedAndStaysPut("TalkBack scroll")

      // 5) Zoom (`zoomStep` / `resetZoom`)
      reEnableFollow()
      rule.runOnUiThread { findSheet().zoomStep(1.25) }
      assertFollowPausedAndStaysPut("zoomStep")
      reEnableFollow()
      rule.runOnUiThread { findSheet().resetZoom() }
      assertFollowPausedAndStaysPut("resetZoom")
    } finally {
      player.close()
      clock.runCurrent()
    }
  }

  // ---- POINT 5 (UI paths): Pause & Play from PlaybackBar and TranscriptSheetScaffold footer ----
  @Test fun point5_pauseAndPlayFromBarAndTranscriptFooterRewindAfterThirtySeconds() {
    var monoMs = 50_000L
    ListeningLead(app).seconds = 5
    val (note, player, schedTracks) = multiPageEditorFixture(monoClock = { monoMs })
    val (clock, tracks) = schedTracks
    val part = note.recordings.single().parts.single()
    val version = RecordingVersion("v1", "Parola di prova", "Locale", listOf(
      TextAnchor(0, 6, AudioAnchor(part.id, 10_000, 12_000)),
    ))
    val noteWithTranscript = note.copy(recordings = listOf(note.recordings.single().copy(versions = listOf(version), currentVersion = version.id)))
    val session = NotebookSession(noteWithTranscript) { d, _ -> d }

    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Column(Modifier.fillMaxSize()) {
            val status by player.state.collectAsState()
            PlaybackBar(player = player, status = status, follow = false, onFollow = {})
            Box(Modifier.weight(1f)) {
              TranscriptSheetScaffold("Trascrizione", noteWithTranscript.info.id, player) {
                TranscriptText(noteWithTranscript, noteWithTranscript.recordings.single(), version, session, null, player.state) {}
              }
            }
          }
          FluidGlassModalHost(state = host, backdrop = backdrop)
        }
      }
    }
    try {
      rule.runOnUiThread { player.play(noteWithTranscript, part.id, 60_000L) }
      clock.runCurrent()
      rule.waitUntil(10_000) {
        rule.onAllNodesWithTag("qvoice:transcript-toggle").fetchSemanticsNodes().isNotEmpty()
      }
      rule.waitForIdle()
      assertEquals(60_000L, player.state.value.positionMs)

      // 1) Pause & Resume from PlaybackBar after 35s monotonic clock -> backs up 3s to 57_000!
      rule.onAllNodesWithContentDescription(app.getString(R.string.qn_listen_pause)).onFirst().performClick()
      clock.runCurrent()
      rule.waitForIdle()
      assertFalse(player.state.value.playing)
      monoMs += 35_000L
      rule.onAllNodesWithContentDescription(app.getString(R.string.qn_listen_resume)).onFirst().performClick()
      clock.runCurrent()
      rule.waitForIdle()
      assertTrue(player.state.value.playing)
      assertEquals(57_000L, player.state.value.positionMs)

      // 2) Pause & Resume from TranscriptSheetScaffold footer (`qvoice:transcript-toggle`) after 35s -> backs up 3s to 54_000!
      rule.onNodeWithTag("qvoice:transcript-toggle").performClick()
      clock.runCurrent()
      rule.waitForIdle()
      assertFalse(player.state.value.playing)
      monoMs += 35_000L
      rule.onNodeWithTag("qvoice:transcript-toggle").performClick()
      clock.runCurrent()
      rule.waitForIdle()
      assertTrue(player.state.value.playing)
      assertEquals(54_000L, player.state.value.positionMs)
    } finally {
      player.close()
      clock.runCurrent()
    }
  }

  // ---- POINT 6: playback failure shown in transcript footer with LiveRegionMode.Polite ----
  @Test fun point6_transcriptFooterShowsFailureMessageWhenPlaybackFails() {
    val part = RecordingPart("p1", asset, 60_000)
    val version = RecordingVersion("v1", "Parola danneggiata", "Locale", listOf(
      TextAnchor(0, 6, AudioAnchor(part.id, 1_000, 2_000)),
    ))
    val rec = Recording("r1", "Corrotta", listOf(part), listOf(version), version.id)
    val note = NotebookDocument(NoteInfo("n1", "Corrotta"), recordings = listOf(rec))
    val session = NotebookSession(note) { d, _ -> d }
    val playback = MutableStateFlow(Playback())
    val player = mockPlayer(playback)

    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            VoicePanel(note, session, player, visible = true, onDismiss = {}, onRecord = {},
              play = {}, onTranscribe = null, playLinked = {
                playback.value = Playback(part.id, 1_000, 60_000, failed = true, noteId = note.info.id)
              })
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.onNodeWithText("Trascrizione").performScrollTo().performClick()
    rule.waitUntil(10_000) {
      rule.onAllNodesWithText("Parola danneggiata", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }
    val failMsg = app.getString(R.string.qn_listen_failed)
    rule.onNodeWithText(failMsg).assertDoesNotExist()

    // Tap word -> triggers failed playback while transcript stays open.
    val node = rule.onNodeWithText("Parola danneggiata", useUnmergedTree = true).performScrollTo()
    node.performTouchInput { click(textLayoutOf("Parola danneggiata").getBoundingBox(2).center) }
    // Which moments a word has is looked for away from the screen.
    rule.waitUntil(20_000) { rule.onAllNodesWithText(failMsg).fetchSemanticsNodes().isNotEmpty() }

    val errorNode = rule.onNodeWithText(failMsg)
    errorNode.assertIsDisplayed()
    assertEquals(LiveRegionMode.Polite, errorNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.LiveRegion))

    // Preview failure or failure from another note must NOT show in this transcript footer.
    playback.value = Playback(part.id, 1_000, 60_000, failed = true, preview = true, noteId = note.info.id)
    rule.waitForIdle()
    rule.onNodeWithText(failMsg).assertDoesNotExist()
    playback.value = Playback(part.id, 1_000, 60_000, failed = true, noteId = "other-note")
    rule.waitForIdle()
    rule.onNodeWithText(failMsg).assertDoesNotExist()
  }

  // ---- POINT 7: new search result wins over following & revoking target doesn't stale plain ----
  @Test fun point7_newSearchResultWinsOverFollowingAndRevokingTargetDoesNotStalePlain() {
    val lines = List(60) { i -> "Frase $i della lezione cercata" }
    val text = lines.joinToString("\n")
    val part = RecordingPart("p1", asset, 120_000)
    val anchors = lines.indices.map { i ->
      val s = text.indexOf(lines[i])
      TextAnchor(s, s + lines[i].length, AudioAnchor(part.id, i * 1_000L + 100L, i * 1_000L + 900L))
    }
    val version = RecordingVersion("v1", text, "Locale", anchors)
    val rec = Recording("r1", "Storia", listOf(part), listOf(version), version.id)
    val note = NotebookDocument(NoteInfo("n1", "Storia"), recordings = listOf(rec))
    val session = NotebookSession(note) { d, _ -> d }
    val playback = MutableStateFlow(
      Playback(part.id, 500, 120_000, playing = true, wanted = true, trimEndMs = 120_000, noteId = note.info.id),
    )
    val player = mockPlayer(playback)
    val edits = VoiceEditing().apply { visible = true }

    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            VoicePanel(note, session, player, visible = true, onDismiss = {}, onRecord = {},
              play = {}, onTranscribe = null, correction = edits)
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.onNodeWithText("Trascrizione").performScrollTo().performClick()
    rule.waitUntil(10_000) {
      rule.onAllNodesWithText(lines[0], substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }
    rule.waitForIdle()
    // Currently following line 0.
    assertOffsetVisible(text, 0)
    rule.onNodeWithTag("qvoice:follow-voice").assertDoesNotExist()

    // Case A: A NEW VoiceSearchTarget arrives targeting line 55 while transcript is already mounted and following!
    val hit55 = text.indexOf(lines[55])
    rule.runOnIdle {
      edits.searchMark = VoiceSearchMark(rec.id, version.id, null, hit55, hit55 + lines[55].length)
    }
    rule.waitForIdle()
    assertOffsetVisible(text, hit55)
    // Playback keeps ticking on line 0/1 -> search result at line 55 MUST win (stay in view, follow paused)!
    playback.value = playback.value.copy(positionMs = 1_500)
    rule.waitForIdle()
    assertOffsetVisible(text, hit55)
    rule.onNodeWithTag("qvoice:follow-voice").assertIsDisplayed()

    // Case B: Enter «Seleziona testo» (`plain = true`) while target is active, then revoke target -> `plain` resets
    // and manual scroll must STILL pause following (no stale `plain` MutableState in LaunchedEffect(sheetHost)!).
    rule.onNodeWithText("Seleziona testo").performScrollTo().performClick()
    rule.waitForIdle()
    rule.runOnIdle { edits.searchMark = null }
    rule.waitForIdle()
    // Follow voice to line 55 so we can manually scroll back up to top.
    playback.value = playback.value.copy(positionMs = 55_500)
    rule.waitForIdle()
    rule.onNodeWithTag("qvoice:follow-voice").performClick()
    rule.waitForIdle()
    assertOffsetVisible(text, hit55)
    rule.onNodeWithTag("qvoice:follow-voice").assertDoesNotExist()
    // Manual scroll up must pause following and bring back «Segui la voce».
    rule.onNodeWithText(app.getString(R.string.qn_transcript_hear)).performScrollTo()
    rule.waitForIdle()
    rule.onNodeWithTag("qvoice:follow-voice").assertIsDisplayed()
  }

  // ---- POINT 8: locked note never writes followSheet to SharedPreferences ----
  @Test @Config(qualifiers = "it-w1220dp-h780dp-land-mdpi")
  fun point8_lockedNoteDoesNotModifyRememberedFollowSheetPreference() {
    ListeningLead(app).followSheet = false
    val (lockedNote, player, schedTracks) = multiPageEditorFixture(locked = true)
    val (clock, _) = schedTracks
    mountEditor(lockedNote, player)
    val followDesc = app.getString(R.string.qn_listen_follow)
    val freeDesc = app.getString(R.string.qn_listen_free)
    try {
      rule.runOnUiThread { player.play(lockedNote, "a", 5_000) }
      clock.runCurrent()
      rule.waitForIdle()

      // Toggle ON inside locked note -> UI activates follow, SharedPreferences MUST remain false!
      rule.onNodeWithContentDescription(followDesc).assertExists().performClick()
      rule.waitForIdle()
      rule.onNodeWithContentDescription(freeDesc).assertExists()
      assertFalse("locked note must not write followSheet=true", ListeningLead(app).followSheet)

      // If preference was true from an unlocked note, toggling OFF inside locked note must keep preference true!
      ListeningLead(app).followSheet = true
      rule.onNodeWithContentDescription(freeDesc).performClick()
      rule.waitForIdle()
      rule.onNodeWithContentDescription(followDesc).assertExists()
      assertTrue("locked note must not overwrite followSheet=false", ListeningLead(app).followSheet)
    } finally {
      player.close()
      clock.runCurrent()
    }
  }

  // ---- POINT 9: skip bringIntoView when visible, single-row recomposition, no semantics churn, TalkBack ----
  private fun point9Fixture(): Triple<NotebookDocument, MutableStateFlow<Playback>, Pair<String, List<String>>> {
    val line0 = "Uno due tre quattro cinque"
    val extraLines = List(55) { i -> "Riga ulteriore numero $i della lezione" }
    val text = "$line0\n" + extraLines.joinToString("\n")
    val part = RecordingPart("p1", asset, 120_000)
    val anchors = buildList {
      val words = line0.split(" ")
      var off = 0
      words.forEachIndexed { idx, w ->
        add(TextAnchor(off, off + w.length, AudioAnchor(part.id, 1_000L + idx * 500L, 1_400L + idx * 500L)))
        off += w.length + 1
      }
      extraLines.forEachIndexed { i, line ->
        val s = text.indexOf(line)
        add(TextAnchor(s, s + line.length, AudioAnchor(part.id, 10_000L + i * 1_000L, 10_800L + i * 1_000L)))
      }
    }
    val version = RecordingVersion("v1", text, "Locale", anchors)
    val rec = Recording("r1", "Fisica", listOf(part), listOf(version), version.id)
    val note = NotebookDocument(NoteInfo("n1", "Fisica"), recordings = listOf(rec))
    val playback = MutableStateFlow(
      Playback(part.id, 1_100, 120_000, playing = true, wanted = true, trimEndMs = 120_000, noteId = note.info.id),
    )
    return Triple(note, playback, text to extraLines)
  }

  @Test fun point9a_skipsBringIntoViewWhileWordsStayOnVisibleLine() {
    val (note, playback, texts) = point9Fixture()
    val (text, extraLines) = texts
    val session = NotebookSession(note) { d, _ -> d }
    val player = mockPlayer(playback)
    val observer = TranscriptObserver()
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(
          LocalFluidGlassModalHostState provides host,
          LocalTranscriptObserver provides observer,
        ) {
          Box(Modifier.fillMaxSize()) {
            VoicePanel(note, session, player, visible = true, onDismiss = {}, onRecord = {}, play = {}, onTranscribe = null)
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.onNodeWithText("Trascrizione").performScrollTo().performClick()
    rule.waitUntil(10_000) {
      rule.onAllNodesWithText("Uno due tre", substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }
    rule.waitForIdle()

    val callsAfterInitial = observer.bringIntoViewCalls
    for (idx in 1..4) {
      playback.value = playback.value.copy(positionMs = 1_100L + idx * 500L)
      rule.waitForIdle()
    }
    assertEquals("no bringIntoView while words stay on visible line", callsAfterInitial, observer.bringIntoViewCalls)

    playback.value = playback.value.copy(positionMs = 10_000L + 50 * 1_000L + 200L)
    rule.waitForIdle()
    assertTrue("off-screen line must call bringIntoView", observer.bringIntoViewCalls > callsAfterInitial)
    assertOffsetVisible(text, text.indexOf(extraLines[50]))
  }

  @Test fun point9b_pointListRecomposesOnlyChangedRows() {
    val (note, playback, _) = point9Fixture()
    playback.value = playback.value.copy(positionMs = 500L) // silence (-1)
    val session = NotebookSession(note) { d, _ -> d }
    val player = mockPlayer(playback)
    val observer = TranscriptObserver()
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(
          LocalFluidGlassModalHostState provides host,
          LocalTranscriptObserver provides observer,
        ) {
          Box(Modifier.fillMaxSize()) {
            VoicePanel(note, session, player, visible = true, onDismiss = {}, onRecord = {}, play = {}, onTranscribe = null)
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.onNodeWithText("Trascrizione").performScrollTo().performClick()
    rule.waitUntil(10_000) {
      rule.onAllNodesWithText(app.getString(R.string.qn_transcript_points)).fetchSemanticsNodes().isNotEmpty()
    }
    rule.onNodeWithText(app.getString(R.string.qn_transcript_points)).performScrollTo().performClick()
    rule.waitForIdle()
    val beforeSilence = observer.pointRowCompositions.toMap()
    assertTrue("expected many rows composed", beforeSilence.size >= 20)
    playback.value = playback.value.copy(positionMs = 1_100L) // -1 -> word 0 (ONLY 1 row recomposes!)
    rule.waitForIdle()
    val recomposedSingle = observer.pointRowCompositions.filter { (idx, count) -> count > (beforeSilence[idx] ?: 0) }.keys
    assertEquals("only the newly active point row may recompose", setOf(0), recomposedSingle)
    val beforeMap = observer.pointRowCompositions.toMap()
    playback.value = playback.value.copy(positionMs = 1_600L) // word 0 -> word 1 (only row 0 and row 1!)
    rule.waitForIdle()
    val recomposedRows = observer.pointRowCompositions.filter { (idx, count) -> count > (beforeMap[idx] ?: 0) }.keys
    assertEquals("only previous and next point row may recompose", setOf(0, 1), recomposedRows)
  }

  @Test fun point9c_realAppHasNoSemanticsChurnOnPlaybackTicks() {
    val (note, playback, texts) = point9Fixture()
    val (text, _) = texts
    val session = NotebookSession(note) { d, _ -> d }
    val player = mockPlayer(playback)
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            VoicePanel(note, session, player, visible = true, onDismiss = {}, onRecord = {}, play = {}, onTranscribe = null)
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.onNodeWithText("Trascrizione").performScrollTo().performClick()
    rule.waitUntil(10_000) {
      rule.onAllNodesWithText("Uno due tre", substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }
    rule.waitForIdle()
    val semBefore = rule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().config
    assertTrue("no ActiveSpokenRange semantics property", semBefore.none { it.key.name == "ActiveSpokenRange" })
    val snapshotBefore = semBefore.associate { it.key.name to it.value }
    playback.value = playback.value.copy(positionMs = 1_600L)
    rule.waitForIdle()
    val semAfter = rule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().config
    assertEquals("semantics config must not churn across playback ticks", snapshotBefore, semAfter.associate { it.key.name to it.value })
  }

  @Test fun point9d_talkBackDisablesAutoFollowAndOffersFollowVoice() {
    Shadows.shadowOf(app.getSystemService(AccessibilityManager::class.java)).setTouchExplorationEnabled(true)
    val lines = List(55) { i -> "Paragrafo $i letto con TalkBack" }
    val text = lines.joinToString("\n")
    val part = RecordingPart("p1", asset, 120_000)
    val anchors = lines.indices.map { i ->
      val s = text.indexOf(lines[i])
      TextAnchor(s, s + lines[i].length, AudioAnchor(part.id, i * 1_000L + 100L, i * 1_000L + 900L))
    }
    val version = RecordingVersion("v1", text, "Locale", anchors)
    val rec = Recording("r1", "Accesso", listOf(part), listOf(version), version.id)
    val note = NotebookDocument(NoteInfo("n1", "Accesso"), recordings = listOf(rec))
    val session = NotebookSession(note) { d, _ -> d }
    val playback = MutableStateFlow(
      Playback(part.id, 50_500, 120_000, playing = true, wanted = true, trimEndMs = 120_000, noteId = note.info.id),
    )
    val player = mockPlayer(playback)

    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            VoicePanel(note, session, player, visible = true, onDismiss = {}, onRecord = {}, play = {}, onTranscribe = null)
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.onNodeWithText("Trascrizione").performScrollTo().performClick()
    rule.waitUntil(10_000) {
      rule.onAllNodesWithText(lines[0], substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }
    rule.waitForIdle()

    // With TalkBack active, auto-follow does NOT jump down to line 50; top stays visible and «Segui la voce» is offered.
    rule.onNodeWithText(app.getString(R.string.qn_transcript_hear)).assertIsDisplayed()
    rule.onNodeWithTag("qvoice:follow-voice").assertIsDisplayed()
  }

  // ---- POINT 10: expectedScroll cleared after clampedByShrink does not swallow subsequent manual scroll ----
  @Test fun point10_expectedScrollClearedAfterShrinkDoesNotSwallowManualScroll() {
    val player = mockPlayer(MutableStateFlow(Playback()))
    var tall by mutableStateOf(true)
    var capturedHost: TranscriptSheetHost? = null

    rule.setContent {
      PampaTheme(EngineSettings()) {
        TranscriptSheetScaffold("Prova", "n1", player) {
          capturedHost = LocalTranscriptSheetHost.current
          Spacer(Modifier.fillMaxWidth().height(if (tall) 2400.dp else 900.dp))
        }
      }
    }
    rule.waitForIdle()
    val liveHost = requireNotNull(capturedHost)
    val target = 500
    assertTrue("scroll maxValue must exceed $target", liveHost.scroll.maxValue >= target)

    // 1) Programmatic scroll to 500, then a second runProgrammatic where scroll.value stays 500
    // (before the fix, this left expectedScroll = 500 armed because value did not change).
    rule.runOnIdle { runBlocking { liveHost.runProgrammatic { liveHost.scroll.scrollTo(target) } } }
    rule.waitForIdle()
    rule.runOnIdle { runBlocking { liveHost.runProgrammatic { } } }
    rule.waitForIdle()
    assertEquals(target, liveHost.scroll.value)
    assertEquals(0, liveHost.manualScroll)

    // 2) Shrink content so maxValue drops below 500 (clampedByShrink == true).
    tall = false
    rule.waitForIdle()
    assertTrue("clamped below $target", liveHost.scroll.value < target)
    assertEquals("shrink clamp is not manual scroll", 0, liveHost.manualScroll)

    // 3) Grow content back and perform a non-touch manual scroll landing back on exact offset 500!
    tall = true
    rule.waitForIdle()
    rule.runOnIdle { runBlocking { liveHost.scroll.scrollTo(target) } }
    rule.waitForIdle()
    assertEquals("manual non-touch scroll back to 500 must be detected", 1, liveHost.manualScroll)

    // 4) Move programmatically to 600 and shrink in the SAME idle before snapshotFlow consumes 600:
    // consumeExpectedScroll must clear expectedScroll even when clampedByShrink fires!
    val beforeManual = liveHost.manualScroll
    rule.runOnIdle {
      runBlocking { liveHost.runProgrammatic { liveHost.scroll.scrollTo(600) } }
      tall = false
    }
    rule.waitForIdle()
    assertTrue("clamped below 600", liveHost.scroll.value < 600)
    assertEquals(beforeManual, liveHost.manualScroll)
    tall = true
    rule.waitForIdle()
    rule.runOnIdle { runBlocking { liveHost.scroll.scrollTo(600) } }
    rule.waitForIdle()
    assertEquals("shrink before consume must not swallow later manual scroll to 600", beforeManual + 1, liveHost.manualScroll)
  }

  // ---- POINT 11: no fake «Segui la voce» button on untimed part or fully trimmed-out part ----
  @Test fun point11_noFakeFollowVoiceButtonForUntimedOrFullyTrimmedPart() {
    val p1 = RecordingPart("p1", asset, 60_000)
    val p2Untimed = RecordingPart("p2", asset, 60_000)
    val lines = List(50) { i -> "Linea $i trascritta solo sulla parte uno" }
    val text = lines.joinToString("\n")
    val anchors = lines.indices.map { i ->
      val s = text.indexOf(lines[i])
      TextAnchor(s, s + lines[i].length, AudioAnchor(p1.id, i * 1_000L + 100L, i * 1_000L + 800L))
    }
    val version = RecordingVersion("v1", text, "Locale", anchors)
    val rec = Recording("r1", "MultiParte", listOf(p1, p2Untimed), listOf(version), version.id)
    val note = NotebookDocument(NoteInfo("n1", "MultiParte"), recordings = listOf(rec))
    val session = NotebookSession(note) { d, _ -> d }
    // Playing Part 2 (untimed!):
    val playback = MutableStateFlow(
      Playback(p2Untimed.id, 5_000, 60_000, playing = true, wanted = true, trimEndMs = 60_000, noteId = note.info.id),
    )
    val player = mockPlayer(playback)

    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            VoicePanel(note, session, player, visible = true, onDismiss = {}, onRecord = {}, play = {}, onTranscribe = null)
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.onNodeWithText("Trascrizione").performScrollTo().performClick()
    rule.waitUntil(10_000) {
      rule.onAllNodesWithText(lines[0], substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }
    rule.waitForIdle()

    // Scroll manually while Part 2 plays -> Pause/Play footer works, but NO fake «Segui la voce»!
    rule.onRoot().performTouchInput { swipeUp(startY = height * 0.7f, endY = height * 0.3f) }
    rule.waitForIdle()
    rule.onNodeWithTag("qvoice:transcript-toggle").assertIsDisplayed()
    rule.onNodeWithTag("qvoice:follow-voice").assertDoesNotExist()
  }

  // ---- POINT 12: ListeningPlaces preserves pause timestamp when speed/rest changes while paused ----
  @Test fun point12_listeningPlacesKeepsTimestampWhenPausedAndOptionsChange() {
    var clock = 100_000L
    val part = RecordingPart("p1", asset, 120_000)
    val rec = Recording("r1", "Lezione", listOf(part))
    val note = NotebookDocument(NoteInfo("n1", "Lezione"), recordings = listOf(rec))
    val places = ListeningPlaces(readingPrefs) { clock }

    // Playing then paused at 60_000 when clock == 100_000.
    places.follow(note, Playback(part.id, 60_000, 120_000, playing = true, wanted = true, trimEndMs = 120_000, noteId = note.info.id))
    places.follow(note, Playback(part.id, 60_000, 120_000, playing = false, wanted = false, trimEndMs = 120_000, noteId = note.info.id))
    assertEquals(100_000L, places.of(note, rec)!!.at)

    // 25s later, still paused at the exact same position, user changes speed & sleep timer -> `at` must NOT be overwritten!
    clock = 125_000L
    places.follow(note, Playback(part.id, 60_000, 120_000, playing = false, wanted = false, speed = 1.75f, rest = Rest.AfterThisPart, trimEndMs = 120_000, noteId = note.info.id))
    val saved = places.of(note, rec)!!
    assertEquals("paused option change must preserve original pause timestamp", 100_000L, saved.at)

    // At t=135_000 (35s since pause), resumeStartMs still sees >= 30s elapsed and backs up!
    val lead = ListeningLead(app).apply { seconds = 5 }
    assertEquals(57_000L, lead.resumeStartMs(saved, part, nowMs = 135_000L))
  }

  // ---- Second review: the sheet follows whoever listens, and stays under whoever works ----

  private class Following(val session: NotebookSession, val hear: (Long) -> Unit, val tick: (Long) -> Unit, val end: () -> Unit)

  private fun following(locked: Boolean = false, steps: Following.() -> Unit) {
    val (note, player, schedTracks) = multiPageEditorFixture(locked = locked, paginated = true, pageHeight = 1600f)
    val (clock, tracks) = schedTracks
    val session = mountEditor(note, player)
    fun run(change: () -> Unit) {
      rule.runOnUiThread { change(); clock.advanceTimeBy(300); clock.runCurrent() }
      rule.waitForIdle()
    }
    try {
      val tick = { ms: Long -> run { tracks.last().positionMs = ms } }
      Following(session, { ms -> run { player.play(note, "a", ms) }; tick(ms) }, tick, { run { tracks.last().end() } }).steps()
    } finally {
      player.close()
      clock.runCurrent()
    }
  }

  private fun Following.page() = session.state.value.page.id
  private fun follows() = rule.onAllNodesWithContentDescription(app.getString(R.string.qn_listen_free)).fetchSemanticsNodes().isNotEmpty()
  private fun later(ms: Long) { rule.runOnUiThread { ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS) }; rule.waitForIdle() }
  private fun hover(x: Float = 240f, y: Float = 240f) = rule.runOnUiThread {
    val t = SystemClock.uptimeMillis()
    val event = stylusEvent(t, t, MotionEvent.ACTION_HOVER_ENTER, x, y)
    try { findSheet().dispatchGenericMotionEvent(event) } finally { event.recycle() }
  }
  private fun away(x: Float = 240f, y: Float = 240f) = rule.runOnUiThread {
    val t = SystemClock.uptimeMillis()
    val event = stylusEvent(t, t, MotionEvent.ACTION_HOVER_EXIT, x, y)
    try { findSheet().dispatchGenericMotionEvent(event) } finally { event.recycle() }
  }

  @Test @Config(qualifiers = "it-w1220dp-h780dp-land-mdpi")
  fun whatWasWrittenBeforeTheVoiceDoesNotStopTheSheet() {
    ListeningLead(app).followSheet = true
    following {
      rule.runOnUiThread {
        val page = session.state.value.page
        session.edit(page.copy(strokes = page.strokes + PenStroke(id = "riga", points = InkPoints.Builder().apply { add(300f, 400f, 0); add(420f, 400f, 50) }.build())))
      }
      // It is seen as soon as it is written, and five seconds go by.
      rule.waitForIdle()
      later(5_000)
      hear(5_000)
      assertTrue("the sheet follows, as it was chosen", follows())
      tick(20_500)
      // Where each word was written is found again after every change, away from the screen.
      rule.waitUntil(20_000) { page() == "p1" }
    }
  }

  @Test @Config(qualifiers = "it-w1220dp-h780dp-land-mdpi")
  fun aPenWhichIsOnlyNearHoldsThePaperAndDoesNotRefuseTheVoice() {
    ListeningLead(app).followSheet = true
    following {
      hover()
      hear(5_000)
      assertTrue(follows())
      tick(20_500)
      assertEquals("not under the pen", "p0", page())
      away(); later(1_500)
      tick(20_600)
      assertEquals("the pen has gone", "p1", page())
    }
  }

  @Test @Config(qualifiers = "it-w1220dp-h780dp-land-mdpi")
  fun inReadingThePenIsAFingerAsAnyOther() {
    ListeningLead(app).followSheet = true
    following {
      rule.onNodeWithContentDescription(app.getString(R.string.qn_reading)).performClick()
      rule.waitForIdle()
      assertTrue(rule.runOnUiThread<Boolean> { findSheet().readingOnly })
      hover()
      hear(5_000)
      tick(20_500)
      assertEquals("nothing can be written: the page turns", "p1", page())
    }
  }

  @Test @Config(qualifiers = "it-w1220dp-h780dp-land-mdpi")
  fun aHandOnThePaperStopsItAndAnOpenWheelIsNotTakenAway() {
    ListeningLead(app).followSheet = true
    following {
      hear(5_000)
      assertTrue(follows())
      // The wheel is opened with the button of the pen, without touching the paper.
      rule.runOnUiThread { findSheet().showWheel() }
      rule.waitForIdle()
      later(1_500)
      tick(20_500)
      assertEquals("p0", page())
      assertTrue("the wheel is still there", rule.runOnUiThread<Boolean> { findSheet().wheelOpen() })
      rule.runOnUiThread { findSheet().onWheel(null) }
      rule.waitForIdle()
      tick(20_600)
      assertEquals("closed, the sheet goes on", "p1", page())

      // The side of a hand: refused as a contact, and the pen is about to come.
      rule.runOnUiThread {
        val t = SystemClock.uptimeMillis()
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { x = 400f; y = 500f; touchMajor = 160f; touchMinor = 120f; pressure = .5f })
        val palm = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        try { findSheet().dispatchTouchEvent(palm) } finally { palm.recycle() }
      }
      rule.waitForIdle()
      later(3_000)
      assertFalse(follows())
      tick(5_500)
      assertEquals("p1", page())
    }
  }

  @Test @Config(qualifiers = "it-w1220dp-h780dp-land-mdpi")
  fun afterTheEndAnotherListeningBeginsFromTheChoice() {
    ListeningLead(app).followSheet = true
    following {
      hear(5_000)
      rule.runOnUiThread { findSheet().listening.onPan() }
      rule.waitForIdle()
      assertFalse(follows())
      end()
      later(1_500)
      hear(5_000)
      assertTrue("looked elsewhere once, not for ever", follows())
    }
  }

  /** A protected note writes nothing outside of itself: the choice is remembered as long as it is open. */
  @Test @Config(qualifiers = "it-w1220dp-h780dp-land-mdpi")
  fun aProtectedNoteRemembersTheChoiceOnlyWhileItIsOpen() {
    following(locked = true) {
      hear(5_000)
      assertFalse(follows())
      rule.onNodeWithContentDescription(app.getString(R.string.qn_listen_follow)).performClick()
      rule.waitForIdle()
      assertTrue(follows())
      assertFalse(ListeningLead(app).followSheet)
      end()
      later(1_500)
      hear(5_000)
      assertTrue(follows())
      assertFalse(ListeningLead(app).followSheet)
    }
  }

  @Test fun aJumpIsOverAlsoWhenTheVoiceDoesNotStopOnTheWord() {
    fun p(part: String, ms: Long, playing: Boolean = true, loading: Boolean = false, from: Long = 0L) =
      Playback(part, ms, 100_000, playing = playing, wanted = playing || loading, loading = loading, trimEndMs = 100_000, followFromMs = from)
    fun jump(word: AudioAnchor, before: Playback, vararg steps: Playback) = PendingJump(word, before).let { jump -> steps.map(jump::arrival) }
    val last = AudioAnchor("a", 99_900, 100_000)
    assertEquals("the ordinary one", listOf(null, null, true),
      jump(last, p("a", 5_000), p("a", 97_900, loading = true), p("a", 98_000, from = 99_900), p("a", 99_950, from = 99_900)))
    assertEquals("at twice the speed the part ends before anybody looks", listOf(null, null, true),
      jump(last, p("a", 5_000), p("a", 97_900, loading = true), p("a", 99_750, from = 99_900), p("b", 100)))
    assertEquals("stopped on the way: the person decides", listOf(null, null, false),
      jump(last, p("a", 5_000), p("a", 97_900, loading = true), p("a", 98_000, from = 99_900), p("a", 98_100, playing = false, from = 99_900)))
    assertEquals("sent back on the way", listOf(null, false),
      jump(last, p("a", 5_000), p("a", 98_000, from = 99_900), p("a", 88_000, from = 99_900)))
    val early = AudioAnchor("a", 1_000, 1_500)
    assertEquals("what it was saying before does not count", listOf(null, null, null, true),
      jump(early, p("a", 9_000), p("a", 9_000), p("a", 9_150), p("a", 1_000, loading = true), p("a", 1_100)))
    assertEquals("ten seconds further", listOf(null, true), jump(early, p("a", 0), p("a", 1_000, loading = true), p("a", 11_000)))
    assertEquals("a word which has just been heard is heard again before anything moves", listOf(null, null, null, true),
      jump(AudioAnchor("a", 9_000, 9_500), p("a", 9_800), p("a", 9_800), p("a", 9_950), p("a", 7_100, from = 9_000), p("a", 9_050, from = 9_000)))
  }

  /** The player takes a moment to go where it is asked: until then the sheet does not go where the voice was. */
  @Test @Config(qualifiers = "it-w1220dp-h780dp-land-mdpi")
  fun aPointChosenWhileWritingDoesNotBringBackTheOldPage() {
    ListeningLead(app).followSheet = true
    following {
      hear(20_500)
      assertEquals("p1", page())
      rule.runOnUiThread { findSheet().listening.onPan(); session.showPage(0) }
      rule.waitForIdle()
      later(1_500)
      assertFalse(follows())
      assertEquals("p0", page())
      // On the page which is open, a word of the first minutes. The player has not heard it yet.
      rule.runOnUiThread { findSheet().listening.onJump(listOf(AudioAnchor("a", 5_000, 6_000))) }
      rule.waitForIdle()
      assertEquals("it would go to the end and come back", "p0", page())
      tick(5_200)
      assertTrue("then it follows again", follows())
      assertEquals("p0", page())
      tick(20_500)
      assertEquals("p1", page())
    }
  }

  /** The hand was there before the voice, and has not moved since. */
  @Test @Config(qualifiers = "it-w1220dp-h780dp-land-mdpi")
  fun aHandWhichWasThereBeforeTheVoiceHoldsThePaper() {
    ListeningLead(app).followSheet = true
    following {
      rule.runOnUiThread {
        val t = SystemClock.uptimeMillis()
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { x = 400f; y = 500f; touchMajor = 160f; touchMinor = 120f; pressure = .5f })
        val palm = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        try { findSheet().dispatchTouchEvent(palm) } finally { palm.recycle() }
      }
      later(3_000)
      hear(5_000)
      tick(20_500)
      assertEquals("p0", page())
    }
  }
}
