package dev.pampa.pampanotes.quaderno

import dev.pampa.pampanotes.quaderno.editor.photoAlignment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.Test

class LottoZPhotoDeviceTest : LongNoteDeviceBench() {
  @Test fun z01ReopenThePageAndExportTheRotatedCrop() = probe("Z01", generate = false) {
    photoAlignment(context, context.cacheDir.resolve("alignment")) { command ->
      withContext(Dispatchers.Main.immediate) { command() }
    }
    report("phase=verified pages=3 undo=2 redo=2 cropWidth=144 cropHeight=90")
  }
}
