package com.codepotro.borno.feature.ime.hardware

import android.content.Context
import android.content.res.Configuration
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.view.InputDevice

class HardwareKeyboardDetector(
    private val context: Context,
    private val onConnectionChanged: (Boolean) -> Unit
) {
    private val inputManager: InputManager? =
        context.getSystemService(Context.INPUT_SERVICE) as? InputManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var started = false

    var isConnected: Boolean = detect(context)
        private set

    private val listener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) { refresh() }
        override fun onInputDeviceRemoved(deviceId: Int) { refresh() }
        override fun onInputDeviceChanged(deviceId: Int) { refresh() }
    }

    fun start() {
        if (started) return
        started = true
        refresh()
        try {
            inputManager?.registerInputDeviceListener(listener, mainHandler)
        } catch (_: Exception) {}
    }

    fun stop() {
        if (!started) return
        started = false
        try {
            inputManager?.unregisterInputDeviceListener(listener)
        } catch (_: Exception) {}
    }

    fun onConfigurationChanged(config: Configuration) {
        refresh(config)
    }

    fun refresh(config: Configuration = context.resources.configuration): Boolean {
        val connected = detect(context, config)
        if (isConnected != connected) {
            isConnected = connected
            onConnectionChanged(connected)
        }
        return connected
    }

    companion object {
        fun detect(
            context: Context,
            config: Configuration = context.resources.configuration
        ): Boolean {
            if (config.keyboard != Configuration.KEYBOARD_NOKEYS &&
                config.keyboard != Configuration.KEYBOARD_UNDEFINED &&
                config.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO
            ) {
                return true
            }
            return try {
                InputDevice.getDeviceIds().any { id ->
                    val device = InputDevice.getDevice(id) ?: return@any false
                    !device.isVirtual &&
                        (device.sources and InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD &&
                        device.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC
                }
            } catch (_: Exception) {
                false
            }
        }

        fun getConnectedKeyboardName(context: Context): String? {
            return try {
                for (id in InputDevice.getDeviceIds()) {
                    val device = InputDevice.getDevice(id) ?: continue
                    if (!device.isVirtual &&
                        (device.sources and InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD &&
                        device.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC
                    ) {
                        return device.name?.takeIf { it.isNotBlank() } ?: "Physical Keyboard"
                    }
                }
                if (detect(context)) "Physical Keyboard" else null
            } catch (_: Exception) {
                null
            }
        }
    }
}
