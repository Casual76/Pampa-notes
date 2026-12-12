package dev.pampa.pampanotes.quaderno.tools

import android.content.Context
import androidx.core.content.edit
import dev.pampa.pampanotes.core.quaderno.model.Brush
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal class ToolPreferences(context: Context) {
  private val preferences = context.applicationContext.getSharedPreferences("quaderno.ink", Context.MODE_PRIVATE)

  fun load(): NotebookTools = runCatching {
    val saved = preferences.getString("tools", null) ?: return NotebookTools()
    val settings = Json.decodeFromString<NotebookTools>(saved)
    require(settings.laserColor ushr 24 == 255 && settings.guideStrength in 25..100 && settings.eraserRadius in 1f..1024f && settings.pen.brush != Brush.HIGHLIGHTER &&
      settings.tape.brush == Brush.TAPE && settings.tape.color ushr 24 == 255 && settings.tape.width in .01f..1024f &&
      settings.marker.brush == Brush.HIGHLIGHTER && settings.pen.valid() && settings.marker.valid())
    settings.forNewNote()
  }.getOrDefault(NotebookTools())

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

  private fun PenPreset.valid() = width in .01f..1024f && brush != Brush.TAPE

  private fun NotebookTools.forNewNote() = copy(selected = EditorTool.PEN, drawWithFinger = false)
}
