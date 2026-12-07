package com.kareliusreks.soundamp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager

/** Держит усиление включённым при погашенном экране и свёрнутом приложении. */
class AmpService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var engine: AudioEngine? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var noisyRegistered = false

    // Срабатывает в момент, когда наушники выдернули или Bluetooth отвалился.
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            shutdown("Наушники отключились — усиление остановлено")
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) shutdown(null) else launch()
        return START_NOT_STICKY
    }

    private fun launch() {
        try {
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            AmpState.status = "Не удалось запустить: " + (e.message ?: e.javaClass.simpleName)
            stopSelf()
            return
        }

        if (!noisyRegistered) {
            val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(noisyReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(noisyReceiver, filter)
            }
            noisyRegistered = true
        }
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "soundamp:audio").apply {
                setReferenceCounted(false)
                acquire()
            }
        }

        engine?.stop()
        AmpState.status = "Запускаю…"
        val e = AudioEngine(this) { who, message ->
            main.post { if (engine === who) shutdown(message ?: "Усиление остановлено") }
        }
        engine = e
        e.start()
    }

    private fun shutdown(message: String?) {
        engine?.stop()
        engine = null
        AmpState.running = false
        AmpState.status = message ?: "Выключено"
        releaseResources()
        if (Build.VERSION.SDK_INT >= 24) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    private fun releaseResources() {
        if (noisyRegistered) {
            try { unregisterReceiver(noisyReceiver) } catch (_: Exception) {}
            noisyRegistered = false
        }
        try { wakeLock?.release() } catch (_: Exception) {}
        wakeLock = null
    }

    override fun onDestroy() {
        engine?.stop()
        engine = null
        AmpState.running = false
        releaseResources()
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Усиление звука", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, AmpService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_hearing)
            .setContentTitle("Усилитель звука включён")
            .setContentText("Звук с микрофона идёт в наушники")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Выключить", stop).build())
            .build()
    }

    companion object {
        const val ACTION_START = "com.kareliusreks.soundamp.START"
        const val ACTION_STOP = "com.kareliusreks.soundamp.STOP"
        private const val CHANNEL_ID = "amp"
        private const val NOTIFICATION_ID = 1
    }
}
