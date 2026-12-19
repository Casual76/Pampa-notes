package dev.pampa.pampanotes.quaderno

import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.editor.tipEraseLesson
import org.junit.Test

class LottoAMTipDeviceTest : LongNoteDeviceBench() {
  @Test fun am01EraseOnlyTheTouchedInk() = probe("AM01", generate = false) {
    ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
      lateinit var sheet: NotebookSheet
      scenario.onActivity { activity ->
        sheet = NotebookSheet(activity)
        activity.setContentView(sheet)
      }
      tipEraseLesson(library, sheet) { perform -> scenario.onActivity { perform() } }
      report("phase=verified light=1 broad=0 pieces=2 audio=1 reloaded=4")
    }
  }
}
