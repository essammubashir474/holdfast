package com.essam.holdfast.core

/**
 * How late a notification was: the time the message carries against the time it appeared.
 *
 * Only the two times are looked at. What a notification says is never read or stored.
 */
object Delays {
    /** Older than this, the time on a notification is no longer "when the message was sent". */
    private const val PLAUSIBLE_MS = 12 * 60 * 60_000L

    /** Closer to the moment of posting than any message from afar can be: the app stamped it itself. */
    private const val STAMPED_HERE_MS = 100L

    /** Phone and server clocks differ a little; a message cannot arrive before it was sent. */
    private const val CLOCK_SLACK_MS = 2_000L

    /**
     * @return the delay in milliseconds, or null when this notification says nothing about it
     */
    fun of(messageTime: Long, postedAt: Long): Long? {
        if (messageTime <= 0L || postedAt <= 0L) return null
        val delay = postedAt - messageTime
        return when {
            delay < -CLOCK_SLACK_MS -> null
            delay > PLAUSIBLE_MS -> null
            // Apps that do not set a time get the moment of posting: that is not a measurement.
            delay in -STAMPED_HERE_MS..STAMPED_HERE_MS -> null
            else -> maxOf(0L, delay)
        }
    }

    data class Summary(val count: Int, val medianMs: Long, val p90Ms: Long, val worstMs: Long, val late: Int)

    /** @param lateMs from which delay on a message counts as late */
    fun summarise(delays: List<Long>, lateMs: Long = 60_000L): Summary? {
        if (delays.isEmpty()) return null
        val sorted = delays.sorted()
        return Summary(
            count = sorted.size,
            medianMs = percentile(sorted, 50),
            p90Ms = percentile(sorted, 90),
            worstMs = sorted.last(),
            late = sorted.count { it >= lateMs },
        )
    }

    /** Nearest-rank percentile of an already sorted list. */
    private fun percentile(sorted: List<Long>, p: Int): Long {
        val rank = (p * sorted.size + 99) / 100
        return sorted[(rank - 1).coerceIn(0, sorted.size - 1)]
    }
}
