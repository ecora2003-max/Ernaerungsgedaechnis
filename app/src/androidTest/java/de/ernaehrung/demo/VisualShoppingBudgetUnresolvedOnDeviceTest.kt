package de.ernaehrung.demo

import android.app.Activity
import android.graphics.Rect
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
import androidx.test.uiautomator.UiObject2
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.screens.shoppingCandidateBudgetAfter
import java.util.regex.Pattern
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VisualShoppingBudgetUnresolvedOnDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val pkg = target.packageName
    private fun text(value: String) = By.pkg(pkg).text(value)
    private fun contains(value: String) = By.pkg(pkg).textContains(value)
    private fun mark(event: String) = Log.i("EG_VISUAL", "budget_preview_$event ${SystemClock.elapsedRealtimeNanos()}")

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

    private fun returnToSavedSummary(total: BySelector, subtotal: BySelector, preview: BySelector) {
        fun viewport() = device.awaitVisualNode(By.pkg(pkg).scrollable(true), 3_000) {
            it.visibleBounds.width() > device.displayWidth / 2 && it.visibleBounds.height() > device.displayHeight / 3
        }
        val before = device.awaitVisualNode(preview, 3_000).visibleBounds
        val aboveSummary = By.pkg(pkg).text(Pattern.compile(
            "Bedarf ab JJJJ-MM-TT|Einkaufsliste anzeigen|Packungsbasis und Preis speichern|Budgetobergrenze speichern|Kosten der gespeicherten Auswahl"))
        val deadline = SystemClock.uptimeMillis() + 16_000
        var swiped = false
        var lastRows: Pair<Rect, Rect>? = null
        do {
            try {
                val container = viewport()
                val area = container.visibleBounds
                val cost = device.findObject(preview)?.visibleBounds
                val moved = cost == null || cost.isEmpty || cost.top > before.top
                val part = device.findObject(subtotal)?.visibleBounds
                val full = device.findObject(total)?.visibleBounds
                fun inside(row: Rect) = !row.isEmpty && area.contains(row) && row.top > area.top && row.bottom < area.bottom
                if (swiped && moved && part != null && full != null &&
                    inside(part) && inside(full) && part.bottom <= full.top) {
                    val sample = part to full
                    if (sample == lastRows) return
                    lastRows = sample
                    SystemClock.sleep(80)
                    continue
                }
                lastRows = null
                // The summary is above the preview. A scroll helper's false result does not
                // establish a page boundary on Compose. Use the actual summary row positions.
                val visibleRows = listOfNotNull(part, full).filter { !it.isEmpty }
                val above = visibleRows.isEmpty() && container.findObjects(aboveSummary).any { node ->
                    val label = node.visibleBounds
                    !label.isEmpty && area.contains(label.centerX(), label.centerY())
                }
                val needLaterContent = above || visibleRows.any { it.bottom >= area.bottom } ||
                    (part != null && !part.isEmpty && (full == null || full.isEmpty))
                val distance = if (!above && visibleRows.isEmpty()) area.height() / 5 else area.height() / 10
                val start = if (needLaterContent) area.centerY() + distance else area.centerY() - distance
                val end = 2 * area.centerY() - start
                assertTrue("Return gesture rejected", device.swipe(area.centerX(), start, area.centerX(), end, 36))
                swiped = true
                device.waitForIdle(200)
            } catch (_: StaleObjectException) {
                lastRows = null
            }
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Saved subtotal and unresolved total were not visible together after returning from the preview")
    }

    private fun reveal(
        selector: BySelector,
        requireSwipe: Boolean = false,
        followingRow: BySelector? = null
    ): UiObject2 {
        val deadline = SystemClock.uptimeMillis() + 16_000
        var swiped = false
        do {
            try {
                val area = device.awaitVisualNode(By.pkg(pkg).scrollable(true), 5_000) {
                    it.visibleBounds.width() > device.displayWidth / 2
                }.visibleBounds
                val found = device.findObjects(selector).firstOrNull { !it.visibleBounds.isEmpty }
                val row = found?.visibleBounds
                if (found != null && row != null && row.top >= area.top + 2 && row.bottom <= area.bottom - 2) {
                    assertTrue("Expected physical scroll to $selector", !requireSwipe || swiped)
                    return found
                }
                val passedTarget = row == null && followingRow != null &&
                    device.findObjects(followingRow).any {
                        val bounds = it.visibleBounds
                        !bounds.isEmpty && area.contains(bounds.centerX(), bounds.centerY())
                    }
                val forward = if (row == null) !passedTarget else row.top >= area.top + 2
                // A short drag can stop beside the picker. Its following action also tells us
                // when to reverse if the picker has already run past the top of the viewport.
                val inset = if (followingRow == null) area.height() / 5 else area.height() * 3 / 8
                val high = area.top + inset
                val low = area.bottom - inset
                val steps = if (followingRow == null) 28 else 48
                val start = if (forward) low else high
                val end = if (forward) high else low
                assertTrue(device.swipe(area.centerX(), start, area.centerX(), end, steps))
                swiped = true
                device.waitForIdle(200)
            } catch (_: StaleObjectException) {
                // Re-read the page bounds after a layout transition.
            }
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Could not reveal $selector while inspecting the budget")
    }

    private fun tap(node: UiObject2) {
        val point = node.visibleCenter
        assertTrue(device.click(point.x, point.y))
    }

    @Test fun inspectReconciledBudgetWithAnUnresolvedPreparedPortion() = runBlocking {
        requireRecordingEmulator()
        val db = FoodDatabase.localSandbox(target)
        val dao = db.foodDao()
        assertEquals("Isolated empty emulator required", 0, dao.operationCount())
        val store = FoodStore(db)
        val today = AppCalendar.today()
        val start = today.toString()
        val past = today.minusDays(1).toString()
        val needDay = today.plusDays(1).toString()
        val end = today.plusDays(6).toString()
        val product = store.rememberProduct("budget-preview-product", ProductInput("Synthetische Einkaufszutat"))
        val recipe = store.saveRecipe("budget-preview-recipe", RecipeInput("Synthetischer Topf", 6_000,
            listOf(RecipeItemInput(product, 300_000)), "Garen"))
        store.savePlan("budget-preview-plan", PlanInput("Offene Zubereitung und Produktbedarf", past, end, listOf(
            PlanEntryInput("cook", past, PlanKind.PREPARATION, recipeVersionId = recipe, amount = 6_000, unit = BaseUnit.PORTION),
            PlanEntryInput("portion", needDay, PlanKind.PREPARED_PORTION, amount = 1_000, unit = BaseUnit.PORTION, preparationKey = "cook"),
            PlanEntryInput("need", needDay, PlanKind.DIRECT_CONSUMPTION, product, amount = 350_000, unit = BaseUnit.GRAM)
        ), "Synthetisch · Zubereitung ist ausgeblieben"))
        val savedOffer = store.savePrice("budget-preview-small", PriceInput(product, "Markt A", start, 200_000, 199,
            true, true, "200 g nutzbar", start, end, true, "Synthetische Preisangabe"))
        val cheaper = store.savePrice("budget-preview-large", PriceInput(product, "Markt B", start, 400_000, 350,
            true, true, "400 g nutzbar", start, end, true, "Synthetische Preisangabe"))
        val budgetLabel = "Synthetisches Tagesbudget"
        val budget = store.saveBudget("budget-preview-limit", BudgetInput(budgetLabel, start, start, 500L, true, "Synthetisch festgelegt"))
        val expenses = store.expenseReport(ExpenseScope(start, start))
        store.setExpenseStatus("budget-preview-reconciled", ExpenseStatusInput(expenses.scope, true, expenses.snapshot,
            "Synthetischer Testtag vollständig abgeglichen"), true)
        val scope = ShoppingScope(start, end, start, budget)
        val unmarked = store.shoppingReport(scope).items.single()
        store.markShopping("budget-preview-choice", ShoppingMarkInput(scope, product, savedOffer, false, unmarked.snapshot))
        val before = store.shoppingReport(scope)
        val line = before.items.single()
        assertTrue(store.planningReport(start, end).entries.any { PlanningIssue.PAST_PREPARATION in it.issues })
        assertEquals(0, line.need.unknownRequirements)
        assertTrue(line.issues.isEmpty())
        assertEquals(398L, line.calculatedCostCents)
        assertEquals(398L, before.knownSubtotalCents)
        assertNull(before.estimatedTotalCents)
        assertEquals(0L, before.budget.paidTotalCents)
        assertEquals(500L, before.budget.remainingBudgetCents)
        val alternative = line.quotes.single { it.offer?.id == cheaper }
        assertTrue(alternative.issues.isEmpty())
        assertEquals(350L, alternative.costCents)
        assertNull(shoppingCandidateBudgetAfter(before, line, alternative))
        val operations = dao.operationCount()
        val marks = dao.shoppingMarks(start, end, start)
        val config = Configurator.getInstance()
        val normalIdle = config.waitForIdleTimeout
        try {
            config.waitForIdleTimeout = 200
            val launch = requireNotNull(target.packageManager.getLaunchIntentForPackage(pkg))
            mark("launch_begin")
            ActivityScenario.launch<Activity>(launch).use {
                try {
                    device.awaitVisualNode(text("Bekannte Produkte: 1"), 10_000)
                    mark("home_ready")
                    mark("menu_tap")
                    tap(device.awaitVisualNode(text("Mehr"), 5_000))
                    device.awaitVisualNode(text("Deine Arbeitsbereiche"), 8_000)
                    mark("menu_ready")
                    mark("shopping_tap")
                    tap(reveal(text("Einkaufsvorschläge")))
                    device.awaitVisualNode(text("Aktuelle Angebote & Preisvergleich"), 8_000)
                    mark("shopping_ready")
                    mark("picker_open")
                    // A launch straddling Berlin midnight still uses the same reconciled day and stored mark.
                    if (AppCalendar.today() != today) {
                        val edit = By.pkg(pkg).clazz("android.widget.EditText")
                        for (label in listOf("Bedarf ab JJJJ-MM-TT", "Geplanter Einkaufstag JJJJ-MM-TT")) {
                            val box = reveal(text(label)).visibleBounds
                            val field = device.awaitVisualNode(edit, 5_000) { it.visibleBounds.contains(box.centerX(), box.centerY()) }
                            field.text = start
                        }
                    }
                    val picker = By.pkg(pkg).text(Pattern.compile(
                        ".*(?:Budget für Einkaufsvergleich|Kein Budget gewählt).*", Pattern.DOTALL))
                    val applyScope = text("Einkaufsliste anzeigen")
                    tap(reveal(picker, followingRow = applyScope))
                    val option = contains(budgetLabel)
                    device.awaitVisualMenuAction(option, 5_000)
                    mark("picker_ready")
                    mark("budget_choose")
                    tap(device.awaitVisualNode(option, 5_000))
                    tap(reveal(applyScope))
                    reveal(contains("Angezeigt: Bedarf $start–$end, Einkauf $start"))
                    mark("scope_ready")
                    mark("total_inspect")
                    val subtotal = text("Berechnete Teilsumme: 3,98 €")
                    val total = text("Voraussichtliche Gesamtkosten: Ungeklärt")
                    reveal(total)
                    device.awaitVisualNode(subtotal, 5_000)
                    mark("unknown_total_ready")
                    mark("balance_inspect")
                    val reconciled = text("Ausgaben bis $start vollständig abgeglichen.")
                    val available = text("Verbleibendes Budget: 5,00 €")
                    reveal(available)
                    device.awaitVisualNode(reconciled, 5_000)
                    mark("reconciled_ready")
                    mark("compare_scroll_begin")
                    val best = contains("Günstigste bekannte Packungskosten für diese Fehlmenge: 3,50 € (Markt B).")
                    reveal(best, requireSwipe = true)
                    mark("known_price_ready")
                    mark("reason_inspect")
                    val reason = contains("Budgetausgaben müssen vollständig abgeglichen, Planbedarf geklärt")
                    reveal(reason)
                    device.awaitVisualNode(best, 5_000)
                    mark("unknown_reason_ready")
                    mark("candidate_inspect")
                    val knownLine = contains("Markt B · 1 Packung · 3,50 € für die bekannte Fehlmenge")
                    val choose = text("Packungsalternative prüfen ${cheaper.take(8)}")
                    reveal(choose)
                    device.awaitVisualNode(knownLine, 5_000)
                    // The numeric claim would appear between this exact candidate and its button.
                    assertNull(device.findObject(contains("Rechnerischer Budgetrest nach dieser Wahl:")))
                    assertNull(device.findObject(contains("1,50 €")))
                    mark("candidate_ready")
                    mark("choice_tap")
                    tap(device.awaitVisualNode(choose, 5_000))
                    device.awaitVisualNode(contains("Markt B · 1 Packung · 3,50 € für die bekannte Fehlmenge · Überschuss 50 g · zur Prüfung ausgewählt"), 5_000)
                    val previewCost = text("Kosten dieser Auswahl: 3,50 €")
                    reveal(previewCost)
                    mark("preview_ready")
                    mark("summary_scroll_begin")
                    returnToSavedSummary(total, subtotal, previewCost)
                    assertEquals(marks, dao.shoppingMarks(start, end, start))
                    assertEquals(operations, dao.operationCount())
                    assertTrue(dao.purchases().isEmpty() && dao.allPaidPrices().isEmpty() && dao.planningBatches().isEmpty())
                    assertEquals(0, dao.activeConsumptionCount())
                    mark("saved_total_restored")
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
