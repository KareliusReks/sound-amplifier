package com.kareliusreks.soundamp

import android.content.Context
import android.media.AudioDeviceInfo

/**
 * Общие настройки и текущее состояние. Экран пишет настройки, звуковой поток
 * читает их на каждом блоке, поэтому изменения слышны сразу.
 */
object AmpState {
    const val MAX_GAIN_DB = 40
    const val MAX_CLARITY_DB = 12

    // --- настройки ---
    @Volatile var gainDb = 6f
    @Volatile var balance = 0f            // -1 = только левое ухо, +1 = только правое
    @Volatile var clarityDb = 0f
    @Volatile var cutRumble = true
    @Volatile var noiseSuppress = false
    @Volatile var autoGain = false        // подтягивать тихие звуки
    @Volatile var callChannel = false     // выводить по Bluetooth через канал звонка
    @Volatile var inputId = -1
    @Volatile var inputType = AudioDeviceInfo.TYPE_BUILTIN_MIC

    // --- состояние работы ---
    @Volatile var serviceActive = false   // усилитель включён (работает или на паузе)
    @Volatile var paused = false
    @Volatile var running = false         // звук реально идёт
    @Volatile var status = "Выключено"
    @Volatile var latencyMs = -1
    @Volatile var latencyMeasured = false
    @Volatile var level = 0f
    @Volatile var limiting = false

    private const val PREFS = "amp"

    fun load(ctx: Context) {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        gainDb = p.getFloat("gainDb", 6f).coerceIn(0f, MAX_GAIN_DB.toFloat())
        balance = p.getFloat("balance", 0f).coerceIn(-1f, 1f)
        clarityDb = p.getFloat("clarityDb", 0f).coerceIn(0f, MAX_CLARITY_DB.toFloat())
        cutRumble = p.getBoolean("cutRumble", true)
        noiseSuppress = p.getBoolean("noiseSuppress", false)
        autoGain = p.getBoolean("autoGain", false)
        callChannel = p.getBoolean("callChannel", false)
        inputId = p.getInt("inputId", -1)
        inputType = p.getInt("inputType", AudioDeviceInfo.TYPE_BUILTIN_MIC)
    }

    fun save(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putFloat("gainDb", gainDb)
            .putFloat("balance", balance)
            .putFloat("clarityDb", clarityDb)
            .putBoolean("cutRumble", cutRumble)
            .putBoolean("noiseSuppress", noiseSuppress)
            .putBoolean("autoGain", autoGain)
            .putBoolean("callChannel", callChannel)
            .putInt("inputId", inputId)
            .putInt("inputType", inputType)
            .apply()
    }
}
