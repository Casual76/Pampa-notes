package dev.pampa.pampanotes.quaderno.editor

import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReplaceLessonTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()

  @Test fun replaceUndoAndRedoSurviveReopening() = runBlocking {
    replaceLesson(folder.newFolder(), System::nanoTime)
    Unit
  }
}
