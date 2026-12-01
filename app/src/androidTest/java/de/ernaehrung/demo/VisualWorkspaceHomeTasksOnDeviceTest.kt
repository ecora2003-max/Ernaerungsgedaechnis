package de.ernaehrung.demo

import android.content.ComponentName
import android.content.Intent
import android.graphics.Rect
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
import de.ernaehrung.demo.data.local.*
import java.util.regex.Pattern
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VisualWorkspaceHomeTasksOnDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val pkg = target.packageName
    private val page get() = UiScrollable(UiSelector().packageName(pkg).scrollable(true))
    private val details = "Planung und offene Bons"

    private fun mark(event: String) = Log.i("EG_VISUAL", "home_tasks_$event ${SystemClock.elapsedRealtimeNanos()}")
    private fun text(value: String) = By.pkg(pkg).text(value)
    private fun visible(value: String) = device.awaitVisualNode(text(value), 10_000)

    private fun awaitLauncherHome() {
        val deadline = SystemClock.uptimeMillis() + 10_000
        val componentInWindow = Regex("""\bu0 ([\w.$]+/[\w.$]+)(?=[\s}])""")
        var home: ComponentName? = null
        do {
            val resolved = device.executeShellCommand("cmd package resolve-activity --brief " +
                "-a android.intent.action.MAIN -c android.intent.category.HOME").trim().lineSequence().last()
            home = ComponentName.unflattenFromString(resolved)
            if (home != null && home.packageName != pkg) {
                val launcher = home.packageName
                val surfaceIds = setOf("$launcher:id/workspace", "$launcher:id/hotseat")
                val controlsVisible = try {
                    device.findObjects(By.pkg(launcher).clickable(true).enabled(true)).any { item ->
                        !item.visibleBounds.isEmpty && (!item.text.isNullOrBlank() || !item.contentDescription.isNullOrBlank()) &&
                            item.selfOrAncestorMatches { it.resourceName in surfaceIds && !it.visibleBounds.isEmpty }
                    }
                } catch (_: StaleObjectException) { false }
                if (controlsVisible) {
                    val focused = device.executeShellCommand("dumpsys window displays").lineSequence()
                        .firstOrNull { it.substringBefore('=').trim() == "mCurrentFocus" }.orEmpty()
                    val component = componentInWindow.find(focused)?.groupValues?.get(1)
                    if (component != null && ComponentName.unflattenFromString(component) == home) return
                }
            }
            SystemClock.sleep(100)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("No focused HOME component with a visible launcher workspace or dock: $home")
    }

    private fun reveal(value: String): UiObject2 {
        val until = SystemClock.uptimeMillis() + 15_000
        do {
            try {
                device.findObjects(text(value)).firstOrNull { !it.visibleBounds.isEmpty }?.let { return it }
                if (page.scrollIntoView(UiSelector().packageName(pkg).text(value))) return visible(value)
            } catch (_: StaleObjectException) {
                // A Room result or navigation transition can replace the scroll container.
            }
            SystemClock.sleep(100)
        } while (SystemClock.uptimeMillis() < until)
        throw AssertionError("Cannot scroll to '$value'")
    }

    private fun tap(value: String) {
        val center = reveal(value).visibleCenter
        assertTrue("Touch rejected on '$value'", device.click(center.x, center.y))
    }

    private fun revealForward(value: String, requiredLabel: String? = null, clickable: Boolean = false): Rect {
        val labels = listOfNotNull(value, requiredLabel)
        val matches = By.pkg(pkg).text(Pattern.compile(labels.joinToString("|", transform = Pattern::quote)))
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (true) {
            var viewport: Rect? = null
            try {
                val container = device.findObjects(By.pkg(pkg).scrollable(true)).firstOrNull {
                    it.visibleBounds.height() > device.displayHeight / 2
                }
                if (container != null) {
                    val bounds = container.visibleBounds
                    val visibleLabels = container.findObjects(matches).mapNotNull { item ->
                        val label = item.text ?: return@mapNotNull null
                        val target = if (clickable) {
                            generateSequence(item) { it.parent }.firstOrNull { it.isClickable && it.isEnabled }
                                ?: return@mapNotNull null
                        } else item
                        val row = target.visibleBounds
                        if (!row.isEmpty && row.top > bounds.top && row.bottom < bounds.bottom) label to row else null
                    }.toMap()
                    if (visibleLabels.keys.containsAll(labels)) return visibleLabels.getValue(value)
                    viewport = bounds
                }
            } catch (_: StaleObjectException) {
                // The exact receipt's Room result can replace the accessibility tree.
            }
            if (SystemClock.uptimeMillis() >= deadline) break
            if (viewport == null) {
                SystemClock.sleep(100)
            } else {
                // The review, original-text fold and its contents follow the draft list in order.
                val x = viewport.centerX()
                val y = viewport.centerY()
                assertTrue(device.swipe(x, y, x, y - viewport.height() / 4, 44))
                device.waitForIdle(300)
            }
        }
        throw AssertionError("Cannot reveal '$value' while scrolling forward in the receipt view")
    }

    private fun reopenHomeDetails() {
        reveal(details)
        // The home fold exposes its actual direction on the title row. Searching the whole
        // page for a hidden child moves the title away before the subsequent tap.
        var previous: Pair<Rect, Boolean>? = null
        device.awaitVisualNode(text(details), 5_000, "stable home details toggle") { title ->
            val row = generateSequence(title) { it.parent }.firstOrNull { it.isClickable && it.isEnabled }
                ?: return@awaitVisualNode false
            val bounds = row.visibleBounds
            fun shows(description: String): Boolean = row.contentDescription == description ||
                row.findObjects(By.pkg(pkg).desc(description)).any { child ->
                    val icon = child.visibleBounds
                    !icon.isEmpty && bounds.contains(icon.centerX(), icon.centerY())
                }
            val closed = shows("Aufklappen")
            val open = shows("Zuklappen")
            if (open == closed) {
                previous = null
                return@awaitVisualNode false
            }
            val sample = bounds to closed
            val stable = sample == previous
            previous = sample
            stable
        }
        val (bounds, closed) = requireNotNull(previous)
        if (closed) assertTrue("Touch rejected on the collapsed home details", device.click(bounds.centerX(), bounds.centerY()))
    }

    private fun count(label: String, expected: String) {
        reveal(label)
        device.awaitVisualNode(text(expected), 10_000, "'$expected' in the row '$label'") { value ->
            val name = device.findObject(text(label))?.visibleBounds
            val number = value.visibleBounds
            name != null && number.left >= name.right &&
                number.top < name.bottom && number.bottom > name.top
        }
    }

    private fun requireRecordingEmulator() {
        assertEquals("true", InstrumentationRegistry.getArguments().getString("eg_visual_runtime"))
        assertEquals(35, Build.VERSION.SDK_INT)
        assertEquals("1", device.executeShellCommand("getprop ro.kernel.qemu").trim())
        assertTrue(device.displayHeight > device.displayWidth)
        for (scale in listOf(Settings.Global.WINDOW_ANIMATION_SCALE, Settings.Global.TRANSITION_ANIMATION_SCALE,
            Settings.Global.ANIMATOR_DURATION_SCALE)) {
            assertEquals(scale, 1f, Settings.Global.getFloat(target.contentResolver, scale, -1f), 0f)
        }
        instrumentation.uiAutomation.adoptShellPermissionIdentity(android.Manifest.permission.ACCESS_NETWORK_STATE)
        try {
            assertNull(target.getSystemService(ConnectivityManager::class.java).activeNetwork)
        } finally {
            instrumentation.uiAutomation.dropShellPermissionIdentity()
        }
    }

    @Test fun openAppliedPlanningAndSelectTheCorrectPendingReceiptWithoutBooking() = runBlocking {
        requireRecordingEmulator()
        val db = FoodDatabase.localSandbox(target)
        val dao = db.foodDao()
        assertEquals("Empty recording sandbox required", 0, dao.operationCount())
        val store = FoodStore(db)
        val today = AppCalendar.today()
        val start = today.toString()
        val past = today.minusDays(1).toString()
        val needDay = today.plusDays(1).toString()
        val end = today.plusDays(6).toString()
        val version = store.rememberProduct("home-product", ProductInput("Synthetische Startseitenzutat"))
        store.consume("home-actual", ConsumptionInput(version, start, "Tatsächlicher Verzehr", 25_000), true)
        val recipe = store.saveRecipe("home-recipe", RecipeInput("Synthetischer Topf", 6_000,
            listOf(RecipeItemInput(version, 300_000)), "Garen"))
        store.savePlan("home-plan", PlanInput("Startseitenplan", past, end, listOf(
            PlanEntryInput("cook", past, PlanKind.PREPARATION, recipeVersionId = recipe, amount = 6_000, unit = BaseUnit.PORTION),
            PlanEntryInput("portion", needDay, PlanKind.PREPARED_PORTION, amount = 1_000, unit = BaseUnit.PORTION, preparationKey = "cook"),
            PlanEntryInput("need", needDay, PlanKind.DIRECT_CONSUMPTION, version, amount = 350_000, unit = BaseUnit.GRAM)
        ), "Synthetische Planung mit ausgebliebener Zubereitung"))
        val original = "ZWEITER TESTMARKT\n01.01.2026\nREIS 3,00\nSUMME 3,00"
        val first = store.saveReceiptScan("home-a01", "ERSTER TESTMARKT\n01.01.2026\nBROT 1,00\nSUMME 1,00", "MANUAL_TEXT")
        val second = store.saveReceiptScan("home-b02", original, "MANUAL_TEXT")
        val discarded = store.saveReceiptScan("home-z03", "DRITTER TESTMARKT\n01.01.2026\nTOFU 2,00\nSUMME 2,00", "MANUAL_TEXT")
        store.discardReceiptScan("discard-home", discarded, "Kein Einkauf", true)
        val plan = store.planningReport(start, end)
        assertEquals(2, plan.entries.size)
        assertEquals(350_000L, plan.shopping.single().knownMissing)
        assertTrue(plan.hasUnknownRequirements)
        val operations = dao.operationCount()
        val drafts = dao.receiptScans()
        val discardedResolution = requireNotNull(dao.scanResolution(discarded))

        val launch = requireNotNull(target.packageManager.getLaunchIntentForPackage(pkg))
        assertEquals(Intent.ACTION_MAIN, launch.action)
        assertTrue(launch.hasCategory(Intent.CATEGORY_LAUNCHER))
        val component = requireNotNull(launch.component)
        assertEquals(pkg, component.packageName)
        assertEquals(MainActivity::class.java.name, component.className)
        val config = Configurator.getInstance()
        val oldIdle = config.waitForIdleTimeout
        try {
            config.waitForIdleTimeout = 200
            assertTrue(device.pressHome())
            awaitLauncherHome()
            mark("launch_begin")
            // Android's ordinary launcher intent and task flags, without an instrumentation-only entry point.
            val response = device.executeShellCommand("am start -W -a android.intent.action.MAIN " +
                "-c android.intent.category.LAUNCHER -f 0x10200000 -n ${component.flattenToShortString()}")
            assertTrue(response, response.lineSequence().any { it.trim() == "Status: ok" })
            val started = response.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("Activity:") }
            assertTrue(response, started?.substringAfter("Activity:")?.trim() in
                setOf(component.flattenToShortString(), component.flattenToString()))
            try {
                visible("Bekannte Produkte: 1")
                count("Chargen mit Bestand", "0")
                count("Verzehre am $start", "1")
                reveal(details)
                mark("home_ready")
                mark("details_tap")
                tap(details)
                reveal("Planzeitraum $start bis $end")
                count("Geplante Einträge", "2")
                count("Artikel mit bekannter Fehlmenge", "1")
                reveal("Weitere Fehlmengen sind ungeklärt.")
                count("Offene Bonentwürfe", "2")
                mark("counts_ready")
                mark("plan_tap")
                tap("Planung ansehen")
                visible("Planung & Bedarf")
                reveal("$start bis $end · Bestandsstand ${plan.asOf}")
                mark("plan_ready")
                mark("plan_back")
                device.pressBack()
                reopenHomeDetails()
                count("Offene Bonentwürfe", "2")
                mark("home_restored")
                mark("receipts_tap")
                tap("Bonentwürfe auswählen")
                visible("Erkennung")
                val camera = "Bon fotografieren · lokal"
                val anchor = reveal(camera).visibleBounds
                mark("chooser_ready")
                mark("list_scroll_begin")
                val viewport = device.awaitVisualNode(By.pkg(pkg).scrollable(true), 10_000).visibleBounds
                val high = viewport.top + viewport.height() / 4
                val low = viewport.bottom - viewport.height() / 4
                assertTrue(device.swipe(viewport.centerX(), low, viewport.centerX(), high, 32))
                device.waitForIdle(300)
                val moved = device.findObject(text(camera))?.visibleBounds
                assertTrue("The receipt list did not physically move", moved == null || moved.isEmpty || moved.top < anchor.top)
                // With no automatic selection, the discarded last draft is the end of the chooser.
                page.scrollToEnd(12)
                visible("Verworfen · keine Zahlung")
                assertFalse("Home selected a draft before the user chose one",
                    page.scrollIntoView(UiSelector().packageName(pkg).text("Bonvorschläge prüfen")))
                reveal("Bonentwurf prüfen $first")
                val secondDraft = "Bonentwurf prüfen $second"
                reveal(secondDraft)
                val secondDraftTap = device.awaitVisualNode(text(secondDraft), 5_000) { action ->
                    action.selfOrAncestorMatches { it.isClickable && it.isEnabled }
                }.visibleCenter
                mark("options_ready")
                mark("second_tap")
                assertTrue("Touch rejected on '$secondDraft'", device.click(secondDraftTap.x, secondDraftTap.y))
                revealForward("Bonvorschläge prüfen", "Entwurf $second · Manuelle Texteingabe")
                mark("review_ready")
                val rawAction = "Unveränderten Ausgangstext ansehen"
                val rawBounds = revealForward(rawAction, clickable = true)
                mark("raw_tap")
                assertTrue("Touch rejected on '$rawAction'", device.click(rawBounds.centerX(), rawBounds.centerY()))
                revealForward(original)
                mark("original_ready")
                mark("scan_back")
                device.pressBack()
                reveal(details)
                assertEquals(operations, dao.operationCount())
                assertEquals(drafts, dao.receiptScans())
                assertNull(dao.scanResolution(first))
                assertNull(dao.scanResolution(second))
                assertEquals(discardedResolution, dao.scanResolution(discarded))
                assertEquals(1, dao.activeConsumptionCount())
                assertTrue(dao.purchases().isEmpty())
                assertTrue(dao.stockMovementSnapshotRows().isEmpty())
                mark("unchanged_home")
            } finally {
                device.preserveVisualFrameStats(target)
            }
            device.recordVisualPostroll()
        } finally {
            config.waitForIdleTimeout = oldIdle
        }
        Unit
    }
}
