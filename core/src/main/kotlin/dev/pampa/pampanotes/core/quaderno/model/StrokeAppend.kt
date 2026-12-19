package dev.pampa.pampanotes.core.quaderno.model

import java.lang.ref.WeakReference

/**
 * Immutable ink snapshots. Closing a pen stroke copies one short tail and the block references.
 * The previous list is weak: this hint for the renderer never keeps past edits alive.
 */
class StrokeAppend(previous: List<PenStroke>, val appended: PenStroke) : AbstractList<PenStroke>(), RandomAccess {
  private val base = WeakReference(previous)
  override val size = previous.size + 1
  private val blocks: Array<List<PenStroke>>

  init {
    val old = if (previous is StrokeAppend) previous.blocks else previous.chunked(BLOCK).toTypedArray()
    val tail = previous.size / BLOCK
    blocks = Array(tail + 1) { i ->
      when {
        i < tail -> old[i]
        i == old.size -> listOf(appended)
        else -> old[i] + appended
      }
    }
  }

  fun follows(other: List<PenStroke>?) = other != null && other.size + 1 == size && base.get() === other

  internal val predecessor: List<PenStroke>? get() = base.get()

  internal val changedListBytes get() = 128L + (blocks.size + BLOCK) * 8L

  override fun get(index: Int): PenStroke {
    if (index !in indices) throw IndexOutOfBoundsException(index.toString())
    return blocks[index / BLOCK][index % BLOCK]
  }

  private companion object { const val BLOCK = 128 }
}
