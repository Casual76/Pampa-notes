package dev.pampa.pampanotes.quaderno

import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.editor.historyLesson
import org.junit.Test

class LottoAKHistoryDeviceTest : LongNoteDeviceBench() {
  @Test fun ak01UndoAndRedoAcrossTwoPagesAndARecordingAppend() = probe("AK01", generate = false) {
    ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
      lateinit var sheet: NotebookSheet
      scenario.onActivity { activity ->
        sheet = NotebookSheet(activity)
        activity.setContentView(sheet)
      }
      historyLesson(library, sheet) { perform -> scenario.onActivity { perform() } }
      report("phase=verified commands=70 undo=64 redo=64 parts=2 reloaded=4")
    }
  }
}
