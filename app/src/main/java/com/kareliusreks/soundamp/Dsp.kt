package com.kareliusreks.soundamp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Фильтр второго порядка (формулы RBJ Audio EQ Cookbook). */
class Biquad {
    private var b0 = 1f
    private var b1 = 0f
    private var b2 = 0f
    private var a1 = 0f
    private var a2 = 0f
    private var z1 = 0f
    private var z2 = 0f

    fun setHighPass(sampleRate: Int, freq: Double, q: Double = 0.7071) {
        val w0 = 2.0 * PI * freq / sampleRate
        val c = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val a0 = 1.0 + alpha
        b0 = ((1.0 + c) / 2.0 / a0).toFloat()
        b1 = (-(1.0 + c) / a0).toFloat()
        b2 = ((1.0 + c) / 2.0 / a0).toFloat()
        a1 = (-2.0 * c / a0).toFloat()
        a2 = ((1.0 - alpha) / a0).toFloat()
    }

    fun setHighShelf(sampleRate: Int, freq: Double, gainDb: Double) {
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * freq / sampleRate
        val c = cos(w0)
        val alpha = sin(w0) / 2.0 * sqrt(2.0)
        val k = 2.0 * sqrt(a) * alpha
        val a0 = (a + 1.0) - (a - 1.0) * c + k
        b0 = (a * ((a + 1.0) + (a - 1.0) * c + k) / a0).toFloat()
        b1 = (-2.0 * a * ((a - 1.0) + (a + 1.0) * c) / a0).toFloat()
        b2 = (a * ((a + 1.0) + (a - 1.0) * c - k) / a0).toFloat()
        a1 = (2.0 * ((a - 1.0) - (a + 1.0) * c) / a0).toFloat()
        a2 = (((a + 1.0) - (a - 1.0) * c - k) / a0).toFloat()
    }

    fun process(x: Float): Float {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        return y
    }
}

/**
 * Обработка одного блока: срез гула → чёткость речи → усиление → ограничитель → баланс.
 * Вход моно, выход стерео (L, R попеременно).
 */
class Processor(private val sampleRate: Int) {
    private val rumble = Biquad().apply { setHighPass(sampleRate, 140.0) }
    private val shelf = Biquad()
    private var shelfDb = -1f
    private var gain = 0f                       // плавно растёт с нуля — мягкое включение
    private var env = 0f
    private val release = exp(-1.0 / (0.12 * sampleRate)).toFloat()
    private val smooth = 1f - exp(-1.0 / (0.03 * sampleRate)).toFloat()

    // Автоусиление: следим за средней громкостью и подтягиваем тихое к обычному уровню речи.
    private var agcEnv = 0f
    private var agcGain = 1f
    private val agcAttack = 1f - exp(-1.0 / (0.010 * sampleRate)).toFloat()
    private val agcRelease = 1f - exp(-1.0 / (1.2 * sampleRate)).toFloat()

    var peak = 0f
        private set
    var limited = false
        private set

    fun process(input: ShortArray, frames: Int, output: ShortArray) {
        val targetGain = 10.0.pow(AmpState.gainDb / 20.0).toFloat()
        val clarity = AmpState.clarityDb
        val useShelf = clarity > 0.05f
        if (useShelf && clarity != shelfDb) {
            shelf.setHighShelf(sampleRate, 2000.0, clarity.toDouble())
            shelfDb = clarity
        }
        val useRumble = AmpState.cutRumble
        val useAgc = AmpState.autoGain
        val bal = AmpState.balance
        val gl = if (bal > 0f) 1f - bal else 1f
        val gr = if (bal < 0f) 1f + bal else 1f

        var blockPeak = 0f
        var wasLimited = false
        for (i in 0 until frames) {
            var x = input[i] / 32768f
            if (useRumble) x = rumble.process(x)
            if (useShelf) x = shelf.process(x)
            var auto = 1f
            if (useAgc) {
                val a = abs(x)
                agcEnv += (a - agcEnv) * (if (a > agcEnv) agcAttack else agcRelease)
                auto = (AGC_TARGET / (if (agcEnv > 1e-5f) agcEnv else 1e-5f)).coerceIn(1f, AGC_MAX)
                // Совсем тихое (шипение микрофона в тишине) почти не поднимаем.
                if (agcEnv < AGC_GATE) auto = 1f + (auto - 1f) * (agcEnv / AGC_GATE)
            }
            agcGain += (auto - agcGain) * smooth
            gain += (targetGain - gain) * smooth
            x *= gain * agcGain

            val ax = abs(x)
            if (ax > blockPeak) blockPeak = ax
            // Ограничитель: мгновенная атака, плавное отпускание. Громче THRESHOLD не выйдет.
            env = if (ax > env) ax else env * release
            if (env > THRESHOLD) {
                x *= THRESHOLD / env
                wasLimited = true
            }

            output[2 * i] = toPcm(x * gl)
            output[2 * i + 1] = toPcm(x * gr)
        }
        peak = blockPeak
        limited = wasLimited
    }

    private fun toPcm(v: Float): Short {
        val s = v * 32767f
        return when {
            s > 32767f -> Short.MAX_VALUE
            s < -32768f -> Short.MIN_VALUE
            else -> s.toInt().toShort()
        }
    }

    companion object {
        const val THRESHOLD = 0.7f
        private const val AGC_TARGET = 0.10f   // к этому уровню подтягивается тихий звук
        private const val AGC_MAX = 8f         // не больше +18 дБ сверх ручного усиления
        private const val AGC_GATE = 0.004f
    }
}
