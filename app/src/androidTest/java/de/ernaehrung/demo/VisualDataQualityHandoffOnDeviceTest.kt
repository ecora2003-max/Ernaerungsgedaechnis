package de.ernaehrung.demo

import android.app.Activity
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.WindowInsets
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import de.ernaehrung.demo.data.local.*
import java.util.regex.Pattern
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VisualDataQualityHandoffOnDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val pkg = target.packageName
    private val editor get() = By.pkg(pkg).clazz("android.widget.EditText")
    private fun text(value: String) = By.pkg(pkg).text(value)
    private fun mark(event: String) = Log.i("EG_VISUAL", "quality_$event ${SystemClock.elapsedRealtimeNanos()}")

    private fun requireRecordingEmulator() {
        assertEquals("true", InstrumentationRegistry.getArguments().getString("eg_visual_runtime"))
        assertEquals(35, Build.VERSION.SDK_INT)
        assertEquals("1", device.executeShellCommand("getprop ro.kernel.qemu").trim())
        assertTrue(device.displayHeight > device.displayWidth)
        for (key in listOf(Settings.Global.WINDOW_ANIMATION_SCALE, Settings.Global.TRANSITION_ANIMATION_SCALE,
            Settings.Global.ANIMATOR_DURATION_SCALE)) {
            assertEquals(key, 1f, Settings.Global.getFloat(target.contentResolver, key, -1f), 0f)
        }
        instrumentation.uiAutomation.adoptShellPermissionIdentity(android.Manifest.permission.ACCESS_NETWORK_STATE)
        try {
            assertNull(target.getSystemService(ConnectivityManager::class.java).activeNetwork)
        } finally {
            instrumentation.uiAutomation.dropShellPermissionIdentity()
        }
    }

    private fun reveal(selector: BySelector, down: Boolean = true, requireSwipe: Boolean = false,
                       alternative: BySelector? = null): UiObject2 {
        val deadline = SystemClock.uptimeMillis() + 18_000
        var swipedInDirection = false
        do {
            try {
                val area = device.awaitVisualNode(By.pkg(pkg).scrollable(true), 5_000) {
                    it.visibleBounds.width() > device.displayWidth / 2
                }.visibleBounds
                val item = listOfNotNull(selector, alternative).firstNotNullOfOrNull { candidate ->
                    device.findObjects(candidate).firstOrNull { !it.visibleBounds.isEmpty }
                }
                val bounds = item?.visibleBounds
                if (item != null && bounds != null && bounds.top >= area.top + 2 && bounds.bottom <= area.bottom - 2) {
                    assertTrue("Expected physical scroll to $selector", !requireSwipe || swipedInDirection)
                    return item
                }
                val forward = if (bounds == null) down else bounds.top >= area.top + 2
                val top = area.top + area.height() / 4
                val bottom = area.bottom - area.height() / 4
                assertTrue(device.swipe(area.centerX(), if (forward) bottom else top,
                    area.centerX(), if (forward) top else bottom, 30))
                if (forward == down) swipedInDirection = true
                device.waitForIdle(180)
            } catch (_: StaleObjectException) {
                // Look the row up again after navigation or a moving layout.
            }
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("No visible $selector in the viewport, down=$down")
    }

    private fun tap(item: UiObject2) {
        val point = item.visibleCenter
        assertTrue(device.click(point.x, point.y))
    }

    private fun back() = tap(device.awaitVisualNode(By.pkg(pkg).desc("Zurück"), 5_000))

    private fun ime(scenario: ActivityScenario<Activity>, expected: Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        do {
            var visible: Boolean? = null
            scenario.onActivity { visible = it.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) }
            if (visible == expected) return
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Expected keyboard visible=$expected")
    }

    private fun dayValue(label: String, value: String, section: IntRange) {
        // The day and meal have the same nutrient labels. Keep both texts inside the day summary.
        val pattern = Pattern.compile("(?s)^" + Pattern.quote(label) + "(?:[\\s,]+" + Pattern.quote(value) + ")?$")
        val row = device.awaitVisualNode(By.pkg(pkg).text(pattern), 5_000) {
            val bounds = it.visibleBounds
            bounds.top in section && bounds.bottom in section
        }
        if (row.text != label) return
        val left = row.visibleBounds
        device.awaitVisualNode(text(value), 5_000) {
            val right = it.visibleBounds
            right.left >= left.right && right.top < left.bottom && right.bottom > left.top
        }
    }

    @Test fun followCurrentProductIssueAndHistoricalDayWithoutSavingTheDraft() = runBlocking {
        requireRecordingEmulator()
        val db = FoodDatabase.localSandbox(target)
        val dao = db.foodDao()
        assertEquals("Requires a fresh synthetic emulator", 0, dao.operationCount())
        val store = FoodStore(db)
        val name = "Synthetische Qualitätsware"
        val day = "2019-06-19"
        val original = ProductInput(name, source = Source.LABEL, quality = Quality.CONFIRMED)
            .withNutrients(Nutrient.entries.associateWith { when (it) {
                Nutrient.ENERGY -> null
                Nutrient.PROTEIN -> 1.5
                else -> 0.0
            } })
        val previous = store.rememberProduct("quality-route-v1", original)
        val identity = requireNotNull(dao.version(previous)).productId
        store.consume("quality-route-meal", ConsumptionInput(previous, day, "Historische Testmahlzeit", 100_000), true)
        store.setDayStatus("quality-route-complete", day, DayStatus.COMPLETE, store.dayNutrition(day).snapshot, true)
        val current = store.rememberProduct("quality-route-v2",
            original.withNutrients(Nutrient.entries.associateWith { if (it == Nutrient.PROTEIN) null else 0.0 }),
            identity, "Neue synthetische Etikettfassung", previous)
        // A different currently complete product must stay out of the filtered catalog.
        val control = store.rememberProduct("quality-route-control", ProductInput("Synthetische Kontrollware")
            .withNutrients(Nutrient.entries.associateWith { 0.0 }))
        val recipe = RecipeInput("Synthetische Rezeptprüfung", 2_000,
            listOf(RecipeItemInput(current, 111_375, "RAW / PIECE · 3 Stück × 37,125 g/Stück (bestätigt)"),
                RecipeItemInput(control, null)), "Schneiden")
        store.saveRecipe("quality-other-recipe", recipe.copy(ingredients =
            listOf(recipe.ingredients.first(), RecipeItemInput(control, 80_000))))
        val recipeVersion = store.saveRecipe("quality-target-recipe", recipe)
        val roomBefore = store.captureBackup(pkg, fitnessIncluded = true, confirmed = true).tables
        val versionsBefore = dao.allVersions()
        val dayBefore = store.dayNutrition(day)
        val operationsBefore = dao.operationCount()
        assertEquals(previous, dayBefore.meals.single().event.productVersionId)
        assertNull(dayBefore.totals[Nutrient.ENERGY].knownAmount)
        assertEquals(DayStatus.COMPLETE, dayBefore.status)
        val config = Configurator.getInstance()
        val normalIdle = config.waitForIdleTimeout
        try {
            config.waitForIdleTimeout = 200
            val launch = requireNotNull(target.packageManager.getLaunchIntentForPackage(pkg))
            mark("launch_begin")
            ActivityScenario.launch<Activity>(launch).use { scenario ->
                try {
                    device.awaitVisualNode(text("Bekannte Produkte: 2"), 10_000)
                    mark("home_ready")
                    mark("menu_tap")
                    tap(device.awaitVisualNode(text("Mehr"), 5_000))
                    device.awaitVisualNode(text("Deine Arbeitsbereiche"), 8_000)
                    mark("menu_ready")
                    mark("menu_scroll_begin")
                    val open = reveal(text("Datenqualität"), requireSwipe = true)
                    mark("entry_ready")
                    mark("open")
                    tap(open)
                    reveal(text("2 aktuelle Produkte · 0 Chargen mit aktivem Bestand · 1 belegter Ernährungstag"))
                    reveal(text("Produktnährwerte: 1 offener Prüfpunkt"))
                    mark("product_count_ready")
                    mark("issue_inspect")
                    reveal(text("Bezug: $current"))
                    device.awaitVisualNode(text("Nicht überliefert: Protein"), 5_000)
                    device.awaitVisualNode(text(name), 5_000)
                    mark("product_issue_ready")
                    mark("catalog_tap")
                    tap(reveal(text("Produkt im Katalog prüfen")))
                    reveal(editor.textContains(identity))
                    mark("catalog_filtered")
                    mark("version_inspect")
                    reveal(text("Produkt: $identity\nVersion: $current"))
                    mark("current_version_ready")
                    mark("editor_inspect")
                    val form = reveal(text("Produkt speichern / neue Version"), down = false)
                    mark("editor_restored")
                    mark("editor_tap")
                    tap(form)
                    tap(reveal(text("Produkt")))
                    val option = text("$name · $identity")
                    device.awaitVisualMenuAction(option, 5_000)
                    mark("picker_ready")
                    mark("product_choose")
                    tap(device.awaitVisualNode(option, 5_000))
                    reveal(editor.textContains(name))
                    mark("product_selected")
                    mark("draft_focus")
                    val protein = "Protein in g · optional"
                    val label = reveal(text(protein), alternative = editor.hintContains(protein)).visibleBounds
                    val emptyProtein = device.awaitVisualNode(editor, 5_000) {
                        it.visibleBounds.contains(label.centerX(), label.centerY()) &&
                            (it.text.isNullOrBlank() || it.text == protein)
                    }
                    tap(emptyProtein)
                    ime(scenario, true)
                    device.awaitVisualNode(editor.focused(true), 5_000)
                    mark("ime_ready")
                    mark("draft_edit")
                    device.executeShellCommand("input text 7.5")
                    device.awaitVisualNode(editor.focused(true).text("7.5"), 5_000)
                    device.pressBack()
                    ime(scenario, false)
                    reveal(editor.text("7.5"))
                    assertNull(dao.version(current)?.proteinGrams)
                    assertEquals(versionsBefore, dao.allVersions())
                    mark("draft_ready")
                    mark("discard_back")
                    back()
                    reveal(text("Produktnährwerte: 1 offener Prüfpunkt"))
                    reveal(text("Bezug: $current"))
                    device.awaitVisualNode(text("Nicht überliefert: Protein"), 5_000)
                    mark("issue_restored")
                    mark("days_tap")
                    tap(reveal(text("Ernährungstage · 1"), down = false))
                    reveal(text("Ungeklärte Beiträge: Energie"))
                    device.awaitVisualNode(text(day), 5_000)
                    mark("day_issue_ready")
                    mark("day_open")
                    tap(reveal(text("Diesen Ernährungstag prüfen")))
                    reveal(text("Erfassung vollständig bestätigt"))
                    device.awaitVisualNode(text(day), 5_000) { it.className != "android.widget.EditText" }
                    mark("day_ready")
                    mark("coverage_inspect")
                    val next = reveal(text("Weitere Tagesnährwerte & Datenqualität")).visibleBounds.top
                    val section = device.awaitVisualNode(text("Mahlzeiten ohne Uhrzeit: 1"), 5_000).visibleBounds.bottom..next
                    dayValue("Energie", "Unbekannt", section)
                    dayValue("Protein", "1,5 g", section)
                    assertEquals(dayBefore, store.dayNutrition(day))
                    mark("historical_values_ready")
                    mark("return_back")
                    back()
                    reveal(text("Ernährungstage: 1 offener Prüfpunkt"), down = false)
                    reveal(text("Ungeklärte Beiträge: Energie"))
                    device.awaitVisualNode(text(day), 5_000)
                    assertEquals(versionsBefore, dao.allVersions())
                    assertEquals(operationsBefore, dao.operationCount())
                    assertEquals(1, dao.activeConsumptionCount())
                    assertTrue(dao.purchases().isEmpty() && dao.stockMovementSnapshotRows().isEmpty())
                    mark("day_issue_restored")
                    mark("quantity_tap")
                    tap(reveal(text("Mengen & Einheiten · 1"), down = false))
                    val recipeReference = text("Bezug: $recipeVersion / 1")
                    reveal(recipeReference)
                    device.awaitVisualNode(text("Synthetische Rezeptprüfung · Synthetische Kontrollware"), 5_000)
                    mark("recipe_issue_ready")
                    mark("ingredient_tap")
                    tap(reveal(text("Rezeptfassung prüfen")))
                    val amountLabel = "Rezeptmenge Zutat 2 in g"
                    fun emptyAmount(): UiObject2 = device.awaitVisualNode(editor, 8_000, amountLabel) { field ->
                        val bounds = field.visibleBounds
                        field.isEnabled && (field.text.isNullOrBlank() || field.text == amountLabel) &&
                            (field.hint == amountLabel || field.text == amountLabel ||
                                device.findObjects(text(amountLabel)).any { labelNode ->
                                    val label = labelNode.visibleBounds
                                    !label.isEmpty && bounds.contains(label.centerX(), label.centerY())
                                })
                    }
                    // Navigation itself must reveal the specific empty field, with its actual article.
                    emptyAmount()
                    device.awaitVisualNode(text("Synthetische Kontrollware · v1 · g · ${control.take(8)}"), 5_000)
                    ime(scenario, false)
                    mark("ingredient_ready")
                    mark("amount_focus")
                    tap(emptyAmount())
                    ime(scenario, true)
                    device.awaitVisualNode(editor.focused(true), 5_000)
                    mark("amount_ime_ready")
                    mark("amount_edit")
                    device.executeShellCommand("input text 35")
                    device.awaitVisualNode(editor.focused(true).text("35"), 5_000)
                    assertTrue(device.pressBack())
                    ime(scenario, false)
                    device.awaitVisualNode(editor.text("35"), 5_000)
                    assertNull(dao.ingredients(recipeVersion).single { it.position == 1 }.amount)
                    mark("quantity_draft_ready")
                    mark("ingredient_back")
                    // UiAutomator can return false after delivering Back. Prove the restored issue on screen.
                    device.pressBack()
                    reveal(recipeReference)
                    device.awaitVisualNode(text("Synthetische Rezeptprüfung · Synthetische Kontrollware"), 5_000)
                    assertEquals(roomBefore, store.captureBackup(pkg, fitnessIncluded = true, confirmed = true).tables)
                    mark("ingredient_issue_restored")
                } finally {
                    device.preserveVisualFrameStats(target)
                }
                device.recordVisualPostroll()
            }
        } finally {
            config.waitForIdleTimeout = normalIdle
        }
        Unit
    }
}
