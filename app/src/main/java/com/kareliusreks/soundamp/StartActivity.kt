package com.kareliusreks.soundamp

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build

/**
 * Невидимый экран для значка в шторке. Android разрешает включать микрофон только
 * приложению, которое сейчас на экране, поэтому значок открывает этот экран,
 * он запускает усилитель и тут же закрывается.
 */
class StartActivity : Activity() {
    private var handled = false

    override fun onResume() {
        super.onResume()
        if (handled) return
        handled = true

        if (!AmpState.serviceActive) AmpState.load(this)
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val micOk = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val btOk = Build.VERSION.SDK_INT < 31 ||
            !(Devices.isBluetooth(AmpState.inputType) || AmpState.callChannel) ||
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

        if (micOk && btOk && Devices.headphones(am).isNotEmpty()) {
            startForegroundService(Intent(this, AmpService::class.java).setAction(AmpService.ACTION_START))
        } else {
            // Чего-то не хватает (разрешения или наушников) — открываем обычный экран, он объяснит.
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(MainActivity.EXTRA_AUTOSTART, true)
            )
        }
        finish()
    }
}
