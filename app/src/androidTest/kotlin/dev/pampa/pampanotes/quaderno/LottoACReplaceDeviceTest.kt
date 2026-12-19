package dev.pampa.pampanotes.quaderno

import android.os.Debug
import dev.pampa.pampanotes.quaderno.editor.replaceLesson
import org.junit.Test

class LottoACReplaceDeviceTest : LongNoteDeviceBench() {
  @Test fun ac01ReplaceAllInALongLesson() = probe("AC01", generate = false) {
    val cpu = replaceLesson(context.cacheDir, Debug::threadCpuTimeNanos)
    report("phase=verified characters=200000 matches=500 anchors=500 tables=1 reopened=3 threadCpuMs=" + cpu / 1e6)
  }
}
