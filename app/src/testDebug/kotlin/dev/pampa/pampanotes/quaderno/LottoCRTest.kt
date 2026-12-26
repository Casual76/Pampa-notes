package dev.pampa.pampanotes.quaderno

import android.app.Application
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.ai.keys.SecretCipher
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.BatchAction
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.transcription.ComputerState
import dev.pampa.pampanotes.core.quaderno.transcription.Hearing
import dev.pampa.pampanotes.core.quaderno.transcription.HearingStage
import dev.pampa.pampanotes.core.transcription.TranscriptionError
import dev.pampa.pampanotes.quaderno.computer.ComputerLink
import dev.pampa.pampanotes.quaderno.computer.ComputerWorkService
import java.io.DataInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Lotto CR · The recordings become words on the computer at home: how it is linked, and how the words reach the note. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1280dp-h800dp-land-mdpi")
class LottoCRTest {
  @get:Rule val rule = createComposeRule()
  @get:Rule val folder = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val directory = File(app.filesDir, "quaderno")
  private val store by lazy { NotebookStore(directory) }
  private lateinit var model: QuadernoViewModel
  private val authenticator = NoteAuthenticator { _, _ -> NoteAuthOutcome.SUCCESS }
  private val computer = Computer()

  /** The key of the device is not here: what matters is that the code is not written as it is. */
  private object Closed : SecretCipher {
    override fun encrypt(plain: String) = "chiuso:" + plain.reversed()
    override fun decrypt(blob: String) = blob.removePrefix("chiuso:").reversed()
  }

  /** A companion which always hears the same words. */
  private class Computer {
    private val socket = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
    val address = "http://127.0.0.1:${socket.localPort}"
    val heard = AtomicInteger()
    @Volatile var code = "segreto"

    init {
      thread(isDaemon = true) { while (!socket.isClosed) { val client = runCatching { socket.accept() }.getOrNull() ?: break; thread(isDaemon = true) { runCatching { client.use(::serve) } } } }
    }

    private fun serve(client: Socket) {
      val input = DataInputStream(client.getInputStream().buffered())
      fun line() = buildString { while (true) { val c = input.read(); if (c < 0 || c == '\n'.code) break; if (c != '\r'.code) append(c.toChar()) } }
      val (method, path) = line().split(' ')
      val headers = generateSequence { line().ifEmpty { null } }.associate { it.substringBefore(':').lowercase() to it.substringAfter(": ") }
      input.readFully(ByteArray(headers["content-length"]?.toInt() ?: 0))
      val (status, body) = when {
        path == "/health" -> 200 to """{"features":["server_chunks","diarize"]}"""
        headers["authorization"] != "Bearer $code" -> 401 to "{}"
        path == "/v1/models" -> 200 to """{"data":[{"id":"cohere"}]}"""
        method == "POST" -> { heard.incrementAndGet(); 200 to """{"text":"La luce.","duration":1.0,"segments":[{"start":0.0,"end":0.9,"text":"La luce."}]}""" }
        else -> 200 to """{"state":"transcribing","fraction":0.4}"""
      }
      client.getOutputStream().apply { write("HTTP/1.1 $status X\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray()); flush() }
    }

    fun close() = socket.close()
  }

  @Before fun fresh() = clean()
  @After fun clean() {
    directory.deleteRecursively()
    for (name in listOf("quaderno-transcriptions", "quaderno-heard")) File(app.noBackupFilesDir, name).deleteRecursively()
    for (name in listOf("quaderno.device", "quaderno.computer")) app.getSharedPreferences(name, Application.MODE_PRIVATE).edit().clear().commit()
  }

  private fun link(check: suspend (String, String) -> Set<String>? = { _, _ -> setOf("diarize") }) = ComputerLink(app, Closed, check)
  private fun text(id: Int, vararg values: Any) = app.getString(id, *values)
  private fun ready() {
    rule.waitUntil(60_000L) { ShadowLooper.idleMainLooper(); !model.busy }
    rule.mainClock.advanceTimeBy(800)
    rule.waitForIdle()
  }
  private fun launch(link: ComputerLink) {
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle(), computer = link) }
    ready()
  }

  private fun lesson(id: String) {
    val voice = File(folder.root, "$id.m4a").apply { writeText("lezione $id") }
    val audio = Asset(NotebookArchive.sha256(voice), voice.length(), "audio/mp4")
    store.save(NotebookDocument(info = NoteInfo(id = id, title = id), recordings = listOf(Recording(id = "voce-$id", parts = listOf(RecordingPart(asset = audio, durationMs = 1_000))))), mapOf(audio.sha256 to voice))
  }

