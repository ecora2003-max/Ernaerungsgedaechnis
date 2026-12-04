package de.ernaehrung.demo

import android.app.Activity
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import de.ernaehrung.demo.data.local.*
import java.time.LocalDate
import java.util.regex.Pattern
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VisualPlanningShoppingOnDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val pkg = target.packageName
    private val timeout = 12_000L
    private fun text(label: String) = By.pkg(pkg).text(label)
    private fun contains(label: String) = By.pkg(pkg).textContains(label)
    private fun mark(name: String) = Log.i("EG_VISUAL", "planning_shopping_$name ${SystemClock.elapsedRealtimeNanos()}")

    private fun requireRecordingEmulator() {
        assertEquals("true", InstrumentationRegistry.getArguments().getString("eg_visual_runtime"))
        assertEquals(35, Build.VERSION.SDK_INT)
        assertEquals("1", device.executeShellCommand("getprop ro.kernel.qemu").trim())
        assertTrue(device.displayHeight > device.displayWidth)
        for (setting in listOf(Settings.Global.WINDOW_ANIMATION_SCALE, Settings.Global.TRANSITION_ANIMATION_SCALE,
            Settings.Global.ANIMATOR_DURATION_SCALE)) {
            assertEquals(setting, 1f, Settings.Global.getFloat(target.contentResolver, setting, -1f), 0f)
        }
        val automation = instrumentation.uiAutomation
        automation.adoptShellPermissionIdentity(android.Manifest.permission.ACCESS_NETWORK_STATE)
        try {
            assertNull(target.getSystemService(ConnectivityManager::class.java).activeNetwork)
        } finally {
            automation.dropShellPermissionIdentity()
        }
    }

    private fun reveal(selector: BySelector, down: Boolean = true, requireSwipe: Boolean = false) {
        val deadline = SystemClock.uptimeMillis() + 25_000
        val page = By.pkg(pkg).scrollable(true)
        var swipes = 0
        do {
            try {
                val viewport = device.awaitVisualNode(page, timeout) {
                    it.visibleBounds.width() > device.displayWidth / 2
                }.visibleBounds
                val row = device.findObjects(selector).firstOrNull { !it.visibleBounds.isEmpty }?.visibleBounds
                if (row != null && row.top >= viewport.top + 3 && row.bottom <= viewport.bottom - 3) {
                    assertTrue("Expected a visible scroll to $selector", !requireSwipe || swipes > 0)
                    return
                }
                val forward = when {
                    row == null -> down
                    row.top < viewport.top + 3 -> false
                    else -> true
                }
                val nearTop = viewport.top + viewport.height() / 4
                val nearBottom = viewport.bottom - viewport.height() / 4
                assertTrue(device.swipe(viewport.centerX(), if (forward) nearBottom else nearTop,
                    viewport.centerX(), if (forward) nearTop else nearBottom, 35))
                swipes++
                device.waitForIdle(230)
            } catch (_: StaleObjectException) {
                // Re-read the nodes after the current animation.
            }
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Could not reveal $selector after $swipes swipes")
    }

    private fun tap(selector: BySelector) {
        val point = device.awaitVisualNode(selector, timeout) {
            it.selfOrAncestorMatches { node -> node.isEnabled && node.isClickable }
        }.visibleCenter
        assertTrue(device.click(point.x, point.y))
    }

    private fun selected(label: String) {
        device.awaitVisualNode(text(label), timeout) {
            it.selfOrAncestorMatches { node -> node.isSelected || (node.isCheckable && node.isChecked) }
        }
    }

    @Test fun inspectRollingPlanningHandoffAndBudgetStatus() = runBlocking {
        requireRecordingEmulator()
        val db = FoodDatabase.localSandbox(target)
        val dao = db.foodDao()
        assertEquals("Isolated empty emulator required", 0, dao.operationCount())
        val store = FoodStore(db)
        val seed = AppCalendar.today()
        val demandDay = seed.plusDays(32).toString()
        val budgetLabel = "Synthetisches Wochenbudget"
        val version = store.rememberProduct("visual-window-item", ProductInput("Synthetische Woche-fünf-Zutat"))
        store.savePlan("visual-window-plan", PlanInput("Synthetischer Bedarf in Woche fünf", demandDay, demandDay,
            listOf(PlanEntryInput("need", demandDay, PlanKind.DIRECT_CONSUMPTION, version, amount = 350_000L,
                unit = BaseUnit.GRAM)), "Synthetischer Zeitfenstervergleich"))
        store.saveBudget("visual-window-budget", BudgetInput(budgetLabel, seed.minusDays(1).toString(),
            seed.plusDays(36).toString(), 500L, true, "Synthetisch bestätigte Grenze"))
        val operations = dao.operationCount()
        val plans = dao.allPlannedEntries()
        val budgets = dao.budgets()
        val idle = Configurator.getInstance()
        val normalTimeout = idle.waitForIdleTimeout
        try {
            idle.waitForIdleTimeout = 250
            val launch = requireNotNull(target.packageManager.getLaunchIntentForPackage(pkg))
            mark("launch_begin")
            ActivityScenario.launch<Activity>(launch).use {
                try {
                    device.awaitVisualNode(text("Bekannte Produkte: 1"), timeout)
                    mark("home_ready")
                    // The home shortcut and the bottom tab both have this label. Use the tab.
                    val tab = device.awaitVisualNode(text("Planung"), timeout) { node ->
                        node.visibleBounds.centerY() > device.displayHeight * 9 / 10 &&
                            node.selfOrAncestorMatches { it.isClickable && it.isEnabled }
                    }.visibleCenter
                    mark("plan_tap")
                    assertTrue(device.click(tab.x, tab.y))
                    device.awaitVisualNode(text("Planung & Bedarf"), timeout)
                    mark("plan_ready")
                    val datePattern = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}")
                    val startField = By.pkg(pkg).clazz("android.widget.EditText")
                        .text(Pattern.compile("(?s).*" + datePattern.pattern() + ".*"))
                    reveal(startField)
                    val match = datePattern.matcher(device.awaitVisualNode(startField, timeout).text)
                    assertTrue(match.find())
                    val first = LocalDate.parse(match.group())
                    assertTrue(first == seed || first == seed.plusDays(1))
                    val end35 = first.plusDays(34)
                    val end28 = first.plusDays(27)
                    mark("select_five_weeks_begin")
                    reveal(text("35 Tage"))
                    tap(text("35 Tage"))
                    selected("35 Tage")
                    mark("plan_five_weeks_selected")
                    val applyPlan = text("Planungszeitraum anzeigen")
                    reveal(applyPlan)
                    mark("plan_apply")
                    tap(applyPlan)
                    val planPeriod = contains("$first bis $end35 · Bestandsstand")
                    reveal(planPeriod)
                    mark("plan_five_weeks_applied")
                    val open = text("Einkauf für $first bis $end35 öffnen")
                    reveal(open)
                    mark("handoff_tap")
                    tap(open)
                    device.awaitVisualNode(text("Aktuelle Angebote & Preisvergleich"), timeout)
                    reveal(text("35 Tage"))
                    selected("35 Tage")
                    mark("shop_five_weeks_selected")
                    mark("shop_five_weeks_scope_begin")
                    reveal(contains("Angezeigt: Bedarf $first–$end35, Einkauf"))
                    mark("shop_five_weeks_applied")
                    mark("need_scroll_begin")
                    reveal(text("Bekannte Fehlmenge: 350 g"), requireSwipe = true)
                    val details = text("Bedarf je Plantermin anzeigen")
                    reveal(details)
                    tap(details)
                    reveal(text("Bedarf 350 g · aus Vorrat 0 g · fehlen 350 g"))
                    mark("need_five_weeks_ready")
                    mark("selector_scroll_begin")
                    reveal(text("28 Tage"), down = false, requireSwipe = true)
                    mark("selector_restored")
                    mark("select_four_weeks_begin")
                    tap(text("28 Tage"))
                    selected("28 Tage")
                    mark("shop_four_weeks_selected")
                    val budgetPicker = contains("Budget für Einkaufsvergleich")
                    reveal(budgetPicker)
                    mark("budget_open")
                    tap(budgetPicker)
                    val budgetChoice = contains(budgetLabel)
                    device.awaitVisualMenuAction(budgetChoice, timeout)
                    mark("budget_picker_ready")
                    mark("budget_choose")
                    tap(budgetChoice)
                    device.awaitVisualNode(budgetChoice, timeout)
                    mark("budget_chosen")
                    val applyShop = text("Einkaufsliste anzeigen")
                    reveal(applyShop)
                    mark("shop_apply")
                    tap(applyShop)
                    reveal(contains("Angezeigt: Bedarf $first–$end28, Einkauf"))
                    mark("shop_four_weeks_applied")
                    mark("budget_scroll_begin")
                    val expenseStatus = contains("nicht vollständig abgeglichen.")
                    reveal(expenseStatus)
                    reveal(contains("Verbleibendes Budget: ungeklärt."))
                    device.awaitVisualNode(expenseStatus, timeout)
                    mark("budget_status_ready")
                    mark("empty_scroll_begin")
                    reveal(contains("Keine aktuelle Produktfehlmenge in diesem Ausschnitt."))
                    assertEquals(plans, dao.allPlannedEntries())
                    assertEquals(budgets, dao.budgets())
                    assertEquals(operations, dao.operationCount())
                    assertTrue(dao.purchases().isEmpty() && dao.planningBatches().isEmpty())
                    assertEquals(0, dao.activeConsumptionCount())
                    mark("empty_four_weeks_ready")
                } finally {
                    device.preserveVisualFrameStats(target)
                }
                device.recordVisualPostroll()
            }
        } finally {
            idle.waitForIdleTimeout = normalTimeout
        }
        Unit
    }
}
