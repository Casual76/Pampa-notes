package dev.pampa.pampanotes.quaderno

import dev.pampa.pampanotes.quaderno.editor.pageTypingLesson
import dev.pampa.pampanotes.quaderno.editor.photoTypingLesson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.Test

class LottoYTypingDeviceTest : LongNoteDeviceBench() {
  @Test fun y01ChangePagesAndContinueTyping() = probe("Y01", generate = false) {
    pageTypingLesson(context, context.cacheDir.resolve("pages")) { command ->
      withContext(Dispatchers.Main.immediate) { command() }
    }
    report("phase=verified commands=2 reopened=2 syntheticAudio=1")
  }

  @Test fun y02ReceiveAPhotoDuringTwoCorrections() = probe("Y02", generate = false) {
    photoTypingLesson(context, context.cacheDir.resolve("photo")) { command ->
      withContext(Dispatchers.Main.immediate) { command() }
    }
    report("phase=verified commands=3 reopened=3 syntheticAudio=1 photo=1")
  }
}
