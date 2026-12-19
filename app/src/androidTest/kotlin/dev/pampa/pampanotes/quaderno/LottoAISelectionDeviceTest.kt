package dev.pampa.pampanotes.quaderno

import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.editor.selectionLesson
import org.junit.Test

class LottoAISelectionDeviceTest : LongNoteDeviceBench() {
  @Test fun ai01MoveCopyAtCornerThenTransferTheOriginal() = probe("AI01", generate = false) {
    ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
      lateinit var sheet: NotebookSheet
      scenario.onActivity { activity ->
        sheet = NotebookSheet(activity)
        activity.setContentView(sheet)
      }
      selectionLesson(library, sheet) { perform -> scenario.onActivity { perform() } }
      report("phase=verified duplicate=1 moved=1 transferred=1 audio=1 reloaded=4")
    }
  }
}
