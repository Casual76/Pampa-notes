package dev.pampa.pampanotes.quaderno

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.Test

class LottoABTextDeviceTest : LongNoteDeviceBench() {
  @Test fun ab01FormulaeAndArabicKeepTheirPrintedPosition() = probe("AB01", generate = false) {
    withContext(Dispatchers.Main.immediate) {
      checkPaperBaselines(context)
      for (width in listOf(420, 713, 1080)) {
        checkFormulaPlacement(context, width, dark = false)
        checkFormulaPlacement(context, width, dark = true)
      }
    }
    report("phase=verified widths=3 locales=2 modes=2 fonts=3 lines=50")
  }
}
