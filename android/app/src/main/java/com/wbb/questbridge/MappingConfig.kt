package com.wbb.questbridge

import android.content.Context

data class ButtonMapping(
    var source: Channel = Channel.NONE,
    var thresholdKg: Float = 10f,
)

class MappingConfig(context: Context) {
    private val prefs = context.getSharedPreferences("wbb_mapping", Context.MODE_PRIVATE)

    var stickXSource: Channel = Channel.BALANCE_X
    var stickYSource: Channel = Channel.BALANCE_Y
    var stickDeadzone: Float = 0.08f
    val buttonA = ButtonMapping(Channel.NONE, 15f)
    val buttonB = ButtonMapping(Channel.NONE, 15f)
    val buttonX = ButtonMapping(Channel.NONE, 15f)
    val buttonY = ButtonMapping(Channel.NONE, 15f)
    var outputPort: Int = 50124

    fun load() {
        stickXSource = readChannel("stickX", Channel.BALANCE_X)
        stickYSource = readChannel("stickY", Channel.BALANCE_Y)
        stickDeadzone = prefs.getFloat("deadzone", 0.08f).coerceIn(0f, 0.95f)
        loadButton("A", buttonA)
        loadButton("B", buttonB)
        loadButton("X", buttonX)
        loadButton("Y", buttonY)
        outputPort = prefs.getInt("outPort", 50124).takeIf { it in 1..65535 } ?: 50124
    }

    private fun readChannel(key: String, fallback: Channel): Channel =
        runCatching { Channel.valueOf(prefs.getString(key, fallback.name) ?: fallback.name) }.getOrDefault(fallback)

    private fun loadButton(key: String, button: ButtonMapping) {
        button.source = readChannel("btn${key}Src", Channel.NONE)
        button.thresholdKg = prefs.getFloat("btn${key}Thr", 15f).takeIf { it.isFinite() && it >= 0f } ?: 15f
    }

    fun save() {
        prefs.edit().apply {
            putString("stickX", stickXSource.name)
            putString("stickY", stickYSource.name)
            putFloat("deadzone", stickDeadzone.coerceIn(0f, 0.95f))
            saveButton("A", buttonA, this)
            saveButton("B", buttonB, this)
            saveButton("X", buttonX, this)
            saveButton("Y", buttonY, this)
            putInt("outPort", outputPort.coerceIn(1, 65535))
        }.apply()
    }

    private fun saveButton(key: String, button: ButtonMapping, editor: android.content.SharedPreferences.Editor) {
        editor.putString("btn${key}Src", button.source.name)
        editor.putFloat("btn${key}Thr", button.thresholdKg.coerceAtLeast(0f))
    }

    fun stickValue(source: Channel, reading: BoardReading): Float {
        val value = when (source) {
            Channel.BALANCE_X, Channel.BALANCE_Y -> source.valueFrom(reading)
            else -> 0f
        }
        return (if (kotlin.math.abs(value) < stickDeadzone) 0f else value).coerceIn(-1f, 1f)
    }

    fun buttonPressed(button: ButtonMapping, reading: BoardReading): Boolean {
        if (button.source == Channel.NONE) return false
        val value = button.source.valueFrom(reading)
        return if (button.source == Channel.BALANCE_X || button.source == Channel.BALANCE_Y) {
            kotlin.math.abs(value) >= (button.thresholdKg / 100f).coerceIn(0f, 1f)
        } else {
            value >= button.thresholdKg
        }
    }
}
