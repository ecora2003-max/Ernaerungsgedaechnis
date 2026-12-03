package de.ernaehrung.demo

import android.Manifest
import android.app.Activity
import android.app.Instrumentation
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.UserManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.ernaehrung.demo.data.ai.DirectModelStatus
import de.ernaehrung.demo.data.ai.DirectRecipeMode
import de.ernaehrung.demo.data.ai.NanoRecipeEngine
import de.ernaehrung.demo.data.integration.RecipeAiExchange
import de.ernaehrung.demo.data.integration.RecipeDraftHostGate
import de.ernaehrung.demo.data.integration.RecipeRequestPreferences
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NanoHardwareProbeTest {
    private val baselineSubject = "de.ernaehrung.demo.localrunner.nano"
    private val diagnosticSubject = "de.ernaehrung.demo.localrunner.nano.diagnostic"

    @Test fun probe(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        require(args.getString("class") == "${NanoHardwareProbeTest::class.java.name}#probe") { "Select NanoHardwareProbeTest#probe explicitly" }
        val nanoKeys = setOf("egNanoAction", "egNanoMode", "egNanoNetwork")
        require(args.keySet().none { it.startsWith("egNano") && it !in nanoKeys })
        val action = args.getString("egNanoAction")
        require(action == "readiness" || action == "inference") { "Select readiness or inference" }
        val mode = when (args.getString("egNanoMode")) {
            "NANO3" -> DirectRecipeMode.NANO3
            "NANO4_FAST" -> DirectRecipeMode.NANO4_FAST
            else -> error("Select NANO3 or NANO4_FAST")
        }

        val runner = InstrumentationRegistry.getInstrumentation()
        val target = runner.targetContext
        check(runner.componentName.className == "androidx.test.runner.AndroidJUnitRunner")
        val subject = when (runner.componentName.packageName) {
            "$baselineSubject.test" -> baselineSubject
            "$diagnosticSubject.test" -> diagnosticSubject
            else -> error("Unexpected Nano probe instrumentation package")
        }
        verifyPackage(target, subject, setOf(Manifest.permission.ACCESS_NETWORK_STATE,
            "com.google.android.apps.aicore.service.BIND_SERVICE"))
        verifyPackage(runner.context, "$subject.test", emptySet())
        check(Build.MANUFACTURER == "Google" && Build.MODEL == "Pixel 9 Pro XL" &&
            Build.DEVICE == "komodo" && Build.VERSION.SDK_INT == 37) { "Unexpected physical test target" }
        val user = requireNotNull(target.getSystemService(UserManager::class.java))
        val power = requireNotNull(target.getSystemService(PowerManager::class.java))
        val lock = requireNotNull(target.getSystemService(KeyguardManager::class.java))
        fun requireUnlocked() {
            check(user.isSystemUser && user.isUserUnlocked && power.isInteractive && !lock.isKeyguardLocked) {
                "Pixel must be manually unlocked"
            }
        }
        // Local SDK execution works over wireless ADB. Only the optional, separately
        // labelled observation requires the operator to disconnect the device.
        val requireOfflineInference = args.containsKey("egNanoNetwork")
        if (requireOfflineInference) {
            require(action == "inference" && args.getString("egNanoNetwork") == "offline") {
                "egNanoNetwork=offline only applies to inference"
            }
        }
        val network = requireNotNull(target.getSystemService(ConnectivityManager::class.java))
        val observedNetwork = AtomicBoolean(false)
        val listener = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { observedNetwork.set(true) }
        }
        @Suppress("DEPRECATION")
        fun requireOffline() {
            if (!requireOfflineInference) return
            check(!observedNetwork.get() && network.activeNetwork == null && network.allNetworks.isEmpty()) {
                "Disconnect networks manually before the local probe"
            }
        }
        requireUnlocked()
        requireOffline()
        if (requireOfflineInference) {
            network.registerNetworkCallback(NetworkRequest.Builder().clearCapabilities().build(), listener)
        }
        try {
            val intent = Intent().setClassName(subject, Activity::class.java.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            val activity = runner.startActivitySync(intent)
            try {
                fun hasFocus(): Boolean {
                    var focused = false
                    runner.runOnMainSync { focused = activity.hasWindowFocus() }
                    return focused
                }
                fun checkEnvironment() {
                    requireUnlocked()
                    requireOffline()
                    check(hasFocus()) { "Nano test window lost focus" }
                }
                withTimeout(15_000) { while (!hasFocus()) delay(100) }
                checkEnvironment()
                val engine = NanoRecipeEngine()
                val before = withTimeout(30_000) { engine.check(mode) }
                check(before.status == DirectModelStatus.READY) { "NANO_READINESS_${before.status}" }
                val name = requireNotNull(before.modelName)
                if (action == "readiness") {
                    checkEnvironment()
                    report(runner, mode, name, "READY", false)
                } else {
                    val input = RecipeAiExchange.Input(
                        wish = "Ein einfaches Rezept mit Reis und Erbsen.",
                        portions = 1, restrictions = emptySet(), preferences = RecipeRequestPreferences(),
                        products = emptyList(), flags = RecipeDraftHostGate.Flags(false, false, false)
                    )
                    val request = RecipeAiExchange.prepare(input, UUID.randomUUID().toString(), OffsetDateTime.now())
                    val binding = RecipeAiExchange.inputBinding(input)
                    val reply = engine.generate(mode, request) { checkEnvironment(); binding }
                    checkEnvironment()
                    check(reply.verifiedModel == name) { "NANO_MODEL_CHANGED" }
                    val draft = try {
                        val inspectedAt = OffsetDateTime.now()
                        if (subject == diagnosticSubject) {
                            NanoProbeDraftDiagnostics.inspect(request, binding, reply.text, inspectedAt).draft
                        } else {
                            RecipeAiExchange.inspectResponse(request, binding, reply.text, inspectedAt).draft
                        }
                    } catch (rejection: NanoProbeDraftRejected) {
                        runner.addResults(Bundle().apply {
                            putString("egNanoFailureCategory", rejection.category.name)
                        })
                        throw rejection
                    } catch (_: IllegalArgumentException) {
                        throw AssertionError("NANO_INVALID_PINNED_RECIPE_V1")
                    }
                    check(draft.title != "Eigener Rezeptvorschlag" && draft.steps != "Zubereitung beschreiben." &&
                        draft.lines.none { it.label == "Zutat ersetzen" }) { "NANO_UNCHANGED_TEMPLATE" }
                    checkEnvironment()
                    report(runner, mode, name, "VALID_V1_INFERENCE", requireOfflineInference)
                }
            } finally {
                runner.runOnMainSync { activity.finishAndRemoveTask() }
            }
        } finally {
            if (requireOfflineInference) network.unregisterNetworkCallback(listener)
        }
    }

    @Suppress("DEPRECATION")
    private fun verifyPackage(context: Context, expected: String, expectedPermissions: Set<String>) {
        check(context.packageName == expected)
        val info = requireNotNull(context.packageManager.getPackageArchiveInfo(
            context.applicationInfo.sourceDir, PackageManager.GET_PERMISSIONS
        ))
        check(info.packageName == expected && context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        val permissions = info.requestedPermissions.orEmpty().toSet() - "$expected.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        check(permissions == expectedPermissions) { "Unexpected package permissions" }
    }

    private fun report(runner: Instrumentation, mode: DirectRecipeMode, model: String, result: String, observedOffline: Boolean) {
        runner.addResults(Bundle().apply {
            putString("egNanoMode", mode.name)
            putString("egNanoModel", model)
            putString("egNanoOutcome", result)
            putString("egNanoNetworkEvidence", if (observedOffline) "NO_APP_VISIBLE_NETWORK" else "NOT_MEASURED")
        })
    }
}
