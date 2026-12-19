package dev.pampa.pampanotes.quaderno.output

import android.os.Bundle
import androidx.lifecycle.SavedStateHandle

/** The system file picker can outlive the process that displayed the preview.
 * Carry only page identifiers and break coordinates, never a document or its preview. */
internal class PendingPrint(private val saved: SavedStateHandle) {
  data class Setup(val breaks: Map<String, List<Float>> = emptyMap(), val policy: OversizedPolicy = OversizedPolicy.SPLIT)

  private var large: Setup? = null

  fun prepare(breaks: Map<String, List<Float>>, policy: OversizedPolicy) {
    clear()
    if (breaks.isEmpty() && policy == OversizedPolicy.SPLIT) return
    // A folder of separate PDFs can hold hundreds of thousands of manual cuts.
    // Keep a large job in the live model. If Android discards it, ask to review
    // the settings again instead of writing a different PDF or filling the IPC bundle.
    val weight = breaks.entries.sumOf { (key, cuts) -> 48L + 2L * key.length + 4L * cuts.size }
    saved[KEY] = Bundle().apply {
      if (weight > 48 * 1024) {
        large = Setup(breaks.mapValues { it.value.toList() }, policy)
        putBoolean("review", true)
      } else {
        putBoolean("fit", policy == OversizedPolicy.FIT_PAGE)
        putBundle("breaks", Bundle().apply {
          for ((key, cuts) in breaks) putFloatArray(key, cuts.toFloatArray())
        })
      }
    }
  }

  fun take(): Setup? {
    val data = saved.remove<Bundle>(KEY) ?: return Setup()
    if (data.getBoolean("review")) return large.also { large = null }
    val raw = data.getBundle("breaks") ?: return null
    val breaks = raw.keySet().associateWith { key -> raw.getFloatArray(key)?.toList() ?: return null }
    return Setup(breaks, if (data.getBoolean("fit")) OversizedPolicy.FIT_PAGE else OversizedPolicy.SPLIT)
  }

  fun clear() {
    large = null
    saved.remove<Bundle>(KEY)
  }

  private companion object {
    const val KEY = "pdfPrintSettings"
  }
}
