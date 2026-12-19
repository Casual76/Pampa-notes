package dev.pampa.pampanotes.quaderno.tools

import android.app.Application
import android.content.Context
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.FluidLanguage
import dev.antigravity.fluidengine.ui.fluid.FluidColorPickerStrings
import dev.antigravity.fluidengine.ui.fluid.fluidColorName
import dev.antigravity.fluidengine.ui.fluid.FluidColorPickerTags
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.FluidRecentColors
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.input.WheelPlacement
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.quaderno.WheelQuickAction
import dev.pampa.pampanotes.ui.theme.PampaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Lotto AG · Le scelte della ruota (D08, D47, D59, D66). Dati inventati, nessun file, nessun dispositivo. Le prove passano
 * dalla semantica (quello che TalkBack legge e tocca), non dalla geometria, che qui non cambia.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w800dp-h900dp-mdpi")
class WheelChoicesTest {
  @get:Rule val rule = createComposeRule()
  private val context = ApplicationProvider.getApplicationContext<Context>()
  private var tools by mutableStateOf(NotebookTools())
  private var recents by mutableStateOf(FluidRecentColors())
  private var epoch by mutableIntStateOf(0)
  private var placement by mutableStateOf(WheelPlacement(ScreenPoint(400.0, 400.0), ScreenPoint(400.0, 400.0), 116.0))
  private var back: OnBackPressedDispatcher? = null
  private val log = mutableListOf<String>()

  private fun s(id: Int) = context.getString(id)

  private fun show(fontScale: Float = 1f, eyedropper: Boolean = true) {
    rule.setContent {
      PampaTheme(settings = EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        back = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
        CompositionLocalProvider(
          LocalDensity provides Density(1f, fontScale),
          LocalFluidGlassModalHostState provides host,
        ) {
          Box(Modifier.fillMaxSize()) {
            key(epoch) {
              NotebookWheel(
                placement = placement, tools = tools, onTools = { tools = it }, dark = false,
                canUndo = true, canRedo = true, onUndo = { log += "annulla" }, onRedo = { log += "ripeti" },
                onDismiss = { log += "chiudi" }, recents = recents,
                onEyedropper = if (eyedropper) ({ log += "contagocce" }) else null,
                quickAction = WheelQuickAction.RULER, onQuickAction = { log += "rapida" },
              )
            }
            FluidGlassModalHost(state = host, backdrop = null)
          }
        }
      }
    }
    rule.waitForIdle()
  }

  /** Riapre la ruota da capo, come un nuovo rilascio del tasto dopo averla chiusa. */
  private fun reopen() {
    rule.runOnIdle { epoch++ }
    rule.waitForIdle()
  }

  private fun SemanticsNode.label() = config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString() ?: "?"
  private fun SemanticsNode.state() = config.getOrNull(SemanticsProperties.StateDescription)
  private fun SemanticsNode.isSelected() = config.getOrNull(SemanticsProperties.Selected) == true

