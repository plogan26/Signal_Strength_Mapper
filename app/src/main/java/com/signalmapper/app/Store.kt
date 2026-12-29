package com.signalmapper.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.Calendar
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The SQLite database.
 *
 * All access goes through [executor], a single thread. Work therefore runs in the order it was
 * queued, so a point recorded during a load is delivered to the map either inside that load or
 * after it: never twice, and never lost.
 */
class Store private constructor(context: Context) :
    SQLiteOpenHelper(context, "signal_mapper.db", null, 1) {

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE sessions (id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "started_at INTEGER NOT NULL, ended_at INTEGER)"
        )
        db.execSQL(
            "CREATE TABLE points (id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "session_id INTEGER NOT NULL REFERENCES sessions(id) ON DELETE CASCADE, " +
                "time INTEGER NOT NULL, lat REAL NOT NULL, lon REAL NOT NULL, accuracy REAL NOT NULL, " +
                "dbm INTEGER, level INTEGER NOT NULL, network TEXT NOT NULL, carrier TEXT NOT NULL)"
        )
        db.execSQL("CREATE INDEX points_session ON points(session_id)")
        db.execSQL("CREATE INDEX points_time ON points(time)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun startSession(time: Long): Long =
        writableDatabase.insertOrThrow("sessions", null, ContentValues().apply { put("started_at", time) })

    /** Ends a trip. A trip that recorded nothing is removed. */
    fun endSession(id: Long, time: Long) {
        writableDatabase.update(
            "sessions", ContentValues().apply { put("ended_at", time) }, "id = ?", arrayOf(id.toString())
        )
        deleteEmptySessions()
    }

    /** Ends trips left open because Android killed the app or the phone restarted. */
    fun closeInterruptedSessions() {
        writableDatabase.execSQL(
            "UPDATE sessions SET ended_at = COALESCE(" +
                "(SELECT MAX(time) FROM points WHERE session_id = sessions.id), started_at) " +
                "WHERE ended_at IS NULL"
        )
        deleteEmptySessions()
    }

    private fun deleteEmptySessions() {
        writableDatabase.delete(
            "sessions", "ended_at IS NOT NULL AND id NOT IN (SELECT session_id FROM points)", null
        )
    }

    fun deleteSession(id: Long) {
        writableDatabase.delete("sessions", "id = ?", arrayOf(id.toString()))
    }

    /** Saves [p] and returns it with its database id. */
    fun addPoint(p: SignalPoint): SignalPoint {
        val id = writableDatabase.insertOrThrow("points", null, ContentValues().apply {
            put("session_id", p.sessionId)
            put("time", p.time)
            put("lat", p.lat)
            put("lon", p.lon)
            put("accuracy", p.accuracy)
            put("dbm", p.signal.dbm)
            put("level", p.signal.level)
            put("network", p.signal.network)
            put("carrier", p.signal.carrier)
        })
        return p.copy(id = id)
    }

    fun trips(): List<Trip> = readableDatabase.rawQuery(
        "SELECT s.id, s.started_at, s.ended_at, COUNT(p.id) FROM sessions s " +
            "LEFT JOIN points p ON p.session_id = s.id GROUP BY s.id ORDER BY s.started_at DESC, s.id DESC",
        null
    ).use { c ->
        buildList {
            while (c.moveToNext()) {
                add(Trip(c.getLong(0), c.getLong(1), if (c.isNull(2)) null else c.getLong(2), c.getInt(3)))
            }
        }
    }

    fun points(filter: Filter): List<SignalPoint> {
        val (where, arg) = when (filter) {
            is Filter.OneTrip -> "session_id = ?" to filter.id
            is Filter.Recent -> "time >= ?" to startOf(filter)
        }
        return readableDatabase.rawQuery(
            "SELECT id, session_id, time, lat, lon, accuracy, dbm, level, network, carrier " +
                "FROM points WHERE $where ORDER BY id",
            arrayOf(arg.toString())
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        SignalPoint(
                            c.getLong(0), c.getLong(1), c.getLong(2), c.getDouble(3), c.getDouble(4), c.getFloat(5),
                            SignalReading(if (c.isNull(6)) null else c.getInt(6), c.getInt(7), c.getString(8), c.getString(9))
                        )
                    )
                }
            }
        }
    }

    private fun startOf(filter: Filter.Recent): Long = when (filter.days) {
        null -> 0L
        0 -> Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        else -> System.currentTimeMillis() - filter.days * 86_400_000L
    }

    companion object {
        val executor: ExecutorService = Executors.newSingleThreadExecutor()

        @Volatile private var instance: Store? = null

        fun get(context: Context): Store = instance ?: synchronized(this) {
            instance ?: Store(context.applicationContext).also { instance = it }
        }
    }
}
