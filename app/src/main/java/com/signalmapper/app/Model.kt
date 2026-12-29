package com.signalmapper.app

import android.graphics.Color
import android.location.Location
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.ln
import kotlin.math.sinh
import kotlin.math.tan

/** Signal levels, with their colors and names. [value] is what is stored in the database. */
enum class Level(val value: Int, val label: String, val color: Int) {
    GREAT(4, "Great", Color.parseColor("#2E9E44")),
    GOOD(3, "Good", Color.parseColor("#9BE15D")),
    FAIR(2, "Fair", Color.parseColor("#FFD93B")),
    POOR(1, "Poor", Color.parseColor("#FF9130")),
    VERY_POOR(0, "Very poor", Color.parseColor("#E53935")),
    NO_SERVICE(-1, "No service", Color.parseColor("#8A8F98"));

    companion object {
        fun of(value: Int): Level = entries.firstOrNull { it.value == value } ?: NO_SERVICE
    }
}

/** The signal at one moment. [dbm] is null and [level] is -1 when there is no service. */
data class SignalReading(val dbm: Int?, val level: Int, val network: String, val carrier: String) {
    fun describe(): String =
        if (level < 0) Level.NO_SERVICE.label
        else listOfNotNull(network, dbm?.let(::formatDbm)).joinToString(" · ")

    companion object {
        val NO_SERVICE = SignalReading(null, -1, "", "")
    }
}

data class SignalPoint(
    val id: Long,
    val sessionId: Long,
    val time: Long,
    val lat: Double,
    val lon: Double,
    val accuracy: Float,
    val signal: SignalReading,
)

data class Trip(val id: Long, val startedAt: Long, val endedAt: Long?, var pointCount: Int)

/** What the map is showing. */
sealed class Filter {
    data class Recent(val label: String, val days: Int?) : Filter()
    data class OneTrip(val id: Long) : Filter()

    companion object {
        val TODAY = Recent("Today", 0)
        val PRESETS = listOf(
            TODAY,
            Recent("Last 7 days", 7),
            Recent("Last 30 days", 30),
            Recent("All time", null),
        )
    }
}

/** Point counts and dBm figures for the summary line. */
class Stats {
    var count = 0; private set
    var noService = 0; private set
    var worst: Int? = null; private set
    private var dbmSum = 0L
    private var dbmCount = 0

    val average: Int? get() = if (dbmCount == 0) null else Math.round(dbmSum.toDouble() / dbmCount).toInt()

    fun add(p: SignalPoint) {
        count++
        if (p.signal.level < 0) noService++
        p.signal.dbm?.let {
            dbmSum += it
            dbmCount++
            worst = minOf(worst ?: it, it)
        }
    }
}

/** Web Mercator, scaled so that the whole world is 0..1 on both axes. */
object Mercator {
    fun x(lon: Double) = (lon + 180.0) / 360.0
    fun y(lat: Double): Double {
        val rad = Math.toRadians(lat.coerceIn(-85.0511, 85.0511))
        return (1 - ln(tan(PI / 4 + rad / 2)) / PI) / 2
    }
    fun lon(x: Double) = x * 360.0 - 180.0
    fun lat(y: Double) = Math.toDegrees(atan(sinh(PI * (1 - 2 * y))))
}

/** True when the route line should run between two consecutive points. */
fun isContinuous(a: SignalPoint, b: SignalPoint): Boolean {
    if (a.sessionId != b.sessionId || b.time - a.time > Tuning.BREAK_AFTER_MS) return false
    val meters = FloatArray(1)
    Location.distanceBetween(a.lat, a.lon, b.lat, b.lon, meters)
    return meters[0] <= Tuning.BREAK_AFTER_M
}

fun formatDbm(dbm: Int) = "$dbm dBm".replace('-', '\u2212')
