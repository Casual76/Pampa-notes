package dev.pampa.pampanotes.quaderno.tools

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import dev.antigravity.fluidengine.ink.FluidInkDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidColorGrid
import dev.pampa.pampanotes.core.quaderno.model.Brush
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Lotto AG · Le funzioni pure delle scelte della ruota (JVM, nessuna interfaccia). Non esistono nella copia congelata. */
class WheelColorsTest {
  private val violet = Color(0xFF8E44AD)
  private val orange = Color(0xFFFF8800)
  private val brown = Color(0xFF795548)
  private val pink = Color(0xFFFF69B4)

  @Test fun theRingIsMadeOfFixedColorsThenRecents() {
    val fixed = (FluidInkDefaults.QuickColors + FluidColorGrid.first()).map { it.toArgb() }.distinct()
    assertEquals(fixed, wheelColors(emptyList()).map { it.toArgb() })
    // Un recente uguale a un colore fisso non prende un secondo posto; l'opacità non conta.
    val mixed = listOf(Color(0xFF007AFF), violet.copy(alpha = .5f), orange, violet, brown, pink, Color(0xFF00FFFF))
    assertEquals(fixed + listOf(violet, orange, brown, pink).map { it.toArgb() }, wheelColors(mixed).map { it.toArgb() })
    assertEquals(wheelColors(listOf(violet, orange)).take(fixed.size), wheelColors(listOf(pink, brown, orange)).take(fixed.size))
  }

  @Test fun sizesBetweenPositionsGetAPlaceOfTheirOwn() {
    val marker = NotebookTools(selected = EditorTool.HIGHLIGHTER)
    assertNull(markedSize(marker))
    assertEquals(listOf(8f, 12f, 18f, 23f, 26f, 36f), wheelSizes(marker))
    val eraser = NotebookTools(selected = EditorTool.ERASER)
    assertEquals(listOf(4f, 8f, 14f, 16f, 22f, 32f), wheelSizes(eraser))
    // Uno spessore che la ruota scrive come una posizione (una cifra decimale) è quella posizione.
    val pen = NotebookTools().withTipSize(3.52f)
    assertEquals(3.5f, markedSize(pen))
    assertEquals(pen.tipSizes, wheelSizes(pen))
    // Oltre l'ultima posizione (un tratto importato) sta in fondo.
    assertEquals(listOf(1f, 2f, 3.5f, 6f, 10f, 14f), wheelSizes(NotebookTools().withTipSize(14f)))
    // Il nastro: sempre i tre massimi, col più vicino segnato (D59).
    val tape = NotebookTools(selected = EditorTool.TAPE, tape = PenPreset(Brush.TAPE, 0xffffff00.toInt(), 30f))
    assertEquals(TapeThickness.entries.map { it.width }, wheelSizes(tape))
    assertEquals(TapeThickness.nearest(30f).width, markedSize(tape))
  }
}
