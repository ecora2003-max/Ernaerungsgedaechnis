package de.ernaehrung.demo

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.UserManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.ernaehrung.demo.data.ai.DirectRecipeMode
import de.ernaehrung.demo.data.ai.NanoModelIdentity
import de.ernaehrung.demo.data.local.FoodDatabase
import java.time.OffsetDateTime
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class PixelNanoRecipeUiTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val runner get() = InstrumentationRegistry.getInstrumentation()
    private val subject = "de.ernaehrung.demo.localrunner.nanorecipeui"
    private lateinit var activity: MainActivity

    @Test fun previewLocalRecipe() {
        val args = InstrumentationRegistry.getArguments()
        require(args.getString("class") == "${javaClass.name}#previewLocalRecipe")
        require(args.keySet().none { it.startsWith("egNano") && it !in setOf("egNanoMode", "egNanoAction") })
        val action = args.getString("egNanoAction")
        require(action == "readiness" || action == "inference")
        val mode = when (args.getString("egNanoMode")) {
            "NANO3" -> DirectRecipeMode.NANO3
            "NANO4_FAST" -> DirectRecipeMode.NANO4_FAST
            else -> error("Select a local model")
        }
        val target = runner.targetContext
        check(runner.componentName.packageName == "$subject.test" &&
            runner.componentName.className == "androidx.test.runner.AndroidJUnitRunner")
        verifyPackage(target, subject, setOf("com.google.android.apps.aicore.service.BIND_SERVICE"))
        verifyPackage(runner.context, "$subject.test", emptySet())
        check(Build.MANUFACTURER == "Google" && Build.MODEL == "Pixel 9 Pro XL" &&
            Build.DEVICE == "komodo" && Build.VERSION.SDK_INT == 37)
        requireUnlocked()
        requireUnusedProfile()
        val launcher = requireNotNull(target.packageManager.getLaunchIntentForPackage(subject))
        check(launcher.action == Intent.ACTION_MAIN && launcher.hasCategory(Intent.CATEGORY_LAUNCHER) &&
            launcher.component?.className == MainActivity::class.java.name)
        launcher.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK
        activity = runner.startActivitySync(launcher) as MainActivity
        val modelName = try {
            stage("NAVIGATION") {
                waitForWindow()
                click(hasTestTag("workspace_tab_MORE"), scroll = false)
                click(hasTestTag("workspace_go_KITCHEN"))
                click(hasText("Rezeptvorschläge und JSON-Import") and hasClickAction())
                check(editable("recipe_offline_portions") == "2")
                setText("recipe_offline_restrictions", NanoRecipeUiEvidence.EXCLUSION)
                for (tag in listOf("recipe_context_stock", "recipe_context_shopping", "recipe_context_offers"))
                    compose.onNodeWithTag(tag).assertIsOff()
                click(hasText("Rezept mit ChatGPT oder anderer KI entwerfen") and hasClickAction())
                setText("recipe_ai_wish", NanoRecipeUiEvidence.WISH)
            }
            stage("MODEL_SELECTION") {
                click(hasTestTag("Direktes Rezeptmodell"))
                // The app's focusable DropdownMenu owns the only permitted popup action.
                val option = hasTestTag("choose_${mode.name}") and hasAnyAncestor(isPopup())
                awaitNode(option)
                requireUnlocked()
                compose.onNode(option).assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
                waitForWindow()
            }
            val request = stage("PROMPT") {
                click(hasTestTag("recipe_ai_prepare"))
                awaitNode(hasTestTag("recipe_ai_prompt"))
                compose.onNodeWithTag("recipe_ai_export_approval").assertIsOff()
                compose.onNodeWithTag("recipe_ai_share").assertIsNotEnabled()
                NanoRecipeUiEvidence.prepared(editable("recipe_ai_prompt"), OffsetDateTime.now())
            }
            stage("CHECK_MODEL") {
                check(textAt("direct_ai_status") == "Status: Noch nicht geprüft")
                click(hasTestTag("direct_ai_check"))
                compose.waitUntil(45_000) {
                    exists(hasTestTag("direct_ai_check") and isEnabled()) &&
                        textAt("direct_ai_status") != "Status: Noch nicht geprüft"
                }
                requireWindow()
            }
            val status = textAt("direct_ai_status")
            if (status != "Status: Gewähltes Modell bereit") {
                stage("UNAVAILABLE_GATE") { compose.onNodeWithTag("direct_ai_generate").assertIsNotEnabled() }
                val reason = when (status) {
                    "Status: Modelldownload erforderlich" -> "DOWNLOAD_REQUIRED"
                    "Status: Systemdownload läuft" -> "SYSTEM_DOWNLOADING"
                    "Status: Tatsächliche Modellversion passt nicht zur Auswahl · Generierung gesperrt" -> "VERSION_MISMATCH"
                    "Status: Auf diesem Gerät nicht verfügbar · AICore/Preview-Freigabe prüfen" -> "UNAVAILABLE"
                    else -> "STATUS_UNVERIFIED"
                }
                error("NANO_UI_$reason")
            }
            val name = stage("READY_IDENTITY") {
                val prefix = "Von SDK/API gemeldeter Modellname: "
                val observed = textAt("direct_ai_model_name")
                check(observed.startsWith(prefix))
                observed.removePrefix(prefix).also {
                    check(NanoModelIdentity.matches(mode, it))
                    compose.onNodeWithTag("direct_ai_generate").assertIsEnabled()
                }
            }
            if (action == "inference") {
                stage("GENERATE_ONCE") {
                    requireUnusedProfile()
                    check(request.prompt == editable("recipe_ai_prompt"))
                    click(hasTestTag("direct_ai_generate"))
                    compose.waitUntil(150_000) {
                        exists(hasTestTag("recipe_ai_result")) || (
                            exists(hasTestTag("direct_ai_message")) &&
                            exists(hasTestTag("direct_ai_check") and isEnabled()) &&
                            !exists(hasTestTag("direct_ai_generate") and isEnabled()))
                    }
                    requireWindow()
                }
                stage("DIRECT_IMPORT") {
                    check(textAt("recipe_ai_result") == "Direkte Antwort von $name lokal eingelesen. " +
                        "Jede Zutat jetzt unabhängig prüfen; es wurde nichts gespeichert oder gebucht.")
                    check(textAt("direct_ai_model_name") == "Von SDK/API gemeldeter Modellname: $name")
                    val raw = editable("recipe_ai_reply")
                    check(raw == editable("recipe_draft_json"))
                    val draft = NanoRecipeUiEvidence.inspect(request, raw, OffsetDateTime.now())
                    awaitNode(hasText("Entwurf: ${draft.title} · 2 Soll-Portionen"))
                    check(editable("recipe_draft_restrictions") == NanoRecipeUiEvidence.EXCLUSION)
                    for (line in draft.lines) {
                        compose.onNodeWithTag("recipe_draft_allergen_${line.foodTypeId}_peanut_Unbekannt").assertIsSelected()
                        compose.onNodeWithTag("recipe_draft_state_${line.foodTypeId}_Ungeprüft").assertIsSelected()
                    }
                    compose.onNodeWithTag("recipe_draft_manual_review_checkbox").assertIsOff()
                    compose.onNodeWithTag("recipe_draft_manual_review").assertIsNotEnabled()
                }
            }
            name
        } finally {
            try { runner.runOnMainSync { activity.finishAndRemoveTask() } }
            finally { requireUnusedProfile() }
        }
        runner.addResults(Bundle().apply {
            putString("egNanoUiOutcome", if (action == "inference") "UI_VALID_V1_UNBOOKED" else "UI_READY")
            putString("egNanoUiMode", mode.name)
            putString("egNanoUiModel", modelName)
            putString("egNanoUiNetworkEvidence", "NOT_MEASURED")
        })
    }

    private fun requireUnusedProfile() {
        val target = runner.targetContext
        val files = checkNotNull(target.noBackupFilesDir.list())
        check(files.none { it.startsWith("recipe-draft-encrypted-import-v1") ||
            it.startsWith("recipe-draft-encrypted-evidence-v1") }) { "EXISTING_DRAFT_CHECKPOINT" }
        val tables = listOf("operations", "recipes", "recipe_versions", "recipe_ingredients", "stock_movements",
            "batches", "consumption_events", "product_versions", "personal_restrictions", "paid_price_observations")
        val query = tables.joinToString(" OR ", prefix = "SELECT ") { "EXISTS (SELECT 1 FROM $it)" }
        val db = FoodDatabase.localSandbox(target).openHelper.readableDatabase
        db.query(query).use { check(it.moveToFirst() && it.getInt(0) == 0) { "NONEMPTY_SYNTHETIC_PROFILE" } }
    }

    private fun verifyPackage(context: Context, expected: String, allowed: Set<String>) {
        check(context.packageName == expected)
        val info = requireNotNull(context.packageManager.getPackageArchiveInfo(
            context.applicationInfo.sourceDir, PackageManager.GET_PERMISSIONS))
        check(info.packageName == expected &&
            info.requestedPermissions.orEmpty().toSet() - "$expected.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" == allowed)
    }

    private fun requireUnlocked() {
        val target = runner.targetContext
        val user = requireNotNull(target.getSystemService(UserManager::class.java))
        val power = requireNotNull(target.getSystemService(PowerManager::class.java))
        val lock = requireNotNull(target.getSystemService(KeyguardManager::class.java))
        check(user.isSystemUser && user.isUserUnlocked && power.isInteractive && !lock.isKeyguardLocked)
    }

    private fun waitForWindow() {
        compose.waitUntil(15_000) { compose.runOnUiThread { activity.hasWindowFocus() } }
        requireWindow()
    }

    private fun requireWindow() {
        requireUnlocked()
        check(compose.runOnUiThread { activity.hasWindowFocus() })
    }

    private fun exists(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().size == 1
    private fun awaitNode(matcher: SemanticsMatcher) = compose.waitUntil(15_000) { exists(matcher) }
    private fun textAt(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode()
        .config[SemanticsProperties.Text].single().text
    private fun editable(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode()
        .config[SemanticsProperties.EditableText].text

    private fun click(matcher: SemanticsMatcher, scroll: Boolean = true) {
        awaitNode(matcher and isEnabled())
        requireWindow()
        val node = compose.onNode(matcher)
        if (scroll) node.performScrollTo()
        requireWindow()
        node.performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun setText(tag: String, value: String) {
        awaitNode(hasTestTag(tag))
        requireWindow()
        compose.onNodeWithTag(tag).performScrollTo().performSemanticsAction(SemanticsActions.SetText) { set ->
            check(set(AnnotatedString(value)))
        }
        check(editable(tag) == value)
    }

    // Compose diagnostics can include the entire visible tree. Only fixed stage names leave the test.
    private inline fun <T> stage(name: String, action: () -> T): T = try {
        action()
    } catch (_: AssertionError) {
        throw AssertionError("NANO_UI_$name")
    } catch (_: Exception) {
        throw AssertionError("NANO_UI_$name")
    }
}
