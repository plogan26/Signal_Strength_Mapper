package com.signalmapper.app

/** Every number worth adjusting lives here. */
object Tuning {
    // Recording
    /** Minimum time between GPS updates. */
    const val MIN_UPDATE_TIME_MS = 5_000L
    /** Minimum movement between GPS updates. Nothing is saved while you stand still. */
    const val MIN_UPDATE_DISTANCE_M = 15f
    /** Fixes less accurate than this are discarded. */
    const val MAX_ACCURACY_M = 50f
    /** How often the signal is re-read, on top of change callbacks (which pause with the screen off). */
    const val SIGNAL_POLL_MS = 5_000L

    // Map
    /** The route line is broken when consecutive points are further apart than either of these. */
    const val BREAK_AFTER_MS = 2 * 60_000L
    const val BREAK_AFTER_M = 1_000f
    /** How close to the track a tap must be to select a point. */
    const val TAP_RADIUS_DP = 40f
    const val LINE_WIDTH_DP = 5f
    /** Closest zoom that "Fit" will use. */
    const val MAX_FIT_ZOOM = 17.0

    const val USER_AGENT = "SignalMapper/1.0"
}
