package dev.pampa.pampanotes.quaderno

import dev.pampa.pampanotes.quaderno.text.transferLesson
import org.junit.Test

class LottoAJTransferDeviceTest : LongNoteDeviceBench() {
  @Test fun aj01TableBetweenParagraphsSurvivesTransferAndHistory() = probe("AJ01", generate = false) {
    transferLesson(library)
    report("phase=verified cells=6 reloaded=5 undo=2 redo=2")
  }
}
