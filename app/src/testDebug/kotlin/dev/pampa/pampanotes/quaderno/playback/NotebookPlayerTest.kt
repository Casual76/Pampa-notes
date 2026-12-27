package dev.pampa.pampanotes.quaderno.playback

import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.Bookmark
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.core.quaderno.model.Recording
import dev.pampa.pampanotes.core.quaderno.model.RecordingPart
import dev.pampa.pampanotes.core.quaderno.model.TextAnchor
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.timeline.ListeningIndex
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

@OptIn(ExperimentalCoroutinesApi::class)
class NotebookPlayerTest {
  @get:Rule val files = TemporaryFolder()
  private val clock = TestCoroutineScheduler()
  private val worker = StandardTestDispatcher(clock)
  private val copies = TestCoroutineScheduler()
  private val store by lazy { NotebookStore(files.newFolder()) }
  private val cache by lazy { files.newFolder() }
  private val tracks = mutableListOf<FakeTrack>()
  private var startups = 0
  private var shutdowns = 0
  private val route = FakeRoute()
  private val player by lazy {
    NotebookPlayer(store, { cache }, { worker.also { startups++ } },
      StandardTestDispatcher(copies), { FakeTrack().also(tracks::add) }, { shutdowns++ }, route)
  }
  /** The note is always the one which was asked for. */
  private val state get() = player.state.value.copy(noteId = null)
  private val note by lazy {
    val sources = listOf("prima", "seconda", "altra").map { id ->
      files.newFile(id).apply { writeText(id) }
    }
    val parts = sources.map { file ->
      val asset = Asset(NotebookArchive.sha256(file), file.length(), "audio/mp4")
      RecordingPart(file.name, asset, if (file.name == "altra") 0 else 1000)
    }
    val document = NotebookDocument(recordings = listOf(
      Recording(parts = parts.take(2)), Recording(parts = parts.takeLast(1)),
    ))
    store.save(document, sources.associateBy(NotebookArchive::sha256)).also {
      sources.forEach { source -> assertTrue(source.delete()) }
    }
  }

  private fun drain() {
    repeat(3) {
      copies.runCurrent()
      clock.runCurrent()
    }
  }

  private fun beforeCopy() {
    copies.runCurrent()
    clock.runCurrent()
    assertTrue(state.loading)
    assertTrue(tracks.isEmpty())
  }

  @After fun close() {
    player.close()
    drain()
    assertEquals(startups, shutdowns)
    assertTrue(startups <= 1)
    assertTrue(cache.listFiles()!!.isEmpty())
    tracks.forEach { assertEquals(1, it.releases) }
  }

  @Test fun nonAvviaIlThreadSeLaNotaNonUsaIlLettore() {
    player.setSpeed(2f)
    player.pause()
    player.stop()
    player.resume()
    player.seek(10)
    player.close()
    player.play(note, "prima")
    drain()
    assertEquals(Playback(), state)
    assertEquals(0, startups)
  }

  @Test fun anUnavailableListeningPointCannotCloseAnExistingTrack() {
    player.play(note, "prima")
    drain()
    val track = tracks.single()
    track.ready(1000)
    val live = state
    val voice = note.recordings.first()
    val second = voice.parts[1]
    val review = voice.copy(parts = listOf(voice.parts.first(), second.copy(needsReview = true)))
    for (unavailable in listOf(note.copy(recordings = listOf(review)),
        note.copy(missingMedia = setOf(second.asset.sha256)))) {
      player.play(unavailable, "seconda", 750)
      drain()
      assertEquals(live, state)
      assertSame(track, tracks.single())
    }
  }

  private fun trimmed() = note.copy(recordings = listOf(Recording(parts = listOf(
    note.recordings.first().parts.first().copy(durationMs = 3_600_000L, trimStartMs = 30_000L, trimEndMs = 3_000_000L),
  ))))

  @Test fun anAnchorAfterAnAudioCutUsesTheLastKeptSecondsEvenOnTheOpenTrack() {
    val doc = trimmed()
    val anchor = AudioAnchor("prima", 3_300_000L)
    player.playLinked(doc, anchor, 2)
    drain()
    val track = tracks.single()
    track.ready(3_600_000L)
    track.sought()
    assertEquals(listOf(2_998_000L), track.seeks)
    assertTrue(state.playing)
    assertEquals(2_998_000L, state.positionMs)
    for ((lead, expected) in listOf(0 to 2_999_999L, 5 to 2_995_000L, 10 to 2_990_000L)) {
      player.playLinked(doc, anchor, lead)
      drain()
      track.sought()
      assertEquals(expected, track.positionMs)
      assertTrue(state.playing)
    }
    assertEquals(1, tracks.size)
    assertEquals(3_300_000L, anchor.startMs)
  }

  @Test fun theBeginningOfTheKeptAudioClampsTheLeadAndTheOriginalPoint() {
    val doc = trimmed()
    player.playLinked(doc, AudioAnchor("prima", 10_000L), 2)
    drain()
    val track = tracks.single()
    track.ready(3_600_000L)
    track.sought()
    for (time in listOf(30_000L, 30_003L, 31_999L, 32_000L, 32_001L)) {
      player.playLinked(doc, AudioAnchor("prima", time), 2)
      drain()
      track.sought()
    }
    assertEquals(List(5) { 30_000L } + 30_001L, track.seeks)
    assertEquals(1, tracks.size)
  }

  @Test fun aDirectRequestPastTheCutCannotRestartAtTheOtherEnd() {
    player.play(trimmed(), "prima", 3_300_000L)
    drain()
    val track = tracks.single()
    track.ready(3_600_000L)
    track.sought()
    assertEquals(listOf(2_999_999L), track.seeks)
    assertTrue(state.playing)
  }

  @Test fun theLastWordUsesTheMeasuredDurationEvenWhenTheRecordingIsShorter() {
    val doc = trimmed()
    player.playLinked(doc, AudioAnchor("prima", 3_300_000L), 2)
    drain()
    val track = tracks.single()
    track.ready(2_820_000L)
    track.sought()
    assertEquals(listOf(2_818_000L), track.seeks)
    assertTrue(state.playing)
    player.playLinked(doc, AudioAnchor("prima", 3_400_000L), 5)
    drain()
    track.sought()
    assertEquals(2_815_000L, state.positionMs)
  }

  @Test fun followDoesNotSendTheReaderBackToThePreviousPageDuringTheLead() {
    val previous = AudioAnchor("prima", 99_500L, 100_700L)
    val word = AudioAnchor("prima", 101_500L, 102_200L)
    val doc = trimmed().copy(paginated = true, pages = listOf(
      NotePage(id = "a", text = PageText("A", anchors = listOf(TextAnchor(0, 1, previous)))),
      NotePage(id = "b", text = PageText("B", anchors = listOf(TextAnchor(0, 1, word)))),
    ))
    val index = ListeningIndex(doc)
    player.playLinked(doc, word, 2)
    drain()
    val track = tracks.single()
    track.ready(3_600_000L)
    track.sought()
    assertEquals(99_500L, state.positionMs)
    assertEquals("a", index.at("prima", state.positionMs)?.pageId)
    assertNull(state.moment(index))
    player.setSpeed(.75f)
    drain()
    track.positionMs = 101_499L
    clock.advanceTimeBy(300)
    assertNull(state.moment(index))
    track.positionMs = 101_500L
    clock.advanceTimeBy(300)
    assertEquals("b", state.moment(index)?.pageId)
    // An explicit seek takes precedence even when it goes back into the lead.
    player.seek(99_750L)
    drain()
    track.sought()
    assertEquals("a", state.moment(index)?.pageId)
  }

