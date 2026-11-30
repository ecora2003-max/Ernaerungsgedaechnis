package de.ernaehrung.demo

import android.graphics.Rect
import android.os.SystemClock
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2

/** Re-read the accessibility tree when a real navigation transition replaces a node. */
internal fun UiDevice.awaitVisualNode(
    selector: BySelector,
    timeoutMs: Long,
    description: String = selector.toString(),
    matches: (UiObject2) -> Boolean = { true }
): UiObject2 = awaitVisualNode(selector, timeoutMs, description, null, matches)

internal fun UiDevice.awaitVisualNode(
    selector: BySelector,
    timeoutMs: Long,
    description: String = selector.toString(),
    observedBounds: ((Rect) -> Unit)?,
    matches: (UiObject2) -> Boolean = { true }
): UiObject2 {
    val deadline = SystemClock.uptimeMillis() + timeoutMs
    do {
        try {
            for (node in findObjects(selector)) {
                val bounds = node.visibleBounds
                if (!bounds.isEmpty && matches(node)) {
                    observedBounds?.invoke(bounds)
                    return node
                }
            }
        } catch (_: StaleObjectException) {
            // Only the lookup is retried. All user inputs stay outside this read.
        }
        val remaining = deadline - SystemClock.uptimeMillis()
        if (remaining > 0) SystemClock.sleep(minOf(remaining, 50))
    } while (SystemClock.uptimeMillis() < deadline)
    throw AssertionError("No visible $description within ${timeoutMs}ms")
}

internal fun UiObject2.selfOrAncestorMatches(predicate: (UiObject2) -> Boolean): Boolean {
    var current: UiObject2? = this
    while (current != null) {
        if (predicate(current)) return true
        current = current.parent
    }
    return false
}

internal fun UiDevice.awaitVisualMenuAction(selector: BySelector, timeoutMs: Long) {
    awaitVisualNode(selector, timeoutMs, "enabled menu action $selector") { item ->
        item.selfOrAncestorMatches { it.isClickable && it.isEnabled }
    }
}
