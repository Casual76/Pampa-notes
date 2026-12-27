@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package dev.pampa.pampanotes.quaderno.tools

import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.TapePattern
import dev.pampa.pampanotes.quaderno.ink.LaserStyle
import dev.pampa.pampanotes.quaderno.ink.TapePalette
import androidx.compose.runtime.saveable.Saver
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

enum class EditorTool { PEN, HIGHLIGHTER, ERASER, LASSO, LASER, TEXT, TAPE }

@Serializable
data class PenPreset(val brush: Brush, val color: Int, val width: Float)

@Serializable
data class NotebookTools(
  val selected: EditorTool = EditorTool.PEN,
  val pen: PenPreset = PenPreset(Brush.FOUNTAIN, 0xff000000.toInt(), 3.5f),
  val marker: PenPreset = PenPreset(Brush.HIGHLIGHTER, 0x80ffda27.toInt(), 23f),
  val eraserRadius: Float = 16f,
  val eraseHighlighterOnly: Boolean = false,
  val wholeStroke: Boolean = true,
  val lassoPens: Boolean = true,
  val lassoHighlighters: Boolean = true,
  val lassoImages: Boolean = true,
  val lassoPartial: Boolean = true,
  val rectangle: Boolean = false,
  val shapes: Boolean = true,
  val drawWithFinger: Boolean = false,
  /** Two fingers move the sheet and do not change its size, which was chosen to write. */
  @EncodeDefault(EncodeDefault.Mode.NEVER) val keepZoom: Boolean = false,
  /** The highlighter goes straight from where it touches to where it lifts, as over a printed line. */
  @EncodeDefault(EncodeDefault.Mode.NEVER) val markerStraight: Boolean = false,
  val writingGuide: Boolean = true,
  val guideStrength: Int = 58,
  val keepGuide: Boolean = false,
  /**
   * One of the three [TapeThickness] widths; the first tape is pastel yellow (D61). Always
   * written: a tape that happens to equal today's default must not follow a future default.
   */
  @EncodeDefault(EncodeDefault.Mode.ALWAYS) val tape: PenPreset = PenPreset(Brush.TAPE, TapePalette.LEMON, TapeThickness.THICK.width),
  val tapeStraight: Boolean = true,
  val tapePattern: TapePattern = TapePattern.PLAIN,
  val tapeFitText: Boolean = false,
  val eraseTapeOnly: Boolean = false,
  val lassoTapes: Boolean = lassoPens,
  val laserStyle: LaserStyle = LaserStyle.OUTLINE,
  val laserRainbow: Boolean = true,
  val laserColor: Int = 0xffff3057.toInt(),
) {
  val activePen: PenPreset get() = when (selected) {
    EditorTool.HIGHLIGHTER -> marker
    EditorTool.TAPE -> tape
    else -> pen
  }
}

/** Saved tools may come from an older build: unknown fields (such as the old tapeFit) are skipped. */
internal val toolsJson = Json { ignoreUnknownKeys = true }

internal val notebookToolsSaver = Saver<NotebookTools, String>(
  save = { Json.encodeToString(it) },
  restore = { runCatching { toolsJson.decodeFromString<NotebookTools>(it) }.getOrNull() },
)
