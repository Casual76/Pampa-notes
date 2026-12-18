package dev.pampa.pampanotes.quaderno

import dev.pampa.pampanotes.quaderno.editor.ImmediateHistoryLesson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.Test

class LottoTHistoryDeviceTest : LongNoteDeviceBench() {
  @Test fun t01NewInputInTheSameTurnAsUndoAndRedo() = probe("T01", generate = false) {
    fun lesson(name: String) = ImmediateHistoryLesson(context, context.cacheDir.resolve(name)) { gesture ->
      withContext(Dispatchers.Main.immediate) { gesture() }
    }
    lesson("undo-ink").eraserAfterHistory(false)
    lesson("redo-ink").eraserAfterHistory(true)
    lesson("undo-style").typingAfterUndo(false)
    lesson("undo-voice").typingAfterUndo(true)
    lesson("redo-text").resumeTypingAfterRedo()
    lesson("finish-voice").finishAudioDuringCorrections()
    lesson("finish-voice-extra").finishAudioDuringCorrections(extra = true)
    lesson("finish-voice-whole").finishAudioDuringCorrections(extra = true, whole = true)
    report("phase=verified commands=8 reopened=16 syntheticAudio=1")
  }
}
