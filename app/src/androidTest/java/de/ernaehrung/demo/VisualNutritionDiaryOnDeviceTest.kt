package de.ernaehrung.demo

import android.app.Activity
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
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
import java.time.Instant
import java.util.regex.Pattern
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VisualNutritionDiaryOnDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val pkg = target.packageName
    private val editor get() = By.pkg(pkg).clazz("android.widget.EditText")
    private val approve = "Tatsächlich gegessen · lokal speichern"
    private val book = "Verzehr lokal buchen"
    private fun text(label: String) = By.pkg(pkg).text(label)
    private fun contains(label: String) = By.pkg(pkg).textContains(label)
    private fun mark(event: String) = Log.i("EG_VISUAL", "diary_$event ${SystemClock.elapsedRealtimeNanos()}")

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
        var swipedInDirection = false
        do {
            try {
                val area = device.awaitVisualNode(By.pkg(pkg).scrollable(true), 5_000) {
                    it.visibleBounds.width() > device.displayWidth / 2
                }.visibleBounds
                val found = listOfNotNull(first, alternative).firstNotNullOfOrNull { selector ->
                    device.findObjects(selector).firstOrNull { !it.visibleBounds.isEmpty }
                }
                val row = found?.visibleBounds
                if (found != null && row != null && row.top >= area.top + 2 && row.bottom <= area.bottom - 2) {
                    assertTrue("Expected a physical scroll to $first, down=$down", !requireSwipe || swipedInDirection)
                    return found
                }
                val forward = if (row == null) down else row.top >= area.top + 2
                val high = area.top + area.height() / 5
                val low = area.bottom - area.height() / 5
                assertTrue(device.swipe(area.centerX(), if (forward) low else high, area.centerX(), if (forward) high else low, 28))
                if (forward == down) swipedInDirection = true
                device.waitForIdle(180)
            } catch (_: StaleObjectException) {
                // Re-read bounds when an animated layout replaces its accessibility nodes.
            }
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Could not reveal $first while scrolling down=$down")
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

    private fun edit(scenario: ActivityScenario<Activity>, selector: BySelector, value: String, label: String) {
        tap(reveal(selector, alternative = editor.hintContains(label)))
        device.awaitVisualNode(editor.focused(true), 5_000)
        ime(scenario, true)
        device.pressKeyCode(KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON)
        device.executeShellCommand("input text $value")
        device.awaitVisualNode(editor.focused(true).textContains(value), 5_000)
        device.pressBack()
        ime(scenario, false)
    }

    private fun choice(label: String, selected: Boolean) = device.awaitVisualNode(text(label), 5_000) { item ->
        item.selfOrAncestorMatches { it.isClickable && it.isEnabled } &&
            item.selfOrAncestorMatches { it.isSelected || it.isCheckable && it.isChecked } == selected
    }

    private fun consent(checked: Boolean): UiObject2 {
        reveal(text(approve))
        return device.awaitVisualNode(text(approve), 5_000) { item ->
            item.selfOrAncestorMatches { it.isCheckable && it.isChecked == checked }
        }
    }

    private fun revealDayCoverageBounds(quality: String, untimed: String): IntRange {
        val count = "1 aktiver Verzehr"
        val labels = listOf(count, quality, untimed, "Weitere Tagesnährwerte & Datenqualität")
        val selector = By.pkg(pkg).text(Pattern.compile(labels.joinToString("|", transform = Pattern::quote)))
        val scrollable = By.pkg(pkg).scrollable(true)
        val minWidth = device.displayWidth / 2
        val minHeight = device.displayHeight / 2
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (true) {
            try {
                val page = device.findObjects(scrollable).firstOrNull {
                    val bounds = it.visibleBounds
                    bounds.width() > minWidth && bounds.height() > minHeight
                }
                if (page != null) {
                    val area = page.visibleBounds
                    val seen = page.findObjects(selector).mapNotNull { item ->
                        val label = item.text ?: return@mapNotNull null
                        val bounds = item.visibleBounds
                        if (bounds.isEmpty || !area.contains(bounds)) null else label to bounds
                    }.toMap()
                    val rows = labels.mapNotNull(seen::get)
                    if (rows.size == labels.size && rows.all { it.top >= area.top + 2 && it.bottom <= area.bottom - 2 } &&
                        rows.zipWithNext().all { (upper, lower) -> upper.bottom <= lower.top }) {
                        return rows[2].bottom..rows.last().top
                    }
                    if (SystemClock.uptimeMillis() >= deadline) break
                    if (rows.isNotEmpty()) {
                        // The count can sit above the fixed header while quality and untimed rows are visible.
                        val countBounds = seen[count]
                        val towardEarlier = countBounds == null || countBounds.top < area.top + 2
                        val distance = area.height() / 10
                        val y = area.centerY()
                        val start = if (towardEarlier) y - distance else y + distance
                        assertTrue(device.swipe(area.centerX(), start, area.centerX(), 2 * y - start, 32))
                        continue
                    }
                }
            } catch (_: StaleObjectException) {
                // Re-read the viewport and day anchors after a layout change.
            }
            if (SystemClock.uptimeMillis() >= deadline) break
            SystemClock.sleep(80)
        }
        throw AssertionError("Cannot show the one-meal day summary and its coverage rows together")
    }

    // Compose may expose a nutrient row as one merged text node or as two text columns.
    private fun valueInRow(label: String, value: String, within: IntRange? = null) {
        val combined = Pattern.compile("(?s)^" + Pattern.quote(label) + "(?:[\\s,]+" + Pattern.quote(value) + ")?$")
        val selector = By.pkg(pkg).text(combined)
        val labelNode = if (within == null) reveal(selector) else device.awaitVisualNode(selector, 5_000) {
            val bounds = it.visibleBounds
            bounds.top in within && bounds.bottom in within
        }
        if (labelNode.text != label && labelNode.text.contains(value)) return
        val labelBounds = labelNode.visibleBounds
        device.awaitVisualNode(text(value), 5_000) {
            val bounds = it.visibleBounds
            bounds.left >= labelBounds.right && bounds.top < labelBounds.bottom && bounds.bottom > labelBounds.top
        }
    }

    @Test fun resolveAmbiguousBerlinMealTimeAndShowRecordedQuality() = runBlocking {
        requireRecordingEmulator()
        val db = FoodDatabase.localSandbox(target)
        val dao = db.foodDao()
        assertEquals("Isolated empty emulator required", 0, dao.operationCount())
        val store = FoodStore(db)
        val date = "2020-10-25"
        val product = "Synthetische Tagebuchzutat"
        val version = store.rememberProduct("visual-diary-label", ProductInput(product, energyKcal = 0.0,
            source = Source.LABEL, quality = Quality.CONFIRMED))
        val operations = dao.operationCount()
        assertTrue(store.dayNutrition(date).meals.isEmpty())
        val config = Configurator.getInstance()
        val normalIdle = config.waitForIdleTimeout
        try {
            config.waitForIdleTimeout = 200
            val launch = requireNotNull(target.packageManager.getLaunchIntentForPackage(pkg))
            mark("launch_begin")
            ActivityScenario.launch<Activity>(launch).use { scenario ->
                try {
                    device.awaitVisualNode(text("Bekannte Produkte: 1"), 10_000)
                    mark("home_ready")
                    mark("menu_tap")
                    tap(device.awaitVisualNode(text("Mehr"), 5_000))
                    device.awaitVisualNode(text("Deine Arbeitsbereiche"), 8_000)
                    mark("menu_ready")
                    mark("open")
                    tap(reveal(text("Ernährung")))
                    reveal(text("Deine lokale Ernährung"))
                    mark("page_ready")
                    mark("date_edit")
                    edit(scenario, editor.text(Pattern.compile("(?s).*[0-9]{4}-[0-9]{2}-[0-9]{2}.*")), date, "Tag JJJJ-MM-TT")
                    tap(reveal(text("Tag anzeigen")))
                    reveal(text("0 aktive Verzehre"))
                    device.awaitVisualNode(text(date), 5_000) { it.className != "android.widget.EditText" }
                    mark("day_ready")
                    mark("editor_open")
                    tap(reveal(text("Tatsächlichen Verzehr erfassen")))
                    reveal(text("Datum: $date. Einen anderen Tag oben auswählen."))
                    tap(reveal(contains("Verzehr-Artikelversion")))
                    val option = text("$product · v1 · g · ${version.take(8)}")
                    device.awaitVisualMenuAction(option, 5_000)
                    tap(device.awaitVisualNode(option, 5_000))
                    device.awaitVisualNode(contains(product), 5_000)
                    mark("product_ready")
                    mark("meal_edit")
                    edit(scenario, text("Mahlzeit / Beschreibung"), "Unterwegs", "Mahlzeit / Beschreibung")
                    edit(scenario, text("Gegessene Menge in g"), "100", "Gegessene Menge in g")
                    tap(reveal(text("Verzehrzeit und Erfassungsqualität")))
                    val timeLabel = "Verzehrzeit (Berlin) HH:MM · optional"
                    edit(scenario, text(timeLabel), "02:30", timeLabel)
                    reveal(text("Diese Uhrzeit kommt zweimal vor. Welcher UTC-Versatz gilt?"))
                    reveal(text("+01:00"))
                    choice("+01:00", false)
                    choice("+02:00", false)
                    device.awaitVisualNode(text("Diese Uhrzeit kommt zweimal vor. Welcher UTC-Versatz gilt?"), 5_000)
                    mark("both_offsets_ready")
                    mark("quality_tap")
                    tap(reveal(text("Geschätzt")))
                    choice("Geschätzt", true)
                    mark("quality_ready")
                    mark("first_consent_tap")
                    tap(consent(false))
                    consent(true)
                    mark("first_consent_ready")
                    mark("ambiguous_book_tap")
                    tap(reveal(text(book)))
                    reveal(contains("Diese Uhrzeit kommt zweimal vor. UTC-Versatz ausdrücklich wählen."), down = false)
                    assertEquals(operations, dao.operationCount())
                    assertEquals(0, dao.activeConsumptionCount())
                    mark("rejection_ready")
                    mark("offset_scroll_begin")
                    reveal(text("+01:00"), requireSwipe = true)
                    choice("+01:00", false)
                    choice("+02:00", false)
                    mark("offsets_restored")
                    mark("offset_tap")
                    tap(choice("+01:00", false))
                    choice("+01:00", true)
                    choice("+02:00", false)
                    mark("offset_selected")
                    mark("consent_inspect")
                    consent(false)
                    mark("fresh_consent_required")
                    mark("fresh_consent_tap")
                    tap(consent(false))
                    consent(true)
                    mark("fresh_consent_ready")
                    mark("book_tap")
                    tap(reveal(text(book)))
                    reveal(text("02:30 (UTC+01:00)"))
                    valueInRow("Verzehrzeit (Berlin)", "02:30 (UTC+01:00)")
                    valueInRow("Erfassungsquelle", "Nutzerangabe")
                    valueInRow("Erfassungsqualität", "Geschätzt")
                    mark("meal_recorded")
                    mark("day_scroll_begin")
                    val quality = "Erfassungsqualität der Mahlzeiten · Geschätzt (1)"
                    reveal(text(quality), down = false, requireSwipe = true)
                    val dayRows = revealDayCoverageBounds(quality, "Mahlzeiten ohne Uhrzeit: 0")
                    mark("day_quality_ready")
                    mark("coverage_inspect")
                    // The individual meal repeats these labels. Read the two visible day rows
                    // between their own heading and the next section without scrolling away.
                    valueInRow("Energie", "0 kcal", dayRows)
                    valueInRow("Protein", "Unbekannt", dayRows)
                    val report = store.dayNutrition(date)
                    val meal = report.meals.single()
                    assertEquals(DayStatus.PARTIAL, report.status)
                    assertEquals(version, meal.event.productVersionId)
                    assertEquals("Unterwegs", meal.event.meal)
                    assertEquals(100_000L, meal.event.amount)
                    assertEquals(Instant.parse("2020-10-25T01:30:00Z").toEpochMilli(), meal.event.occurredAt)
                    assertEquals(Source.USER, meal.event.source)
                    assertEquals(Quality.ESTIMATED, meal.event.quality)
                    assertEquals(setOf(Quality.CONFIRMED), meal.nutrition[Nutrient.ENERGY].qualities)
                    assertEquals(0, report.totals[Nutrient.ENERGY].knownAmount!!.signum())
                    assertNull(report.totals[Nutrient.PROTEIN].knownAmount)
                    assertTrue(dao.movements(meal.event.operationId).isEmpty())
                    assertEquals(operations + 1, dao.operationCount())
                    mark("coverage_ready")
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
