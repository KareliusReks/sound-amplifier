package com.kareliusreks.soundamp

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import kotlin.math.roundToInt

class MainActivity : Activity() {
    private lateinit var am: AudioManager
    private val ui = Handler(Looper.getMainLooper())
    private var choices: List<InputChoice> = emptyList()

    private lateinit var toggle: Button
    private lateinit var status: TextView
    private lateinit var latency: TextView
    private lateinit var latencyHint: TextView
    private lateinit var level: ProgressBar
    private lateinit var limiter: TextView
    private lateinit var source: Spinner
    private lateinit var gainValue: TextView
    private lateinit var balanceValue: TextView
    private lateinit var clarityValue: TextView

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = refreshInputs()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = refreshInputs()
    }

    private val ticker = object : Runnable {
        override fun run() {
            render()
            ui.postDelayed(this, 150)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        volumeControlStream = AudioManager.STREAM_MUSIC
        if (!AmpState.running) AmpState.load(this)

        toggle = findViewById(R.id.toggle)
        status = findViewById(R.id.status)
        latency = findViewById(R.id.latency)
        latencyHint = findViewById(R.id.latencyHint)
        level = findViewById(R.id.level)
        limiter = findViewById(R.id.limiter)
        source = findViewById(R.id.source)
        gainValue = findViewById(R.id.gainValue)
        balanceValue = findViewById(R.id.balanceValue)
        clarityValue = findViewById(R.id.clarityValue)

        toggle.setOnClickListener { if (AmpState.running) stopAmp() else startAmp() }

        val gain = findViewById<SeekBar>(R.id.gain)
        gain.max = AmpState.MAX_GAIN_DB
        gain.progress = AmpState.gainDb.roundToInt()
        gain.setOnSeekBarChangeListener(onSeek { p ->
            AmpState.gainDb = p.toFloat()
            renderLabels()
        })

        val balance = findViewById<SeekBar>(R.id.balance)
        balance.max = 200
        balance.progress = (AmpState.balance * 100).roundToInt() + 100
        balance.setOnSeekBarChangeListener(onSeek { p ->
            // Около середины «прилипаем» к центру, чтобы легко вернуть ровный баланс.
            val v = p - 100
            AmpState.balance = if (v in -6..6) 0f else v / 100f
            renderLabels()
        })

        val clarity = findViewById<SeekBar>(R.id.clarity)
        clarity.max = AmpState.MAX_CLARITY_DB
        clarity.progress = AmpState.clarityDb.roundToInt()
        clarity.setOnSeekBarChangeListener(onSeek { p ->
            AmpState.clarityDb = p.toFloat()
            renderLabels()
        })

        val rumble = findViewById<Switch>(R.id.rumble)
        rumble.isChecked = AmpState.cutRumble
        rumble.setOnCheckedChangeListener { _, on ->
            AmpState.cutRumble = on
            AmpState.save(this)
        }

        val suppress = findViewById<Switch>(R.id.suppress)
        suppress.isChecked = AmpState.noiseSuppress
        suppress.setOnCheckedChangeListener { _, on ->
            AmpState.noiseSuppress = on
            AmpState.save(this)
            restartIfRunning()
        }

        source.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val c = choices.getOrNull(position) ?: return
                if (c.id == AmpState.inputId && c.type == AmpState.inputType) return
                AmpState.inputId = c.id
                AmpState.inputType = c.type
                AmpState.save(this@MainActivity)
                restartIfRunning()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        renderLabels()
    }

    override fun onResume() {
        super.onResume()
        am.registerAudioDeviceCallback(deviceCallback, ui)
        refreshInputs()
        ui.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        ui.removeCallbacks(ticker)
        am.unregisterAudioDeviceCallback(deviceCallback)
        AmpState.save(this)
    }

    // ---------- запуск и остановка ----------

    private fun startAmp() {
        val missing = ArrayList<String>()
        if (!granted(Manifest.permission.RECORD_AUDIO)) missing.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (Build.VERSION.SDK_INT >= 31 && Devices.isBluetooth(AmpState.inputType) &&
            !granted(Manifest.permission.BLUETOOTH_CONNECT)
        ) {
            missing.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), REQUEST_PERMISSIONS)
            return
        }
        if (Devices.headphones(am).isEmpty()) {
            Toast.makeText(
                this,
                "Сначала подключите наушники: через динамик телефона звук засвистит",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        startForegroundService(Intent(this, AmpService::class.java).setAction(AmpService.ACTION_START))
    }

    private fun stopAmp() {
        startService(Intent(this, AmpService::class.java).setAction(AmpService.ACTION_STOP))
    }

    private fun restartIfRunning() {
        if (AmpState.running) startAmp()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_PERMISSIONS) return
        if (granted(Manifest.permission.RECORD_AUDIO)) {
            // Уведомления и Bluetooth не обязательны: без них просто не будет шторки или микрофона гарнитуры.
            val needBt = Build.VERSION.SDK_INT >= 31 && Devices.isBluetooth(AmpState.inputType) &&
                !granted(Manifest.permission.BLUETOOTH_CONNECT)
            if (needBt) {
                Toast.makeText(this, "Без разрешения «Устройства поблизости» микрофон гарнитуры недоступен", Toast.LENGTH_LONG).show()
            } else if (Devices.headphones(am).isNotEmpty()) {
                startForegroundService(Intent(this, AmpService::class.java).setAction(AmpService.ACTION_START))
            } else {
                Toast.makeText(this, "Сначала подключите наушники", Toast.LENGTH_LONG).show()
            }
        } else {
            Toast.makeText(this, "Без доступа к микрофону усиление не работает", Toast.LENGTH_LONG).show()
        }
    }

    private fun granted(permission: String) =
        checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    // ---------- отображение ----------

    private fun refreshInputs() {
        choices = Devices.inputs(am)
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, choices.map { it.label })
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        source.adapter = adapter
        var index = choices.indexOfFirst { it.id == AmpState.inputId && it.type == AmpState.inputType }
        if (index < 0) index = choices.indexOfFirst { it.type == AmpState.inputType }
        if (index < 0) index = 0
        // Запоминаем то, что реально выбрано, чтобы установка списка не выглядела как смена источника.
        AmpState.inputId = choices[index].id
        AmpState.inputType = choices[index].type
        source.setSelection(index)
    }

    private fun renderLabels() {
        gainValue.text = "+" + AmpState.gainDb.roundToInt() + " дБ"
        val b = (AmpState.balance * 100).roundToInt()
        balanceValue.text = when {
            b == 0 -> "по центру"
            b < 0 -> "левее на " + (-b) + "%"
            else -> "правее на $b%"
        }
        val c = AmpState.clarityDb.roundToInt()
        clarityValue.text = if (c == 0) "выкл" else "+$c дБ"
    }

    private fun render() {
        val running = AmpState.running
        toggle.text = if (running) "Выключить" else "Включить"
        status.text = AmpState.status
        val ms = AmpState.latencyMs
        if (running && ms >= 0) {
            latency.text = "Задержка: ≈ $ms мс"
            latencyHint.text = when {
                !AmpState.latencyMeasured -> "оценка по размеру буферов, телефон не сообщает точное время"
                ms <= 40 -> "незаметно, подходит для разговора"
                ms <= 100 -> "лёгкое эхо собственного голоса"
                else -> "заметное отставание — так бывает по Bluetooth; по кабелю будет в разы меньше"
            }
        } else {
            latency.text = "Задержка: —"
            latencyHint.text = "появится после включения"
        }
        level.progress = (AmpState.level * 100).roundToInt()
        limiter.visibility = if (running && AmpState.limiting) View.VISIBLE else View.INVISIBLE
    }

    private fun onSeek(changed: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
            if (fromUser) changed(progress)
        }

        override fun onStartTrackingTouch(seekBar: SeekBar?) {}
        override fun onStopTrackingTouch(seekBar: SeekBar?) {
            AmpState.save(this@MainActivity)
        }
    }

    companion object {
        private const val REQUEST_PERMISSIONS = 1
    }
}
