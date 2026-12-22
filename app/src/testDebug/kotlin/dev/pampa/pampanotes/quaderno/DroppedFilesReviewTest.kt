package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.ClipData
import android.net.Uri
import android.view.DragEvent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.DragEventBuilder

/** Lotto BJ · What the window makes of a clip: words are words, an address of a file is no words. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DroppedFilesReviewTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()

  private fun dropped(clip: ClipData) = DragEventBuilder.newBuilder().setAction(DragEvent.ACTION_DROP)
    .setClipDescription(clip.description).setClipData(clip).build()

  @Test fun anAddressOfAFileIsNotTheTextOfANote() {
    val taken = DroppedFiles.take(app, dropped(ClipData.newRawUri("", Uri.parse("file:///storage/emulated/0/Download/a.pdf"))))
    assertFalse("a file:// address became words: ${taken?.text}", taken?.hasText ?: false)
    // It is told to the person, as for a share.
    assertEquals(1, taken?.uris?.size)
  }

  @Test fun aPreviewNextToWordsIsNotPartOfThem() {
    val clip = ClipData.newPlainText("", "Ciao").apply { addItem(ClipData.Item(Uri.parse("content://media.example/images/1"))) }
    val taken = assertNotNull_(DroppedFiles.take(app, dropped(clip)))
    assertEquals("Ciao", taken.text.toString())
  }

  @Test fun aLinkStaysAsWords() {
    val taken = assertNotNull_(DroppedFiles.take(app, dropped(ClipData.newRawUri("", Uri.parse("https://it.wikipedia.org/wiki/Luce")))))
    assertEquals("https://it.wikipedia.org/wiki/Luce", taken.text.toString())
  }

  private fun <T : Any> assertNotNull_(value: T?): T { assertNotNull(value); return value!! }
}
