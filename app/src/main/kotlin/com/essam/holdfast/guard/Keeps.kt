package com.essam.holdfast.guard

import android.content.Context

/** How firmly an app is held. */
enum class Grip(val pins: Boolean) {
    /** Pinned while it runs, and brought back when it is gone. */
    FIRM(true),

    /** Left to the system while it runs, but brought back when it is gone. Costs less battery. */
    LIGHT(false);

    companion object {
        fun of(number: Int): Grip = entries.getOrElse(number) { FIRM }
    }
}

/** The list of kept apps. Written only by the guard process. */
class Keeps(context: Context) {
    private val prefs = context.getSharedPreferences("keeps", Context.MODE_PRIVATE)

    val isEmpty: Boolean get() = prefs.all.isEmpty()

    fun all(): Map<AppKey, Grip> = prefs.all.entries
        .mapNotNull { (k, v) -> (v as? String)?.let { text -> AppKey.parse(k) to gripOf(text) } }
        .sortedBy { it.first.toString() }
        .toMap()

    fun put(key: AppKey, grip: Grip) = prefs.edit().putString(key.toString(), grip.name).apply()

    fun remove(key: AppKey) = prefs.edit().remove(key.toString()).apply()

    private fun gripOf(text: String) = Grip.entries.firstOrNull { it.name == text } ?: Grip.FIRM
}
