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
import de.ernaehrung.demo.data.ai.DirectModelFailure
import de.ernaehrung.demo.data.ai.DirectRecipeMode
import de.ernaehrung.demo.data.ai.NanoRecipeEngine
import de.ernaehrung.demo.data.integration.RecipeAiExchange
import de.ernaehrung.demo.data.integration.RecipeDraftHostGate
import de.ernaehrung.demo.data.integration.RecipeRequestPreferences
import de.ernaehrung.demo.NanoProbeReason as Reason
import de.ernaehrung.demo.NanoProbeStage as Stage
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NanoHardwareProbeTest {
    private val subject = "de.ernaehrung.demo.localrunner.nano.compact"
    private val nano3 = Regex("(?i)(?:models/)?(?:gemini[- _])?nano[- _]?v?3")
    private val nano4Fast = Regex("(?i)(?:models/)?(?:gemini[- _])?nano[- _]?v?4[- _]fast")

    @Test fun probe(): Unit = runBlocking {
        val runner = InstrumentationRegistry.getInstrumentation()
        val result = try {
            runProbe(runner)
        } catch (rejection: NanoCompactProbeRejected) {
            runner.addResults(Bundle().apply {
                putString("egNanoFailureStage", rejection.failure.stage.name)
                putString("egNanoFailureReason", rejection.failure.reason.name)
            })
            throw rejection
        }
        runner.addResults(result)
    }

    private fun reject(stage: Stage, reason: Reason): Nothing =
        throw NanoCompactProbeRejected(NanoProbeFailure(stage, reason))

    private fun checkProbe(condition: Boolean, stage: Stage, reason: Reason) {
        if (!condition) reject(stage, reason)
    }

    private suspend fun <T> atStage(stage: Stage, block: suspend () -> T): T = try {
        block()
    } catch (rejection: NanoCompactProbeRejected) {
        throw rejection
    } catch (failure: DirectModelFailure) {
        throw NanoCompactProbeRejected(NanoCompactProbeEvidence.directFailure(stage, failure.code))
    } catch (_: TimeoutCancellationException) {
        reject(stage, Reason.TIMEOUT)
    } catch (_: Exception) {
        reject(stage, Reason.UNEXPECTED_FAILURE)
    } catch (_: AssertionError) {
        reject(stage, Reason.UNEXPECTED_FAILURE)
    }

    private suspend fun runProbe(runner: Instrumentation): Bundle {
        val (mode, offline) = atStage(Stage.PREFLIGHT) {
            val args = InstrumentationRegistry.getArguments()
            val nanoKeys = setOf("egNanoAction", "egNanoMode", "egNanoNetwork")
            checkProbe(args.getString("class") == "${NanoHardwareProbeTest::class.java.name}#probe" &&
                args.getString("egNanoAction") == "inference" &&
                args.keySet().none { it.startsWith("egNano") && it !in nanoKeys },
                Stage.PREFLIGHT, Reason.INVALID_ARGUMENTS)
            val selected = when (args.getString("egNanoMode")) {
                "NANO3" -> DirectRecipeMode.NANO3
                "NANO4_FAST" -> DirectRecipeMode.NANO4_FAST
                else -> reject(Stage.PREFLIGHT, Reason.INVALID_ARGUMENTS)
            }
            val observeOffline = args.containsKey("egNanoNetwork")
            checkProbe(!observeOffline || args.getString("egNanoNetwork") == "offline",
                Stage.PREFLIGHT, Reason.INVALID_ARGUMENTS)
            selected to observeOffline
        }
        val target = atStage(Stage.PREFLIGHT) { runner.targetContext }
        val network = atStage(Stage.PREFLIGHT) {
            checkProbe(runner.componentName.packageName == "$subject.test" &&
                runner.componentName.className == "androidx.test.runner.AndroidJUnitRunner",
                Stage.PREFLIGHT, Reason.PACKAGE_IDENTITY)
            verifyPackage(target, subject, setOf(Manifest.permission.ACCESS_NETWORK_STATE,
                "com.google.android.apps.aicore.service.BIND_SERVICE"))
            verifyPackage(runner.context, "$subject.test", emptySet())
            checkProbe(Build.MANUFACTURER == "Google" && Build.MODEL == "Pixel 9 Pro XL" &&
                Build.DEVICE == "komodo" && Build.VERSION.SDK_INT == 37, Stage.PREFLIGHT, Reason.DEVICE_IDENTITY)
            requireNotNull(target.getSystemService(ConnectivityManager::class.java))
        }
        val observedNetwork = AtomicBoolean(false)
        val listener = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { observedNetwork.set(true) }
        }
        @Suppress("DEPRECATION")
        fun requireEnvironment(stage: Stage) {
            val user = requireNotNull(target.getSystemService(UserManager::class.java))
            val power = requireNotNull(target.getSystemService(PowerManager::class.java))
            val lock = requireNotNull(target.getSystemService(KeyguardManager::class.java))
            checkProbe(user.isSystemUser && user.isUserUnlocked && power.isInteractive && !lock.isKeyguardLocked,
                stage, Reason.LOCK_OR_OWNER)
            if (offline) checkProbe(!observedNetwork.get() && network.activeNetwork == null && network.allNetworks.isEmpty(),
                stage, Reason.NETWORK_PRESENT)
        }
        atStage(Stage.PREFLIGHT) {
            requireEnvironment(Stage.PREFLIGHT)
            if (offline) network.registerNetworkCallback(NetworkRequest.Builder().clearCapabilities().build(), listener)
        }
        try {
            val activity = atStage(Stage.LAUNCH) {
                val intent = Intent().setClassName(subject, Activity::class.java.name)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                runner.startActivitySync(intent)
            }
            try {
                fun hasFocus(): Boolean {
                    var focused = false
                    runner.runOnMainSync { focused = activity.hasWindowFocus() }
                    return focused
                }
                fun requireFocused(stage: Stage) {
                    requireEnvironment(stage)
                    checkProbe(hasFocus(), stage, Reason.WINDOW_FOCUS)
                }
                atStage(Stage.LAUNCH) {
                    withTimeout(15_000) { while (!hasFocus()) delay(100) }
                    requireFocused(Stage.LAUNCH)
                }
                val engine = atStage(Stage.READINESS) { NanoRecipeEngine() }
                val model = atStage(Stage.READINESS) {
                    val checked = withTimeout(30_000) { engine.check(mode) }
                    NanoCompactProbeEvidence.readiness(checked.status)?.let { reject(Stage.READINESS, it) }
                    val name = checked.modelName ?: reject(Stage.READINESS, Reason.UNVERIFIED_MODEL)
                    val identity = if (mode == DirectRecipeMode.NANO3) nano3 else nano4Fast
                    checkProbe(identity.matches(name), Stage.READINESS, Reason.UNVERIFIED_MODEL)
                    requireFocused(Stage.READINESS)
                    name
                }
                val (request, binding) = atStage(Stage.REQUEST) {
                    val input = RecipeAiExchange.Input(
                        wish = "Ein einfaches Rezept mit Reis und Erbsen.",
                        portions = 1, restrictions = emptySet(), preferences = RecipeRequestPreferences(),
                        products = emptyList(), flags = RecipeDraftHostGate.Flags(false, false, false)
                    )
                    RecipeAiExchange.prepare(input, UUID.randomUUID().toString(), OffsetDateTime.now()) to
                        RecipeAiExchange.inputBinding(input)
                }
                val reply = atStage(Stage.GENERATION) {
                    val generated = engine.generate(mode, request) { requireFocused(Stage.GENERATION); binding }
                    requireFocused(Stage.GENERATION)
                    checkProbe(generated.verifiedModel == model, Stage.GENERATION, Reason.MODEL_CHANGED)
                    generated
                }
                return atStage(Stage.V1_RESPONSE) {
                    val draft = try {
                        RecipeAiExchange.inspectResponse(request, binding, reply.text, OffsetDateTime.now()).draft
                    } catch (_: IllegalArgumentException) {
                        reject(Stage.V1_RESPONSE, Reason.V1_REJECTED)
                    }
                    checkProbe(!NanoCompactProbeEvidence.unchangedExample(draft.title, draft.lines.map { it.label }, draft.steps),
                        Stage.V1_RESPONSE, Reason.UNCHANGED_EXAMPLE)
                    requireFocused(Stage.V1_RESPONSE)
                    Bundle().apply {
                        putString("egNanoMode", mode.name)
                        putString("egNanoModel", model)
                        putString("egNanoOutcome", "VALID_V1_INFERENCE")
                        putString("egNanoNetworkEvidence", if (offline) "NO_APP_VISIBLE_NETWORK" else "NOT_MEASURED")
                    }
                }
            } finally {
                atStage(Stage.CLEANUP) { runner.runOnMainSync { activity.finishAndRemoveTask() } }
            }
        } finally {
            if (offline) atStage(Stage.CLEANUP) { network.unregisterNetworkCallback(listener) }
        }
    }

    @Suppress("DEPRECATION")
    private fun verifyPackage(context: Context, expected: String, allowed: Set<String>) {
        checkProbe(context.packageName == expected, Stage.PREFLIGHT, Reason.PACKAGE_IDENTITY)
        val info = context.packageManager.getPackageArchiveInfo(context.applicationInfo.sourceDir, PackageManager.GET_PERMISSIONS)
            ?: reject(Stage.PREFLIGHT, Reason.PACKAGE_IDENTITY)
        val permissions = info.requestedPermissions.orEmpty().toSet() - "$expected.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        checkProbe(info.packageName == expected && context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 &&
            permissions == allowed, Stage.PREFLIGHT, Reason.PACKAGE_IDENTITY)
    }
}