  @Test fun theLastJumpControlsFollowIfTwoChoicesArriveDuringPreparation() {
    val desired = AudioAnchor("prima", 90_000L)
    val doc = trimmed().copy(pages = listOf(NotePage(id = "word", text = PageText("x",
      anchors = listOf(TextAnchor(0, 1, desired))))))
    val index = ListeningIndex(doc)
    player.playLinked(doc, AudioAnchor("prima", 120_000L), 5)
    drain()
    val track = tracks.single()
    player.playLinked(doc, desired, 0)
    drain()
    track.ready(3_600_000L)
    track.sought()
    assertEquals(listOf(90_000L), track.seeks)
    assertEquals("word", state.moment(index)?.pageId)
    assertEquals(1, track.starts)
  }

  @Test fun aDecoderWithDiscreteFramesStartsJustInsideBothEdges() {
    for (frame in listOf(8L, 10L, 20L, 25L, 40L)) {
      val start = 10_001L
      val end = 50_000L
      val part = trimmed().recordings.single().parts.single().copy(trimStartMs = start, trimEndMs = end)
      val doc = note.copy(recordings = listOf(Recording(parts = listOf(part))))
      for (preview in listOf(false, true)) {
        for (tail in listOf(false, true)) {
          player.stop()
          val point = if (tail) 110_000L else 1_000L
          if (preview) player.play(doc, "prima", point) else player.playLinked(doc, AudioAnchor("prima", point), 0)
          drain()
          val track = tracks.last()
          track.ready(120_000L)
          for (attempt in 1..8) {
            if (track.starts != 0 || state.failed) break
            track.positionMs = ((track.seeks.last() + frame / 2) / frame) * frame
            track.listener.sought()
          }
          assertEquals("Frame $frame, preview=$preview, tail=$tail, requests=" + track.seeks, 1, track.starts)
          assertEquals(if (tail) end - frame else start - 1 + frame, track.positionMs)
        }
      }
    }
  }

  @Test fun theMeasuredEndCannotRevealAnEarlierPageWhenTheWordWasCutOff() {
    val last = AudioAnchor("prima", 95_000)
    val doc = trimmed().copy(paginated = true, pages = listOf(
      NotePage(id = "a", text = PageText("A", anchors = listOf(TextAnchor(0, 1, AudioAnchor("prima", 39_500))))),
      NotePage(id = "b", text = PageText("B", anchors = listOf(TextAnchor(0, 1, last)))),
    ))
    val index = ListeningIndex(doc)
    player.playLinked(doc, last, 2)
    drain()
    val track = tracks.single()
    track.ready(40_000L)
    track.sought()
    assertEquals(38_000L, track.positionMs)
    track.listener.completed()
    assertNull(state.moment(index))
  }

  @Test fun anImpreciseSeekCannotStartInTheTrimmedTail() {
    player.playLinked(trimmed(), AudioAnchor("prima", 3_300_000), 0)
    drain()
    val track = tracks.single()
    track.ready(3_600_000L)
    track.positionMs = 3_000_001L
    track.listener.sought()
    assertEquals("Outside the cut", 0, track.starts)
    assertTrue(track.seeks.last() in 2_999_750L until 2_999_999L)
    track.sought()
    assertEquals(1, track.starts)
    assertTrue(track.positionMs in 2_999_750L until 3_000_000L)
  }

  @Test fun aNewChoiceReplacesAnOutstandingCorrectionAtTheEdge() {
    val doc = trimmed()
    player.playLinked(doc, AudioAnchor("prima", 0), 2)
    drain()
    val track = tracks.single()
    track.ready(3_600_000L)
    track.positionMs = 29_950L
    track.listener.sought()
    assertEquals(0, track.starts)
    player.playLinked(doc, AudioAnchor("prima", 95_000L), 5)
    drain()
    track.sought()
    assertEquals(0, track.starts)
    track.sought()
    assertEquals(90_000L, track.positionMs)
    assertEquals(1, track.starts)
  }

  @Test fun anUnreachableCutFailsWithoutEverStartingOutsideIt() {
    val doc = trimmed()
    player.playLinked(doc, AudioAnchor("prima", 0), 2)
    drain()
    val track = tracks.single()
    track.ready(3_600_000L)
    repeat(5) {
      track.positionMs = 28_000L
      track.listener.sought()
    }
    assertTrue(state.failed)
    assertEquals(0, track.starts)
    assertEquals(1, track.releases)
    assertTrue(track.seeks.size <= 3)
  }

  @Test fun aZeroLeadAtTheEndDoesNotPlayAnotherProgressIntervalPastTheCut() {
    player.playLinked(trimmed(), AudioAnchor("prima", 3_300_000), 0)
    player.setSpeed(2f)
    drain()
    val track = tracks.single()
    track.ready(3_600_000L)
    track.sought()
    drain()
    assertTrue(state.playing)
    assertEquals(2_999_999L, track.positionMs)
    track.positionMs = 3_000_001L
    clock.advanceTimeBy(2)
    assertFalse(state.playing)
    assertEquals(1, track.releases)
    assertEquals(3_000_000L, state.positionMs)
  }

  @Test fun changingSpeedKeepsSourceTimesForTextInkBookmarksAndFollowOverAnHour() {
    val text = AudioAnchor("prima", 100)
    val ink = AudioAnchor("prima", 1_800_000)
    val mark = Bookmark(label = "", audio = AudioAnchor("prima", 3_599_900))
    val page = NotePage("page", text = PageText("a", anchors = listOf(TextAnchor(0, 1, text))),
      strokes = listOf(PenStroke("ink", width = 2f, audio = ink,
        points = InkPoints.Builder(1).apply { add(10f, 10f, 0) }.build())))
    val part = note.recordings.first().parts.first().copy(durationMs = 3_600_000)
    val recording = Recording(parts = listOf(part), bookmarks = listOf(mark))
    val document = note.copy(pages = listOf(page), recordings = listOf(recording))
    val index = ListeningIndex(document)
    fun jump(anchor: AudioAnchor) {
      player.play(document, anchor.partId, anchor.startMs)
      drain()
    }
    jump(index.hit("page", 0f, 0f, 0f, 0).single())
    val track = tracks.single()
    track.ready(part.durationMs)
    track.sought()
    assertEquals(1f, state.speed)
    assertTrue(track.speedWrites.isEmpty())
    player.setSpeed(2f)
    drain()
    assertEquals(2f, track.speed)
    assertEquals(1, track.starts)
    assertEquals(0, track.pauses)
    assertEquals(text, index.at(state.partId!!, state.positionMs)?.anchor)
    track.positionMs = 1_800_075
    clock.advanceTimeBy(500)
    assertEquals(1_800_075L, state.positionMs)
    assertEquals(ink, index.at(state.partId!!, state.positionMs)?.anchor)
    player.setSpeed(0.75f)
    drain()
    assertEquals(1_800_075L, state.positionMs)
    assertEquals(3_600_000L, state.durationMs)
    jump(index.hit("page", 10f, 10f, 0f).single())
    track.sought()
    jump(recording.bookmarks.single().audio)
    track.sought()
    assertEquals(listOf(100L, 1_800_000L, 3_599_900L), track.seeks)
    assertEquals(3_599_900L, state.positionMs)
    assertEquals(0.75f, track.speed)
  }

