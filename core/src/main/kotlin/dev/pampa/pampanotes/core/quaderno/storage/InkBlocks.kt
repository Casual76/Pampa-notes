package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

internal object InkBlocks {
  private const val VERSION = 1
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
    DataOutputStream(buffer).use { output ->
      output.writeInt(VERSION)
      output.writeInt(strokes.size)
      for (stroke in strokes) {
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
      }
    }
    return buffer.toByteArray().also { require(it.size <= MAX_BYTES) }
  }

  fun decode(data: ByteArray, budget: Budget): List<PenStroke> = DataInputStream(data.inputStream()).use { input ->
    require(input.readInt() == VERSION)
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
      PenStroke(id, brush, color, width, points, audio)
    }
    require(input.read() == -1)
    strokes
  }

  class Budget(var strokes: Int, var points: Int)
}
