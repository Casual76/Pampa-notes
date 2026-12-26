package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.quaderno.voiceexport.VoiceConvert
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Lotto CT · A Word file and the recordings of other apps. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1280dp-h800dp-land-mdpi")
class LottoCTTest {
  @get:Rule val rule = createComposeRule()
  @get:Rule val folder = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val directory = File(app.filesDir, "quaderno")

  @After fun clean() {
    directory.deleteRecursively()
    app.getSharedPreferences("quaderno.device", Application.MODE_PRIVATE).edit().clear().commit()
  }

  @Test fun aWordFileBecomesANoteAndStaysInIt() {
    val file = folder.newFile("Ottica.docx")
    val w = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    ZipOutputStream(file.outputStream()).use { zip ->
      zip.putNextEntry(ZipEntry("word/document.xml"))
      zip.write("<w:document xmlns:w=\"$w\"><w:body><w:p><w:pPr><w:pStyle w:val=\"heading 1\"/></w:pPr><w:r><w:t>La luce</w:t></w:r></w:p><w:p><w:r><w:t>Va dritta.</w:t></w:r></w:p></w:body></w:document>".toByteArray())
      zip.closeEntry()
    }
    lateinit var model: QuadernoViewModel
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    fun ready() { rule.waitUntil(60_000L) { ShadowLooper.idleMainLooper(); !model.busy }; rule.waitForIdle() }
    ready()
    rule.runOnUiThread { model.choose(Uri.fromFile(file)) }
    ready()
    assertNull(model.message)
    val note = model.session!!.state.value.document
    assertEquals("Ottica", note.info.title)
    assertEquals(listOf("La luce", "Va dritta."), note.pages.single().text.value.split('\n').filter { it.isNotEmpty() })
    val original = note.originals.single()
    assertEquals(file.length(), original.bytes)
    model.store.verifyAsset(note.info.id, original)
  }

  @Test fun aSoundIsKnownByHowItBegins() {
    fun bytes(vararg values: Int) = ByteArray(16) { values.getOrElse(it) { 0 }.toByte() }
    fun text(value: String) = value.padEnd(16, ' ').toByteArray(Charsets.ISO_8859_1)
    fun box(brand: String) = byteArrayOf(0, 0, 0, 24) + "ftyp$brand".toByteArray() + ByteArray(4)
    for (sound in listOf("OggS".toByteArray() + ByteArray(12), "fLaC".toByteArray() + ByteArray(12), text("#!AMR\n"), "ID3".toByteArray() + byteArrayOf(4, 0, 0, 0, 0, 2, 1) + ByteArray(6),
      text("RIFF    WAVE"), box("M4A "), box("isom"), box("3gp4"),
      bytes(0xFF, 0xFB, 0x90), bytes(0xFF, 0xF3, 0x40), bytes(0xFF, 0xF1, 0x50), bytes(0x1A, 0x45, 0xDF, 0xA3))) assertTrue(VoiceConvert.recognizes(sound))
    for (other in listOf(text("%PDF-1.7"), text("PK"), text("RIFF    WEBP"), box("heic"), box("avif"), box("miaf"), box("hevx"), text("Ciao a tutti"),
      text("ID3: elenco brani"), text("OggS e altri"), text("fLaC o MP3?"), text("#!AMR, un formato"), text("    ftyp qualcosa"), bytes(0xFF, 0xD8, 0xFF, 0xE0),
      bytes(0xFF, 0xFE, 0x41), bytes(0xFF, 0xFF, 0xFF), bytes(0x89, 0x50, 0x4E, 0x47), ByteArray(2))) assertFalse(String(other, Charsets.ISO_8859_1), VoiceConvert.recognizes(other))
    assertEquals(listOf(48_000, 48_000, 44_100, 16_000, 16_000, 16_000), listOf(96_000, 48_000, 44_100, 8_000, 6_000, 20_000).map(VoiceConvert::rateFor))
  }
}