  @Test fun onlyTheLastChoiceReachesTheDecoderAfterPreparationSerialSeeksAndPause() {
    player.play(note, "prima", 200)
    player.setSpeed(1.25f)
    drain()
    val track = tracks.single()
    track.ready(1000)
    player.setSpeed(2f)
    player.seek(600)
    drain()
    track.sought()
    assertTrue(track.speedWrites.isEmpty())
    player.pause()
    player.setSpeed(0.75f)
    drain()
    track.sought()
    assertEquals(Playback("prima", 600, 1000, speed = 0.75f, followed = true), state)
    assertEquals(0, track.starts)
    assertTrue(track.speedWrites.isEmpty())
    assertNull(route.lost)
    player.resume()
    drain()
    assertEquals(listOf(0.75f), track.speedWrites)
    player.pause()
    player.setSpeed(1f)
    drain()
    assertEquals(1, track.starts)
    assertEquals(listOf(0.75f), track.speedWrites)
    player.resume()
    drain()
    assertEquals(1f, track.speed)
    assertEquals(600L, state.positionMs)
  }

  @Test fun theSpeedOfTheLastTimeIsThereAlsoAfterTheAppWasClosed() {
    var kept = 1.5f
    val evening = NotebookPlayer(store, { cache }, { worker }, StandardTestDispatcher(copies), { FakeTrack().also(tracks::add) }, {},
      FakeRoute(), { kept }, { kept = it })
    evening.play(note, "prima")
    drain()
    val track = tracks.single()
    track.ready(1000)
    drain()
    assertEquals(1.5f, evening.state.value.speed)
    assertEquals(listOf(1.5f), track.speedWrites)
    // Trying a cut nobody sees how fast it goes.
    evening.play(note, "prima", preview = true)
    drain()
    track.sought()
    drain()
    assertEquals(1f, evening.state.value.speed)
    assertEquals(listOf(1.5f, 1f), track.speedWrites)
    evening.play(note, "prima")
    drain()
    track.sought()
    drain()
    assertEquals(1.5f, evening.state.value.speed)
    evening.setSpeed(1.25f)
    drain()
    assertEquals(1.25f, kept)
    evening.close()
    drain()
  }

  @Test fun speedNeverResumesAfterAnInterruptionEvenIfSeekFinishesBeforeTheQueuedPause() {
    player.play(note, "prima")
    drain()
    val track = tracks.single()
    track.ready(1000)
    player.seek(350)
    player.setSpeed(2f)
    drain()
    val interrupted = requireNotNull(route.lost)
    interrupted()
    track.sought()
    drain()
    player.setSpeed(1.5f)
    drain()
    assertEquals(1, track.starts)
    assertTrue(track.speedWrites.isEmpty())
    assertEquals(Playback("prima", 350, 1000, speed = 1.5f, followed = true), state)
    player.resume()
    drain()
    assertEquals(listOf(1.5f), track.speedWrites)
    interrupted()
    drain()
    assertTrue(state.playing)
    player.setSpeed(2f)
    requireNotNull(route.lost).invoke()
    drain()
    assertFalse(state.playing)
    assertEquals(listOf(1.5f), track.speedWrites)
    assertNull(route.lost)
  }

  @Test fun aDecoderLosingItsRateDuringSeekIsCorrectedOnlyAfterTheConfirmedRestart() {
    player.play(note, "prima")
    drain()
    val track = tracks.single()
    track.ready(1000)
    player.setSpeed(1.5f)
    player.seek(350)
    drain()
    track.reportedSpeed = 1f
    assertEquals(listOf(1.5f), track.speedWrites)
    track.sought()
    assertEquals(listOf(1.5f, 1.5f), track.speedWrites)
    assertEquals(Playback("prima", 350, 1000, playing = true, wanted = true, speed = 1.5f, followed = true), state)
  }

  @Test fun theChoiceSurvivesPartChangesAndReopeningInTheSamePlayer() {
    player.play(note, "prima")
    drain()
    val first = tracks.single()
    first.ready(1000)
    player.setSpeed(1.25f)
    drain()
    first.listener.completed()
    drain()
    val second = tracks.last()
    assertTrue(second.speedWrites.isEmpty())
    second.ready(800)
    assertEquals(Playback("seconda", 0, 800, playing = true, wanted = true, speed = 1.25f), state)
    assertEquals(1.25f, second.speed)
    second.listener.completed()
    player.setSpeed(2f)
    drain()
    assertEquals(1, second.starts)
    assertEquals(listOf(1.25f), second.speedWrites)
    player.stop()
    player.play(note, "altra")
    drain()
    tracks.last().ready(400)
    assertEquals(2f, tracks.last().speed)
  }

  @Test fun onePointSeventyFiveAndTwoPointFiveSpeedsWorkAndPersistAlongsidePreviousRates() {
    var kept = 1.5f
    val custom = NotebookPlayer(store, { cache }, { worker }, StandardTestDispatcher(copies),
      { FakeTrack().also(tracks::add) }, {}, route, usualSpeed = { kept }, keepSpeed = { kept = it })
    try {
      custom.play(note, "prima")
      drain()
      tracks.last().ready(1000)
      assertEquals("previously saved speed still restores", 1.5f, tracks.last().speed)
      custom.setSpeed(1.75f)
      drain()
      assertEquals(1.75f, custom.state.value.speed)
      assertEquals(1.75f, kept)
      custom.setSpeed(2.5f)
      drain()
      assertEquals(2.5f, custom.state.value.speed)
      assertEquals(2.5f, kept)
    } finally {
      custom.close()
      drain()
    }
  }

  @Test fun resumeAfterLongPauseBacksUpUsingMonotonicClockUnlessSeekedOrPreviewing() {
    var monoMs = 10_000L
    var lead = 5
    val custom = NotebookPlayer(store, { cache }, { worker }, StandardTestDispatcher(copies),
      { FakeTrack().also(tracks::add) }, {}, route, leadSeconds = { lead }, monotonicMs = { monoMs })
    try {
      val doc = trimmed() // trimStart = 30_000, trimEnd = 3_000_000
      custom.play(doc, "prima", 60_000L)
      drain()
      val track = tracks.last()
      track.ready(3_600_000L)
      track.sought()
      assertEquals(60_000L, custom.state.value.positionMs)

      // Short pause (< 30s): resumes at exact point without extra seek.
      custom.pause()
      drain()
      monoMs += 29_999L
      custom.resume()
      drain()
      assertEquals(60_000L, custom.state.value.positionMs)
      assertEquals(listOf(60_000L), track.seeks)

      // Pause >= 30s (with a duplicate pause halfway that must NOT reset the clock): backs up 3s (capped from lead=5).
      custom.pause()
      drain()
      monoMs += 20_000L
      custom.pause()
      drain()
      monoMs += 10_000L
      custom.resume()
      drain()
      track.sought()
      assertEquals(57_000L, custom.state.value.positionMs)
      assertTrue(custom.state.value.playing)

      // Lead = 0: zero backup even after 60s pause.
      lead = 0
      custom.pause()
      drain()
      monoMs += 60_000L
      custom.resume()
      drain()
      assertEquals(57_000L, custom.state.value.positionMs)

      // Near trimStart: clamped to trimStart (30_000).
      lead = 5
      custom.seek(31_200L)
      drain()
      track.sought()
      custom.pause()
      drain()
      monoMs += 40_000L
      custom.resume()
      drain()
      track.sought()
      assertEquals(30_000L, custom.state.value.positionMs)

      // Seek while paused cancels backup even after > 30s.
      custom.seek(80_000L)
      drain()
      track.sought()
      custom.pause()
      drain()
      monoMs += 10_000L
      custom.seek(90_000L)
      drain()
      track.sought()
      monoMs += 50_000L
      custom.resume()
      drain()
      assertEquals(90_000L, custom.state.value.positionMs)
      assertEquals(90_000L, track.seeks.last())

      // Trim preview never backs up even after > 30s pause.
      custom.play(doc, "prima", 120_000L, preview = true)
      drain()
      track.sought()
      custom.pause()
      drain()
      monoMs += 60_000L
      custom.resume()
      drain()
      assertEquals(120_000L, custom.state.value.positionMs)
      assertEquals(120_000L, track.seeks.last())
    } finally {
      custom.close()
      drain()
    }
  }

