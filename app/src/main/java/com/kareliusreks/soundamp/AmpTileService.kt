package com.kareliusreks.soundamp

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Значок в шторке быстрых настроек: включает и выключает усилитель одним нажатием. */
class AmpTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        render()
    }

    override fun onClick() {
        super.onClick()
        val active = AmpState.serviceActive
        try {
            when {
                active && !AmpState.paused ->
                    startService(Intent(this, AmpService::class.java).setAction(AmpService.ACTION_STOP))
                active && AmpState.paused ->
                    startService(Intent(this, AmpService::class.java).setAction(AmpService.ACTION_START))
                isLocked -> unlockAndRun { openStarter() }
                else -> openStarter()
            }
        } catch (_: Exception) {
            openStarter()
        }
    }

    /**
     * Включить микрофон прямо из шторки Android не разрешает, поэтому на мгновение
     * открывается невидимый экран, который запускает усилитель и сразу закрывается.
     */
    private fun openStarter() {
        val intent = Intent(this, StartActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(
                    PendingIntent.getActivity(
                        this, 10, intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                )
            } else {
                @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
                startActivityAndCollapse(intent)
            }
        } catch (_: Exception) {
        }
    }

    private fun render() {
        val tile = qsTile ?: return
        val active = AmpState.serviceActive
        val on = active && !AmpState.paused
        tile.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Усилитель звука"
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = when {
                on -> "Включён"
                active -> "Пауза"
                else -> "Выключен"
            }
        }
        tile.updateTile()
    }
}
