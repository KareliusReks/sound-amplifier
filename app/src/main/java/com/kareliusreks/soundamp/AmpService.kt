package com.kareliusreks.soundamp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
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
import android.service.quicksettings.TileService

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
        when (intent?.action) {
            ACTION_STOP -> shutdown(null)
            ACTION_PAUSE -> pause()
            else -> launch()
        }
        return START_NOT_STICKY
    }

    /** Включение, продолжение после паузы и перезапуск с новыми настройками. */
    private fun launch() {
        try {
            val notification = buildNotification(paused = false)
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            // Android не даёт включить микрофон из фона, если приложение не было открыто.
            AmpState.status = "Не удалось запустить: откройте приложение и включите оттуда"
            if (!AmpState.serviceActive) stopSelf()
            return
        }
        AmpState.serviceActive = true
        AmpState.paused = false

        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (Devices.headphones(am).isEmpty()) {
            shutdown("Наушники не подключены — усиление остановлено")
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
        refreshTile()
    }

    /** Пауза: микрофон и Bluetooth освобождаются, уведомление остаётся, чтобы быстро продолжить. */
    private fun pause() {
        if (!AmpState.serviceActive) {
            stopSelf()
            return
        }
        engine?.stop()
        engine = null
        AmpState.paused = true
        AmpState.running = false
        AmpState.status = "Пауза"
        try { wakeLock?.release() } catch (_: Exception) {}
        wakeLock = null
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(paused = true))
        refreshTile()
    }

    private fun shutdown(message: String?) {
        engine?.stop()
        engine = null
        AmpState.running = false
        AmpState.paused = false
        AmpState.serviceActive = false
        AmpState.status = message ?: "Выключено"
        releaseResources()
        if (Build.VERSION.SDK_INT >= 24) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
        refreshTile()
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
        AmpState.paused = false
        AmpState.serviceActive = false
        releaseResources()
        refreshTile()
        super.onDestroy()
    }

    /** Просит шторку перерисовать значок быстрых настроек. */
    private fun refreshTile() {
        try {
            TileService.requestListeningState(this, ComponentName(this, AmpTileService::class.java))
        } catch (_: Exception) {
        }
    }

    private fun buildNotification(paused: Boolean): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Усиление звука", NotificationManager.IMPORTANCE_LOW)
        )
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val stop = PendingIntent.getService(this, 1, serviceIntent(ACTION_STOP), flags)
        val pauseOrResume = if (paused) {
            Notification.Action.Builder(
                null, "Продолжить", PendingIntent.getService(this, 3, serviceIntent(ACTION_START), flags)
            ).build()
        } else {
            Notification.Action.Builder(
                null, "Пауза", PendingIntent.getService(this, 2, serviceIntent(ACTION_PAUSE), flags)
            ).build()
        }
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_hearing)
            .setContentTitle(if (paused) "Усилитель звука на паузе" else "Усилитель звука включён")
            .setContentText(
                if (paused) "Микрофон отключён. Нажмите «Продолжить», чтобы вернуть звук"
                else "Звук с микрофона идёт в наушники"
            )
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(pauseOrResume)
            .addAction(Notification.Action.Builder(null, "Выключить", stop).build())
            .build()
    }

    private fun serviceIntent(action: String) = Intent(this, AmpService::class.java).setAction(action)

    companion object {
        const val ACTION_START = "com.kareliusreks.soundamp.START"
        const val ACTION_STOP = "com.kareliusreks.soundamp.STOP"
        const val ACTION_PAUSE = "com.kareliusreks.soundamp.PAUSE"
        private const val CHANNEL_ID = "amp"
        private const val NOTIFICATION_ID = 1
    }
}
