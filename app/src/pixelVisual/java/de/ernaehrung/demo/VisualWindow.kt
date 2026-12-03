package de.ernaehrung.demo

import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect as ComposeRect
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

private data class Target(val id: Int, val tag: String, val bounds: ComposeRect, val ownerPage: String?)
private data class Layout(val crop: Rect, val page: Target, val buttons: List<Target>)
private data class Snapshot(val layout: Layout, val nodes: Map<Int, SemanticsNode>)
private data class Ticket(val created: Long, val layout: Layout)

private fun View.owners(result: MutableList<ViewRootForTest>) {
    if (this is ViewRootForTest) {
        result.add(this)
    } else if (this is ViewGroup) {
        for (i in 0 until childCount) getChildAt(i).owners(result)
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
internal class VisualWindow(
    private val instrumentation: Instrumentation,
    private val activity: MainActivity,
    private val guard: () -> Unit
) : VisualEndpoint {
    private val tickets = LinkedHashMap<String, Ticket>()
    private val main = Handler(Looper.getMainLooper())

    override fun checkSession() = instrumentation.ui(guard)

    /** Called on the app's own UI thread. Only the single Compose owner under Android's private
     * Activity content is traversed. Menus, system overlays and keyboards belong to other windows. */
    private fun snapshot(): Snapshot? {
        guard()
        val content = activity.findViewById<View>(android.R.id.content)
        if (!content.isAttachedToWindow || !content.isShown || content.width !in 1..4096 ||
            content.height !in 1..4096) return null
        val owners = mutableListOf<ViewRootForTest>()
        content.owners(owners)
        val owner = owners.singleOrNull() ?: return null
        if (!owner.isLifecycleInResumedState || owner.hasPendingMeasureOrLayout) return null
        val offset = IntArray(2)
        content.getLocationInWindow(offset)
        val crop = Rect(offset[0], offset[1], offset[0] + content.width, offset[1] + content.height)
        val nodes = mutableMapOf<Int, SemanticsNode>()
        val visible = mutableListOf<Target>()
        fun walk(node: SemanticsNode, ownerPage: String?) {
            val tag = node.config.getOrNull(SemanticsProperties.TestTag)
            val isPage = tag?.startsWith("workspace_page_") == true
            if (tag != null && (isPage || VisualNavigation.isButton(ownerPage, tag)) &&
                !node.config.contains(SemanticsProperties.Disabled)) {
                val b = node.boundsInWindow
                if (b.width > 0 && b.height > 0 &&
                    listOf(b.left, b.top, b.right, b.bottom).all(Float::isFinite)) {
                    nodes[node.id] = node
                    visible.add(Target(node.id, tag, b, ownerPage))
                }
            }
            node.children.forEach { walk(it, if (isPage) tag else ownerPage) }
        }
        walk(owner.semanticsOwner.rootSemanticsNode, null)
        // A second workspace page during a transition also blocks a frame when that page is unsupported.
        val page = visible.singleOrNull { it.tag.startsWith("workspace_page_") } ?: return null
        if (!VisualNavigation.supportsPage(page.tag)) return null
        val buttonsNow = visible.filter { VisualNavigation.canTap(page.tag, it.ownerPage, it.tag) }
        if (buttonsNow.map { it.tag }.distinct().size != buttonsNow.size) return null
        return Snapshot(Layout(crop, page, buttonsNow), nodes)
    }

    override fun frame(): ImageFrame? {
        val before = instrumentation.ui { snapshot()?.layout } ?: return null
        val scale = minOf(1f, 720f / before.crop.width(), 1280f / before.crop.height())
        val bitmap = Bitmap.createBitmap((before.crop.width() * scale).roundToInt().coerceAtLeast(1),
            (before.crop.height() * scale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val done = CountDownLatch(1)
        var copied = false
        // PixelCopy copies only this Activity's Window surface, cropped to its own content.
        // On timeout the callback can still own the bitmap, so only recycle a completed copy.
        instrumentation.ui {
            guard()
            PixelCopy.request(activity.window, Rect(before.crop), bitmap, { status ->
                copied = status == PixelCopy.SUCCESS
                done.countDown()
            }, main)
        }
        if (!done.await(1000, TimeUnit.MILLISECONDS)) return null
        try {
            if (!copied || instrumentation.ui { snapshot()?.layout } != before) return null
            val bytes = ByteArrayOutputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 78, it))
                it.toByteArray()
            }
            val now = SystemClock.elapsedRealtime()
            tickets.entries.removeAll { now - it.value.created > 2000 }
            if (tickets.size >= 24) tickets.remove(tickets.keys.first())
            val id = randomId()
            tickets[id] = Ticket(now, before)
            return ImageFrame(id, bytes)
        } finally {
            bitmap.recycle()
        }
    }

    override fun navigate(command: List<String>): Boolean {
        val ticket = tickets.remove(command[1]) ?: return false
        return instrumentation.ui {
            guard()
            if (SystemClock.elapsedRealtime() - ticket.created > 2000) return@ui false
            val now = snapshot() ?: return@ui false
            if (now.layout != ticket.layout) return@ui false
            val crop = now.layout.crop
            fun point(at: Int) = Offset(crop.left + command[at].toInt() / 9999f * (crop.width() - 1),
                crop.top + command[at + 1].toInt() / 9999f * (crop.height() - 1))
            val from = point(2)
            val ok = if (command[0] == "TAP") {
                val target = now.layout.buttons.singleOrNull { it.bounds.contains(from) } ?: return@ui false
                val click = now.nodes[target.id]?.config?.getOrNull(SemanticsActions.OnClick)?.action
                click?.invoke() == true
            } else {
                val page = now.layout.page
                val to = point(4)
                val dy = from.y - to.y
                if (!page.bounds.contains(from) || !page.bounds.contains(to) ||
                    abs(dy) < 16 || abs(dy) <= abs(to.x - from.x)) return@ui false
                val scroll = now.nodes[page.id]?.config?.getOrNull(SemanticsActions.ScrollBy)?.action
                scroll?.invoke(0f, dy.coerceIn(-page.bounds.height, page.bounds.height)) == true
            }
            if (ok) tickets.clear()
            ok
        }
    }
}
