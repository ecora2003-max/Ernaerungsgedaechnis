package de.ernaehrung.demo;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.KeyguardManager;
import android.app.UiAutomation;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayDeque;
import java.util.regex.Pattern;

/** Exercises only the ordinary launcher activity of the isolated offline build. */
public final class PixelAcceptanceInstrumentation extends Instrumentation {
    private static final Pattern PACKAGE = Pattern.compile(
        "de\\.ernaehrung\\.demo\\.localrunner\\.acceptance\\.r[1-9][0-9]{0,15}a[1-9][0-9]{0,4}"
    );
    private static final String ACTIVITY = "de.ernaehrung.demo.MainActivity";
    private static final String HOME = "Dein Alltag. Im Blick.";
    private static final String WORKSPACES = "Deine Arbeitsbereiche";
    private static final int MAX_NODES = 512;
    private static final long VIEW_TIMEOUT_MS = 8_000L;

    private String subject;
    private Activity activity;
    private UiAutomation automation;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    @Override public void onStart() {
        String phase = "IDENTITY";
        int result = Activity.RESULT_CANCELED;
        try {
            verifyProfile();
            phase = "LAUNCH";
            activity = startActivitySync(new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(new ComponentName(subject, ACTIVITY))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            require(subject.equals(activity.getPackageName()));
            automation = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
            phase = "HOME";
            waitForLabel(HOME, false, false);
            phase = "MORE";
            waitForLabel("Mehr", true, true);
            waitForLabel(WORKSPACES, false, false);
            phase = "TRAINING";
            waitForLabel("Trainingsjournal", true, true);
            waitForLabel("Trainingsjournal · lokal", false, false);
            waitForLabel("Abgeschlossenes Training manuell erfassen", true, false);
            phase = "BACK";
            waitForLabel("Zurück", true, true);
            waitForLabel(WORKSPACES, false, false);
            phase = "RETURN_HOME";
            waitForLabel("Start", true, true);
            waitForLabel(HOME, false, false);
            phase = "COMPLETE";
            result = Activity.RESULT_OK;
        } catch (RuntimeException failure) {
            // Report only the bounded phase, never the received accessibility text or exception.
        } finally {
            try {
                closeActivity();
            } catch (RuntimeException failure) {
                phase = "CLOSE";
                result = Activity.RESULT_CANCELED;
            }
            report(result, result == Activity.RESULT_OK ? "PASS" : "FAIL", phase);
        }
    }

    private void verifyProfile() {
        Context context = getTargetContext();
        subject = context.getPackageName();
        require(PACKAGE.matcher(subject).matches());
        require((subject + ".test").equals(getContext().getPackageName()));
        require(Build.VERSION.SDK_INT == 37 && "Google".equalsIgnoreCase(Build.MANUFACTURER)
            && "Pixel 9 Pro XL".equals(Build.MODEL));
        require(!"ranchu".equals(Build.HARDWARE) && !"goldfish".equals(Build.HARDWARE)
            && !"cuttlefish".equals(Build.HARDWARE));
        ApplicationInfo app = context.getApplicationInfo();
        require((app.flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0);
        require(("/data/user/0/" + subject).equals(app.dataDir)
            || ("/data/data/" + subject).equals(app.dataDir));
        requireInteractiveOwner();
    }

    private void requireInteractiveOwner() {
        Context context = getTargetContext();
        PowerManager power = context.getSystemService(PowerManager.class);
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        require(power != null && keyguard != null && power.isInteractive()
            && !keyguard.isKeyguardLocked() && !keyguard.isDeviceLocked());
    }

    private void waitForLabel(String label, boolean enabled, boolean click) {
        long deadline = SystemClock.uptimeMillis() + VIEW_TIMEOUT_MS;
        do {
            requireInteractiveOwner();
            boolean[] focused = {false};
            runOnMainSync(() -> focused[0] = activity.hasWindowFocus());
            if (focused[0]) {
                AccessibilityNodeInfo root = automation.getRootInActiveWindow();
                if (root != null) {
                    require(matches(subject, root.getPackageName()));
                    AccessibilityNodeInfo match = findLabel(root, label);
                    AccessibilityNodeInfo action = match == null || !enabled ? null : clickable(match);
                    if (match != null && (!enabled || action != null)) {
                        if (click) {
                            requireInteractiveOwner();
                            require(action != null && action.refresh() && ownVisible(action)
                                && action.isEnabled() && action.isClickable()
                                && action.performAction(AccessibilityNodeInfo.ACTION_CLICK));
                        }
                        return;
                    }
                }
            }
            SystemClock.sleep(120L);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new IllegalStateException("Expected view unavailable");
    }

    private AccessibilityNodeInfo findLabel(AccessibilityNodeInfo root, String label) {
        ArrayDeque<AccessibilityNodeInfo> pending = new ArrayDeque<>();
        pending.add(root);
        AccessibilityNodeInfo match = null;
        int visited = 0;
        while (!pending.isEmpty()) {
            AccessibilityNodeInfo node = pending.remove();
            require(++visited <= MAX_NODES);
            if (!ownVisible(node)) continue;
            if (matches(label, node.getText()) || matches(label, node.getContentDescription())) {
                require(match == null || match.equals(node));
                match = node;
            }
            int children = node.getChildCount();
            require(pending.size() + visited + children <= MAX_NODES);
            for (int i = 0; i < children; i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null) pending.add(child);
            }
        }
        return match;
    }

    private AccessibilityNodeInfo clickable(AccessibilityNodeInfo node) {
        for (int depth = 0; depth < 4 && node != null; depth++, node = node.getParent()) {
            if (!ownVisible(node) || !node.isEnabled()) return null;
            if (node.isClickable()) return node;
        }
        return null;
    }

    private boolean ownVisible(AccessibilityNodeInfo node) {
        return matches(subject, node.getPackageName()) && node.isVisibleToUser();
    }

    private static boolean matches(String expected, CharSequence actual) {
        return actual != null && expected.contentEquals(actual);
    }

    private void closeActivity() {
        if (activity != null) runOnMainSync(activity::finishAndRemoveTask);
    }

    private void report(int resultCode, String result, String phase) {
        Bundle report = new Bundle();
        report.putString("egNativeAcceptance", result);
        report.putString("egNativeAcceptancePhase", phase);
        finish(resultCode, report);
    }

    private static void require(boolean expected) {
        if (!expected) throw new IllegalStateException("Acceptance precondition failed");
    }
}
