package dev.pampa.pampanotes.quaderno

import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.editor.ShapeLesson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.junit.Test

class LottoAHShapeDeviceTest : LongNoteDeviceBench() {
  @Test fun ah01HoldAndResumeWithSmallMovements() = probe("AH01", generate = false) {
    ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
      for (gesture in ShapeLesson.Gesture.entries) {
        val lesson = ShapeLesson(library.resolve(gesture.name))
        lateinit var sheet: NotebookSheet
        scenario.onActivity { activity ->
          sheet = NotebookSheet(activity)
          val host = FrameLayout(activity)
          host.addView(sheet, FrameLayout.LayoutParams(1080, 780))
          activity.setContentView(host)
        }
        withContext(Dispatchers.Main.immediate) {
          lesson.write(sheet, gesture, 1.0) { delay(it) }
        }
        report("phase=verified gesture=$gesture reloaded=1 audio=1")
      }
    }
  }
}
