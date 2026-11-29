package de.ernaehrung.demo.data.local

/** Duration diagnostics only. Overlapping energy records are never summed into an energy estimate. */
internal data class FitnessActivityCoverage(
    val dayMillis: Long,
    val coveredMillis: Long,
    val overlapMillis: Long,
    val crossSourceOverlapMillis: Long,
    val sources: Set<String>
) {
    val hasOverlap get() = overlapMillis > 0L
}

/**
 * Intersect current source intervals with the actual local-day bounds, including DST.
 * The same millisecond can enter each duration at most once. Touching intervals
 * are not overlapping. Full time coverage does not establish complete activity energy.
 */
internal fun activityCoverage(
    dayStart: Long,
    dayEnd: Long,
    intervals: List<HealthSourceInterval>
): FitnessActivityCoverage {
    require(dayEnd > dayStart)
    val events = sortedMapOf<Long, MutableMap<String, Int>>()
    val sources = sortedSetOf<String>()
    fun event(at: Long, source: String, delta: Int) {
        val changes = events.getOrPut(at) { mutableMapOf() }
        changes[source] = (changes[source] ?: 0) + delta
    }
    for (interval in intervals) {
        val start = maxOf(dayStart, interval.startAt)
        val end = minOf(dayEnd, interval.endAt)
        if (start >= end) continue
        sources += interval.sourcePackage
        event(start, interval.sourcePackage, 1)
        event(end, interval.sourcePackage, -1)
    }
    var previous = dayStart
    var activeCount = 0
    var covered = 0L
    var overlap = 0L
    var crossSourceOverlap = 0L
    val active = mutableMapOf<String, Int>()
    for ((at, changes) in events) {
        val span = at - previous
        if (activeCount > 0) covered += span
        if (activeCount > 1) overlap += span
        if (active.size > 1) crossSourceOverlap += span
        for ((source, delta) in changes) {
            val count = (active[source] ?: 0) + delta
            if (count == 0) active.remove(source) else active[source] = count
            activeCount += delta
        }
        previous = at
    }
    return FitnessActivityCoverage(dayEnd - dayStart, covered, overlap, crossSourceOverlap, sources)
}