  @Test fun refusedOrAdjustedSpeedReportsTheRealRateWithoutSeekingOrFailingPlayback() {
    player.play(note, "prima", 450)
    drain()
    val track = tracks.single()
    track.ready(1000)
    track.sought()
    player.setSpeed(1.5f)
    drain()
    track.acceptSpeed = { throw IllegalArgumentException() }
    track.canReadSpeed = false
    player.setSpeed(2f)
    drain()
    assertEquals(Playback("prima", 450, 1000, playing = true, wanted = true, speed = 1.5f, speedUnavailable = true, followed = true), state)
    track.canReadSpeed = true
    track.acceptSpeed = { 1.25f }
    player.setSpeed(2f)
    drain()
    assertEquals(1.25f, state.speed)
    assertTrue(state.speedUnavailable)
    track.acceptSpeed = { it }
    player.setSpeed(1f)
    drain()
    assertEquals(Playback("prima", 450, 1000, playing = true, wanted = true, followed = true), state)
    assertEquals(listOf(450L), track.seeks)
    assertEquals(1, track.starts)
    assertEquals(0, track.pauses)
  }

  @Test fun anUnverifiableSpeedChangeCannotSuppressAnExplicitReturnToNormal() {
    player.play(note, "prima")
    drain()
    val track = tracks.single()
    track.ready(1000)
    track.canReadSpeed = false
    player.setSpeed(2f)
    drain()
    assertEquals(listOf(2f), track.speedWrites)
    assertTrue(state.speedUnavailable)
    player.setSpeed(1f)
    drain()
    assertEquals(listOf(2f, 1f), track.speedWrites)
    assertTrue(state.speedUnavailable)
    track.canReadSpeed = true
    player.setSpeed(1f)
    drain()
    assertEquals(1f, track.speed)
    assertFalse(state.speedUnavailable)
  }

  @Test fun invalidSpeedsNeverReachTheDecoder() {
    player.play(note, "prima")
    drain()
    val track = tracks.single()
    track.ready(1000)
    for (invalid in listOf(0f, -1f, 20f, Float.NaN, Float.POSITIVE_INFINITY)) player.setSpeed(invalid)
    drain()
    assertTrue(track.speedWrites.isEmpty())
    assertEquals(Playback("prima", 0, 1000, playing = true, wanted = true, followed = true), state)
  }

  @Test fun copiaSoloLaPartePrivataEAttendeUltimoSaltoEPausaPrimaDiSuonare() {
    assertEquals(Playback(), state)
    player.play(note, "prima", 200)
    player.seek(1200)
    player.pause()
    beforeCopy()
    drain()
    val track = tracks.single()
    assertEquals("prima", track.content)
    assertTrue(cache.listFiles()!!.isEmpty())
    track.ready(1500)
    assertEquals(listOf(1200L), track.seeks)
    assertEquals(0, track.starts)
    track.sought()
    assertEquals(Playback("prima", 1200, 1500, followed = true), state)
    player.resume()
    drain()
    assertTrue(state.playing)
    assertEquals(1, track.starts)
    assertEquals(1, track.seeks.size)
  }

  @Test fun serializzaISaltiEIgnoraCompletamentiSuperatiDuranteLaRicerca() {
    player.play(note, "prima", 100)
    drain()
    val track = tracks.single()
    track.ready(900)
    player.seek(500)
    player.seek(Long.MAX_VALUE)
    player.seek(900)
    drain()
    assertEquals(listOf(100L), track.seeks)
    track.listener.completed()
    track.sought()
    assertEquals(listOf(100L, 900L), track.seeks)
    assertEquals(0, track.starts)
    assertEquals(900L, state.positionMs)
    track.sought()
    assertEquals(1, track.starts)
    player.seek(-8)
    player.pause()
    drain()
    assertEquals(0L, track.seeks.last())
    track.sought()
    assertEquals(Playback("prima", 0, 900, followed = true), state)
    assertEquals(1, track.starts)
  }

  @Test fun dueRichiesteSullaStessaParteRiutilizzanoIlLettoreESaltanoUnaVoltaSola() {
    player.play(note, "prima", 80)
    drain()
    val track = tracks.single()
    track.ready(1000)
    player.play(note, "prima", 250)
    player.seek(250)
    drain()
    track.sought()
    track.sought()
    assertEquals(listOf(80L, 250L), track.seeks)
    assertEquals(1, track.starts)
    assertEquals(1, tracks.size)
    assertEquals(Playback("prima", 250, 1000, playing = true, wanted = true, followed = true), state)
    player.play(note, "prima", 550)
    drain()
    assertEquals(1, track.pauses)
    track.sought()
    assertEquals(2, track.starts)
    assertEquals(Playback("prima", 550, 1000, playing = true, wanted = true, followed = true), state)
  }

  @Test fun leggeIlTempoDellaParteAncheSenzaDurataEPausaFermaLAggiornamento() {
    player.play(note, "altra", 300)
    drain()
    val track = tracks.single()
    track.ready(-1)
    assertEquals(listOf(300L), track.seeks)
    track.sought()
    track.positionMs = 410
    clock.advanceTimeBy(500)
    assertEquals(Playback("altra", 410, playing = true, wanted = true), state)
    track.positionMs = 525
    player.pause()
    drain()
    track.positionMs = 700
    clock.advanceTimeBy(500)
    assertEquals(Playback("altra", 525), state)
    track.listener.completed()
    assertFalse(state.playing)
    player.resume()
    drain()
    assertEquals(2, track.starts)
  }

  @Test fun continuaDaZeroSoloNellaStessaRegistrazioneERilasciaAllaFine() {
    player.play(note, "prima")
    drain()
    val first = tracks.single()
    first.ready(-1)
    assertEquals(Playback("prima", 0, 1000, playing = true, wanted = true, followed = true), state)
    assertTrue(first.seeks.isEmpty())
    first.listener.completed()
    drain()
    assertEquals(1, first.releases)
    val second = tracks.last()
    assertEquals("seconda", second.content)
    second.ready(800)
    assertEquals(Playback("seconda", 0, 800, playing = true, wanted = true), state)
    second.listener.completed()
    drain()
    assertEquals(Playback("seconda", 800, 800), state)
    assertEquals(1, second.releases)
    assertEquals(2, tracks.size)
  }

  @Test fun automaticAdvanceStopsAtTheLastAvailablePart() {
    val second = note.recordings.first().parts[1]
    player.play(note.copy(missingMedia = setOf(second.asset.sha256)), "prima")
    drain()
    val source = tracks.single()
    source.ready(1000)
    source.listener.completed()
    drain()
    assertEquals(1, tracks.size)
    assertEquals(1, source.releases)
    assertFalse(state.failed)
    assertFalse(state.playing)
    assertEquals(1000L, state.positionMs)
  }

  @Test fun cambiaSessioneDuranteLaCopiaEIgnoraAncheLeCallbackDellaStessaParteRiavviata() {
    player.play(note, "prima")
    beforeCopy()
    player.play(note, "altra")
    drain()
    val stale = tracks.single()
    assertEquals("altra", stale.content)
    player.stop()
    player.play(note, "altra")
    drain()
    val active = tracks.last()
    active.ready(600)
    stale.ready(1500)
    stale.listener.sought()
    stale.listener.completed()
    stale.listener.failed()
    drain()
    assertEquals(0, stale.starts)
    assertEquals(1, stale.releases)
    assertEquals(Playback("altra", 0, 600, playing = true, wanted = true), state)
    player.stop()
    drain()
    assertEquals(Playback(), state)
    assertEquals(1, active.releases)
  }

