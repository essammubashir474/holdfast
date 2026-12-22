package com.essam.holdfast.core

/**
 * The connection over which Google Play services receives messages for nearly every app. When it is
 * down, notifications wait at Google, no matter how alive the app itself is.
 *
 * Read from `dumpsys activity service com.google.android.gms/.gcm.GcmService`.
 */
data class PushLine(
    val connected: Boolean,
    /** How long the present connection has been up, or null when it is down or not told. */
    val upForMs: Long?,
    /** Minutes and seconds between signs of life, as the client last chose it; null if not told. */
    val heartbeatMs: Long?,
    /** Lost connections and late messages in the last 24 hours; null when this version keeps no record. */
    val dropsToday: Int?,
    val delayedToday: Int?,
) {
    companion object {
        private val CONNECTED = Regex("""Is client connected:\s*(true|false)""")
        private val CONNECT_TIME = Regex("""connectTime=([\d:]+)""")
        private val HEARTBEAT = Regex("""Heartbeat:.*?initial:\s*(\d+)s""")
        private const val SUMMARY = "24-Hour Hourly Activity"

        /** Null when the text is not that readout, for example because Play services is absent. */
        fun parse(dump: String): PushLine? {
            val connected = CONNECTED.find(dump)?.groupValues?.get(1)?.toBoolean()
                ?: if ("GcmService" in dump && "connected=" in dump) !dump.contains("connected=false") else return null
            val record = hourly(dump)
            return PushLine(
                connected = connected,
                upForMs = if (connected) CONNECT_TIME.find(dump)?.let { clock(it.groupValues[1]) } else null,
                heartbeatMs = HEARTBEAT.find(dump)?.let { it.groupValues[1].toLong() * 1000 },
                dropsToday = record?.first,
                delayedToday = record?.second,
            )
        }

        /** "33:23" is minutes and seconds, "1:02:03" has hours in front, "2:01:02:03" days. */
        internal fun clock(text: String): Long? {
            val parts = text.split(':').map { it.toLongOrNull() ?: return null }
            val units = longArrayOf(1, 60, 3_600, 86_400)
            if (parts.isEmpty() || parts.size > units.size) return null
            return parts.asReversed().withIndex().sumOf { (i, v) -> v * units[i] } * 1000
        }

        /**
         * `Hour (UTC)  | Conns | Drops | Primary Error | HiPri | Delay | MaxLat | HB>2s`, one row per
         * hour with activity. Columns are found by their title, since the table is not a fixed format.
         */
        private fun hourly(dump: String): Pair<Int, Int>? {
            val lines = dump.substringAfter(SUMMARY, "").lines()
            val head = lines.indexOfFirst { "| Drops" in it && "| Delay" in it }
            if (head < 0) return null
            val titles = lines[head].split('|').map { it.trim() }
            val drops = titles.indexOf("Drops")
            val delay = titles.indexOf("Delay")
            var rows = 0
            var sumDrops = 0
            var sumDelay = 0
            for (line in lines.drop(head + 1)) {
                val cells = line.split('|').map { it.trim() }
                if (cells.size == titles.size) {
                    rows++
                    sumDrops += cells[drops].toIntOrNull() ?: 0
                    sumDelay += cells[delay].toIntOrNull() ?: 0
                } else if (line.trim().startsWith("---") || (line.isBlank() && rows > 0)) {
                    break
                }
            }
            return sumDrops to sumDelay
        }
    }
}
