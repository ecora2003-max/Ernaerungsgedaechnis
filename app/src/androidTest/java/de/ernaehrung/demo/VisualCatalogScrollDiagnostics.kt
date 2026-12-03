package de.ernaehrung.demo

import android.content.Context
import android.graphics.Rect
import android.os.SystemClock

/** Observe existing UiAutomator calls. Formatting and I/O happen after the test. */
internal class VisualCatalogScrollDiagnostics(private val captureId: String) {
    private data class Call(
        val direction: String, val attempt: Int, val operation: String,
        val start: Long, val end: Long, val result: Boolean?
    )

    private val calls = mutableListOf<Call>()
    private data class Swipe(val direction: String, val attempt: Int, val viewport: Rect,
                             val x1: Int, val y1: Int, val x2: Int, val y2: Int, val steps: Int)
    private val swipes = mutableListOf<Swipe>()
    private var heading: Pair<String, Rect>? = null
    private val reached = mutableMapOf<String, Pair<String, Rect>>()

    init {
        require(captureId.matches(Regex("[a-f0-9]{32}")))
    }

    fun record(direction: String, attempt: Int, operation: String, start: Long, end: Long, result: Boolean?) {
        calls.add(Call(direction, attempt, operation, start, end, result))
    }

    fun menuHeading(label: String, bounds: Rect) { heading = label to bounds }

    fun swipe(direction: String, attempt: Int, viewport: Rect, x1: Int, y1: Int, x2: Int, y2: Int, steps: Int) {
        swipes.add(Swipe(direction, attempt, viewport, x1, y1, x2, y2, steps))
    }

    fun reachedTarget(direction: String, label: String, bounds: Rect) { reached[direction] = label to bounds }

    private fun Rect.columns() = listOf(left, top, right, bottom).joinToString("\t")

    fun save(context: Context) {
        context.openFileOutput("eg-catalog-scroll.tsv", Context.MODE_PRIVATE).bufferedWriter().use { output ->
            output.appendLine(captureId)
            calls.forEach { call ->
                output.appendLine(listOf(call.direction, call.attempt, call.operation, call.start,
                    call.end, call.result ?: "-").joinToString("\t"))
            }
            output.appendLine("scroll-input-v2")
            heading?.let { (label, bounds) -> output.appendLine("heading\t$label\t${bounds.columns()}") }
            for (direction in listOf("down", "up")) {
                for (swipe in swipes.filter { it.direction == direction }) {
                    output.appendLine(listOf("swipe", direction, swipe.attempt, swipe.viewport.columns(),
                        swipe.x1, swipe.y1, swipe.x2, swipe.y2, swipe.steps).joinToString("\t"))
                }
                reached[direction]?.let { (label, bounds) ->
                    output.appendLine("reached\t$direction\t$label\t${bounds.columns()}")
                }
            }
        }
    }
}

internal inline fun <T> VisualCatalogScrollDiagnostics?.observe(
    direction: String, attempt: Int, operation: String, resultFlag: (T) -> Boolean? = { it as? Boolean },
    action: () -> T
): T {
    if (this == null) return action()
    val start = SystemClock.elapsedRealtimeNanos()
    val result = action()
    val end = SystemClock.elapsedRealtimeNanos()
    record(direction, attempt, operation, start, end, resultFlag(result))
    return result
}
