package dev.pampa.pampanotes.core.quaderno.search

import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer

/**
 * Estremi UTF-16 intercalati. Alla posizione 2*i c'è l'inizio, a 2*i+1 la fine esclusiva.
 * Senza trasformazioni sono i, i+1. Memorizziamo solo le coppie (posizione, nuovo scarto)
 * in cui cambia la differenza rispetto a questa sequenza. Un estremo interno a un grafema
 * è registrato come -1. La tabella densa contiene direttamente gli estremi.
 */
internal class SearchOffsets private constructor(
  private val entries: IntArray,
  private val dense: Boolean,
) {
  internal val storageInts: Int get() = entries.size

  operator fun get(position: Int): Int {
    if (dense) return entries[position]
    var lo = 0
    var hi = entries.size / 2
    while (lo < hi) {
      val mid = (lo + hi) ushr 1
      if (entries[mid * 2] <= position) lo = mid + 1 else hi = mid
    }
    return base(position) + if (lo == 0) 0 else entries[lo * 2 - 1]
  }

  // Private to the live reader. The persisted index contains original text only.
  fun write(out: DataOutputStream) {
    out.writeInt(if (dense) entries.size.inv() else entries.size)
    if (entries.isEmpty()) return
    val buffer = ByteBuffer.allocate(4 * minOf(CHUNK, entries.size))
    val target = buffer.asIntBuffer()
    var i = 0
    while (i < entries.size) {
      val n = minOf(CHUNK, entries.size - i)
      target.clear()
      target.put(entries, i, n)
      out.write(buffer.array(), 0, 4 * n)
      i += n
    }
  }

  class Builder(originalLength: Int) {
    private val initialLimit = originalLength * 2
    private var entries = IDENTITY.entries
    private var used = 0
    private var dense = false

    /** Posizioni consecutive. I segni combinanti possono riscrivere l'ultima fine. */
    fun put(position: Int, original: Int) {
      if (!dense) {
        if (used != 0 && entries[used - 2] == position) used -= 2
        val delta = original - base(position)
        if (delta == (if (used == 0) 0 else entries[used - 1])) return
        if (used == entries.size) {
          // Un prefisso irregolare non deve rendere densa tutta una pagina di prosa.
          // Dopo un'espansione NFKD evita di riallocare a ogni nuovo scarto.
          val next = maxOf(8, used * 2)
          if (used >= initialLimit && next > position) {
            expand(position, maxOf(initialLimit, position + 1))
          } else {
            entries = entries.copyOf(if (used < initialLimit) minOf(next, initialLimit) else next)
          }
        }
        if (!dense) {
          entries[used++] = position
          entries[used++] = delta
          return
        }
      }
      if (position == entries.size) entries = entries.copyOf(entries.size * 2)
      entries[position] = original
    }

    private fun expand(count: Int, capacity: Int) {
      val result = IntArray(capacity)
      var cursor = 0
      var delta = 0
      for (position in 0 until count) {
        if (cursor < used && entries[cursor] == position) {
          delta = entries[cursor + 1]
          cursor += 2
        }
        result[position] = base(position) + delta
      }
      entries = result
      dense = true
    }

    fun finish(length: Int): SearchOffsets {
      if (!dense && used == 0) return IDENTITY
      val count = length * 2
      if (!dense && used >= count) expand(count, count)
      val size = if (dense) count else used
      return SearchOffsets(if (entries.size == size) entries else entries.copyOf(size), dense)
    }
  }

  companion object {
    private const val CHUNK = 8192
    private val IDENTITY = SearchOffsets(IntArray(0), false)
    fun read(input: DataInputStream, length: Int): SearchOffsets {
      val value = input.readInt()
      if (value == 0) return IDENTITY
      val dense = value < 0
      val count = if (dense) value.inv() else value
      require(count % 2 == 0 && count in 2..length * 2 && (!dense || count == length * 2))
      val entries = IntArray(count)
      val buffer = ByteBuffer.allocate(4 * minOf(CHUNK, count))
      val source = buffer.asIntBuffer()
      var i = 0
      while (i < count) {
        val n = minOf(CHUNK, count - i)
        input.readFully(buffer.array(), 0, 4 * n)
        source.clear()
        source.get(entries, i, n)
        i += n
      }
      return SearchOffsets(entries, dense)
    }

    private fun base(position: Int): Int = (position + 1) ushr 1
  }
}
