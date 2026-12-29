package com.signalmapper.app

/** Live recording state, shared by the service (which writes it) and the screen. Main thread only. */
object Recorder {
    interface Listener {
        /** Signal, GPS status or the recording flag changed. */
        fun onRecorderChanged()
        fun onTripStarted(id: Long)
        fun onTripEnded(id: Long)
        fun onPointRecorded(point: SignalPoint)
    }

    val listeners = LinkedHashSet<Listener>()

    var isRecording = false
    var pointCount = 0
    var signal = SignalReading.NO_SERVICE
    /** Why points are not being saved right now, or null when all is well. */
    var problem: String? = null

    fun statusLine(): String =
        listOfNotNull(
            signal.describe(),
            if (pointCount == 1) "1 point" else "%,d points".format(pointCount),
            problem
        ).joinToString(" · ")

    fun notify(event: Listener.() -> Unit) = listeners.toList().forEach(event)
}
