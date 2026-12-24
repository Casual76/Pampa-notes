package dev.pampa.pampanotes.quaderno

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.conversion.SamsungImport
import dev.pampa.pampanotes.core.quaderno.text.continuesText
import dev.pampa.pampanotes.quaderno.text.textEnd
import dev.pampa.pampanotes.quaderno.text.withFlowingText
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The private notes of [SamsungImport], when their folder is given. Only counts come out of here. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [32], application = Application::class)
class SamsungTextFlowSamplesTest {
  @Test fun theTextOfARealNoteStaysOnItsPages() {
    val directory = System.getenv("PAMPA_SDOCX_SAMPLES")
    assumeTrue(!directory.isNullOrBlank())
    val app = ApplicationProvider.getApplicationContext<Application>()
    val report = StringBuilder()
    for (file in File(directory!!).walk().filter { it.isFile && it.extension == "sdocx" }.sortedBy { it.length() }) {
      val staging = Files.createTempDirectory("stage").toFile()
      try {
        val note = SamsungImport.prepare(file, staging).document
        val laid = note.withFlowingText(app)
        laid.validate()
        val text = note.pages.first().text.value
        report.appendLine("paginated=${note.paginated} pages=${note.pages.size}->${laid.pages.size} size=${note.pages[0].width.toInt()}x${note.pages[0].height.toInt()} " +
          "pdf=${note.pages.count { it.pdf != null }} letters=${text.count { !it.isWhitespace() }} returns=${text.count { it == '\n' }} " +
          "sizes=${note.pages[0].text.spans.mapNotNull { it.style.fontSize }.distinct()} " +
          "seen=${laid.pages.map { page -> page.text.value.count { !it.isWhitespace() } }} lines=${laid.pages.map { page -> page.text.value.count { it == '\n' } }}")
        if (!note.paginated) continue
        assertTrue(laid.pages.all { it.textEnd(app) == null })
        assertEquals(text.filterNot { it.isWhitespace() }, laid.pages.joinToString("") { it.text.value }.filterNot { it.isWhitespace() })
        assertTrue((1 until laid.pages.size).all { laid.pages[it].text.value.isEmpty() || laid.pages[it].continuesText(laid.pages[it - 1]) })
        assertEquals(note.pages.map { it.id }, laid.pages.map { it.id }.filter { id -> note.pages.any { it.id == id } })
      } finally { staging.deleteRecursively() }
    }
    System.getenv("QUADERNO_SAMPLES_REPORT")?.let { File(it).writeText(report.toString()) }
  }
}
