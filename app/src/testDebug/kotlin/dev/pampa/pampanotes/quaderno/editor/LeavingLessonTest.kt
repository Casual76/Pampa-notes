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
@Config(sdk = [26, 30, 35], application = Application::class)
class LeavingLessonTest {
  @get:Rule val folder = TemporaryFolder()

  @Test fun onlyTheOutgoingNoteFinishesItsText() = runBlocking {
    leavingLesson(ApplicationProvider.getApplicationContext<Application>(), folder.newFolder()) { it() }
  }

  @Test @Config(sdk = [34])
  @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
  fun aPhotoDeliveredOnEitherSideOfTheSaveStaysWithTheWord() = runBlocking {
    for (timing in PhotoTiming.entries.filter { it != PhotoTiming.BATCH }) {
      photoTypingLesson(ApplicationProvider.getApplicationContext<Application>(), folder.newFolder(), timing) { it() }
    }
  }
}