  @Test fun chiudeAncheDuranteLaConsegnaDelDescrittoreEScartaNuoviComandi() {
    player.play(note, "prima")
    beforeCopy()
    player.close()
    copies.runCurrent()
    player.play(note, "altra")
    drain()
    assertEquals(Playback(), state)
    assertTrue(tracks.isEmpty())
  }

  @Test fun parteAssenteArchivioAssenteODimensioneErrataNonArrivanoAlLettore() {
    player.play(note, "inesistente")
    drain()
    assertTrue(state.failed)
    player.play(note.copy(info = note.info.copy(id = "assente")), "prima")
    drain()
    assertTrue(state.failed)
    val first = note.recordings.first().parts.first()
    val wrong = first.copy(asset = first.asset.copy(bytes = first.asset.bytes - 1))
    player.play(note.copy(recordings = listOf(Recording(parts = listOf(wrong)))), "prima")
    drain()
    assertEquals("prima", state.partId)
    assertTrue(state.failed)
    assertFalse(state.loading)
    assertFalse(state.playing)
    assertTrue(tracks.isEmpty())
  }

  @Test fun unErroreNonPassaAllaParteSuccessivaEPuoRiprovare() {
    player.play(note, "prima")
    drain()
    val first = tracks.single()
    first.listener.failed()
    first.listener.completed()
    drain()
    assertTrue(state.failed)
    assertEquals(1, first.releases)
    player.play(note, "prima")
    drain()
    tracks.last().ready(1000)
    assertEquals(Playback("prima", 0, 1000, playing = true, wanted = true, followed = true), state)
  }

  @Test fun adottaLaDurataEffettivaQuandoDiventaDisponibileDopoLaPreparazione() {
    player.play(note, "prima")
    drain()
    val track = tracks.single()
    track.ready(-1)
    assertEquals(1000L, state.durationMs)
    track.durationMs = 1800
    track.positionMs = 1210
    clock.advanceTimeBy(500)
    assertEquals(Playback("prima", 1210, 1800, playing = true, wanted = true, followed = true), state)
    player.seek(5000)
    drain()
    assertEquals(listOf(1800L), track.seeks)
  }

  @Test fun chiudeConUnSaltoInCorsoENonRiparteAllaConferma() {
    player.play(note, "prima", 400)
    drain()
    val track = tracks.single()
    track.ready(1000)
    player.close()
    drain()
    track.sought()
    track.listener.completed()
    player.resume()
    drain()
    assertEquals(0, track.starts)
    assertEquals(Playback(), state)
  }

  @Test fun erroreSincronoDelDecoderRilasciaIlLettoreSenzaBloccareIlComandoSuccessivo() {
    player.play(note, "prima")
    drain()
    val track = tracks.single()
    track.failStart = true
    track.ready(1000)
    assertTrue(state.failed)
    assertEquals(1, track.releases)
    player.resume()
    drain()
    tracks.last().ready(1000)
    assertTrue(state.playing)
  }

  private class FakeRoute : ListeningRoute {
    var turn = ListeningRoute.Turn.NOW
    var listener: ListeningRoute.Listener? = null
    var asked = 0
    var released = 0
    val lost: (() -> Unit)? get() = listener?.let { it::lost }
    override fun acquire(listener: ListeningRoute.Listener): ListeningRoute.Turn {
      asked++
      if (turn != ListeningRoute.Turn.NEVER) this.listener = listener
      return turn
    }
    override fun release() { listener = null; released++ }
  }

  @Test fun losingHeadphonesDuringPreparationNeverAutoplaysThroughTheSpeaker() {
    player.play(note, "prima")
    beforeCopy()
    requireNotNull(route.lost).invoke()
    drain()
    val track = tracks.single()
    track.ready(1000)
    assertFalse(state.playing)
    assertEquals(0, track.starts)
    player.resume()
    drain()
    assertTrue(state.playing)
    requireNotNull(route.lost).invoke()
    drain()
    assertFalse(state.playing)
    assertEquals(1, track.pauses)
    assertNull(route.lost)
  }

  @Test fun deniedFocusNeverStartsPlaybackAndOldInterruptionsCannotPauseANewRecording() {
    route.turn = ListeningRoute.Turn.NEVER
    player.play(note, "prima")
    drain()
    assertTrue(state.failed)
    assertTrue(tracks.isEmpty())
    route.turn = ListeningRoute.Turn.NOW
    player.play(note, "prima")
    drain()
    val first = requireNotNull(route.lost)
    player.stop()
    player.play(note, "altra")
    drain()
    tracks.last().ready(1000)
    first()
    drain()
    assertTrue(state.playing)
    player.stop()
    drain()
    assertNull(route.lost)
  }

  // ---------- Lotto BN: a sound which comes back ----------

  private val phone get() = requireNotNull(route.listener)
  private fun playing(part: String = "prima"): FakeTrack {
    player.play(note, part)
    drain()
    return tracks.last().also { it.ready(1000); drain() }
  }

  @Test fun aMessageWhichChimesStopsTheVoiceOnlyWhileItSounds() {
    val track = playing()
    track.positionMs = 420
    phone.lent()
    drain()
    assertFalse(state.playing)
    assertTrue(state.waiting)
    assertEquals(420L, state.positionMs)
    assertNotNull("The phone must be able to say that it is over", route.listener)
    phone.returned()
    drain()
    assertTrue(state.playing)
    assertFalse(state.waiting)
    assertEquals(2, track.starts)
    assertTrue(track.seeks.isEmpty())
  }

  /** The sentence was cut by the call, and two minutes later nobody remembers how it began. */
  @Test fun afterALongCallTheVoiceBeginsAMomentBefore() {
    var mono = 10_000L
    val custom = NotebookPlayer(store, { cache }, { worker }, StandardTestDispatcher(copies),
      { FakeTrack().also(tracks::add) }, {}, route, leadSeconds = { 2 }, monotonicMs = { mono })
    try {
      custom.play(trimmed(), "prima", 60_000L)
      drain()
      val track = tracks.last()
      track.ready(3_600_000L)
      track.sought()
      for ((call, from) in listOf(20_000L to 60_000L, 120_000L to 58_000L)) {
        phone.lent()
        drain()
        assertTrue(custom.state.value.waiting)
        mono += call
        phone.returned()
        drain()
        if (from != 60_000L) track.sought()
        drain()
        assertTrue(custom.state.value.playing)
        assertEquals("after ${call / 1000} seconds", from, custom.state.value.positionMs)
      }
    } finally {
      custom.close()
      drain()
    }
  }

  @Test fun whoPausesDuringTheCallIsNotAnsweredByTheVoice() {
    val track = playing()
    val call = phone
    call.lent()
    drain()
    player.pause()
    drain()
    assertFalse(state.waiting)
    assertNull(route.listener)
    call.returned()
    drain()
    assertFalse(state.playing)
    assertEquals(1, track.starts)
  }

  @Test fun headphonesPulledOutDuringTheCallKeepTheSpeakerSilent() {
    val track = playing()
    val call = phone
    call.lent()
    call.lost()
    call.returned()
    drain()
    assertFalse(state.playing)
    assertFalse(state.waiting)
    assertEquals(1, track.starts)
  }

  @Test fun anotherPlayerIsNotATemporaryNoise() {
    playing()
    phone.lost()
    drain()
    assertFalse(state.playing)
    assertFalse(state.waiting)
    assertNull(route.listener)
  }

  @Test fun aVoiceAskedForDuringACallStartsWhenItEnds() {
    route.turn = ListeningRoute.Turn.LATER
    val track = playing()
    assertFalse(state.failed)
    assertFalse(state.loading)
    assertTrue(state.waiting)
    assertEquals(0, track.starts)
    phone.returned()
    drain()
    assertTrue(state.playing)
    assertFalse(state.waiting)
    assertEquals(1, track.starts)
  }

