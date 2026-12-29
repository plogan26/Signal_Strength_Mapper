package com.signalmapper.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.database.sqlite.SQLiteException
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/** Records one trip: runs from Start until Stop, saving the signal with every usable GPS fix. */
class RecordingService : Service(), LocationListener {

    private val main = Handler(Looper.getMainLooper())
    private val store by lazy { Store.get(this) }
    private val locationManager by lazy { getSystemService(LocationManager::class.java) }
    private val signalReader by lazy { SignalReader(this, ::onSignalChanged) }
    private var wakeLock: PowerManager.WakeLock? = null
    private var recording = false

    /** Only touched on [Store.executor]. */
    private var tripId = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> if (!recording) begin()
            else -> stopSelf()
        }
        // Not sticky: Android would restart the service without access to location.
        return START_NOT_STICKY
    }

    // The wake lock is held exactly as long as the user is recording, and a missing permission is caught.
    @SuppressLint("WakelockTimeout", "MissingPermission")
    private fun begin() {
        try {
            createChannel()
            startForeground(NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            // Also throws SecurityException if location permission has been taken away.
            locationManager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER, Tuning.MIN_UPDATE_TIME_MS, Tuning.MIN_UPDATE_DISTANCE_M,
                this, Looper.getMainLooper()
            )
        } catch (e: RuntimeException) { // no permission, no GPS hardware, or not allowed to start now
            Log.e(TAG, "Could not start recording", e)
            Toast.makeText(this, "Could not start recording", Toast.LENGTH_LONG).show()
            stopSelf()
            return
        }
        recording = true
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SignalMapper:recording")
            .apply { acquire() }

        Recorder.isRecording = true
        Recorder.pointCount = 0
        Recorder.problem =
            if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) WAITING else GPS_OFF
        signalReader.start()
        Recorder.signal = signalReader.current

        val startedAt = System.currentTimeMillis()
        Store.executor.execute {
            val id = try {
                store.startSession(startedAt)
            } catch (e: SQLiteException) {
                Log.e(TAG, "Could not create the trip", e)
                main.post { stopSelf() }
                return@execute
            }
            tripId = id
            main.post { Recorder.notify { onTripStarted(id) } }
        }
        publish()
    }

    override fun onDestroy() {
        if (recording) {
            recording = false
            locationManager.removeUpdates(this)
            signalReader.stop()
            wakeLock?.release()
            Recorder.isRecording = false
            Recorder.problem = null
            val endedAt = System.currentTimeMillis()
            Store.executor.execute {
                if (tripId != 0L) try {
                    store.endSession(tripId, endedAt)
                } catch (e: SQLiteException) {
                    Log.e(TAG, "Could not close the trip", e) // closed on the next launch instead
                }
                val id = tripId
                main.post { Recorder.notify { onTripEnded(id) } }
            }
            Recorder.notify { onRecorderChanged() }
        }
        super.onDestroy()
    }

    // LocationListener. All four methods are implemented because the last three have no
    // default implementation on Android 10, where leaving them out would crash.

    override fun onLocationChanged(location: Location) {
        if (!recording) return
        if (!location.hasAccuracy() || location.accuracy > Tuning.MAX_ACCURACY_M) {
            setProblem("Weak GPS")
            return
        }
        val point = SignalPoint(
            id = 0, sessionId = 0, time = System.currentTimeMillis(),
            lat = location.latitude, lon = location.longitude, accuracy = location.accuracy,
            signal = signalReader.current
        )
        Store.executor.execute {
            if (tripId == 0L) return@execute
            try {
                val saved = store.addPoint(point.copy(sessionId = tripId))
                main.post {
                    Recorder.pointCount++
                    Recorder.problem = null
                    Recorder.notify { onPointRecorded(saved) }
                    if (recording) publish()
                }
            } catch (e: SQLiteException) {
                Log.e(TAG, "Could not save a point", e)
                main.post { setProblem("Can't save (storage full?)") }
            }
        }
    }

    override fun onProviderEnabled(provider: String) = setProblem(WAITING)

    override fun onProviderDisabled(provider: String) = setProblem(GPS_OFF)

    @Deprecated("Never called on Android 10+, but still abstract there")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

    private fun onSignalChanged() {
        Recorder.signal = signalReader.current
        if (recording) publish()
    }

    private fun setProblem(text: String) {
        if (!recording || Recorder.problem == text) return
        Recorder.problem = text
        publish()
    }

    /** Updates the notification and the screen. */
    private fun publish() {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
        Recorder.notify { onRecorderChanged() }
    }

    private fun createChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Recording", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Shown while a trip is being recorded" }
        )
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, RecordingService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_signal)
            .setColor(getColor(R.color.accent))
            .setContentTitle("Recording signal")
            .setContentText(if (recording) Recorder.statusLine() else WAITING)
            .setContentIntent(open)
            .addAction(R.drawable.ic_stop, "Stop", stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        private const val TAG = "RecordingService"
        private const val CHANNEL_ID = "recording"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_START = "com.signalmapper.app.START"
        private const val ACTION_STOP = "com.signalmapper.app.STOP"
        private const val WAITING = "Waiting for GPS"
        private const val GPS_OFF = "Location is off"

        fun hasPermission(context: Context) = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        fun start(context: Context) = ContextCompat.startForegroundService(
            context, Intent(context, RecordingService::class.java).setAction(ACTION_START)
        )

        fun stop(context: Context) {
            context.stopService(Intent(context, RecordingService::class.java))
        }
    }
}
