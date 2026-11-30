package de.ernaehrung.demo

import android.app.Activity
import android.content.Context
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
import de.ernaehrung.demo.data.local.FoodDatabase
import de.ernaehrung.demo.data.local.FoodStore
import de.ernaehrung.demo.data.local.PrivateRecipeDraftEncryptedImportCheckpoint
import de.ernaehrung.demo.data.local.ProductInput
import de.ernaehrung.demo.data.local.Quality
import de.ernaehrung.demo.data.local.Source
import java.io.File
import java.security.KeyStore
import java.time.OffsetDateTime
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VisualRecipePieceReviewOnDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val pkg = target.packageName
    private val device = UiDevice.getInstance(instrumentation)
    private val editor get() = By.pkg(pkg).clazz("android.widget.EditText")
    private val manualCheck = "Ich habe Katalogzuordnung, Basis, Zustand und angegebene Ausschlüsse unabhängig vom JSON geprüft."
    private val reviewButton = "Geprüfte Vorschau zur separaten Bestätigung"
    private var swipes = 0

    private fun text(label: String) = By.pkg(pkg).text(label)
    private fun mark(name: String) = Log.i("EG_VISUAL", "$name ${SystemClock.elapsedRealtimeNanos()}")
    private fun isSelected(node: UiObject2) = node.selfOrAncestorMatches { it.isSelected || (it.isCheckable && it.isChecked) }

    private fun reveal(selector: BySelector, down: Boolean, matches: (UiObject2) -> Boolean = { true }): UiObject2 {
        val deadline = SystemClock.uptimeMillis() + 18_000
        do {
            val area = device.awaitVisualNode(By.pkg(pkg).scrollable(true), 5_000) {
                it.visibleBounds.width() > device.displayWidth / 2 && it.visibleBounds.height() > device.displayHeight / 2
            }.visibleBounds
            try {
                device.findObjects(selector).firstOrNull { node ->
                    val box = node.visibleBounds
                    !box.isEmpty && area.contains(box) && box.top > area.top + 2 && box.bottom < area.bottom - 2 && matches(node)
                }?.let { return it }
            } catch (_: StaleObjectException) { continue }
            val top = area.top + area.height() / 4
            val bottom = area.bottom - area.height() / 4
            assertTrue(device.swipe(area.centerX(), if (down) bottom else top, area.centerX(), if (down) top else bottom, 26))
            swipes++
            device.waitForIdle(220)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Could not reveal $selector (down=$down)")
    }

    private fun tap(node: UiObject2, marker: String) {
        val point = node.visibleCenter
        mark(marker)
        assertTrue(device.click(point.x, point.y))
    }

    private fun checkbox(label: String, down: Boolean): UiObject2 {
        val row = reveal(text(label), down).visibleBounds
        return device.awaitVisualNode(By.pkg(pkg).checkable(true).checked(false), 5_000, "unchecked $label") {
            it.visibleBounds.centerY() in row.top..row.bottom && it.visibleBounds.centerX() < row.left
        }
    }

    private fun weightField(down: Boolean) = reveal(editor, down) { field ->
        val label = "Gewogenes Gewicht je Stück (g)"
        val box = field.visibleBounds
        field.isEnabled && (field.hint.orEmpty().contains(label) || field.text.orEmpty().contains(label) ||
            device.findObjects(text(label)).any { node ->
                val bounds = node.visibleBounds
                !bounds.isEmpty && box.contains(bounds.centerX(), bounds.centerY())
            })
    }

    private fun awaitIme(scenario: ActivityScenario<Activity>, expected: Boolean) {
        val deadline = SystemClock.uptimeMillis() + 6_000
        do {
            var visible: Boolean? = null
            scenario.onActivity { visible = it.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) }
            if (visible == expected) return
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Expected kitchen IME visibility $expected")
    }

    private fun requireRecordingFixture() {
        assertEquals("true", InstrumentationRegistry.getArguments().getString("eg_visual_runtime"))
        assertEquals(35, Build.VERSION.SDK_INT)
        assertEquals("1", device.executeShellCommand("getprop ro.kernel.qemu").trim())
        assertTrue(device.displayHeight > device.displayWidth)
        for (scale in listOf(Settings.Global.WINDOW_ANIMATION_SCALE, Settings.Global.TRANSITION_ANIMATION_SCALE,
            Settings.Global.ANIMATOR_DURATION_SCALE)) {
            assertEquals(scale, 1f, Settings.Global.getFloat(target.contentResolver, scale, -1f), 0f)
        }
        instrumentation.uiAutomation.adoptShellPermissionIdentity(android.Manifest.permission.ACCESS_NETWORK_STATE)
        try { assertNull((target.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).activeNetwork) }
        finally { instrumentation.uiAutomation.dropShellPermissionIdentity() }
    }

    @Test fun reviewWeighedPieceThroughKitchenWithoutConsent() = runBlocking {
        requireRecordingFixture()
        val aliases = listOf(PrivateRecipeDraftEncryptedImportCheckpoint.KEY_ALIAS, "eg.recipe.unconfirmed.evidence.v1")
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val files = listOf("recipe-draft-encrypted-import-v1", "recipe-draft-encrypted-evidence-v1").flatMap { name ->
            listOf("", ".bak", ".new").map { File(target.noBackupFilesDir, name + it) }
        }
        assertTrue(files.none(File::exists))
        assertTrue(aliases.none(keys::containsAlias))
        assertFalse(target.getDatabasePath(FoodDatabase.TEST_DATABASE_NAME).exists())
        val db = FoodDatabase.localSandbox(target)
        val dao = db.foodDao()
        val store = FoodStore(db)
        val checkpoint = PrivateRecipeDraftEncryptedImportCheckpoint(target)
        val config = Configurator.getInstance()
        val idleTimeout = config.waitForIdleTimeout
        try {
            val product = ProductInput("Synthetische Äpfel", packageAmount = 500_000L, source = Source.USER, quality = Quality.CONFIRMED)
            val first = store.rememberProduct("piece-visual-first", product)
            val previous = requireNotNull(dao.version(first))
            val version = store.rememberProduct("piece-visual-current", product.copy(name = "Äpfel im 500-g-Beutel"),
                previous.productId, "Geprüfte Packungsangabe", previous.id)
            val current = requireNotNull(dao.version(version))
            assertEquals(2, current.revision)
            assertEquals(500_000L, current.packageAmount)
            assertEquals(2, dao.operationCount())
            val fixtureOperations = listOf("piece-visual-first", "piece-visual-current").associateWith { requireNotNull(dao.operation(it)) }
            val selectedVersion = "${current.name} · v${current.revision} · $version"
            val title = "Synthetische Apfelprobe"
            val raw = """
                {"contractVersion":"1.0.0-draft","messageType":"recipe.draft",
                 "meta":{"producer":"synthetic","traceId":"visual-piece","createdAt":"${OffsetDateTime.now()}"},
                 "payload":{"draftId":"visual-piece","title":"$title","portionCount":2,
                   "ingredients":[{"label":"Apfel","foodTypeId":"apple","sourceStatus":"CONFIRMED",
                     "quantity":{"amount":3,"unit":"piece","basis":"PIECE","confirmed":true}}],
                   "steps":["Waschen"],"flags":{"considerStock":false,"considerShopping":false,"considerOffers":false},
                   "warnings":[],"status":"DRAFT"}}
            """.trimIndent()
            checkpoint.save(raw)
            config.waitForIdleTimeout = 220
            val launch = requireNotNull(target.packageManager.getLaunchIntentForPackage(pkg))
            mark("piece_launch_begin")
            ActivityScenario.launch<Activity>(launch).use { scenario ->
                try {
                    device.awaitVisualNode(text("Bekannte Produkte: 1"), 10_000)
                    mark("piece_home_ready")
                    tap(device.awaitVisualNode(text("Mehr"), 5_000), "piece_menu_tap")
                    device.awaitVisualNode(text("Deine Arbeitsbereiche"), 8_000)
                    mark("piece_menu_ready")
                    tap(reveal(text("Rezepte & Küche"), true), "piece_kitchen_tap")
                    device.awaitVisualNode(text("Rezepte & tatsächliche Herstellung"), 8_000)
                    mark("piece_kitchen_ready")
                    tap(reveal(text("Rezeptvorschläge und JSON-Import"), true), "piece_panel_tap")
                    reveal(text("Vorgaben für den Rezeptvorschlag"), true)
                    mark("piece_panel_ready")
                    val start = swipes
                    mark("piece_json_scroll_begin")
                    val load = reveal(text("Gemerkten JSON-Entwurf laden"), true)
                    assertTrue("Loading the import requires an actual swipe", swipes > start)
                    mark("piece_json_control_ready")
                    tap(load, "piece_load_tap")
                    reveal(editor.textContains(title), true)
                    mark("piece_json_ready")
                    tap(reveal(text("JSON-Entwurf lokal prüfen"), true), "piece_inspect_tap")
                    reveal(By.pkg(pkg).textContains("Entwurf: $title"), true)
                    mark("piece_draft_ready")
                    tap(reveal(text("Unabhängig geprüfte Katalogversion"), true), "piece_version_tap")
                    val option = device.awaitVisualNode(text(selectedVersion), 6_000)
                    mark("piece_version_options")
                    tap(option, "piece_current_tap")
                    device.awaitVisualNode(By.pkg(pkg).clickable(true).hasDescendant(text("Unabhängig geprüfte Katalogversion"))
                        .hasDescendant(text(selectedVersion)), 5_000)
                    mark("piece_current_ready")
                    tap(reveal(text("PIECE"), true), "piece_basis_tap")
                    device.awaitVisualNode(text("PIECE"), 5_000, matches = ::isSelected)
                    mark("piece_basis_ready")
                    tap(reveal(text("RAW"), true), "piece_state_tap")
                    device.awaitVisualNode(text("RAW"), 5_000, matches = ::isSelected)
                    val empty = weightField(true)
                    assertFalse("Unexpected prefilled piece weight for the 500-g package", empty.text.orEmpty().any(Char::isDigit))
                    mark("piece_weight_empty")
                    tap(checkbox(manualCheck, true), "piece_manual_tap")
                    val review = reveal(text(reviewButton), true) { it.selfOrAncestorMatches { n -> n.isClickable && n.isEnabled } }
                    mark("piece_review_enabled")
                    tap(review, "piece_missing_tap")
                    reveal(text("Das gewogene Gewicht je Stück fehlt für die geprüfte Produktversion."), true)
                    mark("piece_gap_visible")
                    mark("piece_weight_return_begin")
                    val field = weightField(false)
                    mark("piece_weight_ready")
                    tap(field, "piece_weight_focus")
                    awaitIme(scenario, true)
                    device.awaitVisualNode(editor.focused(true), 5_000)
                    mark("piece_ime_ready")
                    mark("piece_weight_type")
                    device.executeShellCommand("input text 37,125")
                    device.awaitVisualNode(editor.focused(true).text("37,125"), 5_000)
                    mark("piece_weight_entered")
                    mark("piece_ime_close")
                    device.pressBack()
                    awaitIme(scenario, false)
                    device.awaitVisualNode(editor.text("37,125"), 5_000)
                    mark("piece_ime_closed")
                    tap(checkbox(manualCheck, true), "piece_recheck_tap")
                    val approvedReview = reveal(text(reviewButton), true) { it.selfOrAncestorMatches { n -> n.isClickable && n.isEnabled } }
                    mark("piece_review_ready")
                    tap(approvedReview, "piece_preview_tap")
                    reveal(text("Artikelversion $version · Menge in bestätigter Basiseinheit: 111,375"), true)
                    mark("piece_amount_visible")
                    mark("piece_basis_inspect")
                    reveal(text("Mengenbasis · RAW / PIECE · 3 Stück × 37,125 g/Stück (bestätigt)"), true)
                    mark("piece_conversion_visible")
                    mark("piece_consent_inspect")
                    checkbox("Diese konkrete Rezeptvorschau und die geprüften Zutaten ausdrücklich übernehmen.", true)
                    val consent = reveal(text("Rezeptentwurf bestätigen"), true)
                    assertTrue(consent.selfOrAncestorMatches { !it.isEnabled })
                    assertEquals(fixtureOperations.size, dao.operationCount())
                    for ((id, original) in fixtureOperations) assertEquals(original, dao.operation(id))
                    assertTrue(dao.observeRecipes().first().isEmpty())
                    assertTrue(dao.stockMovementSnapshotRows().isEmpty())
                    assertEquals(0, dao.consumptionCount())
                    mark("piece_consent_off")
                } finally { device.preserveVisualFrameStats(target) }
                device.recordVisualPostroll()
            }
        } finally {
            config.waitForIdleTimeout = idleTimeout
            checkpoint.discard()
            for (alias in aliases) if (keys.containsAlias(alias)) keys.deleteEntry(alias)
            db.close()
            target.deleteDatabase(FoodDatabase.TEST_DATABASE_NAME)
            assertTrue(files.none(File::exists))
            assertTrue(aliases.none(keys::containsAlias))
            assertFalse(target.getDatabasePath(FoodDatabase.TEST_DATABASE_NAME).exists())
        }
    }
}
