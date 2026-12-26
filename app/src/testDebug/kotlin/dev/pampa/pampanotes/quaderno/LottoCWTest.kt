package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import dev.pampa.pampanotes.quaderno.playback.ListeningPlaces
import dev.pampa.pampanotes.quaderno.playback.Playback
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Lotto CW · What was left in the middle goes on from there. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "it-w1280dp-h800dp-land-mdpi")
class LottoCWTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val directory = File(app.filesDir, "quaderno")
  private val preferences = app.getSharedPreferences("quaderno.reading", Context.MODE_PRIVATE)
  private lateinit var model: QuadernoViewModel
  private val sound by lazy { File(app.cacheDir, "voce.m4a").apply { writeText("voce") } }
  private fun parts() = listOf("p1", "p2").map { RecordingPart(it, Asset(NotebookArchive.sha256(sound), sound.length(), "audio/mp4"), 600_000) }
  private fun lesson(id: String = "a", words: String = "", locked: Boolean = false) = NotebookDocument(NoteInfo(id, "Ottica", locked = locked),
    pages = listOf(NotePage(text = PageText(words))), recordings = listOf(Recording("r-$id", "Lezione", parts().map { it.copy(id = "${it.id}-$id") })))

  @Before fun begin() = clean()
  @After fun clean() {
    directory.deleteRecursively()
    preferences.edit().clear().commit()
    runBlocking { app.libraryPreferences.updateData { LibraryPreferences() } }
  }

  private fun ready() { rule.waitUntil(60_000L) { ShadowLooper.idleMainLooper(); !model.busy }; rule.waitForIdle() }
  private fun start() {
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    rule.setContent { QuadernoApp(model) }
    ready()
  }
  private fun playing(part: String, at: Long, playing: Boolean = true) = Playback(part, at, 600_000, playing = playing, wanted = playing, trimEndMs = 600_000)

  @Test fun aVoiceIsRememberedInTheMiddleAndForgottenAtTheEnd() {
    var clock = 1_000L
    val note = lesson()
    val voice = note.recordings.single()
    val places = ListeningPlaces(preferences) { clock }
    places.follow(note, playing("p1-a", 8_000))
    assertNull("it has just begun", places.of(note, voice))
    places.follow(note, playing("p2-a", 60_000))
    assertEquals(listOf(60_000L, 660_000L), places.of(note, voice)!!.run { listOf(positionMs, heardMs) })
    // A moment later, and then paused: another app of this device reads exactly where.
    places.follow(note, playing("p2-a", 63_000))
    assertEquals(60_000L, ListeningPlaces(preferences).of(note, voice)!!.positionMs)
    places.follow(note, playing("p2-a", 63_500, playing = false))
    assertEquals(63_500L, ListeningPlaces(preferences).of(note, voice)!!.positionMs)
    // Cut away since, or gone with its part: there is nothing to go back to.
    assertNull(places.of(note, voice.copy(parts = voice.parts.map { it.copy(trimEndMs = 30_000) })))
    assertNull(places.of(note, voice.copy(parts = voice.parts.take(1))))
    assertNull("its file is not here", places.of(note.copy(missingMedia = voice.parts.mapTo(hashSetOf()) { it.asset.sha256 }), voice))
    val other = lesson("b")
    clock = 2_000
    places.follow(other, playing("p1-b", 100_000))
    assertEquals(listOf("r-b", "r-a"), places.newest().map { it.recordingId })
    places.follow(note, playing("p2-a", 590_000))
    assertEquals("it is over", listOf("r-b"), places.newest().map { it.recordingId })
    // Protected: until the app ends, and never on the disk.
    places.protect(setOf("b"), emptySet())
    assertNotNull(places.of(other, other.recordings.single()))
    assertTrue(ListeningPlaces(preferences).newest().isEmpty())
    preferences.edit().putString("listening", "[[1,2").commit()
    assertTrue(ListeningPlaces(preferences).newest().isEmpty())
  }

  @Test fun theLibraryOffersToGoOn() {
    val note = NotebookStore(directory).save(lesson(words = "Appunti"), mapOf(NotebookArchive.sha256(sound) to sound))
    ListeningPlaces(preferences).follow(note, playing("p2-a", 60_000))
    start()
    rule.onAllNodesWithText(app.getString(R.string.qnav_all)).onFirst().performClick()
    ready()
    rule.onNodeWithTag("qlib:resume").assertExists()
    rule.onNodeWithText(app.getString(R.string.qlottocw_resume_listening, "11:00")).assertExists()
    rule.onNodeWithTag("qlib:resume").performClick()
    ready()
    assertEquals("a", model.session?.noteId)
    assertFalse("the voice goes on by itself", model.voiceEdits.visible)
    rule.waitUntil(10_000L) { ShadowLooper.idleMainLooper(); model.player.state.value.partId == "p2-a" }
    // The recording was thrown away: there is nothing to go back to, and it is not offered.
    rule.runOnUiThread { model.player.stop(); model.session!!.removeRecording("r-a") }
    ready()
    rule.runOnUiThread { model.close() }
    ready()
    assertTrue(model.listeningPlaces.newest().isEmpty())
    rule.onNodeWithTag("qlib:resume").assertDoesNotExist()
  }

  /** While something is still being recorded in it, nothing is heard. */
  @Test fun aNoteWithAVoiceWhichIsNotOverDoesNotSpeak() {
    val note = NotebookStore(directory).save(lesson(), mapOf(NotebookArchive.sha256(sound) to sound))
    ListeningPlaces(preferences).follow(note, playing("p2-a", 60_000))
    start()
    model.store.save(note.copy(draft = CaptureDraft(title = "In corso")), emptyMap())
    rule.runOnUiThread { model.resumeListening(model.listeningPlaces.newest().single()) }
    ready()
    assertEquals("a", model.session?.noteId)
    assertNull(model.player.state.value.partId)
    assertFalse(model.voiceEdits.visible)
  }

  @Test fun whatIsHeardInAProtectedNoteIsNotWritten() {
    val places = ListeningPlaces(preferences)
    for (i in 1..64) places.follow(lesson("u$i"), playing("p1-u$i", 60_000))
    val before = preferences.getString("listening", null)
    val secret = lesson("sec", locked = true)
    for (at in listOf(60_000L, 75_000, 76_000)) places.follow(secret, playing("p1-sec", at, playing = at < 76_000))
    assertEquals(before, preferences.getString("listening", null))
    assertEquals(64, places.newest().size)
    assertEquals(76_000L, places.of(secret, secret.recordings.single())!!.positionMs)
    places.follow(secret, Playback())
    assertEquals(before, preferences.getString("listening", null))
    // When it is not protected any more it is one of the others.
    places.protect(emptySet(), setOf("sec"))
    assertEquals("sec", ListeningPlaces(preferences).newest().first().noteId)
  }

  /** Protected on the disk by somebody else, and opened here before the library knows it. */
  @Test fun aNoteWhichIsFoundProtectedLeavesNothingOnTheDisk() {
    val places = ListeningPlaces(preferences)
    val note = lesson()
    places.follow(note, playing("p1-a", 60_000))
    val locked = note.copy(info = note.info.copy(locked = true))
    places.settle(locked)
    assertNull(preferences.getString("listening", null)?.takeIf { "r-a" in it })
    places.follow(locked, playing("p1-a", 90_000))
    assertEquals(90_000L, places.of(locked, locked.recordings.single())!!.positionMs)
    assertNull(preferences.getString("listening", null)?.takeIf { "r-a" in it })
  }

  /** Whoever shows them hears of it now and then while the voice goes, and always when it stops. */
  @Test fun whoShowsThePlaceIsTold() {
    val places = ListeningPlaces(preferences)
    for (note in listOf(lesson("a"), lesson("b", locked = true))) {
      val id = note.info.id
      fun told(at: Long, playing: Boolean = true): Boolean = places.version.let { before -> places.follow(note, playing("p1-$id", at, playing)); places.version != before }
      assertTrue(told(60_000))
      assertFalse(told(65_000))
      assertTrue(told(70_000))
      assertTrue(told(71_000, playing = false))
      assertFalse(told(71_000, playing = false))
      assertFalse(told(73_000))
      val before = places.version
      places.follow(note, Playback())
      assertNotEquals(before, places.version)
    }
    // The same point of another one is now the last which was heard.
    places.follow(lesson("c"), playing("p1-c", 60_000, playing = false))
    places.follow(lesson("a"), playing("p1-a", 73_000, playing = false))
    assertEquals("r-a", ListeningPlaces(preferences).newest().first().recordingId)
  }

  @Test fun theLastSecondsAreNotLost() {
    val note = lesson()
    val places = ListeningPlaces(preferences)
    places.follow(note, playing("p1-a", 60_000))
    places.follow(note, playing("p1-a", 69_000))
    assertEquals(60_000L, ListeningPlaces(preferences).newest().single().positionMs)
    places.follow(note, Playback())
    assertEquals(69_000L, ListeningPlaces(preferences).newest().single().positionMs)
  }

  /** A recording is moved, and what the player says a moment later is still of the note of before. */
  @Test fun aRecordingWhichIsMovedGoesOnFromThere() {
    val store = NotebookStore(directory)
    val a = store.save(lesson("a", words = "Qui"), mapOf(NotebookArchive.sha256(sound) to sound))
    store.save(NotebookDocument(NoteInfo("b", "Altra"), pages = listOf(NotePage(text = PageText("Là")))), emptyMap())
    ListeningPlaces(preferences).follow(a, playing("p2-a", 60_000))
    start()
    rule.runOnUiThread { model.open("a") }
    ready()
    model.listeningPlaces.follow(lesson("z").copy(recordings = a.recordings), playing("p2-a", 90_000).copy(noteId = "a"))
    rule.runOnUiThread { model.moveRecording("r-a", "b") }
    ready()
    rule.runOnUiThread { model.close() }
    ready()
    val b = store.load("b")
    val place = model.listeningPlaces.newest().single()
    assertEquals(listOf("b", b.recordings.single().id, 60_000L), place.run { listOf(noteId, recordingId, positionMs) })
    assertNotNull(model.listeningPlaces.of(b, b.recordings.single()))
  }

  /** What was changed here was thrown away: on the disk the recording is whole. */
  @Test fun aConflictDoesNotForgetAVoiceWhichIsStillThere() {
    val store = NotebookStore(directory)
    val a = store.save(lesson("a", words = "Qui"), mapOf(NotebookArchive.sha256(sound) to sound))
    ListeningPlaces(preferences).follow(a, playing("p1-a", 300_000))
    start()
    rule.runOnUiThread { model.open("a") }
    ready()
    store.save(a.copy(pages = listOf(NotePage(text = PageText("Dal disco")))), emptyMap())
    rule.runOnUiThread { model.session!!.removeRecording("r-a") }
    rule.waitUntil(20_000L) { ShadowLooper.idleMainLooper(); model.session?.state?.value?.save == SaveState.CONFLICT }
    rule.runOnUiThread { model.resolveConflictUseDisk() }
    ready()
    val now = model.session!!.state.value.document
    assertNotNull(model.listeningPlaces.of(now, now.recordings.single()))
  }

  @Test fun aNoteWhichCannotBeReadTodayIsNotForgotten() {
    val store = NotebookStore(directory)
    val a = store.save(lesson("a"), mapOf(NotebookArchive.sha256(sound) to sound))
    ListeningPlaces(preferences).follow(a, playing("p1-a", 300_000))
    File(directory, "a.pn").writeText("illeggibile")
    start()
    assertEquals(1, ListeningPlaces(preferences).newest().size)
  }

  @Test fun aLessonWhichIsOverIsNotOffered() {
    val note = lesson()
    val voice = note.recordings.single()
    val places = ListeningPlaces(preferences)
    // The file is shorter than what it says.
    val single = note.copy(recordings = listOf(voice.copy(parts = voice.parts.take(1))))
    places.follow(single, Playback("p1-a", 300_000, 580_000, playing = true, wanted = true, trimEndMs = 580_000))
    places.follow(single, Playback("p1-a", 580_000, 580_000, trimEndMs = 580_000))
    assertTrue(places.newest().isEmpty())
    // The part which comes after is not here.
    places.follow(note, playing("p1-a", 300_000))
    places.follow(note, Playback("p1-a", 600_000, 600_000, trimEndMs = 600_000))
    assertTrue(places.newest().isEmpty())
    // It is, and the first one has just ended.
    places.follow(note, playing("p1-a", 300_000).copy(followed = true))
    places.follow(note, playing("p1-a", 600_000).copy(followed = true))
    assertEquals(300_000L, places.newest().single().positionMs)
  }

  @Test fun aNoteWhichIsLeftSaysWhatIsStillThere() {
    val note = lesson()
    val voice = note.recordings.single()
    val places = ListeningPlaces(preferences)
    places.follow(note, playing("p2-a", 60_000))
    // Five seconds from the end now.
    assertNull(places.of(note, voice.copy(parts = listOf(voice.parts[0], voice.parts[1].copy(trimEndMs = 65_000)))))
    places.settle(note.copy(recordings = listOf(voice.copy(parts = listOf(voice.parts[0].copy(trimEndMs = 300_000), voice.parts[1])))))
    assertEquals(360_000L, ListeningPlaces(preferences).newest().single().heardMs)
    // In another note it has another name, and so have its parts.
    val there = lesson("b").let { it.copy(recordings = listOf(Recording("altra", "Altra", emptyList()), voice.copy(id = "nuova", parts = voice.parts.map { part -> part.copy(id = "n-${part.id}") }))) }
    places.moved(voice, there, "nuova")
    assertEquals(listOf("b", "nuova", "n-p2-a"), ListeningPlaces(preferences).newest().single().run { listOf(noteId, recordingId, partId) })
    assertNotNull(places.of(there, there.recordings.last()))
    // Its file is away: it is not offered, and it is not forgotten.
    places.settle(there.copy(missingMedia = setOf(voice.parts[0].asset.sha256)))
    assertTrue(ListeningPlaces(preferences).newest().single().away)
    places.settle(there)
    assertFalse(ListeningPlaces(preferences).newest().single().away)
    places.settle(note.copy(recordings = emptyList()))
    assertEquals("it is of another note", 1, places.newest().size)
    places.keepOnly(setOf("a"))
    assertTrue(ListeningPlaces(preferences).newest().isEmpty())
  }

  @Test fun aDamagedPreferenceIsOnlyForgotten() {
    for (row in listOf("""["a","r","p",60000,60000]""", """[null,"r","p",60000,60000,1]""", """["a","r","p","x",60000,1]""", """["a","r","p",-5,60000,1]""", """["a","r","p",60000,0,1]""",
      """["a","r","p",60000,60000,9223372036854775807]""", """["a","r","p",60000,60000,1,true,2]""", """{"a":1}""")) {
      preferences.edit().putString("listening", "[$row]").commit()
      assertTrue(row, ListeningPlaces(preferences).newest().isEmpty())
    }
    preferences.edit().putString("listening", """[["a","r","p",60000,60000,5000000000]]""").commit()
    // The clock of a tablet which was off for months goes back for a moment.
    assertEquals(1, ListeningPlaces(preferences) { 1_000L }.newest().size)
  }

  @Test fun aNoteWhichIsOnlyAVoiceOpensOnIt() {
    val store = NotebookStore(directory)
    val files = mapOf(NotebookArchive.sha256(sound) to sound)
    val only = store.save(lesson("a"), files)
    store.save(lesson("b", "Con appunti"), files)
    ListeningPlaces(preferences).follow(only, playing("p1-a", 90_000))
    start()
    rule.runOnUiThread { model.open("b") }
    ready()
    assertFalse(model.voiceEdits.visible)
    rule.runOnUiThread { model.close() }
    ready()
    rule.runOnUiThread { model.open("a") }
    ready()
    assertTrue(model.voiceEdits.visible)
    rule.onNodeWithTag("qvoice:resume").assertExists()
    rule.onNodeWithText(app.getString(R.string.qlottocw_resume_from, "01:30")).assertExists()
  }

  @Test fun theWordsChosenInAnotherAppAreReceived() {
    val chosen = readShared(Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain").putExtra(Intent.EXTRA_PROCESS_TEXT, "La luce va dritta").putExtra(Intent.EXTRA_TEXT, "altro"))
    assertEquals("La luce va dritta", chosen.text.toString())
    assertTrue(chosen.uris.isEmpty())
  }

  @Test fun whoeverBeginsHereFindsTheWayFromTheOldApp() {
    start()
    rule.onNodeWithTag("qlib:old-library").assertExists().assertHasClickAction()
  }
}
