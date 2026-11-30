package de.ernaehrung.demo

import android.graphics.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Host-side counterexamples for the instrumentation helper; these do not start an emulator. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class StandardBackupPickerItemsTest {
    private class Node(val area: Rect, val parent: Node? = null, val enabled: Boolean = true)
    private val pane = Node(Rect(0, 20, 320, 600))
    private val firstItem = Node(Rect(0, 60, 320, 120), pane)
    private val title = Node(Rect(16, 70, 260, 100), firstItem)

    private fun rows(vararg titles: Node) = pickerItems(pane, titles.toList(), { it.parent }, { it.area }, { it.enabled })

    @Test fun fiveReportsOfOneItemYieldOneSharedClickableArea() {
        val nested = Node(Rect(22, 75, 252, 98), title)
        val observed = rows(title, nested, title, nested, title)
        assertEquals(listOf(PickerItem(firstItem, Rect(22, 75, 252, 98))), observed)
    }

    @Test fun coincidentBoundsOfTwoRealItemsStayAmbiguous() {
        val secondItem = Node(Rect(firstItem.area), pane)
        assertEquals(2, rows(title, Node(Rect(title.area), secondItem)).size)
    }

    @Test fun otherPanesAndClippedOrConflictingLabelsCannotProduceATap() {
        val directory = Node(Rect(pane.area))
        val foreign = Node(Rect(title.area), Node(Rect(firstItem.area), directory))
        assertTrue(rows(foreign).isEmpty())
        assertTrue(rows(title, Node(Rect(16, 101, 50, 111), firstItem)).isEmpty())
        assertTrue(rows(Node(Rect(16, 118, 50, 131), firstItem)).single().bounds == Rect(16, 118, 50, 120))
        assertTrue(rows(Node(Rect(16, 120, 50, 150), firstItem)).isEmpty())
    }
}
