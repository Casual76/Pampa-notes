package dev.pampa.pampanotes.quaderno.tools

import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.quaderno.editor.RULES_ACROSS
import kotlin.math.abs

/**
 * D59: i tre spessori del nastro, sempre visibili nel pannello. Si ricavano dal passo della carta a
 * righe sul foglio di serie (1080 / 36 = 30 unità): mezza riga, tre quarti di riga, una riga e un
 * quinto. Lo spesso copre anche una riga digitata del corpo (28 punti, circa 33 di glifi).
 * «Adatta spessore al testo» può solo ridurre lo spessore scelto.
 */
enum class TapeThickness(val width: Float) {
  THIN(LINE * .5f),
  MEDIUM(LINE * .75f),
  THICK(LINE * 1.2f);

  /** What the panel and the wheel call it, for the eye and for TalkBack. */
  val label: Int
    get() = when (this) {
      THIN -> R.string.qtools_tape_thin
      MEDIUM -> R.string.qtools_tape_medium
      THICK -> R.string.qtools_tape_thick
    }

  companion object {
    fun nearest(width: Float): TapeThickness = entries.minBy { abs(it.width - width) }
  }
}

/** The ruled line pitch on a standard sheet, as PaperRenderer draws it. */
private val LINE = NotePage().width / RULES_ACROSS
