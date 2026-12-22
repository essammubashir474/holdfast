package com.essam.holdfast.guard

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log

/** What happened, and when. The basis for every number the app shows. */
enum class Kind {
    /** A process of a kept app ended. `detail` is the ExitCause, `text` the system's own words. */
    GONE,

    /** We brought it back. `value` is how long it was away, in milliseconds. */
    WOKEN,

    /** It is running again, but not through us. `value` is how long it was away. */
    BACK,

    /** We tried, and it did not come back. */
    WAKE_FAILED,

    /** We left it alone on purpose. `detail` says why. */
    LEFT,

    /** A notification arrived. `value` is its delay in milliseconds. */
    DELAY,

    /** The phone holds its process frozen, although it is kept. */
    FROZEN,

    /** An app that is not kept had been silenced and was made reachable again. `detail` is the ExitCause. */
    FREED,

    /** The guard itself started. `detail` says what started it, `value` how long it was away. */
    GUARD_UP,
}

class Entry(
    val id: Long,
    val at: Long,
    val app: String,
    val kind: Kind,
    val value: Long,
    val detail: String,
    val text: String,
)

class Journal(context: Context) : SQLiteOpenHelper(context, "journal.db", null, 1) {
    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE entry(
                 id INTEGER PRIMARY KEY AUTOINCREMENT, at INTEGER NOT NULL, app TEXT NOT NULL,
                 kind TEXT NOT NULL, value INTEGER NOT NULL, detail TEXT NOT NULL, text TEXT NOT NULL)""",
        )
        db.execSQL("CREATE INDEX entry_app ON entry(app, at)")
        db.execSQL("CREATE INDEX entry_at ON entry(at)")
    }

    override fun onUpgrade(db: SQLiteDatabase, from: Int, to: Int) = Unit

    fun add(kind: Kind, app: String, value: Long = 0, detail: String = "", text: String = "", at: Long = System.currentTimeMillis()) {
        val row = ContentValues().apply {
            put("at", at); put("app", app); put("kind", kind.name)
            put("value", value); put("detail", detail); put("text", text.take(300))
        }
        write { insert("entry", null, row) }
    }

    /** The phone's storage may be full or failing. The apps are to be looked after all the same. */
    private fun write(block: SQLiteDatabase.() -> Unit) {
        try {
            writableDatabase.block()
        } catch (e: SQLiteException) {
            Log.w(Guard.TAG, "the journal cannot be written: $e")
        }
    }

    /** Everything but message delays, newest first. An empty [app] means every app. */
    fun events(app: String, since: Long, limit: Int): List<Entry> {
        val where = "at >= ? AND kind <> ?" + if (app.isEmpty()) "" else " AND app = ?"
        val args = if (app.isEmpty()) arrayOf("$since", Kind.DELAY.name) else arrayOf("$since", Kind.DELAY.name, app)
        readableDatabase.query("entry", null, where, args, null, null, "id DESC", "$limit").use { c ->
            val out = ArrayList<Entry>(c.count)
            while (c.moveToNext()) {
                val kind = runCatching { Kind.valueOf(c.getString(3)) }.getOrNull() ?: continue
                out += Entry(c.getLong(0), c.getLong(1), c.getString(2), kind, c.getLong(4), c.getString(5), c.getString(6))
            }
            return out
        }
    }

    fun count(kind: Kind, app: String, since: Long): Int {
        val sql = "SELECT COUNT(*) FROM entry WHERE kind = ? AND at >= ?" + if (app.isEmpty()) "" else " AND app = ?"
        val args = if (app.isEmpty()) arrayOf(kind.name, "$since") else arrayOf(kind.name, "$since", app)
        readableDatabase.rawQuery(sql, args).use { return if (it.moveToFirst()) it.getInt(0) else 0 }
    }

    fun values(kind: Kind, app: String, since: Long): List<Long> {
        val sql = "SELECT value FROM entry WHERE kind = ? AND at >= ?" + if (app.isEmpty()) "" else " AND app = ?"
        val args = if (app.isEmpty()) arrayOf(kind.name, "$since") else arrayOf(kind.name, "$since", app)
        readableDatabase.rawQuery(sql, args).use { c ->
            return ArrayList<Long>(c.count).apply { while (c.moveToNext()) add(c.getLong(0)) }
        }
    }

    /** Keeps the file small: a month is enough to see whether things got better. */
    fun trim(now: Long = System.currentTimeMillis()) {
        write { delete("entry", "at < ?", arrayOf("${now - KEEP_MS}")) }
    }

    private companion object {
        const val KEEP_MS = 30L * 24 * 60 * 60_000
    }
}
