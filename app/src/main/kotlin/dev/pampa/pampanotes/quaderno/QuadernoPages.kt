package dev.pampa.pampanotes.quaderno

internal const val LIBRARY_PAGE = "library"
internal const val SETTINGS_PAGE = "settings"

internal fun editorPage(noteId: String) = "editor:$noteId"

/**
 * D50, D55 · Le pagine dell'app, dal fondo: la biblioteca sempre, sopra o le Impostazioni o la nota, che copre tutto
 * anche sul tablet. Indietro toglie l'ultima; dalla biblioteca, dopo le sue viste, si esce.
 */
internal fun quadernoStack(editing: String?, settings: Boolean): List<String> = buildList {
  add(LIBRARY_PAGE)
  if (editing != null) add(editorPage(editing)) else if (settings) add(SETTINGS_PAGE)
}
