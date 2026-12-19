package dev.pampa.pampanotes.quaderno

import dev.pampa.pampanotes.quaderno.editor.HandOnPaper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.Test
import java.io.File

class LottoASHandDeviceTest : LongNoteDeviceBench() {
  @Test fun as01KeepInkAndAllowImmediateHistory() = probe("AS01", generate = false) {
    withContext(Dispatchers.Main.immediate) {
      fun sheet(id: String) = HandOnPaper(context, File(library, id))
      sheet("history").keepWriting()
      sheet("undo").immediateHistory(finger = false)
      sheet("finger").immediateHistory(finger = true)
      sheet("pinch").ordinaryPinch()
      sheet("rest").aHandCannotDrawOrErase()
      sheet("resume").keepTheDrawingFinger(60f, canceled = true, liftFingerFirst = false)
      sheet("lift").keepTheDrawingFinger(200f, canceled = false, liftFingerFirst = true)
      sheet("pan").withdrawPan(growing = false)
      sheet("growing").withdrawPan(growing = true, atEnd = true)
      sheet("zoom").withdrawPinch()
      sheet("twice").doubleTap()
      sheet("pinchAtBottom").pinchAtBottom()
      sheet("paper").paperAfterZoom()
      sheet("drift").dragWithHorizontalDrift()
      sheet("third").keepAValidPinchAfterTheThirdContactIsWithdrawn()
      sheet("fixed").keepRedoDuringAPinch(fixed = true)
      for (first in listOf(false, true)) {
        HandOnPaper(context, File(library, "neighbour-" + first), pages = 3)
          .resumeWhenTheSecondFingerIsWithdrawn(writerFirst = first, neighbour = true)
      }
    }
    report("phase=verified notes=18 checkedAfterReload=10 immediateMs=8")
  }
}