  @Test fun askingAgainTakesTheSoundIfThePhoneLetsIt() {
    val track = playing()
    val call = phone
    call.lent()
    drain()
    player.resume()
    drain()
    assertTrue("The button says «Riproduci»: it plays", state.playing)
    assertFalse(state.waiting)
    assertEquals(2, track.starts)
    // The answer to the old request says nothing of the new one.
    call.returned()
    call.lent()
    drain()
    assertTrue(state.playing)
    route.turn = ListeningRoute.Turn.LATER
    phone.lent()
    drain()
    player.resume()
    drain()
    assertTrue("Still in the call", state.waiting)
    assertFalse(state.playing)
  }

  @Test fun anotherWordTappedDuringTheCallIsWhereItGoesOn() {
    val track = playing()
    phone.lent()
    drain()
    route.turn = ListeningRoute.Turn.LATER
    player.play(note, "prima", 700)
    drain()
    track.sought()
    drain()
    assertTrue(state.waiting)
    assertEquals(700L, state.positionMs)
    phone.returned()
    drain()
    assertTrue(state.playing)
    assertEquals(listOf(700L), track.seeks)
  }

  @Test fun aSeekDuringTheCallWaitsToo() {
    val track = playing()
    phone.lent()
    drain()
    player.seek(300)
    drain()
    track.sought()
    drain()
    assertTrue(state.waiting)
    assertEquals(1, track.starts)
    phone.returned()
    drain()
    assertTrue(state.playing)
    assertEquals(300L, state.positionMs)
  }

  @Test fun aPartWhichEndsUnderAChimeIsFollowedByTheNextOne() {
    val track = playing()
    phone.lent()
    track.positionMs = 1000
    track.listener.completed()
    drain()
    assertEquals("prima", state.partId)
    assertTrue(state.waiting)
    phone.returned()
    drain()
    assertEquals("seconda", state.partId)
    tracks.last().ready(1000)
    assertTrue(state.playing)
    assertEquals("The end of the first part is not played again", 1, track.starts)
  }

  @Test fun askingAgainUnderTheCallAfterTheEndOfAPartGoesToTheNextOne() {
    for (turn in listOf(ListeningRoute.Turn.LATER, ListeningRoute.Turn.NOW)) {
      route.turn = ListeningRoute.Turn.NOW
      val track = playing()
      phone.lent()
      track.positionMs = 1000
      track.listener.completed()
      drain()
      route.turn = turn
      player.resume()
      drain()
      if (turn == ListeningRoute.Turn.LATER) {
        assertEquals("prima", state.partId)
        assertTrue(state.waiting)
        phone.returned()
        drain()
      }
      assertEquals("seconda", state.partId)
      tracks.last().ready(1000)
      assertTrue(state.playing)
      assertEquals("the first part does not begin again", 1, track.starts)
      player.stop()
      drain()
    }
  }

  @Test fun theLastPartCanBeHeardAgain() {
    val track = playing("seconda")
    phone.lent()
    track.positionMs = 1000
    track.listener.completed()
    drain()
    route.turn = ListeningRoute.Turn.LATER
    player.resume()
    drain()
    assertTrue(state.waiting)
    phone.returned()
    drain()
    assertTrue(state.playing)
    assertEquals(2, track.starts)
  }

  @Test fun headphonesPulledOutBetweenTwoPartsKeepTheSpeakerSilent() {
    // Before the next part is ready, and in the same moment in which the first one ends.
    for (late in listOf(false, true)) {
      val asked = route.asked
      val track = playing()
      val ear = phone
      track.positionMs = 1000
      if (late) {
        track.listener.completed()
        assertEquals("seconda", state.partId)
        ear.lost()
        drain()
      } else {
        ear.lost()
        track.listener.completed()
        drain()
      }
      tracks.last().takeIf { it !== track }?.ready(1000)
      drain()
      assertFalse(state.playing)
      assertFalse(state.wanted)
      assertEquals("nothing starts by itself", 1, tracks.takeLast(if (late) 2 else 1).sumOf { it.starts })
      assertEquals("the phone was asked once", asked + 1, route.asked)
      assertNull(route.listener)
      player.resume()
      drain()
      tracks.last().takeIf { it.durationMs < 0 }?.ready(1000)
      drain()
      assertTrue("only who listens decides to go on", state.playing)
      assertEquals("seconda", state.partId)
      player.stop()
      drain()
    }
  }

  /** The finger asks, the headphones go out, and only then the player hears both. */
  @Test fun whatWasAskedBeforeTheHeadphonesWentOutIsNoLongerWanted() {
    val asks = listOf<Pair<String, () -> Unit>>(
      "Riproduci" to { player.resume() }, "another word" to { player.play(note, "prima", 700) },
      "another recording" to { player.play(note, "altra") },
    )
    for ((what, ask) in asks) for (turn in listOf(ListeningRoute.Turn.LATER, ListeningRoute.Turn.NOW)) {
      route.turn = ListeningRoute.Turn.NOW
      val track = playing()
      val ear = phone
      ear.lent()
      drain()
      route.turn = turn
      ask()
      ear.lost()
      drain()
      if (track.seeks.isNotEmpty()) track.sought()
      tracks.last().takeIf { it !== track }?.ready(500)
      drain()
      route.listener?.returned()
      drain()
      assertFalse("$what, $turn", state.playing || state.wanted || state.waiting)
      assertEquals("$what, $turn", 1, track.starts + if (tracks.last() === track) 0 else tracks.last().starts)
      assertNull(route.listener)
      route.turn = ListeningRoute.Turn.NOW
      player.resume()
      drain()
      assertTrue("$what, $turn: asked again, from the speaker", state.playing)
      player.stop()
      drain()
    }
  }

  @Test fun theEndIsRememberedInWhateverOrderItComes() {
    // The call first, then the end of the file; and the same with a finger instead of the call.
    for (call in listOf(true, false)) {
      val track = playing()
      track.positionMs = 1000
      if (call) phone.lent() else player.pause()
      drain()
      track.listener.completed()
      if (call) phone.returned() else player.resume()
      drain()
      assertEquals("seconda", state.partId)
      tracks.last().ready(1000)
      assertTrue(state.playing)
      assertEquals(1, track.starts)
      player.stop()
      drain()
    }
  }

  private fun cutInTwo() = note.copy(recordings = listOf(note.recordings.first().let { voice ->
    voice.copy(parts = voice.parts.map { it.copy(trimEndMs = 800) })
  }))

  @Test fun aCutPartWhichEndsUnderACallIsNotPlayedAgain() {
    for (button in listOf(true, false)) {
      player.play(cutInTwo(), "prima")
      drain()
      val track = tracks.last().also { it.ready(1000) }
      track.positionMs = 800
      phone.lent()
      drain()
      if (button) player.resume() else phone.returned()
      drain()
      assertEquals("seconda", state.partId)
      assertTrue(track.seeks.isEmpty())
      player.stop()
      drain()
    }
  }

  @Test fun theEndOfACutClosesItsDecoderAndGoesOn() {
    player.play(cutInTwo(), "prima")
    drain()
    tracks.last().ready(1000)
    tracks.last().positionMs = 800
    clock.advanceTimeBy(1_000)
    drain()
    assertEquals("seconda", state.partId)
    tracks.last().ready(1000)
    tracks.last().positionMs = 800
    clock.advanceTimeBy(1_000)
    drain()
    assertFalse(state.playing || state.wanted || state.failed)
    player.resume()
    drain()
    tracks.last().ready(1000)
    assertTrue("the player is still alive", state.playing)
  }

