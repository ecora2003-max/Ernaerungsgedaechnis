package de.ernaehrung.demo

import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.Instrumentation
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.os.UserManager
import android.view.Display
import android.view.ViewTreeObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.ernaehrung.demo.data.local.FoodDatabase
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

private const val SUBJECT = "de.ernaehrung.demo.localrunner.visual"

internal fun <T> Instrumentation.ui(block: () -> T): T {
    // Propagate assertions to the instrumentation thread without crashing the app's main thread.
    var result: Result<T>? = null
    runOnMainSync { result = runCatching(block) }
    return checkNotNull(result).getOrThrow()
}

internal class DeviceScope(private val context: Context, private val displayId: Int) {
    private val displays = checkNotNull(context.getSystemService(DisplayManager::class.java))
    private val users = checkNotNull(context.getSystemService(UserManager::class.java))
    private val lock = checkNotNull(context.getSystemService(KeyguardManager::class.java))
    private val power = checkNotNull(context.getSystemService(PowerManager::class.java))
    private val expires = SystemClock.elapsedRealtime() + 30 * 60_000L

    fun checkDevice() {
        check(SystemClock.elapsedRealtime() < expires && context.deviceId == Context.DEVICE_ID_DEFAULT)
        check(displays.getDisplay(Display.DEFAULT_DISPLAY)?.state == Display.STATE_ON)
        check(users.isSystemUser && users.isUserForeground && users.isUserUnlocked)
        check(power.isInteractive && !lock.isDeviceLocked && !lock.isKeyguardLocked)
        val display = checkNotNull(displays.getDisplay(displayId))
        check(displayId > Display.DEFAULT_DISPLAY && display.isValid && display.name == "scrcpy")
        check(display.flags and Display.FLAG_PRESENTATION != 0 && display.state == Display.STATE_ON)
    }

    fun checkActivity(activity: MainActivity) {
        checkDevice()
        check(!activity.isFinishing && !activity.isDestroyed && activity.hasWindowFocus())
        check(activity.lifecycle.currentState == Lifecycle.State.RESUMED)
        check(activity.packageName == SUBJECT && activity.display?.displayId == displayId &&
            activity.window.decorView.display?.displayId == displayId)
    }
}

@RunWith(AndroidJUnit4::class)
class PixelVisualSessionTest {
    @Test fun serveIsolatedDisplay() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val args = InstrumentationRegistry.getArguments()
        val id = checkNotNull(args.getString("egVisualDisplay")?.toIntOrNull())
        val socket = checkNotNull(args.getString("egVisualSocket"))
        check(socket.matches(Regex("[0-9a-f]{32}")))
        val key = decodeKey(checkNotNull(args.getString("egVisualKey")))
        check(id > Display.DEFAULT_DISPLAY && Build.MANUFACTURER == "Google" &&
            Build.MODEL == "Pixel 9 Pro XL" && Build.VERSION.SDK_INT == 37)
        check(target.packageName == SUBJECT && instrumentation.context.packageName == "$SUBJECT.test")
        check(target.applicationContext is VisualSandboxApplication)
        check(target.packageManager.hasSystemFeature(PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS))
        for (apk in listOf(target, instrumentation.context)) {
            val info = checkNotNull(apk.packageManager.getPackageArchiveInfo(
                apk.applicationInfo.sourceDir, PackageManager.GET_PERMISSIONS))
            check(info.packageName == apk.packageName)
            check(info.requestedPermissions.orEmpty().none { it.startsWith("android.permission.") })
        }
        val scope = DeviceScope(target, id)
        scope.checkDevice()

        // Validate the actual opened database before rendering anything. An ordinary or previously
        // used on-disk subject, even an empty one, may never supply the browser's business data.
        val app = target.applicationContext as VisualSandboxApplication
        val expected = app.getDatabasePath(FoodDatabase.TEST_DATABASE_NAME)
        check(expected.parentFile?.parentFile?.canonicalFile == app.cacheDir.canonicalFile)
        val privateFiles = app.noBackupFilesDir.canonicalFile
        check(privateFiles == File(expected.parentFile, "no_backup").canonicalFile)
        check(privateFiles.list()?.isEmpty() == true)
        check(!expected.exists())
        val db = FoodDatabase.localSandbox(app)
        check(File(checkNotNull(db.openHelper.writableDatabase.path)).canonicalFile == expected.canonicalFile)
        check(runBlocking { db.foodDao().operationCount() }.toLong() == 0L)
        val launch = Intent(target, MainActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        check(!target.packageManager.getActivityInfo(checkNotNull(launch.component), 0).exported)
        check(checkNotNull(target.getSystemService(ActivityManager::class.java))
            .isActivityStartAllowedOnDisplay(target, id, launch))
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(id)
        scope.checkDevice()
        val activity = instrumentation.startActivitySync(launch, options.toBundle()) as MainActivity
        val scopeLost = AtomicBoolean(false)
        // The virtual display can keep its own focus while the physical device locks.
        // Latch the protected screen-off broadcast even while a client handshake is stalled.
        val screenOff = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) scopeLost.set(true)
            }
        }
        var observingScreen = false
        val onFocus = ViewTreeObserver.OnWindowFocusChangeListener { focus -> if (!focus) scopeLost.set(true) }
        val onState = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_DESTROY) scopeLost.set(true)
        }
        try {
            target.registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), Context.RECEIVER_NOT_EXPORTED)
            observingScreen = true
            val start = SystemClock.elapsedRealtime()
            while (!instrumentation.ui { activity.hasWindowFocus() }) {
                scope.checkDevice()
                check(SystemClock.elapsedRealtime() - start < 8000)
                SystemClock.sleep(40)
            }
            instrumentation.ui {
                scope.checkActivity(activity)
                activity.window.decorView.viewTreeObserver.addOnWindowFocusChangeListener(onFocus)
                activity.lifecycle.addObserver(onState)
            }
            val window = VisualWindow(instrumentation, activity) {
                check(!scopeLost.get())
                scope.checkActivity(activity)
            }
            serveVisual(socket, key, window) {
                instrumentation.sendStatus(1, Bundle().apply { putString("egVisualReady", "1") })
            }
        } finally {
            key.fill(0)
            if (observingScreen) target.unregisterReceiver(screenOff)
            instrumentation.ui {
                activity.lifecycle.removeObserver(onState)
                val observer = activity.window.decorView.viewTreeObserver
                if (observer.isAlive) observer.removeOnWindowFocusChangeListener(onFocus)
                if (!activity.isDestroyed) activity.finishAndRemoveTask()
            }
        }
    }
}
