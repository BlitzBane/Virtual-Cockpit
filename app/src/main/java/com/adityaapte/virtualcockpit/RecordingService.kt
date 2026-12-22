package com.adityaapte.virtualcockpit

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * Foreground (location) service that keeps the process, GNSS and sensors alive in the background
 * while a flight is recorded or followed (active route, DEMO), even with the screen off or another
 * app open. It holds no logic itself: the FlightDataSource singleton decides (onKeepAliveChanged).
 * While recording it also holds a partial wake lock so the IMU/baro log keeps running in Doze.
 * If Android kills the process during a recording, START_STICKY restarts the service and the
 * recording resumes (new session folder, reason "resume").
 */
class RecordingService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val flight = (application as VirtualCockpitApp).flight
        val restarted = intent == null
        val stopAction = intent?.action == ACTION_STOP
        val recording = !stopAction && (restarted || intent?.getBooleanExtra(EXTRA_RECORDING, false) == true)
        // Every start (also a stop action or a sticky restart) calls startForeground FIRST: Android
        // kills the app if a startForegroundService() is not followed by it (build 194 crash).
        val ok = runCatching {
            val n = buildNotification(recording)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            } else {
                startForeground(NOTIF_ID, n)
            }
        }.isSuccess
        if (stopAction) {
            flight.exitRequested = true   // first, so stopping the recording does not ask for "following"
            flight.stopRecording("notification")
            stopSelf()
            return START_NOT_STICKY
        }
        // Restarted by Android after the process died (null intent): resume only a recording.
        if (!ok || (restarted && !flight.wasRecordingWhenKilled())) { stopSelf(); return START_NOT_STICKY }
        if (restarted) flight.startRecording("resume")
        setWakeLock(recording)
        return START_STICKY
    }

    private var wakeLock: android.os.PowerManager.WakeLock? = null

    override fun onCreate() { super.onCreate(); isRunning = true }

    private fun setWakeLock(on: Boolean) {
        if (on && wakeLock == null) {
            val pm = getSystemService(android.os.PowerManager::class.java)
            wakeLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "VirtualCockpit:recording").apply {
                setReferenceCounted(false)
                acquire(24 * 60 * 60_000L) // safety cap: longer than any airline flight
            }
        } else if (!on) {
            wakeLock?.let { runCatching { if (it.isHeld) it.release() } }
            wakeLock = null
        }
    }

    override fun onDestroy() {
        isRunning = false
        setWakeLock(false)
        super.onDestroy()
    }

    private fun buildNotification(recording: Boolean): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Flight recording", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Shown while a flight is being recorded or followed in the background"
                }
            )
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, RecordingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL) else @Suppress("DEPRECATION") Notification.Builder(this)
        b.setSmallIcon(R.drawable.ic_stat_rec)
            .setOngoing(true)
            .setContentIntent(open)
        if (recording) {
            b.setContentTitle("Recording flight")
                .setContentText("GPS and sensors are being logged. Tap to open.")
                .addAction(Notification.Action.Builder(null, "Stop recording", stop).build())
        } else {
            b.setContentTitle("Following flight")
                .setContentText("GPS keeps tracking the route in the background. Tap to open.")
                .addAction(Notification.Action.Builder(null, "Stop", stop).build())
        }
        return b.build()
    }

    companion object {
        private const val CHANNEL = "flight_recording"
        private const val NOTIF_ID = 42
        private const val ACTION_STOP = "com.adityaapte.virtualcockpit.STOP_RECORDING"
        private const val EXTRA_RECORDING = "recording"

        @Volatile var isRunning = false
            private set

        fun start(context: Context, recording: Boolean) {
            val i = Intent(context, RecordingService::class.java).putExtra(EXTRA_RECORDING, recording)
            // Already running in the foreground: a plain start only updates the notification (no
            // startForeground deadline). Otherwise a foreground start.
            if (isRunning && runCatching { context.startService(i) }.isSuccess) return
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(i) else context.startService(i)
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, RecordingService::class.java)) }
        }
    }
}