  @Test fun tenSecondsOnCloseToTheEndOfACutGoToTheNextPart() {
    fun cut(part: String) = tracks.size.let { before ->
      player.play(cutInTwo(), part)
      drain()
      assertEquals(before + 1, tracks.size)
      tracks.last().also { it.ready(1000) }
    }
    // While it plays, and from a pause.
    for (paused in listOf(false, true)) {
      cut("prima")
      if (paused) player.pause()
      player.seek(800)
      drain()
      tracks.last().sought()
      drain()
      if (paused) { assertEquals("prima", state.partId); player.resume(); drain() }
      assertEquals("seconda", state.partId)
      player.stop()
      drain()
    }
    val last = cut("seconda")
    player.seek(800)
    drain()
    last.sought()
    drain()
    assertFalse("the lesson is over", state.playing || state.wanted)
    assertEquals(800L, state.positionMs)
    assertEquals(listOf(800L), last.seeks)
    player.resume()
    drain()
    tracks.last().ready(1000)
    assertTrue("and is heard again only by who asks", state.playing)
    assertEquals(0L, state.positionMs)
  }

  @Test fun playAskedWhileTheEndIsLookedForIsNotForgotten() {
    player.play(cutInTwo(), "seconda")
    drain()
    val last = tracks.single().also { it.ready(1000) }
    player.pause()
    player.seek(800)
    drain()
    player.resume()
    drain()
    last.sought()
    drain()
    assertEquals(listOf(800L, 0L), last.seeks)
    last.sought()
    drain()
    assertTrue(state.playing)
    assertEquals(0L, state.positionMs)
    // Changed idea in the meantime: it stays at the end.
    player.pause()
    player.seek(800)
    player.resume()
    player.pause()
    drain()
    last.sought()
    drain()
    assertFalse(state.playing || state.wanted)
    assertEquals(800L, state.positionMs)
  }

  /** With the turn given back and asked again, the news of the headphones would find nobody in between. */
  @Test fun anotherRecordingKeepsTheSameEar() {
    playing()
    val (asked, released) = route.asked to route.released
    player.play(note, "altra")
    drain()
    tracks.last().ready(500)
    assertTrue(state.playing)
    assertEquals("the sound was already ours", asked, route.asked)
    phone.lent()
    drain()
    route.turn = ListeningRoute.Turn.LATER
    player.play(note, "prima")
    drain()
    tracks.last().ready(1000)
    assertTrue(state.waiting)
    assertEquals("in a call it is asked again", asked + 1, route.asked)
    assertEquals("and never given back in between", released, route.released)
    phone.returned()
    drain()
    assertTrue(state.playing)
    phone.lost()
    drain()
    assertFalse(state.playing)
    assertEquals(released + 1, route.released)
  }

  /** The phone can say no even to who was already waiting. It is a failure of this voice, not of the player. */
  @Test fun aRefusalDuringTheCallLeavesThePlayerAlive() {
    for (ask in listOf<() -> Unit>({ player.resume() }, { player.play(note, "prima", 700) })) {
      route.turn = ListeningRoute.Turn.NOW
      playing()
      phone.lent()
      drain()
      route.turn = ListeningRoute.Turn.NEVER
      ask()
      drain()
      assertTrue(state.failed)
      assertFalse(state.wanted || state.waiting)
      assertNull(route.listener)
      route.turn = ListeningRoute.Turn.NOW
      playing()
      assertTrue(state.playing)
      player.stop()
      drain()
    }
  }

  @Test fun theEndOfBeforeDoesNotCountAfterASeek() {
    val track = playing()
    player.seek(300)
    drain()
    track.listener.completed()
    track.sought()
    drain()
    assertEquals("prima", state.partId)
    assertTrue(state.playing)
    assertEquals(1, tracks.size)
  }

  @Test fun aCallIsKnownWhileTheLessonIsStillBeingCopied() {
    route.turn = ListeningRoute.Turn.LATER
    player.play(note, "prima")
    beforeCopy()
    assertTrue(state.wanted && state.waiting)
    assertFalse("the phone may sleep", state.going)
    phone.returned()
    clock.runCurrent()
    assertTrue(state.going)
    drain()
    tracks.single().ready(1000)
    assertTrue(state.playing)
    phone.lent()
    drain()
    player.play(note, "prima", 400)
    drain()
    assertTrue("and while it looks for another word", state.loading && state.waiting)
    assertFalse(state.going)
  }

  @Test fun aCoveredNoteIsNotHeardWhoeverAsks() {
    player.permit = { false }
    player.play(note, "prima")
    player.playLinked(note, AudioAnchor("prima", 100), 2)
    drain()
    assertEquals(Playback(), state)
    player.permit = { true }
    playing()
    player.pause()
    drain()
    player.permit = { false }
    player.resume()
    drain()
    assertFalse(state.playing || state.wanted)
  }

  @Test fun aCallBetweenTwoPartsIsWaitedForByTheNextOne() {
    val track = playing()
    val ear = phone
    track.positionMs = 1000
    track.listener.completed()
    ear.lent()
    drain()
    tracks.last().ready(1000)
    drain()
    assertEquals("seconda", state.partId)
    assertTrue(state.waiting)
    assertEquals(0, tracks.last().starts)
    ear.returned()
    drain()
    assertTrue(state.playing)
    assertEquals(1, tracks.last().starts)
  }

  /** The screen can go off while a long lesson is still being copied: the wish is known before the voice. */
  @Test fun theWishToHearIsKnownBeforeTheVoiceStarts() {
    player.play(note, "prima")
    beforeCopy()
    assertTrue(state.wanted && state.going)
    player.pause()
    clock.runCurrent()
    assertTrue(state.loading)
    assertFalse("nothing is about to sound", state.wanted || state.going)
    player.resume()
    clock.runCurrent()
    assertTrue(state.going)
    phone.lent()
    clock.runCurrent()
    assertTrue(state.wanted && state.waiting)
    assertFalse(state.going)
    phone.returned()
    drain()
    tracks.single().ready(1000)
    assertTrue(state.playing && state.wanted)
    player.pause()
    drain()
    player.seek(300)
    drain()
    assertTrue(state.loading)
    assertFalse("a seek while paused", state.wanted || state.going)
    tracks.single().sought()
    player.play(note, "altra")
    drain()
    tracks.last().ready(500)
    tracks.last().listener.completed()
    drain()
    assertFalse("the lesson is over", state.wanted)
  }

  @Test fun resumeNeverPauses() {
    val track = playing()
    player.resume()
    drain()
    assertTrue(state.playing)
    assertEquals(1, track.starts)
    player.pause()
    player.resume()
    drain()
    assertTrue(state.playing)
    assertEquals(2, track.starts)
  }

  // ---------- Lotto CS ----------

  /** Somebody speaks for two seconds, is silent for twenty, and speaks again. */
  private fun withSilence(): NotebookDocument {
    val voice = note.recordings.first()
    val part = voice.parts.first().copy(durationMs = 60_000)
    val anchors = listOf(AudioAnchor(part.id, 0, 2_000), AudioAnchor(part.id, 22_000, 60_000)).mapIndexed { i, it -> TextAnchor(i, i + 1, it) }
    val version = dev.pampa.pampanotes.core.quaderno.model.RecordingVersion("v", "ab", "m", anchors)
    return note.copy(recordings = listOf(voice.copy(parts = listOf(part, voice.parts[1]), versions = listOf(version), currentVersion = "v")))
  }

  private fun FakeTrack.tick(at: Long) { positionMs = at; clock.advanceTimeBy(151); clock.runCurrent() }

