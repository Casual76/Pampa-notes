package dev.pampa.pampanotes.quaderno

import android.app.ActivityManager
import android.app.Application
import android.os.Process
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.quaderno.capture.FakePcm
import dev.pampa.pampanotes.quaderno.capture.MicPhase
import dev.pampa.pampanotes.quaderno.capture.NotebookCapture
import dev.pampa.pampanotes.quaderno.capture.notebookRecorder
import dev.pampa.pampanotes.quaderno.editor.SideBySide
import dev.pampa.pampanotes.quaderno.playback.ListeningRoute
import dev.pampa.pampanotes.quaderno.playback.LocalTrack
import dev.pampa.pampanotes.quaderno.playback.NotebookListeningService
import dev.pampa.pampanotes.quaderno.playback.NotebookPlayer
import java.io.File
import java.io.FileDescriptor
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Lotto AU · The voice of a lesson while ⇄ takes it to the other half: played, about to be played, being recorded. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1280dp-h1280dp-mdpi")
class SwapAudioTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
  private val desk by lazy {
    SideBySide(rule, ApplicationProvider.getApplicationContext(), { ShadowLooper.idleMainLooper(it, TimeUnit.MILLISECONDS) })
  }
  private val pen = MotionEvent.TOOL_TYPE_STYLUS
  private fun tick() = ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS)

  // ---------- A decoder which is ready at once, on a thread of its own ----------

  private val thread = Executors.newSingleThreadExecutor()
  private inner class Track : LocalTrack {
    @Volatile var sounding = false
    override var positionMs = 0L
    override val durationMs = 120_000L
    override var speed = 1f
    private lateinit var events: LocalTrack.Listener
    override fun prepare(fd: FileDescriptor, listener: LocalTrack.Listener) { events = listener; listener.prepared() }
    override fun seek(positionMs: Long) { this.positionMs = positionMs; events.sought() }
    override fun start() { sounding = true }
    override fun pause() { sounding = false }
    override fun close() { sounding = false }
  }
  private val tracks = CopyOnWriteArrayList<Track>()
  private var turn = ListeningRoute.Turn.NOW
  private val silent = object : ListeningRoute {
    override fun acquire(listener: ListeningRoute.Listener) = turn.also { phone = listener }
    override fun release() { phone = null }
  }
  @Volatile private var phone: ListeningRoute.Listener? = null
  private fun QuadernoViewModel.listenWithTheTestDecoder() {
    val mine = NotebookPlayer(store, { app().cacheDir }, { thread.asCoroutineDispatcher() }, Dispatchers.IO,
      { Track().also(tracks::add) }, {}, silent)
    mine.permit = player.permit
    QuadernoViewModel::class.java.getDeclaredField("player").apply { isAccessible = true }.set(this, mine)
  }
  private fun app() = ApplicationProvider.getApplicationContext<Application>()
  @After fun close() { thread.shutdown() }

  /** Everything the player was asked has happened. */
  private fun SideBySide.heard() {
    repeat(3) { thread.submit {}.get(); Thread.sleep(60); tick() }
    settle()
  }
  private fun sounding() = tracks.count { it.sounding }

  /** A spoken mark in a corner of its own, and [ink] which takes time to save. */
  private fun SideBySide.lessonWithAVoice(ink: Int = 2) {
    start { listenWithTheTestDecoder() }
    val voice = File(app.cacheDir, "voce.wav").apply { writeText("voce") }
    val asset = Asset(NotebookArchive.sha256(voice), voice.length(), "audio/wav")
    val part = RecordingPart("voce", asset, 120_000L)
    val spoken = PenStroke(audio = AudioAnchor("voce", 30_000L, 30_400L), points = InkPoints.Builder().apply {
      for (i in 0..10) add(300f + i * 4f, 900f, i * 8, .6f)
    }.build())
    lesson = model.store.save(NotebookDocument(info = NoteInfo(title = "Lezione", folderId = NoteInfo.ROOT),
      recordings = listOf(Recording(id = "registrazione", parts = listOf(part),
        bookmarks = listOf(Bookmark("segno", "Teorema", AudioAnchor("voce", 30_000L))))),
      pages = listOf(NotePage(strokes = listOf(spoken))) + List(3) { NotePage(strokes = List(ink) { s ->
        PenStroke(points = InkPoints.Builder().apply {
          for (i in 0..119) add(60f + (s * 7 + i * 1.7f) % 900f, 60f + (s * 13 + i) % 300f, i * 4, .5f)
        }.build())
      }) }, paginated = true), mapOf(asset.sha256 to voice))
    exercises = model.store.save(NotebookDocument(info = NoteInfo(title = "Esercizi", folderId = NoteInfo.ROOT)))
    open(lesson); beside(exercises)
  }
  private fun SideBySide.spokenMark(): Offset = rule.runOnIdle {
    val sheet = editor()
    val seen = sheet.pageToScreen(SheetPoint(320.0, 900.0))
    val origin = IntArray(2).also(sheet::getLocationInWindow)
    Offset(origin[0] + seen.x.toFloat(), origin[1] + seen.y.toFloat())
  }
  private fun SideBySide.assertQuiet(what: String) {
    heard()
    assertEquals("$what: nothing sounds", 0, sounding())
    assertNull("$what: no player bar", model.player.state.value.partId)
    assertNull(model.message)
  }

  @Test fun aLessonBeingPlayedStopsWhenItGoesToThePane() = desk.run {
    lessonWithAVoice()
    Contacts().tap(spokenMark()); heard()
    assertEquals("the mark speaks", 1, sounding())
    swap(); assertQuiet("exercises in the editor")
    swap(); assertQuiet("the lesson back")
    Contacts().tap(spokenMark()); heard()
    assertEquals("and it still speaks when asked", 1, sounding())
  }

  @Test fun aMarkTappedJustBeforeTheSwap() = desk.run {
    lessonWithAVoice()
    val mark = spokenMark()
    hurry {
      Contacts().tap(mark)
      rule.runOnUiThread { model.swapWithReference(auth) }
      opened(exercises)
    }
    assertQuiet("tapped, then ⇄")
  }

  /** The lesson takes time to save, and its page is still there to be tapped. */
  private fun tappedWhileSaving(leave: SideBySide.() -> Unit, arrived: SideBySide.() -> Boolean) = desk.run {
    lessonWithAVoice(ink = 900)
    val mark = spokenMark(); val paper = at(editor(), .6f, .3f)
    val session = model.session!!
    var tapped = false
    hurry {
      Contacts().run { val nib = down(paper, pen); write(nib, 1..6); up(nib) }
      rule.runOnUiThread { leave() }
      val end = System.nanoTime() + 20_000_000_000L
      while (rule.runOnUiThread<Any?> { model.session } === session) {
        assertTrue(System.nanoTime() < end)
        if (session.state.value.save == SaveState.SAVING) tapped = true
        // As late as possible: on every turn, until the page is taken away.
        if (tapped && !session.closed) {
          rule.runOnUiThread {
            val now = android.os.SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
              val event = MotionEvent.obtain(now, now + action * 40L, action, mark.x, mark.y, 0)
              root.dispatchTouchEvent(event); event.recycle()
            }
          }
        }
        tick()
      }
      until("the next page") { arrived() }
    }
    assertTrue("the mark was tapped while the note was being saved", tapped)
    assertQuiet("tapped while saving")
    assertEquals(2, saved(lesson).size - 3 * 900)
  }
  @Test fun aMarkTappedWhileTheLessonIsSavedForTheSwap() =
    tappedWhileSaving({ model.swapWithReference(auth) }) { model.session?.noteId == exercises.info.id }
  @Test fun aMarkTappedWhileTheLessonIsSavedToClose() = tappedWhileSaving({ model.close() }) { model.session == null }

  /** The finger went down on the open note, and lifts in the same frame in which the note closes. */
  private fun liftedOnceClosed(leave: SideBySide.() -> Unit, arrived: SideBySide.() -> Boolean) = desk.run {
    lessonWithAVoice(ink = 900)
    val mark = spokenMark(); val paper = at(editor(), .6f, .3f)
    val session = model.session!!
    val page = root
    fun finger(action: Int, from: Long) {
      val event = MotionEvent.obtain(from, from + action * 40L, action, mark.x, mark.y, 0)
      page.dispatchTouchEvent(event); event.recycle()
    }
    hurry {
      Contacts().run { val nib = down(paper, pen); write(nib, 1..6); up(nib) }
      rule.runOnUiThread { leave() }
      val now = android.os.SystemClock.uptimeMillis()
      rule.runOnUiThread { finger(MotionEvent.ACTION_DOWN, now) }
      assertFalse("the finger is on an open note", session.closed)
      val end = System.nanoTime() + 20_000_000_000L
      while (!session.closed) { assertTrue(System.nanoTime() < end); tick() }
      rule.runOnUiThread { finger(MotionEvent.ACTION_UP, now) }
      until("the next page") { arrived() }
    }
    assertQuiet("lifted once closed")
  }
  @Test fun aFingerLiftedOnAMarkOnceTheLessonWentToThePane() =
    liftedOnceClosed({ model.swapWithReference(auth) }) { model.session?.noteId == exercises.info.id }
  @Test fun aFingerLiftedOnAMarkOnceTheLessonClosed() = liftedOnceClosed({ model.close() }) { model.session == null }

  // ---------- Lotto BN: behind another app ----------

  private fun SideBySide.behind() { rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED); heard() }
  private fun inFront(front: Boolean = true) {
    val process = ActivityManager.RunningAppProcessInfo().apply {
      pid = Process.myPid()
      importance = if (front) ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        else ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
    }
    shadowOf(app().getSystemService(ActivityManager::class.java)).setProcesses(listOf(process))
  }

  @Test fun theLessonGoesOnWithTheScreenOff() = desk.run {
    inFront()
    lessonWithAVoice()
    Contacts().tap(spokenMark()); heard()
    assertEquals(1, sounding())
    assertTrue("the phone was asked while the app was in front", NotebookListeningService.keeps(model.player))
    behind()
    assertEquals("the screen is off", 1, sounding())
    home()
    assertEquals(1, sounding())
    rule.runOnUiThread { model.toggleActiveNoteLock(auth) }; heard()
    assertTrue(model.session!!.state.value.document.info.locked)
    assertFalse("a protected note is not carried behind", NotebookListeningService.keeps(model.player))
    assertEquals("in front of the app it still speaks", 1, sounding())
    behind()
    assertEquals("a covered note is silent", 0, sounding())
  }

  /** The editor of a covered note may already be gone: the voice is kept in front by who holds the note. */
  @Test fun aProtectedVoiceDoesNotNeedTheEditorToStayInFront() = desk.run {
    inFront()
    lessonWithAVoice()
    Contacts().tap(spokenMark()); heard()
    rule.runOnUiThread { model.toggleActiveNoteLock(auth) }; heard()
    assertEquals(1, sounding())
    rule.runOnUiThread {
      NotebookListeningService.keep(app, model.player)
      assertTrue(NotebookListeningService.keeps(model.player))
      model.onAppBackground()
      assertFalse("the headphones no longer reach it", NotebookListeningService.keeps(model.player))
    }
    heard()
    assertEquals(0, sounding())
  }

  @Test fun aVoiceWhichWaitsForTheEndOfACallIsCarriedToo() = desk.run {
    inFront()
    turn = ListeningRoute.Turn.LATER
    lessonWithAVoice()
    Contacts().tap(spokenMark()); heard()
    assertTrue(model.player.state.value.waiting)
    assertTrue(NotebookListeningService.keeps(model.player))
    behind()
    assertTrue("it still comes back by itself", model.player.state.value.waiting)
    phone!!.returned(); heard()
    assertEquals("the call is over, the screen is still off", 1, sounding())
  }

  /** The screen goes off in the same moment as the finger lifts: the player has not even begun. */
  @Test fun theScreenGoesOffRightAfterTheTap() = desk.run {
    inFront()
    lessonWithAVoice()
    val busy = CountDownLatch(1)
    thread.submit { busy.await() }
    rule.runOnUiThread { model.player.play(model.session!!.state.value.document, "voce", 30_000) }
    rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
    assertNull("nothing is known of it yet", model.player.state.value.partId)
    busy.countDown(); heard()
    assertEquals(1, sounding())
    assertTrue(NotebookListeningService.keeps(model.player))
  }

  /** A word is looked for in a long transcript, and found when the note is already covered. */
  @Test fun aWordFoundLateDoesNotSpeakForACoveredNote() = desk.run {
    inFront()
    lessonWithAVoice()
    rule.runOnUiThread { model.toggleActiveNoteLock(auth) }; heard()
    val protected = model.session!!.state.value.document
    behind()
    rule.runOnUiThread { model.player.play(protected, "voce", 30_000); model.player.resume() }; heard()
    assertEquals(0, sounding())
    assertFalse(NotebookListeningService.keeps(model.player))
  }

  @Test fun aWordTappedWhileItsRecordingLeavesTheNote() = desk.run {
    lessonWithAVoice()
    val archive = model.store.save(NotebookDocument(info = NoteInfo(title = "Archivio", folderId = NoteInfo.ROOT, locked = true)))
    // The finger lifts while the phone asks for the fingerprint of the other note.
    val tapping = NoteAuthenticator { _, _ ->
      model.player.play(model.session!!.state.value.document, "voce", 30_000)
      NoteAuthOutcome.SUCCESS
    }
    rule.runOnUiThread { model.moveRecording("registrazione", archive.info.id, tapping) }
    until("the recording is in the other note") { model.store.load(archive.info.id).recordings.isNotEmpty() }
    heard()
    assertEquals(0, sounding())
    assertNull(model.player.state.value.partId)
  }

  /** The same word in a note which is not protected: without its service it would speak with nothing to stop it. */
  @Test fun aWordFoundLateDoesNotSpeakBehindWithoutItsService() = desk.run {
    inFront(false)
    lessonWithAVoice()
    val lesson = model.session!!.state.value.document
    behind()
    rule.runOnUiThread { model.player.play(lesson, "voce", 30_000) }; heard()
    assertEquals(0, sounding())
    home()
    rule.runOnUiThread { model.player.play(lesson, "voce", 30_000) }; heard()
    assertEquals("in front it speaks", 1, sounding())
  }

  /** The disk fails while the note is being protected: nobody knows how it was left, so it is covered, and silent. */
  @Test fun aNoteCoveredByAFailureIsSilentToo() = desk.run {
    inFront()
    lessonWithAVoice()
    Contacts().tap(spokenMark()); heard()
    assertEquals(1, sounding())
    val file = File(app.filesDir, "quaderno/${lesson.info.id}.pn")
    val kept = file.readBytes()
    val breaking = NoteAuthenticator { _, _ ->
      assertTrue(file.delete() && file.mkdirs() && File(file, "x").createNewFile())
      NoteAuthOutcome.SUCCESS
    }
    try {
      rule.runOnUiThread { model.toggleActiveNoteLock(breaking) }
      until("the note is covered") { model.relocked }
      heard()
      assertEquals(0, sounding())
      assertFalse(NotebookListeningService.keeps(model.player))
    } finally {
      file.deleteRecursively(); file.writeBytes(kept)
    }
  }

  @Test fun withoutTheServiceTheVoiceStopsWithTheApp() = desk.run {
    inFront(false)
    lessonWithAVoice()
    Contacts().tap(spokenMark()); heard()
    assertEquals(1, sounding())
    assertFalse(NotebookListeningService.keeps(model.player))
    behind()
    assertEquals(0, sounding())
  }

  // ---------- The preview of a cut ----------

  private fun previewOfACut(closing: Boolean) = desk.run {
    lessonWithAVoice()
    tap(R.string.qn_voice)
    rule.onNode(hasText(app.getString(R.string.qn_voice_options)) and hasClickAction()).performScrollTo().performClick(); settle()
    rule.onNodeWithTag("qvoice:trim-toggle").performScrollTo().performClick(); settle()
    val button = rule.onNodeWithTag("qvoice:trim-preview:voce").performScrollTo()
    settle()
    if (!closing) {
      button.performClick(); heard()
      assertEquals("the button speaks", 1, sounding())
      // Lotto CF · It was a try of that part: it ends with the cut which was being tried.
      rule.onNodeWithTag("qvoice:trim-toggle").performScrollTo().performClick(); settle()
      assertEquals("and stops with it", 0, sounding())
      // What is listened to after a try is not one, and goes on.
      rule.onNodeWithTag("qvoice:trim-toggle").performScrollTo().performClick(); settle()
      rule.onNodeWithTag("qvoice:trim-preview:voce").performScrollTo().performClick(); heard()
      rule.runOnUiThread { model.player.play(model.session!!.state.value.document, "voce") }; heard()
      rule.onNodeWithTag("qvoice:trim-toggle").performScrollTo().performClick(); settle()
      assertEquals("the lesson goes on", 1, sounding())
      return@run
    }
    val place = button.fetchSemanticsNode().boundsInWindow.center
    val session = model.session!!
    hurry {
      val now = android.os.SystemClock.uptimeMillis()
      fun finger(action: Int) = rule.runOnUiThread {
        val event = MotionEvent.obtain(now, now + action * 40L, action, place.x, place.y, 0)
        root.dispatchTouchEvent(event); event.recycle()
      }
      finger(MotionEvent.ACTION_DOWN)
      rule.runOnUiThread { model.close() }
      val end = System.nanoTime() + 20_000_000_000L
      while (!session.closed) { assertTrue(System.nanoTime() < end); tick() }
      // In the same frame: the panel is still there, under the finger.
      finger(MotionEvent.ACTION_UP)
      until("the library") { model.session == null }
    }
    assertQuiet("a preview for a note which has closed")
  }
  @Test fun thePreviewOfACutSpeaks() = previewOfACut(closing = false)
  @Test fun aFingerLiftedOnThePreviewOnceTheLessonClosed() = previewOfACut(closing = true)

  // ---------- The microphone ----------

  @Test fun anOldVoiceIsNotPlayedIntoTheMicrophone() = desk.run {
    lessonWithAVoice()
    val session = model.session!!
    assertTrue(session.reserveRecording(CaptureDraft(partId = "dal-vivo", title = "Lezione")))
    waitForTheFile(); settle()
    Contacts().tap(spokenMark()); heard()
    assertQuiet("a word, while recording")
    // The list of what is in the note stays open to who records: a mark of the old voice too.
    command(R.string.qn6b_outline)
    rule.onNodeWithTag("qnav:voice-bm:segno").performScrollTo().performClick(); heard()
    assertEquals(app.getString(R.string.qlisten_recording), model.message)
    rule.runOnUiThread { model.message = null }
    assertQuiet("a mark of the old voice, while recording")
  }

  @Test fun aLessonBeingRecordedStaysWhereItIs() = desk.run {
    openBoth()
    val session = model.session!!
    val mic = FakePcm()
    val part = "dal-vivo"
    val directory = File(app.filesDir, "voice-drafts").apply { mkdirs() }
    assertTrue(session.reserveRecording(CaptureDraft(partId = part, title = "Lezione")))
    waitForTheFile()
    val started = CoroutineScope(Dispatchers.IO).async {
      notebookRecorder.start(part, File(directory, "$part.wav"), app.filesDir, { true }, { it.confirm {} }) { mic }
    }
    fun phase(expected: MicPhase) = rule.waitUntil(10_000L) { tick(); NotebookCapture.state.value.phase == expected }
    fun refused(what: String) {
      rule.runOnUiThread { model.message = null }
      swap()
      assertEquals("$what: the lesson stays", lesson.info.id, model.session!!.noteId)
      assertSame(session, model.session)
      assertEquals("$what: the exercises stay beside it", exercises.info.id, model.referenceDoc?.info?.id)
      assertEquals(app.getString(R.string.qn_record_block), model.message)
      // The notice is a window: it goes away before writing.
      rule.runOnUiThread { model.message = null }; settle()
    }
    try {
      phase(MicPhase.RECORDING); mic.send(ShortArray(320))
      rule.waitUntil(10_000L) { tick(); started.isCompleted && NotebookCapture.elapsedMs() >= 20L }
      refused("recording")
      assertEquals("the microphone never stopped", MicPhase.RECORDING, NotebookCapture.state.value.phase)
      val before = strokes().map { it.id }
      draw(at(editor(), .25f, .7f))
      val written = strokes().filter { it.id !in before }
      assertEquals("and the pen still writes", 1, written.size)
      assertEquals("in time with the voice", part, written.single().audio?.partId)
      NotebookCapture.pause(part); phase(MicPhase.PAUSED)
      refused("paused")
      assertEquals(MicPhase.PAUSED, NotebookCapture.state.value.phase)
      NotebookCapture.resume(part); phase(MicPhase.RECORDING); mic.send(ShortArray(320))
      rule.waitUntil(10_000L) { tick(); NotebookCapture.elapsedMs() >= 40L }
    } finally {
      NotebookCapture.finish(part)
    }
    phase(MicPhase.IDLE)
    settle(); waitForTheFile()
    rule.runOnUiThread { model.message = null }
    swap()
    assertEquals("once it ends ⇄ goes through", exercises.info.id, model.session!!.noteId)
    val kept = model.store.load(lesson.info.id)
    assertNull(kept.draft)
    assertEquals(listOf(part), kept.recordings.flatMap { it.parts }.map { it.id })
    assertTrue("both halves of the voice", kept.recordings.single().parts.single().durationMs >= 40L)
    assertEquals("the pane shows it", kept.recordings, rule.runOnIdle { model.referenceDoc!!.recordings })
    assertNull(model.message)
  }
}
