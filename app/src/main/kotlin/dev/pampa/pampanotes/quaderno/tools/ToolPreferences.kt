package dev.pampa.pampanotes.quaderno.tools

import android.content.Context
import androidx.core.content.edit
import dev.pampa.pampanotes.core.quaderno.model.Brush
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject

internal class ToolPreferences(context: Context) {
  private val preferences = context.applicationContext.getSharedPreferences("quaderno.ink", Context.MODE_PRIVATE)

  fun load(drawWithFingerDefault: Boolean = false): NotebookTools = runCatching {
    val saved = preferences.getString("tools", null) ?: return NotebookTools(drawWithFinger = drawWithFingerDefault)
    val raw = toolsJson.parseToJsonElement(saved).jsonObject
    val settings = toolsJson.decodeFromJsonElement<NotebookTools>(raw).migrateTape(raw)
    require(settings.laserColor ushr 24 == 255 && settings.guideStrength in 25..100 && settings.eraserRadius in 1f..1024f && settings.pen.brush != Brush.HIGHLIGHTER &&
      settings.tape.brush == Brush.TAPE && settings.tape.color ushr 24 == 255 && settings.tape.width in .01f..1024f &&
      settings.marker.brush == Brush.HIGHLIGHTER && settings.pen.valid() && settings.marker.valid())
    settings.forNewNote(drawWithFingerDefault)
  }.getOrDefault(NotebookTools(drawWithFinger = drawWithFingerDefault))

  fun save(tools: NotebookTools) {
    preferences.edit { putString("tools", Json.encodeToString(tools.forNewNote())) }
  }

  fun favorites(defaults: List<PenPreset>): List<PenPreset> = runCatching {
    val saved = preferences.getString("favorites", null) ?: return defaults
    Json.decodeFromString<List<PenPreset>>(saved).filter { it.valid() }.distinct().take(6)
  }.getOrDefault(defaults)

  fun saveFavorites(pens: List<PenPreset>) {
    require(pens.size <= 6 && pens.all { it.valid() })
    preferences.edit { putString("favorites", Json.encodeToString(pens)) }
  }

  /** N6b · Ultimi colori inchiostro usati (fino a [MAX_RECENT_COLORS], opachi ARGB), persistiti fra riavvii. */
  fun recentColors(): List<Int> = runCatching {
    val saved = preferences.getString("recent_colors", null) ?: return emptyList()
    Json.decodeFromString<List<Int>>(saved)
      .map { it or 0xff000000.toInt() }
      .distinct()
      .take(MAX_RECENT_COLORS)
  }.getOrDefault(emptyList())

  fun saveRecentColors(colors: List<Int>) {
    val normalized = colors.map { it or 0xff000000.toInt() }.distinct().take(MAX_RECENT_COLORS)
    preferences.edit { putString("recent_colors", Json.encodeToString(normalized)) }
  }

  private fun PenPreset.valid() = width in .01f..1024f && brush != Brush.TAPE

  companion object {
    const val MAX_RECENT_COLORS = 8
  }

  private fun NotebookTools.forNewNote(drawWithFinger: Boolean = false) =
    copy(selected = EditorTool.PEN, drawWithFinger = drawWithFinger)

  /**
   * D59: older builds saved a free tape width and, with fitting on, how much of the line to cover.
   * Both become one of the three thicknesses: the old mode when fitting was on (the whole line is
   * the thick tape, its top part the medium, its middle the thin), otherwise the nearest width.
   */
  private fun NotebookTools.migrateTape(raw: JsonObject): NotebookTools {
    val fitOn = (raw["tapeFitText"] as? JsonPrimitive)?.booleanOrNull == true
    val mode = (raw["tapeFit"] as? JsonPrimitive)?.contentOrNull
    val thickness = when {
      // FULL was the default and was never written: fitting on with no mode is FULL.
      fitOn && (mode == null || mode == "FULL") -> TapeThickness.THICK
      fitOn && mode == "TOP" -> TapeThickness.MEDIUM
      fitOn && mode == "MIDDLE" -> TapeThickness.THIN
      else -> TapeThickness.nearest(tape.width)
    }
    return if (tape.width == thickness.width) this else copy(tape = tape.copy(width = thickness.width))
  }
}
