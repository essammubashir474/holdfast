package com.essam.holdfast.core

/**
 * One running process, as `dumpsys activity lru` lists it.
 *
 * @param uid the uid the process really runs under (an isolated child has its own, see [ownerUid])
 * @param ownerUid the uid of the app it belongs to
 * @param rank how important the system thinks it is right now
 */
data class Proc(
    val pid: Int,
    val name: String,
    val uid: Int,
    val ownerUid: Int,
    val rank: Rank,
    val state: String,
) {
    val isIsolated: Boolean get() = uid != ownerUid
    val userId: Int get() = ownerUid / Uids.PER_USER
}

/** The system's own importance ladder, from "never touch" down to "kill whenever you like". */
enum class Rank(val label: String, val adj: Int) {
    NATIVE("ntv", -1000),
    SYSTEM("sys", -900),
    PERSISTENT("pers", -800),
    PERSISTENT_SERVICE("psvc", -700),
    FOREGROUND("fg", 0),
    VISIBLE("vis", 100),
    PERCEPTIBLE("prcp", 200),
    PERCEPTIBLE_MEDIUM("prcm", 225),
    PERCEPTIBLE_LOW("prcl", 250),
    BACKUP("bkup", 300),
    HEAVY("hvy", 400),
    SERVICE("svc", 500),
    HOME("home", 600),
    PREVIOUS("prev", 700),
    SERVICE_B("svcb", 800),
    CACHED("cch", 900),
    UNKNOWN("?", 1001);

    /** True when neither Android's freezer nor its cached-process clean-up will pick this process. */
    val isHeld: Boolean get() = adj <= PERCEPTIBLE_LOW.adj

    /** True for processes that Android itself treats as spare and may freeze or drop at any time. */
    val isSpare: Boolean get() = this == CACHED || this == UNKNOWN

    companion object {
        fun of(text: String): Rank {
            // "cch+ 5", "cch+15" and plain "cch" are all the same rung.
            val key = text.trim().substringBefore('+').trim().lowercase()
            return entries.firstOrNull { it.label == key } ?: UNKNOWN
        }
    }
}

object Uids {
    const val PER_USER = 100_000
    const val FIRST_APP = 10_000
    const val FIRST_ISOLATED = 99_000

    fun uid(userId: Int, appId: Int): Int = userId * PER_USER + appId
    fun userOf(uid: Int): Int = uid / PER_USER
    fun appOf(uid: Int): Int = uid % PER_USER
}

object LruParser {
    /**
     * `  #66: cch+ 5 CEM  -------- 7714:com.example:push/u0a149 act:recents`
     *
     * The importance column can contain a blank, so the line is anchored on the
     * `pid:process/user` part and everything in front of it is read backwards.
     */
    private val LINE = Regex("""^\s*#\s*\d+:\s+(.*?)\s+(\d+):(\S+)/(\S+?)(?:\s.*)?$""")
    private val OWNER = Regex("""^u(\d+)([as])(\d+)(?:i(\d+)|ai(\d+))?$""")

    fun parse(dump: String): List<Proc> = dump.lineSequence().mapNotNull(::parseLine).toList()

    fun parseLine(line: String): Proc? {
        val m = LINE.find(line) ?: return null
        val (head, pid, name, owner) = m.destructured
        val pidNumber = pid.toIntOrNull() ?: return null
        val (uid, ownerUid) = parseOwner(owner) ?: return null

        // head = "<rank> <state> <capabilities>". The state is found by name, not by position, so
        // an extra or missing column in some phone maker's build does not shift everything.
        val words = head.trim().split(Regex("""\s+"""))
        val at = words.indexOfLast { it in STATES }
        val state = if (at >= 0) words[at] else ""
        val rankText = if (at >= 0) words.subList(0, at).joinToString(" ") else words.first()
        return Proc(pidNumber, name, uid, ownerUid, Rank.of(rankText), state)
    }

    /** Short names from ProcessList.makeProcStateString. */
    private val STATES = setOf(
        "PER", "PERU", "TOP", "BTOP", "FGS", "BFGS", "IMPF", "IMPB", "TRNB", "BKUP", "SVC", "RCVR",
        "TPSL", "HVY", "HOME", "LAST", "CAC", "CACC", "CRE", "CEM", "NONE", "??",
    )

    /** Returns (real uid, uid of the owning app). */
    internal fun parseOwner(text: String): Pair<Int, Int>? {
        text.toIntOrNull()?.let { return it to it }
        val m = OWNER.find(text) ?: return null
        val user = m.groupValues[1].toInt()
        val number = m.groupValues[3].toInt()
        val appId = if (m.groupValues[2] == "a") Uids.FIRST_APP + number else number
        val owner = Uids.uid(user, appId)
        val isolated = m.groupValues[4].ifEmpty { m.groupValues[5] }
        if (isolated.isEmpty()) return owner to owner
        return Uids.uid(user, Uids.FIRST_ISOLATED + isolated.toInt()) to owner
    }
}
