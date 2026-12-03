package de.ernaehrung.demo

import android.app.Activity
import android.graphics.Rect
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.view.WindowInsets
import androidx.room.Room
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
class VisualUnidentifiedMealOnDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val pkg = target.packageName
    private val editor get() = By.pkg(pkg).clazz("android.widget.EditText")
    private val approve = "Tatsächlich gegessen · lokal speichern"
    private val book = "Verzehr lokal buchen"
    private fun text(label: String) = By.pkg(pkg).text(label)
    private fun contains(label: String) = By.pkg(pkg).textContains(label)
    private fun mark(event: String) = Log.i("EG_VISUAL", "neutral_$event ${SystemClock.elapsedRealtimeNanos()}")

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

    private fun reveal(first: BySelector, down: Boolean = true, alternative: BySelector? = null,
                       requireSwipe: Boolean = false): UiObject2 {
        val deadline = SystemClock.uptimeMillis() + 15_000
        val minWidth = device.displayWidth / 2
        val scrollable = By.pkg(pkg).scrollable(true)
        val selectors = listOfNotNull(first, alternative)
        var swipedInDirection = false
        while (true) {
            try {
                val area = device.findObjects(scrollable).firstNotNullOfOrNull { item ->
                    item.visibleBounds.takeIf { !it.isEmpty && it.width() > minWidth }
                }
                if (area != null) {
                    val found = selectors.firstNotNullOfOrNull { selector ->
                        device.findObjects(selector).firstNotNullOfOrNull { item ->
                            item.visibleBounds.takeUnless { it.isEmpty }?.let { bounds -> item to bounds }
                        }
                    }
                    val row = found?.second
                    if (found != null && row != null && row.top >= area.top + 2 && row.bottom <= area.bottom - 2) {
                        assertTrue("Expected a physical scroll to $first, down=$down", !requireSwipe || swipedInDirection)
                        return found.first
                    }
                    if (SystemClock.uptimeMillis() >= deadline) break
                    val forward = if (row == null) down else row.top >= area.top + 2
                    // Nudge a clipped target into view. A long drag can pass the adjacent editor fields.
                    val distance = if (row == null) area.height() * 3 / 10 else area.height() / 12
                    val start = area.centerY() + if (forward) distance else -distance
                    assertTrue(device.swipe(area.centerX(), start, area.centerX(), 2 * area.centerY() - start, 28))
                    if (forward == down) swipedInDirection = true
                    // findObjects begins by waiting for UiAutomation idle before another bounds sample.
                    continue
                }
            } catch (_: StaleObjectException) {
                // Re-read bounds when an animated layout replaces its accessibility nodes.
            }
            if (SystemClock.uptimeMillis() >= deadline) break
            SystemClock.sleep(50)
        }
        throw AssertionError("Could not reveal $first while scrolling down=$down")
    }

    private fun awaitReopenedDay(day: String, gapFold: String, unknownMeal: String, measuredMeal: String) {
        val status = "Erfassung teilweise"
        val count = "2 aktive Verzehre"
        val before = setOf("Deine lokale Ernährung", "Tag anzeigen")
        val after = setOf(gapFold, "Tatsächlichen Verzehr erfassen", "Tatsächlich erfasst", unknownMeal, measuredMeal)
        val labels = before + after + listOf(day, status, count)
        val selector = By.pkg(pkg).text(Pattern.compile(labels.joinToString("|", transform = Pattern::quote)))
        val deadline = SystemClock.uptimeMillis() + 15_000
        var previous: List<Rect>? = null
        do {
            try {
                val page = device.awaitVisualNode(By.pkg(pkg).scrollable(true), 3_000) { node ->
                    node.visibleBounds.width() > device.displayWidth / 2 && node.visibleBounds.height() > device.displayHeight / 2
                }
                val area = page.visibleBounds
                val seen = page.findObjects(selector).mapNotNull { item ->
                    val label = item.text ?: return@mapNotNull null
                    val bounds = item.visibleBounds
                    if (bounds.isEmpty || !area.contains(bounds)) return@mapNotNull null
                    if (label == day && item.selfOrAncestorMatches { it.className == "android.widget.EditText" }) null
                    else label to bounds
                }.toMap()
                val rows = listOfNotNull(seen[day], seen[status], seen[count])
                if (rows.size == 3 && rows.all { it.top > area.top && it.bottom < area.bottom } &&
                    rows.zipWithNext().all { (upper, lower) -> upper.bottom <= lower.top }) {
                    if (previous == rows) return
                    previous = rows
                    SystemClock.sleep(80)
                    continue
                }
                previous = null
                // A transitioning menu or a busy screen is no basis for a gesture. Once on
                // the diary, the fields above and the details below bound the requested card.
                if (seen.isEmpty()) {
                    SystemClock.sleep(80)
                    continue
                }
                val towardEarlier = (seen[day] == null && (seen[status] != null || seen[count] != null)) ||
                    (rows.isEmpty() && after.any { it in seen }) || rows.any { it.top <= area.top }
                val distance = if (rows.isEmpty()) area.height() / 6 else area.height() / 12
                val start = if (towardEarlier) area.centerY() - distance else area.centerY() + distance
                assertTrue(device.swipe(area.centerX(), start, area.centerX(), 2 * area.centerY() - start, 36))
                device.waitForIdle(180)
            } catch (_: StaleObjectException) {
                previous = null
            }
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("No stable, visible partial day $day with two recorded meals")
    }

    private fun tap(node: UiObject2) {
        val point = node.visibleCenter
        assertTrue(device.click(point.x, point.y))
    }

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

    private fun edit(scenario: ActivityScenario<Activity>, selector: BySelector, value: String, label: String, down: Boolean = true) {
        tap(reveal(selector, down, alternative = editor.hintContains(label)))
        device.awaitVisualNode(editor.focused(true), 5_000)
        ime(scenario, true)
        assertTrue(device.pressKeyCode(KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON))
        device.executeShellCommand("input text $value")
        device.awaitVisualNode(editor.focused(true).textContains(value), 5_000)
        device.pressBack()
        ime(scenario, false)
    }

    private fun choice(label: String, selected: Boolean) = device.awaitVisualNode(text(label), 5_000) { item ->
        item.selfOrAncestorMatches { it.isClickable && it.isEnabled } &&
            item.selfOrAncestorMatches { it.isSelected || it.isCheckable && it.isChecked } == selected
    }

    private fun awaitRevealedState(selector: BySelector, down: Boolean = true, matches: (UiObject2) -> Boolean): UiObject2 {
        val item = reveal(selector, down)
        try {
            if (matches(item)) return item
        } catch (_: StaleObjectException) {
            // Wait for the replacement node with the same required state.
        }
        return device.awaitVisualNode(selector, 5_000, matches = matches)
    }

    private fun consent(checked: Boolean, down: Boolean = true) = awaitRevealedState(text(approve), down) { item ->
        item.selfOrAncestorMatches { it.isCheckable && it.isChecked == checked }
    }

    private fun visibleQuantity(value: String) {
        val label = reveal(text("Menge")).visibleBounds
        device.awaitVisualNode(text(value), 5_000) {
            val bounds = it.visibleBounds
            bounds.left >= label.right && label.top < bounds.bottom && label.bottom > bounds.top
        }
    }

    @Test fun recordUnidentifiedMealsWithUnknownAmountAndMeasuredVolume() = runBlocking {
        requireRecordingEmulator()
        val db = FoodDatabase.localSandbox(target)
        val dao = db.foodDao()
        val store = FoodStore(db)
        val day = AppCalendar.today().toString()
        val unknownLabel = "Bistroessen"
        val measuredLabel = "Bistrogetraenk"
        val nameField = "Mahlzeit / Beschreibung"
        val amountField = "Gegessene Menge · optional"
        val unknownFood = "Artikel unbekannt · ohne Zuordnung"
        val gapFold = "Weitere Tagesnährwerte & Datenqualität"
        suspend fun assertCounts(meals: Int) {
            assertEquals(meals, dao.operationCount())
            assertEquals(meals, dao.activeConsumptionCount())
            db.openHelper.readableDatabase.query("SELECT (SELECT COUNT(*) FROM products) + (SELECT COUNT(*) FROM consumption_allocations)").use {
                assertTrue(it.moveToFirst())
                assertEquals(0L, it.getLong(0))
            }
            assertTrue(dao.allVersions().isEmpty())
            assertTrue(dao.planningBatches().isEmpty())
            assertTrue(dao.stockMovementSnapshotRows().isEmpty())
        }
        assertCounts(0)
        val config = Configurator.getInstance()
        val usualIdle = config.waitForIdleTimeout
        try {
            config.waitForIdleTimeout = 200
            mark("launch_begin")
            ActivityScenario.launch<Activity>(requireNotNull(target.packageManager.getLaunchIntentForPackage(pkg))).use { scenario ->
                try {
                    device.awaitVisualNode(text("Bekannte Produkte: 0"), 10_000)
                    mark("home_ready")
                    mark("more_tap")
                    tap(device.awaitVisualNode(text("Mehr"), 5_000))
                    device.awaitVisualNode(text("Deine Arbeitsbereiche"), 8_000)
                    mark("menu_ready")
                    mark("nutrition_tap")
                    tap(reveal(text("Ernährung")))
                    reveal(text("0 aktive Verzehre"))
                    mark("empty_day_ready")
                    mark("editor_open")
                    tap(reveal(text("Tatsächlichen Verzehr erfassen")))
                    tap(reveal(text(unknownFood)))
                    reveal(text("Beschreibung genügt. Ohne Artikelzuordnung bleiben die Nährwerte unbekannt."))
                    mark("unidentified_ready")
                    mark("description_edit")
                    edit(scenario, text(nameField), unknownLabel, nameField)
                    consent(false)
                    assertCounts(0)
                    mark("unknown_draft_ready")
                    mark("unconfirmed_book")
                    tap(reveal(text(book)))
                    reveal(contains("Nicht gespeichert. Tatsächlichen Verzehr bestätigen."), down = false)
                    assertCounts(0)
                    mark("rejection_ready")
                    mark("first_consent")
                    tap(consent(false))
                    consent(true)
                    mark("first_consent_ready")
                    mark("first_book")
                    tap(reveal(text(book)))
                    reveal(text("Kein Artikel zugeordnet"))
                    visibleQuantity("Unbekannt")
                    val first = store.dayNutrition(day).meals.single()
                    assertEquals(unknownLabel, first.event.meal)
                    assertNull(first.event.productVersionId)
                    assertNull(first.event.amount)
                    assertNull(first.unit)
                    assertCounts(1)
                    mark("unknown_meal_ready")
                    mark("new_operation")
                    tap(reveal(text("Neuen Vorgang beginnen"), down = false))
                    consent(false)
                    assertCounts(1)
                    mark("second_draft_ready")
                    mark("volume_edit")
                    edit(scenario, editor.textContains(unknownLabel), measuredLabel, nameField, down = false)
                    edit(scenario, text(amountField), "125", amountField)
                    awaitRevealedState(text(book)) { it.selfOrAncestorMatches { node -> !node.isEnabled } }
                    assertCounts(1)
                    mark("unit_required_ready")
                    mark("unit_tap")
                    tap(reveal(text("g"), down = false))
                    choice("g", true)
                    tap(consent(false))
                    consent(true)
                    mark("volume_approved")
                    mark("unit_correct")
                    tap(reveal(text("ml"), down = false))
                    choice("ml", true)
                    consent(false)
                    assertCounts(1)
                    mark("fresh_consent_ready")
                    mark("second_consent")
                    tap(consent(false))
                    consent(true)
                    mark("second_consent_ready")
                    mark("second_book")
                    tap(reveal(text(book)))
                    reveal(text("125 ml"))
                    assertCounts(2)
                    mark("measured_meal_ready")
                    mark("back_tap")
                    tap(device.awaitVisualNode(By.pkg(pkg).desc("Zurück"), 5_000))
                    device.awaitVisualNode(text("Mehr"), 5_000) { item ->
                        item.selfOrAncestorMatches { it.isSelected }
                    }
                    device.awaitVisualMenuAction(text("Ernährung"), 5_000)
                    mark("menu_restored")
                    mark("reopen_tap")
                    tap(reveal(text("Ernährung")))
                    awaitReopenedDay(day, gapFold, unknownLabel, measuredLabel)
                    mark("reopened_day_ready")
                    mark("meal_inspect")
                    reveal(text(measuredLabel))
                    reveal(text("125 ml"))
                    val reopened = Room.databaseBuilder(target, FoodDatabase::class.java, FoodDatabase.TEST_DATABASE_NAME).build()
                    try {
                        val report = FoodStore(reopened).dayNutrition(day)
                        assertEquals(DayStatus.PARTIAL, report.status)
                        assertEquals(first, report.meals.single { it.event.id == first.event.id })
                        val measured = report.meals.single { it.event.meal == measuredLabel }
                        assertNull(measured.event.productVersionId)
                        assertEquals(125_000L, measured.event.amount)
                        assertEquals(BaseUnit.MILLILITRE, measured.unit)
                        assertTrue(measured.nutrition.values.values.all { it.gaps == setOf(NutritionGap.UNIDENTIFIED_FOOD) })
                        assertTrue(report.totals.values.values.all {
                            it.knownAmount == null && it.missingCount == 2 &&
                                it.gaps == setOf(NutritionGap.UNIDENTIFIED_FOOD, NutritionGap.UNKNOWN_AMOUNT)
                        })
                    } finally { reopened.close() }
                    mark("measured_value_ready")
                    mark("gaps_scroll_begin")
                    reveal(text(gapFold), down = false, requireSwipe = true)
                    mark("gap_fold_ready")
                    mark("gaps_tap")
                    tap(reveal(text(gapFold)))
                    val foodGap = "Für mindestens eine Mahlzeit ist kein Artikel zugeordnet."
                    val amountGap = "Mindestens eine Menge ist ungeklärt."
                    reveal(text(foodGap))
                    reveal(text(amountGap))
                    device.awaitVisualNode(text(foodGap), 5_000)
                    assertCounts(2)
                    mark("coverage_ready")
                } finally {
                    device.preserveVisualFrameStats(target)
                }
                device.recordVisualPostroll()
            }
        } finally {
            config.waitForIdleTimeout = usualIdle
        }
        Unit
    }
}
