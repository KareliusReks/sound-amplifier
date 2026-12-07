package com.kareliusreks.soundamp

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

data class InputChoice(val id: Int, val type: Int, val label: String)

object Devices {
    // Константы появились в API 31, значения фиксированы.
    private const val TYPE_BLE_HEADSET = 26

    fun isBluetooth(type: Int): Boolean =
        type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || type == TYPE_BLE_HEADSET

    /** Источники звука, которые можно выбрать на экране. */
    fun inputs(am: AudioManager): List<InputChoice> {
        val out = ArrayList<InputChoice>()
        var builtin = 0
        for (d in am.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            val name = d.productName?.toString()?.trim().orEmpty()
            val label: String = when (d.type) {
                AudioDeviceInfo.TYPE_BUILTIN_MIC -> {
                    builtin++
                    if (builtin == 1) {
                        "Микрофон телефона"
                    } else {
                        val addr = if (Build.VERSION.SDK_INT >= 28) d.address.orEmpty() else ""
                        "Микрофон телефона (" + addr.ifBlank { "№$builtin" } + ")"
                    }
                }
                AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Микрофон проводной гарнитуры"
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_USB_DEVICE -> "USB-микрофон" + suffix(name)
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth-гарнитура" + suffix(name)
                TYPE_BLE_HEADSET -> "Bluetooth LE-гарнитура" + suffix(name)
                else -> continue
            }
            out.add(InputChoice(d.id, d.type, label))
        }
        if (out.isEmpty()) {
            out.add(InputChoice(-1, AudioDeviceInfo.TYPE_BUILTIN_MIC, "Микрофон телефона"))
        }
        return out
    }

    private fun suffix(name: String) = if (name.isBlank()) "" else ": $name"

    /** Выбранный источник; если он отключён — такой же по типу, иначе микрофон телефона. */
    fun resolveInput(am: AudioManager, id: Int, type: Int): AudioDeviceInfo? {
        val all = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
        return all.firstOrNull { it.id == id && it.type == type }
            ?: all.firstOrNull { it.type == type }
            ?: all.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
    }

    /** Можно ли выводить усиленный звук в это устройство (то есть это не динамик). */
    fun isHeadphoneOutput(type: Int): Boolean = when (type) {
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_LINE_ANALOG,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_HEARING_AID,
        TYPE_BLE_HEADSET -> true
        else -> false
    }

    private fun btName(name: String) = if (name.isBlank()) "Bluetooth-наушники" else "Bluetooth $name"

    /** Есть ли наушники, подключённые по LE Audio (а не по обычному Bluetooth). */
    fun hasLeAudio(am: AudioManager): Boolean =
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type == TYPE_BLE_HEADSET }

    /** Есть ли обычная Bluetooth-гарнитура, которую можно переключить в режим звонка. */
    fun hasCallChannel(am: AudioManager): Boolean =
        if (Build.VERSION.SDK_INT >= 31) {
            am.availableCommunicationDevices.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
        } else {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
        }

    fun headphones(am: AudioManager): List<AudioDeviceInfo> =
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { isHeadphoneOutput(it.type) }

    fun isWirelessOutput(type: Int): Boolean = when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_HEARING_AID,
        TYPE_BLE_HEADSET -> true
        else -> false
    }

    fun outputLabel(d: AudioDeviceInfo): String {
        val name = d.productName?.toString()?.trim().orEmpty()
        return when (d.type) {
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_LINE_ANALOG -> "проводные наушники"
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE -> "USB-наушники"
            AudioDeviceInfo.TYPE_HEARING_AID -> "слуховой аппарат"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> btName(name)
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> btName(name) + " (канал звонка)"
            TYPE_BLE_HEADSET -> btName(name) + " (LE Audio)"
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "динамик телефона"
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "разговорный динамик"
            else -> if (name.isBlank()) "другое устройство" else name
        }
    }
}