  private fun titles(): List<String> = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.PaneTitle))
    .fetchSemanticsNodes().map { it.config[SemanticsProperties.PaneTitle] }

  /** I comandi della pagina, in ordine, senza il centro (Chiudi la ruota). */
  private fun commands(): List<SemanticsNode> {
    rule.waitForIdle()
    return rule.onAllNodes(hasClickAction()).fetchSemanticsNodes().filter { it.label() != s(R.string.qtools_close) }
  }

  private fun tap(label: String) {
    val node = rule.onNode(hasContentDescription(label) and hasClickAction())
    runCatching { node.performScrollTo() }
    node.performSemanticsAction(SemanticsActions.OnClick)
    rule.waitForIdle()
  }

  private fun tap(label: Int) = tap(s(label))

  // ── D08 · Le quattro penne senza preferiti ─────────────────────────────────────────────────────────────────────

  @Test fun everyPenIsReachableWithoutFavorites() {
    ToolPreferences(context).saveFavorites(emptyList())
    tools = NotebookTools(selected = EditorTool.HIGHLIGHTER)
    show()
    // Da un altro strumento il comando Penna sceglie subito la penna, come prima: nessuna pagina in mezzo.
    tap(R.string.qtools_pen)
    rule.runOnIdle { assertEquals(EditorTool.PEN, tools.selected) }
    assertEquals(listOf(s(R.string.qtools_wheel)), titles())
    // Ritoccata quando è già quella in uso, apre le punte.
    tap(R.string.qtools_pen)
    assertEquals(listOf(s(R.string.qtools_pen)), titles())
    val tips = commands().map { it.label() }
    assertEquals(listOf(s(R.string.qtools_back)) + penStyles.values.map { s(it) }, tips)
    val chosen = commands().single { it.isSelected() }
    assertEquals(s(R.string.qtools_pressure), chosen.label())
    assertNotNull("la punta scelta dice colore e spessore", chosen.state())
    for ((brush, name) in penStyles) {
      if (titles() != listOf(s(R.string.qtools_pen))) tap(R.string.qtools_pen)
      tap(name)
      rule.runOnIdle {
        assertEquals(EditorTool.PEN, tools.selected)
        assertEquals(brush, tools.pen.brush)
        // Colore e spessore restano, come nella striscia del pannello.
        assertEquals(0xff000000.toInt(), tools.pen.color)
        assertEquals(3.5f, tools.pen.width, 0f)
      }
      assertEquals("dopo la scelta si torna alla ruota", listOf(s(R.string.qtools_wheel)), titles())
    }
    assertTrue(log.isEmpty())
  }

  @Test fun penTipsAreReachableInTheLinearWheelToo() {
    placement = WheelPlacement(ScreenPoint(0.0, 0.0), ScreenPoint(90.0, 90.0), 90.0)
    show(fontScale = 2f)
    tap(R.string.qtools_pen)
    tap(R.string.qtools_monoline)
    rule.runOnIdle { assertEquals(Brush.MONOLINE, tools.pen.brush) }
    // Indietro dalla pagina delle punte torna alla ruota e non la chiude.
    tap(R.string.qtools_pen)
    rule.runOnIdle { back!!.onBackPressed() }
    rule.waitForIdle()
    assertEquals(listOf(s(R.string.qtools_wheel)), titles())
    assertTrue(log.isEmpty())
  }

  // ── Lo spessore esatto, anche fuori dalle posizioni ────────────────────────────────────────────────────────────

  @Test fun theExactSizeIsMarkedEvenBetweenPositions() {
    val cases = listOf(
      Triple("gomma di serie", NotebookTools(selected = EditorTool.ERASER), "16"),
      Triple("evidenziatore di serie", NotebookTools(selected = EditorTool.HIGHLIGHTER), "23"),
      Triple("matita 3,5", NotebookTools(pen = PenPreset(Brush.PENCIL, 0xff000000.toInt(), 3.5f)), "3,5"),
      Triple("penna 4,5", NotebookTools(pen = PenPreset(Brush.FOUNTAIN, 0xff000000.toInt(), 4.5f)), "4,5"),
      Triple("penna di serie", NotebookTools(), "3,5"),
    )
    show()
    for ((name, t, value) in cases) {
      rule.runOnIdle { tools = t }
      reopen()
      val label = s(if (t.selected == EditorTool.ERASER) R.string.qtools_radius else R.string.qtools_width)
      tap(label)
      val dots = commands().filter { it.config.getOrNull(SemanticsProperties.Selected) != null }
      val chosen = dots.filter { it.isSelected() }
      assertEquals("$name: una posizione scelta", 1, chosen.size)
      assertEquals(context.getString(R.string.qtools_size_value, label, value), chosen.single().label())
      val preset = t.tipSizes.any { kotlin.math.abs(it - t.tipSize) < 0.05f }
      assertEquals("$name: posizioni", if (preset) t.tipSizes.size else t.tipSizes.size + 1, dots.size)
      // In ordine di spessore: la posizione in più sta fra le vicine.
      val sizes = dots.map { it.label().substringAfterLast(", ").replace(',', '.').toFloat() }
      assertEquals(sizes.sorted(), sizes)
      assertTrue(commands().size <= 13)
      // Toccarla non cambia niente e torna alla ruota.
      tap(chosen.single().label())
      rule.runOnIdle { assertEquals(t, tools) }
      assertEquals(listOf(s(R.string.qtools_wheel)), titles())
      // Anche il comando della pagina principale dice il valore, per TalkBack.
      assertEquals("$name: il comando dice il valore", value, commands().single { it.label() == label }.state())
    }
    // Una posizione vera continua a cambiare lo spessore.
    rule.runOnIdle { tools = NotebookTools(selected = EditorTool.ERASER) }
    reopen()
    tap(R.string.qtools_radius)
    tap(context.getString(R.string.qtools_size_value, s(R.string.qtools_radius), "22"))
    rule.runOnIdle { assertEquals(22f, tools.eraserRadius, 0f) }
  }

  @Test fun theTapeKeepsItsThreeMaxima() {
    for (thickness in TapeThickness.entries) {
      tools = NotebookTools(selected = EditorTool.TAPE).let { it.withTipSize(thickness.width) }
      if (thickness == TapeThickness.entries.first()) show() else reopen()
      tap(R.string.qtools_width)
      val dots = commands().filter { it.config.getOrNull(SemanticsProperties.Selected) != null }
      assertEquals(TapeThickness.entries.map { s(it.label) }, dots.map { it.label() })
      assertEquals(s(thickness.label), dots.single { it.isSelected() }.label())
      rule.runOnIdle { back!!.onBackPressed() }
      rule.waitForIdle()
      // Il comando Spessore non ripete il nome: lo dice il centro, una volta sola (NotebookToolsTest).
      assertEquals(null, commands().single { it.label() == s(R.string.qtools_width) }.state())
      val center = rule.onAllNodes(hasContentDescription(s(R.string.qtools_close))).fetchSemanticsNodes().single()
      assertTrue(center.state()!!.startsWith(s(thickness.label)))
    }
  }

  // ── I colori restano al loro posto ─────────────────────────────────────────────────────────────────────────────

  private val violet = Color(0xFF8E44AD)
  private val orange = Color(0xFFFF8800)
  private val brown = Color(0xFF795548)
  private val pink = Color(0xFFFF69B4)

  private fun colorDots(): List<String> {
    val skip = setOf(s(R.string.qtools_back), s(R.string.qlotto4_eyedropper), otherColor())
    return commands().map { it.label() }.filter { it !in skip }
  }

  private fun otherColor() = FluidColorPickerStrings.of(
    FluidLanguage.Italian,
  ).custom

  @Test fun colorsKeepTheirPlacesAndTheFourRecentsStay() {
    recents = FluidRecentColors(listOf(violet, orange, brown, pink))
    show()
    tap(R.string.qtools_color)
    val first = colorDots()
    assertEquals("6 fissi + 4 recenti", 10, first.size)
    assertTrue("al più 13 comandi oltre al centro", commands().size <= 13)
    val names = { c: Color -> fluidColorName(c, FluidLanguage.Italian) }
    for (c in listOf(violet, orange, brown, pink)) assertTrue("recente ${names(c)}", names(c) in first)
    // Si sceglie un colore rapido (il blu), poi un recente (il rosa): la ruota resta aperta e i posti non cambiano.
    for (pick in listOf(Color(0xFF007AFF), pink)) {
      if (pick != Color(0xFF007AFF)) tap(R.string.qtools_color)
      val index = first.indexOf(names(pick))
      val node = rule.onAllNodes(hasClickAction()).fetchSemanticsNodes().filter {
        it.label() !in setOf(s(R.string.qtools_back), s(R.string.qlotto4_eyedropper), otherColor(), s(R.string.qtools_close))
      }[index]
      rule.onNode(SemanticsMatcher("dot $index") { it.id == node.id }).performSemanticsAction(SemanticsActions.OnClick)
      rule.waitForIdle()
      rule.runOnIdle { assertEquals(pick.toArgb(), tools.pen.color) }
      tap(R.string.qtools_color)
      assertEquals("dopo ${names(pick)}", first, colorDots())
      assertEquals(names(pick), commands().single { it.isSelected() }.label())
      rule.runOnIdle { back!!.onBackPressed() }
      rule.waitForIdle()
    }
    // Alla riapertura i colori fissi restano dov'erano e i quattro recenti ci sono ancora tutti.
    reopen()
    tap(R.string.qtools_color)
    val again = colorDots()
    assertEquals(first.take(6), again.take(6))
    assertEquals(first.toSet(), again.toSet())
  }

  // ── Il selettore completo del pannello, dalla ruota ────────────────────────────────────────────────────────────

  // Il selettore disegna una scacchiera in un ImageBitmap: serve la grafica nativa di Robolectric, come nell'engine.
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  @Test fun theFullPickerOpensFromTheColorsPage() {
    show()
    tap(R.string.qtools_color)
    val command = commands().single { it.label() == otherColor() }
    assertEquals("il comando dice il colore in uso", "nero", command.state())
    tap(otherColor())
    rule.mainClock.advanceTimeBy(600)
    rule.waitForIdle()
    rule.onNodeWithTag(FluidColorPickerTags.Picker).assertExists()
    // La ruota resta sotto, sulla pagina Colore, e non si è chiusa.
    assertTrue(titles().toString(), s(R.string.qtools_color) in titles())
    assertTrue(log.isEmpty())
    // Una casella della griglia: il colore va sulla punta subito.
    val cell = rule.onAllNodes(SemanticsMatcher("casella") {
      it.config.getOrNull(SemanticsProperties.Role) == androidx.compose.ui.semantics.Role.RadioButton &&
        it.config.getOrNull(SemanticsProperties.ContentDescription) != null && it.config.getOrNull(SemanticsActions.OnClick) != null
    }).fetchSemanticsNodes().first { n ->
      generateSequence(n.parent) { it.parent }.any { p -> p.config.getOrNull(SemanticsProperties.TestTag) == FluidColorPickerTags.Grid }
    }
    rule.onNode(SemanticsMatcher("cella") { it.id == cell.id }).performSemanticsAction(SemanticsActions.OnClick)
    rule.waitForIdle()
    val picked = rule.runOnIdle { tools.pen.color }
    assertFalse("il colore è cambiato", picked == NotebookTools().pen.color)
    // Indietro chiude il foglio, non la ruota: il colore nuovo entra nei recenti e la ruota torna alla pagina principale.
    rule.runOnIdle { back!!.onBackPressed() }
    rule.mainClock.advanceTimeBy(800)
    rule.waitForIdle()
    rule.onNodeWithTag(FluidColorPickerTags.Picker).assertDoesNotExist()
    assertTrue(log.toString(), log.isEmpty())
    assertEquals(listOf(s(R.string.qtools_wheel)), titles())
    rule.runOnIdle { assertEquals(picked, recents.colors.first().toArgb()) }
    // I posti della ruota non cambiano finché è aperta.
    tap(R.string.qtools_color)
    assertEquals("sei fissi, nessun recente all'apertura", 6, colorDots().size)
  }

  @Test fun noPageHasMoreThanThirteenCommands() {
    recents = FluidRecentColors(listOf(violet, orange, brown, pink))
    show()
    val opener = listOf(null, R.string.qtools_color, R.string.qtools_width, R.string.qtools_favorites, R.string.qtools_tools, R.string.qtools_pen)
    for (o in opener) {
      reopen()
      if (o != null) tap(o)
      val n = commands().size
      assertTrue("${o?.let { s(it) } ?: "principale"}: $n comandi", n <= 13)
    }
    // La pagina principale ha gli stessi comandi di prima, nello stesso ordine.
    reopen()
    assertEquals(
      listOf(R.string.qtools_undo, R.string.qtools_favorites, R.string.qtools_redo, R.string.qtools_width,
        R.string.qtools_highlighter, R.string.qtools_tools, R.string.qtools_pen, R.string.qtools_color,
        R.string.qlottoe_wheel_action_ruler).map { s(it) },
      commands().map { it.label() },
    )
  }
}
