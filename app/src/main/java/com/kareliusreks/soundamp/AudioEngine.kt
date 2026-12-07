package com.kareliusreks.soundamp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Process
import android.os.SystemClock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Звуковой поток: читает микрофон маленькими блоками, обрабатывает и сразу пишет в наушники.
 * [onExit] вызывается, только если поток остановился сам (ошибка или звук ушёл в динамик).
 */
class AudioEngine(
    private val ctx: Context,
    private val onExit: (AudioEngine, String?) -> Unit,
) {
    private val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    @Volatile
    private var stopRequested = false
    private var thread: Thread? = null
    private var commDeviceSet = false
    private var legacyScoStarted = false
    private var modeChanged = false

    fun start() {
        val t = Thread({ run() }, "amp-audio")
        thread = t
        t.start()
    }

    fun stop() {
        stopRequested = true
        try {
            thread?.join(3000)
        } catch (_: InterruptedException) {
        }
    }

    private fun run() {
        var error: String? = null
        var rec: AudioRecord? = null
        var track: AudioTrack? = null
        var suppressor: NoiseSuppressor? = null
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            AmpState.latencyMs = -1
            AmpState.level = 0f
            AmpState.limiting = false

            val input = Devices.resolveInput(am, AmpState.inputId, AmpState.inputType)
            val inputBt = input != null && Devices.isBluetooth(input.type)
            // «Быстрый Bluetooth»: микрофон телефона, а вывод — через канал звонка гарнитуры.
            // По LE Audio он не нужен: там задержка и так маленькая.
            val callOut = !inputBt && AmpState.callChannel &&
                !Devices.hasLeAudio(am) && Devices.hasCallChannel(am)
            val bt = inputBt || callOut
            if (bt) {
                AmpState.status =
                    if (inputBt) "Подключаю микрофон гарнитуры…" else "Переключаю наушники в режим звонка…"
                val want = if (inputBt) input!!.type else AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                if (!enableBluetoothMic(want)) {
                    if (!stopRequested) {
                        error = if (inputBt) "Не удалось включить микрофон Bluetooth-гарнитуры"
                        else "Не удалось переключить наушники в режим звонка"
                    }
                    return
                }
            }

            val sr = am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
                ?.toIntOrNull()?.takeIf { it in 8000..192000 } ?: 48000
            val burst = (am.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)
                ?.toIntOrNull() ?: 240).coerceIn(64, 2048)

            // --- вход ---
            val minRec = AudioRecord.getMinBufferSize(
                sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            if (minRec <= 0) {
                error = "Микрофон не поддерживает частоту $sr Гц"
                return
            }
            val source = if (inputBt) MediaRecorder.AudioSource.MIC
            else MediaRecorder.AudioSource.VOICE_RECOGNITION
            val r = AudioRecord.Builder()
                .setAudioSource(source)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sr)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build()
                )
                .setBufferSizeInBytes(max(minRec, burst * 2 * 2))
                .build()
            rec = r
            if (r.state != AudioRecord.STATE_INITIALIZED) {
                error = "Микрофон занят другим приложением или недоступен"
                return
            }
            if (input != null) r.setPreferredDevice(input)

            if (AmpState.noiseSuppress && NoiseSuppressor.isAvailable()) {
                suppressor = NoiseSuppressor.create(r.audioSessionId)
                suppressor?.enabled = true
            }

            // --- выход ---
            val minTrk = AudioTrack.getMinBufferSize(
                sr, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT
            )
            if (minTrk <= 0) {
                error = "Не удалось открыть вывод звука"
                return
            }
            val t = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(
                            if (bt) AudioAttributes.USAGE_VOICE_COMMUNICATION
                            else AudioAttributes.USAGE_MEDIA
                        )
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sr)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(max(minTrk, burst * 4 * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()
            track = t
            if (t.state != AudioTrack.STATE_INITIALIZED) {
                error = "Не удалось открыть вывод звука"
                return
            }

            // Маленький буфер = маленькая задержка. Если звук начнёт «рваться», буфер подрастёт сам.
            val wireless = bt || Devices.headphones(am).any { Devices.isWirelessOutput(it.type) }
            t.setBufferSizeInFrames(burst * (if (wireless) 4 else 2))

            val inBuf = ShortArray(burst)
            val outBuf = ShortArray(burst * 2)
            val dsp = Processor(sr)
            val tsIn = AudioTimestamp()
            val tsOut = AudioTimestamp()

            t.play()
            r.startRecording()
            if (r.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                error = "Микрофон занят другим приложением"
                return
            }

            val inputLabel = Devices.inputs(am).firstOrNull { it.id == input?.id }?.label
                ?: "Микрофон телефона"
            AmpState.status = "Работает: $inputLabel"
            AmpState.running = true

            val startedAt = SystemClock.elapsedRealtime()
            val statEvery = sr / 2
            var sinceStat = 0
            var discarded = 0L
            var lastUnderruns = t.underrunCount
            var latency = -1.0
            var badRoute = 0
            var shownPeak = 0f

            while (!stopRequested) {
                val n = r.read(inBuf, 0, burst)
                if (n < 0) {
                    error = "Микрофон перестал отвечать (код $n)"
                    break
                }
                if (n == 0) continue

                dsp.process(inBuf, n, outBuf)
                shownPeak = max(dsp.peak, shownPeak * 0.9f)
                AmpState.level = min(1f, shownPeak)
                AmpState.limiting = dsp.limited

                val before = SystemClock.elapsedRealtimeNanos()
                val w = t.write(outBuf, 0, n * 2)
                if (w < 0) {
                    error = "Вывод звука перестал отвечать (код $w)"
                    break
                }
                // Если вывод надолго «залип», во входе накопился старый звук — выбрасываем его,
                // иначе он навсегда добавится к задержке.
                if (SystemClock.elapsedRealtimeNanos() - before > 80_000_000L) {
                    var guard = 0
                    while (guard++ < 400) {
                        val k = r.read(inBuf, 0, burst, AudioRecord.READ_NON_BLOCKING)
                        if (k <= 0) break
                        discarded += k
                        if (k < burst) break
                    }
                }

                sinceStat += n
                if (sinceStat < statEvery) continue
                sinceStat = 0

                // Рвётся звук — увеличиваем буфер на один шаг.
                val underruns = t.underrunCount
                if (underruns > lastUnderruns) {
                    lastUnderruns = underruns
                    val grown = t.bufferSizeInFrames + burst
                    if (grown <= t.bufferCapacityInFrames) t.setBufferSizeInFrames(grown)
                }

                // Задержка: когда звук был записан и когда этот же кадр дойдёт до наушников.
                var measured = false
                if (t.getTimestamp(tsOut) &&
                    r.getTimestamp(tsIn, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS
                ) {
                    val frames = tsIn.framePosition - tsOut.framePosition - discarded
                    val nanos = (tsOut.nanoTime - tsIn.nanoTime) + frames * 1_000_000_000L / sr
                    val ms = nanos / 1e6
                    if (ms > 1.0 && ms < 1500.0) {
                        latency = if (latency < 0) ms else latency * 0.6 + ms * 0.4
                        AmpState.latencyMs = latency.roundToInt()
                        AmpState.latencyMeasured = true
                        measured = true
                    }
                }
                if (!measured && latency < 0) {
                    // Телефон не отдаёт точные метки времени — показываем оценку по буферам.
                    val est = (t.bufferSizeInFrames + minRec / 4 + burst) * 1000.0 / sr
                    AmpState.latencyMs = est.roundToInt()
                    AmpState.latencyMeasured = false
                }

                // Защита от свиста: звук не должен попасть в динамик телефона.
                val routed: AudioDeviceInfo? = t.routedDevice
                if (routed != null && SystemClock.elapsedRealtime() - startedAt > 1500) {
                    if (Devices.isHeadphoneOutput(routed.type)) {
                        badRoute = 0
                        AmpState.status = "Работает: $inputLabel → " + Devices.outputLabel(routed)
                    } else if (++badRoute >= 2) {
                        error = "Наушники отключились — усиление остановлено"
                        break
                    }
                }
            }
        } catch (e: SecurityException) {
            error = "Нет разрешения: " + (e.message ?: "доступ к микрофону запрещён")
        } catch (e: Exception) {
            error = "Ошибка звука: " + (e.message ?: e.javaClass.simpleName)
        } finally {
            AmpState.running = false
            AmpState.level = 0f
            AmpState.limiting = false
            AmpState.latencyMs = -1
            try { suppressor?.release() } catch (_: Exception) {}
            try { rec?.stop() } catch (_: Exception) {}
            try { rec?.release() } catch (_: Exception) {}
            try { track?.pause() } catch (_: Exception) {}
            try { track?.flush() } catch (_: Exception) {}
            try { track?.release() } catch (_: Exception) {}
            disableBluetoothMic()
            if (!stopRequested) onExit(this, error)
        }
    }

    // ---------- микрофон Bluetooth-гарнитуры ----------

    private fun enableBluetoothMic(inputType: Int): Boolean {
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        modeChanged = true
        return if (Build.VERSION.SDK_INT >= 31) enableCommDevice(inputType) else enableScoLegacy()
    }

    private fun enableCommDevice(inputType: Int): Boolean {
        if (Build.VERSION.SDK_INT < 31) return false
        val candidates = am.availableCommunicationDevices
        val dev = candidates.firstOrNull { it.type == inputType }
            ?: candidates.firstOrNull { Devices.isBluetooth(it.type) }
            ?: return false
        if (!am.setCommunicationDevice(dev)) return false
        commDeviceSet = true
        // Связь с гарнитурой поднимается не мгновенно — ждём до 5 секунд.
        val deadline = SystemClock.elapsedRealtime() + 5000
        while (!stopRequested && SystemClock.elapsedRealtime() < deadline) {
            if (am.communicationDevice?.type == dev.type) return true
            SystemClock.sleep(100)
        }
        return false
    }

    @Suppress("DEPRECATION")
    private fun enableScoLegacy(): Boolean {
        val latch = CountDownLatch(1)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                val state = i?.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1)
                if (state == AudioManager.SCO_AUDIO_STATE_CONNECTED) latch.countDown()
            }
        }
        ctx.registerReceiver(receiver, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED))
        try {
            am.startBluetoothSco()
            am.isBluetoothScoOn = true
            legacyScoStarted = true
            return latch.await(6, TimeUnit.SECONDS) && !stopRequested
        } finally {
            try { ctx.unregisterReceiver(receiver) } catch (_: Exception) {}
        }
    }

    @Suppress("DEPRECATION")
    private fun disableBluetoothMic() {
        try {
            if (commDeviceSet && Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice()
            if (legacyScoStarted) {
                am.isBluetoothScoOn = false
                am.stopBluetoothSco()
            }
            if (modeChanged) am.mode = AudioManager.MODE_NORMAL
        } catch (_: Exception) {
        }
        commDeviceSet = false
        legacyScoStarted = false
        modeChanged = false
    }
}
