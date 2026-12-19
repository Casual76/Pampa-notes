package dev.pampa.pampanotes.quaderno

import dev.pampa.pampanotes.quaderno.editor.PhotoTiming
import dev.pampa.pampanotes.quaderno.editor.leavingLesson
import dev.pampa.pampanotes.quaderno.editor.photoTypingLesson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.Test

class LottoAFInputDeviceTest : LongNoteDeviceBench() {
  @Test fun af01TwoNotesWithUnfinishedText() = probe("AF01", generate = false) {
    leavingLesson(context, context.cacheDir.resolve("leaving")) { command ->
      withContext(Dispatchers.Main.immediate) { command() }
    }
    report("phase=verified notes=2 staleCommands=1 reopened=2")
  }

  @Test fun af02PhotoAndCorrectionWhileLeaving() = probe("AF02", generate = false) {
    for (timing in PhotoTiming.entries.filter { it != PhotoTiming.BATCH }) {
      photoTypingLesson(context, context.cacheDir.resolve(timing.name), timing) { command ->
        withContext(Dispatchers.Main.immediate) { command() }
      }
    }
    report("phase=verified notes=4 corrected=4 photos=4 reopened=8")
  }
}
