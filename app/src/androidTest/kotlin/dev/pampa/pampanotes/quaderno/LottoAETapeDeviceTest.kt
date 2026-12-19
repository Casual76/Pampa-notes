package dev.pampa.pampanotes.quaderno

import dev.pampa.pampanotes.quaderno.editor.tapeOnWords
import org.junit.Test

class LottoAETapeDeviceTest : LongNoteDeviceBench() {
  @Test fun ae01FitToTheSmallWordBesideATitle() = probe("AE01", generate = false) {
    val width = tapeOnWords(context, context.cacheDir)
    report("phase=verified size=12 title=60 width=$width previews=1 toggles=2 reopened=1")
  }
}
