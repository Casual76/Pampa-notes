package dev.pampa.pampanotes.quaderno.editor

import dev.pampa.pampanotes.core.quaderno.model.NotePage
import java.util.IdentityHashMap

/**
 * Whether something on these pages is linked to a voice. It is asked at every letter and at every stroke, which change one
 * page: the others are the same ones as before, and in a book of three hundred they are not looked at again.
 */
internal class AudioLinks {
  private var known = IdentityHashMap<NotePage, Boolean>()

  fun any(pages: List<NotePage>): Boolean {
    val next = IdentityHashMap<NotePage, Boolean>(pages.size)
    var found = false
    for (page in pages) {
      val linked = known[page] ?: (page.text.anchors.isNotEmpty() || page.strokes.any { it.audio != null })
      next[page] = linked
      found = found || linked
    }
    known = next
    return found
  }
}
