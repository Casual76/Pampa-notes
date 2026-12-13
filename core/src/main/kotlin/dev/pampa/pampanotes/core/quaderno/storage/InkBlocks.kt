package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.core.quaderno.model.TapePattern
import dev.pampa.pampanotes.core.quaderno.model.TapeStyle
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

internal object InkBlocks {
  private const val VERSION = 1
  // Ogni tratto porta in coda una lista di attributi «chiave = valore». Si scrive solo se un
  // tratto del blocco ne ha, cosi' i blocchi senza attributi restano identici byte per byte.
  private const val VERSION_ATTRIBUTES = 2
  private const val MAX_ATTRIBUTES = 32
  private const val TAPE_PATTERN = "tape.pattern"
  private const val MAX_STROKES = 128
  private const val TARGET_POINTS = 32_768
  private const val STANDALONE_POINTS = TARGET_POINTS / 4
  const val MAX_BYTES = 5 * 1024 * 1024

  fun split(
    strokes: List<PenStroke>,
    boundaries: Set<String>,
    previousEnds: Set<String> = emptySet(),
    isolateLong: Boolean = false,
  ): List<List<PenStroke>> {
    val result = mutableListOf<List<PenStroke>>()
    var start = 0
    var samples = 0
    for ((index, stroke) in strokes.withIndex()) {
      if (index > start && (index - start >= MAX_STROKES || samples + stroke.points.size > TARGET_POINTS ||
        stroke.id in boundaries || strokes[index - 1].id in previousEnds ||
        isolateLong && (stroke.points.size >= STANDALONE_POINTS || strokes[index - 1].points.size >= STANDALONE_POINTS))) {
        result.add(strokes.subList(start, index).toList())
        start = index
        samples = 0
      }
      samples += stroke.points.size
    }
    if (start < strokes.size) result.add(strokes.subList(start, strokes.size).toList())
    return result
  }

  fun encode(strokes: List<PenStroke>): ByteArray {
    val buffer = ByteArrayOutputStream()
    val attributes = strokes.map { it.attributes() }
    val described = attributes.any { it.isNotEmpty() }
    DataOutputStream(buffer).use { output ->
      output.writeInt(if (described) VERSION_ATTRIBUTES else VERSION)
      output.writeInt(strokes.size)
      for ((index, stroke) in strokes.withIndex()) {
        output.writeUTF(stroke.id)
        output.writeUTF(stroke.brush.name)
        output.writeInt(stroke.color)
        output.writeFloat(stroke.width)
        output.writeBoolean(stroke.audio != null)
        stroke.audio?.let { anchor ->
          output.writeUTF(anchor.partId)
          output.writeLong(anchor.startMs)
          output.writeLong(anchor.endMs)
        }
        stroke.points.write(output)
        if (described) {
          output.writeShort(attributes[index].size)
          for ((key, value) in attributes[index]) {
            output.writeUTF(key)
            output.writeUTF(value)
          }
        }
      }
    }
    return buffer.toByteArray().also { require(it.size <= MAX_BYTES) }
  }

  fun decode(data: ByteArray, budget: Budget): List<PenStroke> = DataInputStream(data.inputStream()).use { input ->
    val version = input.readInt()
    require(version == VERSION || version == VERSION_ATTRIBUTES)
    val count = input.readInt()
    require(count in 1..minOf(MAX_STROKES, budget.strokes))
    budget.strokes -= count
    val strokes = List(count) {
      val id = input.readUTF()
      val brush = Brush.valueOf(input.readUTF())
      val color = input.readInt()
      val width = input.readFloat()
      val audio = if (input.readBoolean()) AudioAnchor(input.readUTF(), input.readLong(), input.readLong()) else null
      val points = InkPoints.read(input, budget.points)
      budget.points -= points.size
      val attributes = if (version == VERSION_ATTRIBUTES) {
        val size = input.readUnsignedShort()
        require(size <= MAX_ATTRIBUTES)
        List(size) { input.readUTF() to input.readUTF() }
      } else emptyList()
      val style = tapeStyle(brush, attributes)
      // Keep what this version would not have written itself, so an untouched stroke goes back as it came.
      val stored = if (attributes == canonical(brush, style)) emptyList() else attributes
      PenStroke(id, brush, color, width, points, audio, style, stored)
    }
    require(input.read() == -1)
    strokes
  }

  class Budget(var strokes: Int, var points: Int)

  private fun canonical(brush: Brush, style: TapeStyle?): List<Pair<String, String>> {
    val pattern = style?.pattern?.takeIf { brush == Brush.TAPE && it != TapePattern.PLAIN } ?: return emptyList()
    return listOf(TAPE_PATTERN to pattern.name)
  }

  private fun PenStroke.attributes(): List<Pair<String, String>> {
    val style = tape?.takeUnless { it.isDefault }
    val known = canonical(brush, style)
    if (storedAttributes.isEmpty()) return known
    // Unchanged since it was read: exactly the same pairs, in the same order.
    if (tapeStyle(brush, storedAttributes) == style.takeIf { brush == Brush.TAPE }) return storedAttributes
    return known + storedAttributes.filter { it.first != TAPE_PATTERN }
  }

  // Una chiave o un valore sconosciuti vengono da uno scrittore piu' nuovo: la nota si apre lo
  // stesso, con la tinta piena al posto di un motivo che questo lettore non sa disegnare.
  private fun tapeStyle(brush: Brush, attributes: List<Pair<String, String>>): TapeStyle? {
    if (brush != Brush.TAPE || attributes.isEmpty()) return null
    val name = attributes.lastOrNull { it.first == TAPE_PATTERN }?.second
    val style = TapeStyle(TapePattern.entries.firstOrNull { it.name == name } ?: TapePattern.PLAIN)
    return style.takeUnless { it.isDefault }
  }
}
