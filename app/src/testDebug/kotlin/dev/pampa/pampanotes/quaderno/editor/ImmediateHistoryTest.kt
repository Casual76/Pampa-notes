package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1080dp-h780dp-mdpi")
class ImmediateHistoryTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()
  private fun lesson() = ImmediateHistoryLesson(
    ApplicationProvider.getApplicationContext<Application>(), folder.newFolder(),
  ) { gesture -> gesture() }

  @Test fun typingAfterUndoKeepsTheRestoredVoiceLink() = runBlocking { lesson().typingAfterUndo(true) }
  @Test fun typingAfterUndoDoesNotReapplyTheRemovedStyle() = runBlocking { lesson().typingAfterUndo(false) }
  @Test fun erasingImmediatelyAfterUndoKeepsTheRestOfTheStroke() = runBlocking { lesson().eraserAfterHistory(false) }
  @Test fun erasingImmediatelyAfterRedoKeepsTheExistingCutAndOnlyOneLink() = runBlocking { lesson().eraserAfterHistory(true) }
  @Test fun correctionsPreserveTheTimeClippedToTheRecordedDuration() = runBlocking { lesson().finishAudioDuringCorrections() }
  @Test fun redoOnAnEmptyPageLetsTypingContinueAfterTheRestoredWord() = runBlocking { lesson().resumeTypingAfterRedo() }

  @Test fun droppingALaterTimeDoesNotLoseTheEarlierCorrectedTime() = runBlocking {
    lesson().finishAudioDuringCorrections(extra = true)
  }

  @Test fun replacingTheWholeWordDoesNotRestoreTheMiddleTime() = runBlocking {
    lesson().finishAudioDuringCorrections(extra = true, whole = true)
  }

  @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
  fun aPhotoDeliveredInTheMiddleOfAnImeBatchRetainsTheAudioLinks() = runBlocking {
    photoTypingLesson(ApplicationProvider.getApplicationContext<Application>(), folder.newFolder()) { it() }
  }

  @Test fun changingPageRetiresOldConnectionsBeforeNewTextArrives() = runBlocking {
    pageTypingLesson(ApplicationProvider.getApplicationContext<Application>(), folder.newFolder()) { it() }
  }
}
