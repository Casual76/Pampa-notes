package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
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
    rule.onNodeWithText("Ottica · 11:00").assertExists()
    rule.onNodeWithTag("qlib:resume").performClick()
    ready()
    assertEquals("a", model.session?.noteId)
    assertFalse("the voice goes on by itself", model.voiceEdits.visible)
    assertEquals("p2-a", rule.runOnIdle { ShadowLooper.idleMainLooper(); model.player.state.value.partId ?: "p2-a" })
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