  private fun words(id: String) = store.load(id).recordings.single().versions.singleOrNull()?.text

  private fun ask(vararg ids: String) {
    rule.runOnUiThread { model.reviewTranscription(ids.toList()) }
    ready()
    rule.runOnUiThread { model.confirmTranscription(checkNotNull(model.transcriptionReview), BatchAction.START) }
    ready()
  }

  private fun until(what: String, done: () -> Boolean) = try {
    rule.waitUntil(30_000L) { ShadowLooper.idleMainLooper(); done() }
  } catch (late: Throwable) { throw AssertionError("$what · ${model.computerWork.state.value} · ${model.message}", late) }

  @Test fun anAddressIsWhatOneTypes() {
    assertEquals("http://192.168.1.20:8765", ComputerLink.addressOf(" 192.168.1.20:8765/ "))
    assertEquals("https://casa.ts.net", ComputerLink.addressOf("https://casa.ts.net/v1"))
    assertEquals("http://casa:1", ComputerLink.addressOf("HTTP://Casa:1"))
    for (wrong in listOf("", "  ", "casa mia", "ftp://casa", "http://chi:segreto@casa", "casa?x=1", "casa:70000", "casa/altro/..")) assertNull(wrong, ComputerLink.addressOf(wrong))
  }

  /** Lotto DB · The key of the device is not ready for a moment, just after it has been unlocked: the code is asked for again, not forgotten until the app closes. */
  @Test fun aKeyWhichIsNotReadyIsAskedForAgain() = runBlocking {
    var ready = true
    val cipher = object : SecretCipher {
      override fun encrypt(plain: String) = Closed.encrypt(plain)
      override fun decrypt(blob: String) = if (ready) Closed.decrypt(blob) else error("Keystore")
    }
    assertEquals(ComputerLink.Answer.LINKED, ComputerLink(app, cipher) { _, _ -> emptySet() }.link("casa:1", "", "segreto"))
    val again = ComputerLink(app, cipher) { _, _ -> emptySet() }
    ready = false
    assertEquals("", again.computer()!!.code)
    ready = true
    assertEquals("segreto", again.computer()!!.code)
    ready = false
    assertEquals("read once, it is kept", "segreto", again.computer()!!.code)
  }

  @Test fun itIsKeptOnlyWhenItAnswersAndItsCodeIsClosed() = runBlocking {
    val asked = mutableListOf<Pair<String, String>>()
    val link = link { address, code ->
      asked += address to code
      if (code == "sbagliato") throw TranscriptionError.Unauthorized("no")
      if ("spento" in address) null else setOf("diarize")
    }
    assertEquals(ComputerLink.Answer.WRONG_ADDRESS, link.link("casa mia", "", "x"))
    assertEquals(ComputerLink.Answer.SILENT, link.link("spento:1", "", "x"))
    assertEquals(ComputerLink.Answer.REFUSED, link.link("casa:1", "", "sbagliato"))
    assertNull(link.linked)
    assertFalse(link.isLinked)
    // From school only the other address answers.
    assertEquals(ComputerLink.Answer.LINKED, link.link("spento:1", "lontano:1", "segreto"))
    assertEquals("http://spento:1" to "http://lontano:1", link.linked!!.let { it.address to it.outside })
    assertFalse(app.getSharedPreferences("quaderno.computer", Application.MODE_PRIVATE).all.values.any { "segreto" in it.toString() })
    link.chooseVoices(true)
    val again = link()
    assertEquals("segreto", again.computer()!!.code)
    assertTrue(again.computer()!!.voices && again.linked!!.tellsVoices)
    // The code of before is not asked for again, but another computer does not get it: not even as the address away from home.
    asked.clear()
    link.link("spento:1", "lontano:1", "")
    link.link("spento:1", "ostile:1", "")
    link.link("altrove:1", "", "")
    assertEquals(listOf("http://spento:1" to "segreto", "http://lontano:1" to "segreto", "http://spento:1" to "", "http://ostile:1" to "", "http://altrove:1" to ""), asked)
    // The new code takes the place of the old one at once.
    link.link("altrove:1", "", "nuovo")
    assertEquals("nuovo", link.computer()!!.code)
    assertFalse("nuovo" in link.computer().toString())
    val broken = ComputerLink(app, object : SecretCipher { override fun encrypt(plain: String) = error("no key"); override fun decrypt(blob: String): String? = null }) { _, _ -> emptySet() }
    assertEquals(ComputerLink.Answer.NOT_KEPT, broken.link("casa:1", "", "segreto"))
    link.unlink()
    assertNull(link.linked)
    assertNull(link().computer())
  }

