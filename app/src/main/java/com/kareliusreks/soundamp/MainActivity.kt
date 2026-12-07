package com.kareliusreks.soundamp

import android.Manifest
import android.app.Activity
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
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
    private lateinit var pause: Button
    private lateinit var status: TextView
    private lateinit var latency: TextView
    private lateinit var latencyHint: TextView
    private lateinit var level: ProgressBar
    private lateinit var limiter: TextView
    private lateinit var source: Spinner
    private lateinit var sourceHint: TextView
    private lateinit var linkInfo: TextView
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
        if (!AmpState.serviceActive) AmpState.load(this)

        toggle = findViewById(R.id.toggle)
        pause = findViewById(R.id.pause)
        status = findViewById(R.id.status)
        latency = findViewById(R.id.latency)
        latencyHint = findViewById(R.id.latencyHint)
        level = findViewById(R.id.level)
        limiter = findViewById(R.id.limiter)
        source = findViewById(R.id.source)
        sourceHint = findViewById(R.id.sourceHint)
        linkInfo = findViewById(R.id.linkInfo)
        gainValue = findViewById(R.id.gainValue)
        balanceValue = findViewById(R.id.balanceValue)
        clarityValue = findViewById(R.id.clarityValue)

        // Главная кнопка: Включить → Выключить, а на паузе — Продолжить.
        toggle.setOnClickListener {
            if (AmpState.serviceActive && !AmpState.paused) stopAmp() else startAmp()
        }
        // Вторая кнопка: Пауза, а на паузе — Выключить.
        pause.setOnClickListener {
            if (AmpState.paused) stopAmp() else sendToService(AmpService.ACTION_PAUSE)
        }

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

        bindSwitch(R.id.autoGain, AmpState.autoGain, restart = false) { AmpState.autoGain = it }
        bindSwitch(R.id.rumble, AmpState.cutRumble, restart = false) { AmpState.cutRumble = it }
        bindSwitch(R.id.suppress, AmpState.noiseSuppress, restart = true) { AmpState.noiseSuppress = it }
        bindSwitch(R.id.callChannel, AmpState.callChannel, restart = true) { AmpState.callChannel = it }

        source.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val c = choices.getOrNull(position) ?: return
                if (c.id == AmpState.inputId && c.type == AmpState.inputType) return
                AmpState.inputId = c.id
                AmpState.inputType = c.type
                AmpState.save(this@MainActivity)
                renderSourceHint()
                restartIfRunning()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        val addTile = findViewById<Button>(R.id.addTile)
        val tileHint = findViewById<TextView>(R.id.tileHint)
        if (Build.VERSION.SDK_INT >= 33) {
            addTile.setOnClickListener { requestTile() }
        } else {
            addTile.visibility = View.GONE
            tileHint.text = "Значок для шторки: откройте шторку, нажмите «Изменить» и перетащите «Усилитель звука» к остальным значкам."
        }

        renderLabels()
        if (savedInstanceState == null) handleAutostart(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleAutostart(intent)
    }

    private fun handleAutostart(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_AUTOSTART, false) == true) {
            intent.removeExtra(EXTRA_AUTOSTART)
            if (!AmpState.serviceActive) ui.post { startAmp() }
        }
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
        if (needsBluetoothPermission()) missing.add(Manifest.permission.BLUETOOTH_CONNECT)
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), REQUEST_PERMISSIONS)
            return
        }
        launchService()
    }

    private fun launchService() {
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

    /** Разрешение «Устройства поблизости» нужно только для микрофона гарнитуры и канала звонка. */
    private fun needsBluetoothPermission(): Boolean =
        Build.VERSION.SDK_INT >= 31 &&
            (Devices.isBluetooth(AmpState.inputType) || AmpState.callChannel) &&
            !granted(Manifest.permission.BLUETOOTH_CONNECT)

    private fun stopAmp() = sendToService(AmpService.ACTION_STOP)

    private fun sendToService(action: String) {
        try {
            startService(Intent(this, AmpService::class.java).setAction(action))
        } catch (_: Exception) {
        }
    }

    private fun restartIfRunning() {
        if (AmpState.serviceActive && !AmpState.paused) startAmp()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_PERMISSIONS) return
        if (!granted(Manifest.permission.RECORD_AUDIO)) {
            Toast.makeText(this, "Без доступа к микрофону усиление не работает", Toast.LENGTH_LONG).show()
            return
        }
        // Уведомления не обязательны. Без Bluetooth-разрешения не работают только микрофон гарнитуры и канал звонка.
        if (needsBluetoothPermission()) {
            Toast.makeText(
                this,
                "Без разрешения «Устройства поблизости» недоступны микрофон гарнитуры и быстрый Bluetooth",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        launchService()
    }

    private fun granted(permission: String) =
        checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun requestTile() {
        if (Build.VERSION.SDK_INT < 33) return
        val sbm = getSystemService(StatusBarManager::class.java) ?: return
        sbm.requestAddTileService(
            ComponentName(this, AmpTileService::class.java),
            "Усилитель звука",
            Icon.createWithResource(this, R.drawable.ic_stat_hearing),
            mainExecutor
        ) { result ->
            val text = when (result) {
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "Значок добавлен в шторку"
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "Значок уже есть в шторке"
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> "Значок не добавлен"
                else -> "Не получилось. Добавьте вручную: шторка → «Изменить» → «Усилитель звука»"
            }
            Toast.makeText(this, text, Toast.LENGTH_LONG).show()
        }
    }

    // ---------- отображение ----------

    private fun bindSwitch(id: Int, initial: Boolean, restart: Boolean, set: (Boolean) -> Unit) {
        val sw = findViewById<Switch>(id)
        sw.isChecked = initial
        sw.setOnCheckedChangeListener { _, on ->
            set(on)
            AmpState.save(this)
            if (restart) restartIfRunning()
        }
    }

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
        renderSourceHint()
        renderLink()
    }

    private fun renderSourceHint() {
        if (Devices.isBluetooth(AmpState.inputType)) {
            sourceHint.visibility = View.VISIBLE
            sourceHint.text = "Микрофоны наушников в режиме гарнитуры настроены на голос владельца и глушат всё вокруг — " +
                "это делает прошивка наушников, приложение повлиять не может. Чтобы слышать окружение, выключите " +
                "шумоподавление в приложении наушников и включите ниже «Подтягивать тихие звуки»."
        } else {
            sourceHint.visibility = View.GONE
        }
    }

    /** Как сейчас подключены наушники: от этого зависит задержка. */
    private fun renderLink() {
        val outs = Devices.headphones(am)
        linkInfo.text = when {
            outs.isEmpty() -> "Наушники не подключены"
            outs.any { !Devices.isWirelessOutput(it.type) } ->
                "Наушники подключены проводом — задержка минимальная"
            Devices.hasLeAudio(am) ->
                "Наушники подключены по Bluetooth LE Audio — задержка небольшая"
            else ->
                "Наушники подключены по обычному Bluetooth (не LE Audio) — задержка большая. " +
                    "Помогает «Быстрый Bluetooth» ниже или переходник USB-C → 3,5 мм"
        }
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
        val active = AmpState.serviceActive
        val paused = active && AmpState.paused
        val running = AmpState.running
        toggle.text = when {
            paused -> "Продолжить"
            active -> "Выключить"
            else -> "Включить"
        }
        pause.visibility = if (active) View.VISIBLE else View.GONE
        pause.text = if (paused) "Выключить совсем" else "Пауза"
        status.text = AmpState.status
        val ms = AmpState.latencyMs
        if (running && ms >= 0) {
            latency.text = "Задержка: ≈ $ms мс"
            latencyHint.text = when {
                !AmpState.latencyMeasured -> "оценка по размеру буферов, телефон не сообщает точное время"
                ms <= 40 -> "незаметно, подходит для разговора"
                ms <= 100 -> "лёгкое эхо собственного голоса"
                else -> "заметное отставание — так бывает по обычному Bluetooth"
            }
        } else {
            latency.text = "Задержка: —"
            latencyHint.text = if (paused) "на паузе" else "появится после включения"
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
        const val EXTRA_AUTOSTART = "autostart"
        private const val REQUEST_PERMISSIONS = 1
    }
}
