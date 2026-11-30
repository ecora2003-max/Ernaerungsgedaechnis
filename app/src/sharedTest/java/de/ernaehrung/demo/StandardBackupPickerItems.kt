package de.ernaehrung.demo

import android.graphics.Rect

internal data class PickerItem<N>(val node: N, val bounds: Rect)

/** The ListView dispatches an item click to its direct child, even if nested title nodes repeat. */
internal fun <N : Any> pickerItems(
    pane: N, titles: List<N>, parent: (N) -> N?, bounds: (N) -> Rect, enabled: (N) -> Boolean
): List<PickerItem<N>> {
    val paneBounds = bounds(pane)
    val byItem = mutableMapOf<N, Rect>()
    for (title in titles) {
        val hit = Rect(bounds(title))
        if (!enabled(title) || hit.isEmpty) continue
        var item = title
        var ancestor = parent(item)
        while (ancestor != null && ancestor != pane) {
            item = ancestor
            ancestor = parent(item)
        }
        if (ancestor == null || !enabled(item) || !hit.intersect(bounds(item)) || !hit.intersect(paneBounds)) {
            return emptyList()
        }
        val previous = byItem[item]
        if (previous == null) byItem[item] = hit
        else if (!previous.intersect(hit)) return emptyList()
    }
    return byItem.map { (item, hit) -> PickerItem(item, hit) }
}
