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
class SelectionLessonTest {
  @get:Rule val folder = TemporaryFolder()

  @Test fun thePencilTipIsInsideThePaperAfterMovingAndChangingPages() = runBlocking {
    val sheet = NotebookSheet(ApplicationProvider.getApplicationContext<Application>())
    selectionLesson(folder.newFolder(), sheet) { it() }
  }
}
