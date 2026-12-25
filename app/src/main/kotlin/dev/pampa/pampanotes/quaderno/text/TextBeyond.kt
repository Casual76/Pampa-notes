package dev.pampa.pampanotes.quaderno.text

import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.text.CutWords
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor

/** D79 · Words of the same text which are chosen on other pages too. While they are [visible] every command of this view is for all of them. */
internal interface TextBeyond {
  val visible: Boolean
  /** A photo is between them: it cannot go away with the words. */
  val hasPhoto: Boolean
  fun words(): PageText?
  /** The same words in the text of their pages, for who may have to put them back. */
  fun whole(): CutWords?
  fun change(action: PageTextEditor.() -> Unit): Boolean
  fun erase(): Boolean
  /** Shift and an arrow, where this page ends. */
  fun extend(edge: TextEdge): Boolean
  /** The whole text, when this page is already chosen from the beginning to the end. */
  fun everything(): Boolean
  fun collapse(toStart: Boolean)
  fun clear()
  fun selectionMoved(start: Int, end: Int)
}
