package de.ernaehrung.demo

import android.app.Activity
import android.graphics.Rect
import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.view.WindowInsets
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import de.ernaehrung.demo.data.local.FoodDatabase
import java.util.regex.Pattern
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VisualTimedFefoMealOnDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val pkg = target.packageName
    private val editor get() = By.pkg(pkg).clazz("android.widget.EditText")
    private val approve = "Tatsächlich gegessen · lokal speichern"
    private val book = "Verzehr lokal buchen"
    private val timeLabel = "Verzehrzeit (Berlin) HH:MM · optional"
    private fun text(label: String) = By.pkg(pkg).text(label)
    private fun contains(label: String) = By.pkg(pkg).textContains(label)
    private fun mark(event: String) = Log.i("EG_VISUAL", "fefo_$event ${SystemClock.elapsedRealtimeNanos()}")

    private fun verifyEnvironment() {
        assertEquals("true", InstrumentationRegistry.getArguments().getString("eg_visual_runtime"))
        assertEquals(35, Build.VERSION.SDK_INT)
        assertEquals("1", device.executeShellCommand("getprop ro.kernel.qemu").trim())
        assertTrue(device.displayHeight > device.displayWidth)
        listOf(Settings.Global.WINDOW_ANIMATION_SCALE, Settings.Global.TRANSITION_ANIMATION_SCALE,
            Settings.Global.ANIMATOR_DURATION_SCALE).forEach { key ->
            assertEquals(key, 1f, Settings.Global.getFloat(target.contentResolver, key, -1f), 0f)
        }
        instrumentation.uiAutomation.adoptShellPermissionIdentity(android.Manifest.permission.ACCESS_NETWORK_STATE)
        try {
            assertNull(target.getSystemService(ConnectivityManager::class.java).activeNetwork)
        } finally {
            instrumentation.uiAutomation.dropShellPermissionIdentity()
        }
    }

    private fun viewport() = device.awaitVisualNode(By.pkg(pkg).scrollable(true), 5_000) {
        val bounds = it.visibleBounds
        bounds.width() > device.displayWidth / 2 && bounds.height() > device.displayHeight / 4
    }.visibleBounds

    private fun swipePage(towardLater: Boolean, bounds: Rect = viewport()) {
        val top = bounds.top + bounds.height() / 4
        val bottom = bounds.bottom - bounds.height() / 4
        assertTrue(device.swipe(bounds.centerX(), if (towardLater) bottom else top,
            bounds.centerX(), if (towardLater) top else bottom, 28))
        device.waitForIdle(180)
    }

    private fun reveal(selector: BySelector, later: Boolean = true, alternative: BySelector? = null): UiObject2 {
        val deadline = SystemClock.uptimeMillis() + 15_000
        do {
            try {
                val area = viewport()
                val node = listOfNotNull(selector, alternative).firstNotNullOfOrNull { target ->
                    device.findObjects(target).firstOrNull { !it.visibleBounds.isEmpty }
                }
                val bounds = node?.visibleBounds
                if (bounds != null && bounds.top >= area.top + 2 && bounds.bottom <= area.bottom - 2) return node
                swipePage(if (bounds == null) later else bounds.top >= area.top + 2, area)
            } catch (_: StaleObjectException) {
                // Query again after the animated scroll replaces an accessibility node.
            }
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Could not reveal $selector")
    }

    private fun tap(node: UiObject2) {
        val point = node.visibleCenter
        assertTrue(device.click(point.x, point.y))
    }

    private fun keyboard(scenario: ActivityScenario<Activity>, visible: Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        do {
            var actual: Boolean? = null
            scenario.onActivity { actual = it.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) }
            if (actual == visible) return
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Expected software keyboard visible=$visible")
    }

    private fun edit(scenario: ActivityScenario<Activity>, label: String, value: String, later: Boolean = true,
        selector: BySelector = text(label), keepKeyboard: Boolean = false) {
        val target = reveal(selector, later, editor.hintContains(label))
        val targetField = generateSequence(target) { it.parent }.firstOrNull { it.className == "android.widget.EditText" }
        tap(target)
        device.awaitVisualNode(editor.focused(true), 5_000, "focused field '$label'") { field ->
            val bounds = field.visibleBounds
            field == targetField || field.hint.orEmpty().contains(label) || field.text.orEmpty().contains(label) ||
                device.findObjects(text(label)).any { title ->
                    val box = title.visibleBounds
                    !box.isEmpty && bounds.contains(box.centerX(), box.centerY())
                }
        }
        keyboard(scenario, true)
        // All passed values are controlled synthetic ASCII input, including the Berlin clock and date.
        assertTrue(device.pressKeyCode(KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON))
        device.executeShellCommand("input text $value")
        device.awaitVisualNode(editor.focused(true).textContains(value), 5_000)
        if (!keepKeyboard) {
            device.pressBack()
            keyboard(scenario, false)
        }
    }

    private fun consent(checked: Boolean): UiObject2 {
        fun matches(node: UiObject2) = node.selfOrAncestorMatches { it.isCheckable && it.isChecked == checked }
        val row = reveal(text(approve))
        try {
            if (matches(row)) return row
        } catch (_: StaleObjectException) {
            // The tap may replace the checkbox. Read its actual state again.
        }
        return device.awaitVisualNode(text(approve), 5_000, matches = ::matches)
    }

    @Test fun reviewTimedFefoAndBookOnlyAfterFreshConsent() = runBlocking {
        verifyEnvironment()
        val db = FoodDatabase.localSandbox(target)
        val dao = db.foodDao()
        assertEquals("Fresh, isolated recording emulator required", 0, dao.operationCount())
        val fixture = timedFefoFixture(db)
        val before = dao.operationCount()
        val date = fixture.day.toString()
        val config = Configurator.getInstance()
        val normalIdle = config.waitForIdleTimeout
        try {
            config.waitForIdleTimeout = 200
            mark("launch_begin")
            ActivityScenario.launch<Activity>(requireNotNull(target.packageManager.getLaunchIntentForPackage(pkg))).use { scenario ->
                try {
                    device.awaitVisualNode(text("Bekannte Produkte: 1"), 10_000)
                    mark("home_ready")
                    mark("menu_tap")
                    tap(device.awaitVisualNode(text("Mehr"), 5_000))
                    device.awaitVisualNode(text("Deine Arbeitsbereiche"), 8_000)
                    mark("menu_ready")
                    mark("nutrition_tap")
                    tap(reveal(text("Ernährung")))
                    reveal(text("Deine lokale Ernährung"))
                    mark("nutrition_ready")
                    mark("day_edit")
                    edit(scenario, "Tag JJJJ-MM-TT", date, selector = editor.text(Pattern.compile("(?s).*[0-9]{4}-[0-9]{2}-[0-9]{2}.*")))
                    tap(reveal(text("Tag anzeigen")))
                    reveal(text("0 aktive Verzehre"))
                    device.awaitVisualNode(text(date), 5_000) { it.className != "android.widget.EditText" }
                    mark("day_ready")
                    mark("editor_open")
                    tap(reveal(text("Tatsächlichen Verzehr erfassen")))
                    tap(reveal(text("Bestand nach FEFO")))
                    tap(reveal(contains("Verzehr-Artikelversion")))
                    val product = text("${fixture.product} · v1 · g · ${fixture.version.take(8)}")
                    tap(device.awaitVisualNode(product, 5_000) { option ->
                        option.selfOrAncestorMatches { it.isClickable && it.isEnabled }
                    })
                    device.awaitVisualNode(contains(fixture.product), 5_000)
                    mark("product_ready")
                    mark("amount_edit")
                    // The two adjacent fields belong to one input phase. Keep the real IME
                    // open for the amount, then close it before inspecting the FEFO proposal.
                    edit(scenario, "Mahlzeit / Beschreibung", "Fruehstueck", keepKeyboard = true)
                    edit(scenario, "Gegessene Menge in g", "25")
                    reveal(text("25 g · Keller · ${fixture.late}"))
                    assertEquals(before, dao.operationCount())
                    mark("date_proposal_ready")
                    mark("approve_tap")
                    tap(consent(false))
                    consent(true)
                    mark("date_approved")
                    mark("time_scroll_begin")
                    swipePage(towardLater = false)
                    val timeSection = "Verzehrzeit und Erfassungsqualität"
                    val scrollable = UiScrollable(UiSelector().packageName(pkg).scrollable(true))
                    assertTrue(scrollable.scrollIntoView(UiSelector().packageName(pkg).text(timeSection)))
                    tap(reveal(text(timeSection), later = false))
                    reveal(text(timeLabel), alternative = editor.hintContains(timeLabel))
                    mark("time_options_ready")
                    mark("time_edit")
                    edit(scenario, timeLabel, "09:00")
                    reveal(text("25 g · Speisekammer · ${fixture.older}"))
                    reveal(text("Verbrauchsdatum: ${fixture.day.plusDays(3)} · MHD: unbekannt"))
                    reveal(contains("${fixture.late}: Zugang erst nach der Verzehrzeit"))
                    consent(false)
                    assertEquals(before, dao.operationCount())
                    mark("historical_ready")
                    mark("invalid_edit")
                    edit(scenario, timeLabel, "9:0", later = false, selector = editor.textContains("09:00"))
                    reveal(text("Verzehrzeit als HH:MM eingeben."))
                    reveal(text(book))
                    device.awaitVisualNode(text(book), 5_000) { it.selfOrAncestorMatches { ancestor -> !ancestor.isEnabled } }
                    assertEquals(before, dao.operationCount())
                    mark("invalid_ready")
                    mark("repair_edit")
                    edit(scenario, timeLabel, "09:00", later = false, selector = editor.textContains("9:0"))
                    reveal(text("25 g · Speisekammer · ${fixture.older}"))
                    consent(false)
                    mark("fresh_approval_ready")
                    mark("confirm_tap")
                    tap(consent(false))
                    consent(true)
                    mark("confirmed")
                    mark("book_tap")
                    tap(reveal(text(book)))
                    val offset = fixture.day.atTime(9, 0).atZone(java.time.ZoneId.of("Europe/Berlin")).offset.id
                    reveal(text("09:00 (UTC$offset)"))
                    fixture.assertRecorded(db, before)
                    mark("booked")
                } finally {
                    device.preserveVisualFrameStats(target)
                }
                device.recordVisualPostroll()
            }
        } finally {
            config.waitForIdleTimeout = normalIdle
        }
        // The host also requires AndroidJUnitRunner's terminal success. This separate status
        // distinguishes completed postroll and Activity cleanup from a lost runner response.
        instrumentation.sendStatus(2, Bundle().apply {
            putLong("EG_FEFO_POSTROLL_ACTIVITY_CLOSED_NS", SystemClock.elapsedRealtimeNanos())
        })
        Unit
    }
}