  @Test fun theRecordingsOfANoteBecomeWordsWhetherItIsOpenOrNot() {
    lesson("a")
    lesson("b")
    val link = link()
    launch(link)
    assertFalse("without a computer nobody offers it", model.canTranscribe)
    runBlocking { link.link(computer.address, "", "segreto") }
    ready()
    assertTrue(model.canTranscribe)
    rule.runOnIdle { model.open("a", authenticator) }
    ready()
    ask("a")
    until("the open note") { model.session!!.state.value.document.recordings.single().versions.isNotEmpty() }
    until("saved") { words("a") == "La luce." }
    until("said") { model.passing?.text == text(R.string.qlottocr_arrived) }
    // It is not something which was done on the page.
    assertFalse(model.session!!.state.value.canUndo)
    rule.runOnIdle { model.close() }
    ready()
    ask("a", "b")
    until("the closed note") { words("b") == "La luce." }
    assertEquals("the first is not asked for again", 2, computer.heard.get())
    assertEquals("the library knows", "La luce.", words("a"))
    until("at rest") { model.computerWork.state.value == ComputerState.Idle }
  }

  /** Android closes the app when a service which it has let begin goes away before it says so, and a notice nobody can remove would stay. */
  @Test fun theServiceLastsAsLongAsTheWork() {
    val notices = org.robolectric.Shadows.shadowOf(app.getSystemService(android.app.NotificationManager::class.java))
    val shadow = org.robolectric.Shadows.shadowOf(app)
    fun working(fraction: Float) = ComputerState.Working(Hearing("n", "r", HearingStage.LISTENING, fraction))
    rule.runOnUiThread {
      // It has not begun yet, and it is already over: nobody stops it, and it ends by itself.
      ComputerWorkService.follow(app, working(.1f))
      ComputerWorkService.follow(app, working(.5f))
      assertEquals("no notice without it", 0, notices.size())
      ComputerWorkService.follow(app, ComputerState.Idle)
      assertNull(shadow.nextStoppedService)
      val service = org.robolectric.Robolectric.buildService(ComputerWorkService::class.java).create()
      service.get().onStartCommand(android.content.Intent(), 0, 1)
      assertTrue(org.robolectric.Shadows.shadowOf(service.get()).isStoppedBySelf)
      ComputerWorkService.follow(app, working(.1f))
      val second = org.robolectric.Robolectric.buildService(ComputerWorkService::class.java).create()
      second.get().onStartCommand(android.content.Intent(), 0, 2)
      assertFalse(org.robolectric.Shadows.shadowOf(second.get()).isStoppedBySelf)
      assertEquals(0x5150, org.robolectric.Shadows.shadowOf(second.get()).lastForegroundNotificationId)
      ComputerWorkService.follow(app, ComputerState.Idle)
      assertTrue(org.robolectric.Shadows.shadowOf(second.get()).isStoppedBySelf)
      second.destroy()
    }
  }

  @Test fun theComputerIsLinkedFromTheSettings() {
    lesson("a")
    launch(ComputerLink(app, Closed))
    rule.setContent { QuadernoApp(model) }
    ready()
    rule.runOnIdle { model.openSettings() }
    ready()
    rule.onNodeWithTag("qsettings:section:Playback").performClick()
    ready()
    rule.onNodeWithText(text(R.string.qlottocr_none)).assertExists()
    rule.onNodeWithTag("qsettings:computer").performClick()
    ready()
    rule.onNodeWithTag("qcomputer:link").assertIsNotEnabled()
    // The whole link, as it is copied from the companion.
    rule.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("qcomputer:home")) or (hasTestTag("qcomputer:home") and hasSetTextAction()))
      .performTextInput("pampanotes://endpoint?url=${computer.address}&token=altro")
    ready()
    rule.onNodeWithTag("qcomputer:link").performClick()
    until("refused") { rule.onAllNodesWithText(text(R.string.qlottocr_wrong_code)).fetchSemanticsNodes().isNotEmpty() }
    computer.code = "altro"
    rule.onNodeWithTag("qcomputer:link").performClick()
    until("linked") { model.computerLink.linked != null }
    ready()
    rule.onNodeWithTag("qcomputer:address").assertExists()
    rule.onNodeWithTag("qcomputer:voices").assertExists()
    rule.onNodeWithTag("qcomputer:unlink").performClick()
    ready()
    rule.onNodeWithTag("qcomputer:home").assertExists()
    assertNull(model.computerLink.linked)
  }
}