  @Test fun aLongSilenceIsPassedOverAndSaid() {
    player.passSilences = true
    player.play(withSilence(), "prima")
    drain()
    val track = tracks.single()
    track.ready(60_000)
    assertTrue(state.silences)
    track.tick(2_500)
    assertTrue("a second of it is heard", track.seeks.isEmpty())
    track.tick(3_100)
    assertEquals(listOf(21_000L), track.seeks)
    assertEquals(17_900L, state.skippedMs)
    track.sought()
    assertTrue(state.playing)
    track.tick(21_200)
    assertTrue(state.skippedMs > 0)
    track.tick(24_100)
    assertEquals(0L, state.skippedMs)
    // Whoever goes there wants to hear it.
    player.seek(10_000)
    drain()
    track.sought()
    track.tick(10_200)
    assertEquals(listOf(21_000L, 10_000L), track.seeks)
    track.tick(23_000)
    player.passSilences = false
    player.play(withSilence(), "prima")
    drain()
    track.sought()
    track.tick(3_100)
    assertEquals("it is a choice", 3_100L, state.positionMs)
  }

  @Test fun fromTheBeginningTheSilencesArePassedOverAgain() {
    player.passSilences = true
    val voice = note.recordings.first()
    val part = voice.parts.first().copy(durationMs = 60_000, trimEndMs = 50_000)
    val anchors = listOf(TextAnchor(0, 1, AudioAnchor(part.id, 20_000, 50_000)))
    val version = dev.pampa.pampanotes.core.quaderno.model.RecordingVersion("v", "a", "m", anchors)
    val cut = note.copy(recordings = listOf(voice.copy(parts = listOf(part), versions = listOf(version), currentVersion = "v")))
    player.play(cut, "prima", 5_000)
    drain()
    val track = tracks.single()
    track.ready(60_000)
    track.sought()
    track.tick(5_150)
    assertEquals("this silence was chosen", listOf(5_000L), track.seeks)
    player.play(cut, "prima")
    drain()
    track.sought()
    track.tick(1_150)
    assertEquals("the beginning was not", 19_000L, track.seeks.last())
    track.sought()
    // Paused at the end of the cut, and then heard again.
    player.pause()
    player.seek(50_000)
    drain()
    track.sought()
    player.resume()
    drain()
    track.sought()
    track.tick(1_150)
    assertEquals(19_000L, track.seeks.last())
    // Paused while the voice after the silence is being looked for.
    player.pause()
    drain()
    track.sought()
    assertEquals(0L, state.skippedMs)
    assertFalse(state.playing)
  }

  @Test fun theLastPartHasNoEndToWaitFor() {
    player.play(withSilence(), "prima")
    drain()
    assertTrue(state.followed)
    player.restAfter(0)
    drain()
    assertEquals(Rest.AfterThisPart, state.rest)
    player.play(withSilence(), withSilence().recordings.first().parts[1].id)
    drain()
    assertFalse(state.followed)
    assertEquals(Rest.Never, state.rest)
    player.restAfter(0)
    drain()
    assertEquals(Rest.Never, state.rest)
  }

  @Test fun theLeadBeforeAWordIsNotASilenceToPass() {
    player.passSilences = true
    val note = withSilence()
    // A mark in the silence, listened to from two seconds before.
    player.playLinked(note, AudioAnchor("prima", 12_000), 2)
    drain()
    val track = tracks.single()
    track.ready(60_000)
    track.sought()
    assertEquals(listOf(10_000L), track.seeks)
    track.tick(10_500)
    track.tick(12_100)
    assertEquals("what was chosen is heard", listOf(10_000L), track.seeks)
    // Paused while it is said that a silence was passed over: it is not said for ever.
    player.play(note, "prima")
    drain()
    track.sought()
    track.tick(500)
    track.tick(3_100)
    track.sought()
    assertTrue(state.skippedMs > 0)
    player.pause()
    drain()
    assertEquals(0L, state.skippedMs)
    // Who tries a cut listens to what is there.
    assertFalse(state.preview)
    player.play(note, "prima", preview = true)
    drain()
    track.sought()
    val before = track.seeks.size
    track.tick(3_100)
    assertEquals(before, track.seeks.size)
    // Whoever hears of it later still knows that it was only a try.
    assertTrue(state.preview)
    // «At the end of this part» was said of this one.
    player.restAfter(0)
    player.play(note, "seconda")
    drain()
    assertFalse(state.preview)
    assertEquals(Rest.Never, state.rest)
  }

  /** A cut which was tried to its end is still a try for whoever asks to hear it again from the headphones. */
  @Test fun aTryWhichIsOverIsStillATry() {
    player.play(note, "seconda", preview = true)
    drain()
    tracks.last().ready(1000)
    assertEquals(note.info.id, player.state.value.noteId)
    tracks.last().listener.completed()
    drain()
    assertTrue(state.preview)
    player.resume()
    drain()
    assertTrue(state.preview)
    tracks.last().ready(1000)
    tracks.last().listener.completed()
    drain()
    player.seek(200)
    drain()
    assertTrue(state.preview)
    player.play(note, "seconda")
    drain()
    assertFalse(state.preview)
  }

  @Test fun theVoiceStopsByItself() {
    player.play(note, "prima")
    drain()
    val track = tracks.single()
    track.ready(1000)
    player.restAfter(15)
    drain()
    assertEquals(15, (state.rest as Rest.Later).minutes)
    player.restAfter(30)
    drain()
    clock.advanceTimeBy(16 * 60_000L)
    assertTrue("the last choice counts", state.playing)
    clock.advanceTimeBy(15 * 60_000L)
    drain()
    assertFalse(state.playing)
    assertEquals(Rest.Never, state.rest)
    assertEquals(0, track.releases)
    player.resume()
    drain()
    assertTrue("and can go on", state.playing)
    player.restAfter(15)
    player.restAfter(null)
    drain()
    clock.advanceTimeBy(20 * 60_000L)
    assertTrue(state.playing)
  }

  @Test fun theVoiceStopsAtTheEndOfAPart() {
    player.play(note, "prima")
    drain()
    tracks.single().ready(1000)
    player.restAfter(0)
    drain()
    tracks.single().listener.completed()
    drain()
    assertEquals("the next one is ready", "seconda", state.partId)
    tracks.last().ready(1000)
    drain()
    assertFalse(state.playing || state.wanted)
    assertEquals(Rest.Never, state.rest)
    assertNull("the sound is given back", route.listener)
    player.resume()
    drain()
    assertTrue(state.playing)
    tracks.last().listener.completed()
    drain()
  }

  private class FakeTrack : LocalTrack {
    lateinit var listener: LocalTrack.Listener
    lateinit var content: String
    // MediaPlayer throws once it is released, and the error would end the player with it.
    override var positionMs = 0L
      get() { check(releases == 0) { "A closed decoder" }; return field }
    override var durationMs = -1L
    var failStart = false
    var starts = 0
    var pauses = 0
    var releases = 0
    val seeks = mutableListOf<Long>()
    val speedWrites = mutableListOf<Float>()
    var acceptSpeed: (Float) -> Float = { it }
    var reportedSpeed = 1f
    var canReadSpeed = true
    override var speed: Float
      get() {
        check(canReadSpeed)
        return reportedSpeed
      }
      set(value) {
        assertTrue("A positive speed can start a paused MediaPlayer", starts > pauses && releases == 0)
        speedWrites += value
        reportedSpeed = acceptSpeed(value)
      }

    override fun prepare(fd: FileDescriptor, listener: LocalTrack.Listener) {
      this.listener = listener
      content = FileInputStream(fd).use { it.readBytes().decodeToString() }
    }

    fun ready(duration: Long) {
      durationMs = duration
      listener.prepared()
    }
    fun sought() {
      positionMs = seeks.last()
      listener.sought()
    }

    override fun seek(positionMs: Long) { seeks += positionMs }
    override fun start() {
      check(!failStart)
      starts++
    }
    override fun pause() { pauses++ }
    override fun close() { releases++ }
  }
}
