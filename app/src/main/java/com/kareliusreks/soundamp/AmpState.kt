package com.kareliusreks.soundamp

import android.content.Context
import android.media.AudioDeviceInfo

/**
 * Общие настройки и текущее состояние. Экран пишет настройки, звуковой поток
 * читает их на каждом блоке, поэтому изменения слышны сразу.
 */
object AmpState {
    const val MAX_GAIN_DB = 30
    const val MAX_CLARITY_DB = 12

    // --- настройки ---
    @Volatile var gainDb = 6f
    @Volatile var balance = 0f            // -1 = только левое ухо, +1 = только правое
    @Volatile var clarityDb = 0f
    @Volatile var cutRumble = true
    @Volatile var noiseSuppress = false
    @Volatile var inputId = -1
    @Volatile var inputType = AudioDeviceInfo.TYPE_BUILTIN_MIC

    // --- состояние работы ---
    @Volatile var running = false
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
            .putInt("inputId", inputId)
            .putInt("inputType", inputType)
            .apply()
    }
}
