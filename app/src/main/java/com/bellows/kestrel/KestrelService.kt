package com.bellows.kestrel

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
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.core.app.NotificationCompat
import fi.iki.elonen.NanoHTTPD
import java.io.File

/**
 * Foreground service that keeps the CPU awake (PARTIAL_WAKE_LOCK) while the server runs,
 * hosts the HTTP server, loads the model, and shows the floating bubble.
 */
class KestrelService : Service() {

    companion object {
        const val PORT = 8080
        const val ACTION_STOP = "com.bellows.kestrel.STOP"
        private const val CHANNEL = "kestrel_server"
        private const val NOTIF_ID = 1

        @Volatile
        var running = false

        @Volatile
        var url = ""
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var server: KestrelServer? = null
    private var db: Database? = null
    private var bubble: FloatingBubble? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) return START_STICKY

        createChannel()
        url = "http://${NetUtil.localIp() ?: "0.0.0.0"}:$PORT"
        val notification = buildNotification(url)
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } catch (e: Exception) {
                // A missing or rejected foreground-service type must never take the app down.
                startForeground(NOTIF_ID, notification)
            }
        } else {
            startForeground(NOTIF_ID, notification)
        }

        // Keep the CPU running with the screen off.
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Kestrel::Server").apply {
            setReferenceCounted(false)
            acquire()
        }

        try {
            val database = Database(this).also { db = it }
            val s = KestrelServer(this, PORT, database)
            s.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
            server = s
        } catch (e: Exception) {
            Toast.makeText(this, "Could not start server on port $PORT: ${e.message}", Toast.LENGTH_LONG).show()
            stopSelf()
            return START_NOT_STICKY
        }
        running = true

        if (Settings.canDrawOverlays(this)) {
            bubble = FloatingBubble(this).also { it.show(url) }
        }

        val prefs = getSharedPreferences("kestrel", Context.MODE_PRIVATE)
        val textPath = prefs.getString("model_path", null)
        val visionPath = prefs.getString("vision_path", null)
        val mmprojPath = prefs.getString("mmproj_path", null)
        if (textPath != null) {
            // Vision model and projector are optional (ADR-0002); null paths mean text-only.
            LlamaEngine.load(this, textPath, visionPath, mmprojPath, prefs.getBoolean("force_gpu", false))
        } else {
            LlamaEngine.fail("Import a text model first. (Vision model and projector are optional.)")
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        bubble?.hide()
        bubble = null
        try { server?.stop() } catch (e: Exception) { }
        server = null
        db?.close()
        db = null
        Thread { LlamaEngine.unload() }.start()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    private fun createChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Kestrel server", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, KestrelService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_kestrel_fg)
            .setContentTitle("Kestrel server running")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }
}
