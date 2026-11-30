package de.ernaehrung.demo

import android.content.Context
import android.os.SystemClock

/** Observe existing UiAutomator calls. Formatting and I/O happen after the test. */
internal class VisualCatalogScrollDiagnostics(private val captureId: String) {
    private data class Call(
        val direction: String, val attempt: Int, val operation: String,
        val start: Long, val end: Long, val result: Boolean?
    )

    private val calls = mutableListOf<Call>()

    init {
        require(captureId.matches(Regex("[a-f0-9]{32}")))
    }

    fun record(direction: String, attempt: Int, operation: String, start: Long, end: Long, result: Boolean?) {
        calls.add(Call(direction, attempt, operation, start, end, result))
    }

    fun save(context: Context) {
        context.openFileOutput("eg-catalog-scroll.tsv", Context.MODE_PRIVATE).bufferedWriter().use { output ->
            output.appendLine(captureId)
            calls.forEach { call ->
                output.appendLine(listOf(call.direction, call.attempt, call.operation, call.start,
                    call.end, call.result ?: "-").joinToString("\t"))
            }
        }
    }
}

internal inline fun <T> VisualCatalogScrollDiagnostics?.observe(
    direction: String, attempt: Int, operation: String, action: () -> T
): T {
    if (this == null) return action()
    val start = SystemClock.elapsedRealtimeNanos()
    val result = action()
    val end = SystemClock.elapsedRealtimeNanos()
    record(direction, attempt, operation, start, end, result as? Boolean)
    return result
}
