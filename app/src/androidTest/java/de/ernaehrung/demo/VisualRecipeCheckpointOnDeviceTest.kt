package de.ernaehrung.demo

import android.app.Activity
import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import de.ernaehrung.demo.data.local.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import java.time.OffsetDateTime
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class VisualRecipeCheckpointOnDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val pkg = target.packageName
    private val device = UiDevice.getInstance(instrumentation)
    private val title = "Synthetische Reisprobe"
    private val jsonButton = "Gemerkten JSON-Entwurf laden"
    private var swipes = 0

    private fun text(value: String) = By.pkg(pkg).text(value)
    private fun contains(value: String) = By.pkg(pkg).textContains(value)
    private fun mark(name: String) = Log.i("EG_VISUAL", "$name ${SystemClock.elapsedRealtimeNanos()}")

    private fun reveal(selector: BySelector, down: Boolean): UiObject2 {
        val end = SystemClock.uptimeMillis() + 15_000L
        do {
            val viewport = device.awaitVisualNode(By.pkg(pkg).scrollable(true), 5_000) {
                it.visibleBounds.width() > device.displayWidth / 2 && it.visibleBounds.height() > device.displayHeight / 2
            }.visibleBounds
            try {
                val node = device.findObjects(selector).firstOrNull {
                    val r = it.visibleBounds
                    !r.isEmpty && r.centerY() in (viewport.top + 6)..(viewport.bottom - 6)
                }
                if (node != null) return node
            } catch (_: StaleObjectException) { continue }
            val top = viewport.top + viewport.height() / 4
            val bottom = viewport.bottom - viewport.height() / 4
            assertTrue(device.swipe(viewport.centerX(), if (down) bottom else top,
                viewport.centerX(), if (down) top else bottom, 28))
            swipes++
            device.waitForIdle(220)
        } while (SystemClock.uptimeMillis() < end)
        throw AssertionError("Could not reveal $selector (down=$down)")
    }

    private fun tap(node: UiObject2, marker: String) {
        val point = node.visibleCenter
        mark(marker)
        assertTrue(device.click(point.x, point.y))
    }

    private fun selected(node: UiObject2) = node.selfOrAncestorMatches {
        it.isSelected || (it.isCheckable && it.isChecked)
    }

    // Each group has its own "Ungeprüft" chip. Identify the group by the alternative on that row.
    private fun assertUncheckedChoice(alternative: String) {
        val other = reveal(text(alternative), down = true)
        val bounds = other.visibleBounds
        assertFalse(selected(other))
        device.awaitVisualNode(text("Ungeprüft"), 5_000) {
            abs(it.visibleBounds.centerY() - bounds.centerY()) < bounds.height() / 2 && selected(it)
        }
    }

    private fun assertEmptyDraft() {
        val save = device.awaitVisualNode(text("JSON verschlüsselt merken"), 8_000)
        assertTrue("Empty JSON cannot be saved", save.selfOrAncestorMatches { !it.isEnabled })
        device.awaitVisualMenuAction(text(jsonButton), 8_000)
    }

    private fun recordingGuard() {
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
            assertNull((target.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).activeNetwork)
        } finally { automation.dropShellPermissionIdentity() }
    }

    @Test fun restoreUnconfirmedDraftAndRejectReplacedIngredient() = runBlocking {
        recordingGuard()
        // The normal kitchen uses these actual private stores. Refuse existing files, keys or a pre-existing
        // database before seeding, so cleanup can only remove this disposable installation's own fixture.
        val files = listOf("recipe-draft-encrypted-import-v1", "recipe-draft-encrypted-evidence-v1")
        val aliases = listOf(PrivateRecipeDraftEncryptedImportCheckpoint.KEY_ALIAS, "eg.recipe.unconfirmed.evidence.v1")
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val privateFiles = files.flatMap { name ->
            listOf("", ".bak", ".new").map { suffix -> File(target.noBackupFilesDir, name + suffix) }
        }
        assertTrue(privateFiles.none(File::exists))
        for (alias in aliases) assertFalse(keyStore.containsAlias(alias))
        assertFalse(target.getDatabasePath(FoodDatabase.TEST_DATABASE_NAME).exists())
        val database = FoodDatabase.localSandbox(target)
        val dao = database.foodDao()
        val store = FoodStore(database)
        val json = PrivateRecipeDraftEncryptedImportCheckpoint(target)
        val evidence = PrivateRecipeDraftEncryptedEvidenceCheckpoint(target)
        val configuration = Configurator.getInstance()
        val originalIdle = configuration.waitForIdleTimeout
        try {
            val product = ProductInput("Testreis", source = Source.USER, quality = Quality.CONFIRMED)
            val original = store.rememberProduct("visual-rice-original", product)
            val identity = requireNotNull(dao.version(original)).productId
            val raw = """{"contractVersion":"1.0.0-draft","messageType":"recipe.draft","meta":{"producer":"synthetic","traceId":"visual-rice","createdAt":"${OffsetDateTime.now()}"},"payload":{"draftId":"visual-rice","title":"$title","portionCount":2,"ingredients":[{"label":"Reis","foodTypeId":"rice","sourceStatus":"CONFIRMED","quantity":{"amount":200,"unit":"g","basis":"NET","confirmed":true}}],"steps":["Kochen"],"flags":{"considerStock":false,"considerShopping":false,"considerOffers":false},"warnings":[],"status":"DRAFT"}}"""
            json.save(raw)
            evidence.save(RecipeDraftEvidenceForm(recipeDraftEvidenceDigest(raw), mapOf("rice" to original),
                mapOf("rice" to "NET"), mapOf("rice" to "RAW"), mapOf(("rice" to "SOY") to false), "ALLERGEN:SOY"))
            val replacement = store.rememberProduct("visual-rice-replacement", product.copy(name = "Testreis neue Rezeptur"),
                productId = identity, reason = "Testrezeptur aktualisiert", expectedVersionId = original)
            assertEquals(2, requireNotNull(dao.version(replacement)).revision)
            assertTrue(files.all { File(target.noBackupFilesDir, it).isFile })
            val before = dao.operationCount()
            assertEquals(2, before)
            assertTrue(dao.observeRecipes().first().isEmpty())
            assertEquals(0, dao.consumptionCount())

            configuration.waitForIdleTimeout = 250
            val launch = requireNotNull(target.packageManager.getLaunchIntentForPackage(pkg))
            mark("recipe_launch_begin")
            ActivityScenario.launch<Activity>(launch).use { scenario ->
                try {
                    device.awaitVisualNode(text("Bekannte Produkte: 1"), 10_000)
                    mark("recipe_home_ready")
                    tap(device.awaitVisualNode(text("Mehr"), 5_000), "recipe_menu_tap")
                    device.awaitVisualNode(text("Deine Arbeitsbereiche"), 8_000)
                    mark("recipe_menu_ready")
                    tap(reveal(text("Rezepte & Küche"), down = true), "recipe_kitchen_tap")
                    device.awaitVisualNode(text("Rezepte & tatsächliche Herstellung"), 8_000)
                    mark("recipe_kitchen_ready")
                    tap(reveal(text("Rezeptvorschläge und JSON-Import"), down = true), "recipe_panel_tap")
                    reveal(text("Vorgaben für den Rezeptvorschlag"), down = true)
                    mark("recipe_panel_ready")
                    val beforeJsonScroll = swipes
                    mark("recipe_json_scroll_begin")
                    reveal(text(jsonButton), down = true)
                    assertEmptyDraft()
                    assertTrue(swipes > beforeJsonScroll)
                    mark("recipe_empty_ready")

                    mark("recipe_stop_begin")
                    device.executeShellCommand("am start -W -a android.settings.SETTINGS")
                    assertTrue(device.wait(Until.hasObject(By.pkg("com.android.settings").depth(0)), 8_000))
                    val stopDeadline = SystemClock.uptimeMillis() + 5_000
                    while (scenario.state != Lifecycle.State.CREATED && SystemClock.uptimeMillis() < stopDeadline) {
                        SystemClock.sleep(50)
                    }
                    assertEquals(Lifecycle.State.CREATED, scenario.state)
                    mark("recipe_stopped")
                    mark("recipe_resume_begin")
                    // The dispatch Boolean does not establish navigation; the observed UI and lifecycle do.
                    device.pressBack()
                    assertEmptyDraft()
                    assertEquals(Lifecycle.State.RESUMED, scenario.state)
                    mark("recipe_empty_restored")

                    tap(device.awaitVisualNode(text(jsonButton), 5_000), "recipe_json_tap")
                    reveal(By.pkg(pkg).clazz("android.widget.EditText").textContains(title), down = true)
                    reveal(contains("JSON wiederhergestellt."), down = true)
                    mark("recipe_json_restored")
                    tap(reveal(text("JSON-Entwurf lokal prüfen"), down = false), "recipe_inspect_tap")
                    reveal(contains("Entwurf: $title"), down = true)
                    mark("recipe_preview_ready")
                    tap(reveal(text("Unbestätigtes Prüf-Formular laden"), down = true), "recipe_form_tap")
                    reveal(contains("Formular nur als unbestätigte Eingabe geladen."), down = false)
                    mark("recipe_form_restored")
                    val beforeStaleScroll = swipes
                    mark("recipe_stale_scroll_begin")
                    reveal(By.pkg(pkg).clazz("android.widget.EditText").text("ALLERGEN:SOY"), down = true)
                    reveal(contains("Nicht zugeordnet"), down = true)
                    assertUncheckedChoice("NET")
                    assertUncheckedChoice("RAW")
                    assertTrue(selected(reveal(text("Unbekannt"), down = true)))
                    assertTrue(swipes > beforeStaleScroll)
                    mark("recipe_stale_answers_ready")

                    mark("recipe_review_scroll_begin")
                    val approval = reveal(contains("Ich habe Katalogzuordnung, Basis, Zustand"), down = true).visibleBounds
                    device.awaitVisualNode(By.pkg(pkg).checkable(true).checked(false), 5_000) {
                        val box = it.visibleBounds
                        box.centerY() in approval.top..approval.bottom && box.centerX() < approval.left
                    }
                    val review = reveal(text("Geprüfte Vorschau zur separaten Bestätigung"), down = true)
                    assertTrue(review.selfOrAncestorMatches { !it.isEnabled })
                    mark("recipe_consent_off")
                    tap(device.awaitVisualNode(By.pkg(pkg).desc("Zurück"), 5_000), "recipe_back")
                    device.awaitVisualMenuAction(text("Rezepte & Küche"), 8_000)
                    assertEquals(before, dao.operationCount())
                    assertTrue(dao.observeRecipes().first().isEmpty())
                    assertEquals(0, dao.consumptionCount())
                    mark("recipe_return_ready")
                } finally {
                    device.preserveVisualFrameStats(target)
                }
                device.recordVisualPostroll()
            }
        } finally {
            configuration.waitForIdleTimeout = originalIdle
            json.discard()
            evidence.discard()
            for (alias in aliases) if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
            database.close()
            target.deleteDatabase(FoodDatabase.TEST_DATABASE_NAME)
            assertTrue(privateFiles.none(File::exists))
            assertTrue(aliases.none(keyStore::containsAlias))
            assertFalse(target.getDatabasePath(FoodDatabase.TEST_DATABASE_NAME).exists())
        }
    }
}
