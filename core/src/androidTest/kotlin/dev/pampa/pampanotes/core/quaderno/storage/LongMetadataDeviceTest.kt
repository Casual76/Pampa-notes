package dev.pampa.pampanotes.core.quaderno.storage

import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.quaderno.model.*
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Expensive, synthetic PN read/write on ART. The scratch directory belongs only to the test APK. */
class LongMetadataDeviceTest {
  @Test fun textAndTranscriptSurviveASecondReader() {
    val run = InstrumentationRegistry.getInstrumentation()
    val context = run.targetContext
    require(context.packageName == PACKAGE && run.context.packageName == PACKAGE)
    assumeTrue(InstrumentationRegistry.getArguments().getString("pnLongText") == "1")
    val root = Files.createTempDirectory(context.cacheDir.toPath(), "pn-large-").toFile()
    try {
      val sheets = root.resolve("sheets")
      val hash = writeSheet(sheets)
      pin(sheets, hash)
      checkSheet(sheets, hash)
      val voices = root.resolve("voices")
      writeHistory(voices)
      checkHistory(voices)
    } finally {
      check(root.deleteRecursively())
    }
    run.sendStatus(2, Bundle().apply {
      putString("pnTextVerified", "characters=$LENGTH heapBytes=${Runtime.getRuntime().maxMemory()}")
    })
  }

  private fun note(page: PageText = PageText()) = NotebookDocument(
    NoteInfo(id = "n", createdAt = 123), pages = listOf(NotePage(id = "p", text = page)),
  )

  private fun writeSheet(directory: File): Int {
    val value = CharArray(LENGTH) { i ->
      when {
        i == 14_500 -> '\n'
        i == 14_501 -> '漢'
        i >= 14_615 && (i - 14_615) % 127 == 0 -> '\n'
        else -> 'a'
      }
    }.concatToString()
    NotebookStore(directory).save(note(PageText(value)))
    return value.hashCode()
  }

  private fun pin(directory: File, hash: Int) {
    val store = NotebookStore(directory)
    val doc = store.load("n")
    assertEquals(hash, doc.pages.single().text.value.hashCode())
    store.save(doc.copy(info = doc.info.copy(pinned = true)))
  }

  private fun checkSheet(directory: File, hash: Int) {
    val entry = NotebookStore(directory).inspect("n")
    assertTrue(entry.info.pinned)
    assertEquals(2L, entry.revision)
    ZipFile(directory.resolve("n.pn")).use { zip ->
      val value = NotebookArchive.preview(zip, entry.info) {}.text.value
      assertEquals(LENGTH, value.length)
      assertEquals(hash, value.hashCode())
      assertEquals('漢', value[14_501])
    }
  }

  private fun writeHistory(directory: File) {
    val versions = listOf(
      RecordingVersion(id = "first", text = "b".repeat(4_000), model = "m"),
      RecordingVersion(id = "last", text = "漢" + "a".repeat(LENGTH - 1), model = "m"),
    )
    val recording = Recording(id = "r", parts = emptyList(), currentVersion = "last", versions = versions)
    NotebookStore(directory).save(note().copy(recordings = listOf(recording)))
  }

  private fun checkHistory(directory: File) {
    ZipFile(directory.resolve("n.pn")).use { zip ->
      val recording = NotebookArchive.orderSummary(zip, "n") { true }.recordings.single()
      assertEquals(listOf("first", "last"), recording.versions.map { it.id })
      assertTrue(recording.versions.all { it.text.isEmpty() })
    }
    val version = NotebookStore(directory).load("n").recordings.single().versions.last()
    assertEquals(LENGTH, version.text.length)
    assertEquals('漢', version.text.first())
  }

  private companion object {
    const val LENGTH = 15_200_000
    const val PACKAGE = "dev.pampa.pampanotes.core.test"
  }
}
