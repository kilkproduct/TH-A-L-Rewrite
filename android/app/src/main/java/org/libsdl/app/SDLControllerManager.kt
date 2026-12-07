package org.libsdl.app

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.content.Context
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.lights.Light
import android.hardware.lights.LightState
import android.hardware.lights.LightsManager
import android.hardware.lights.LightsRequest
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import kotlin.math.roundToInt

object SDLControllerManager {

    @JvmStatic
    external fun nativeSetupJNI()

    @JvmStatic
    external fun nativeAddJoystick(
        device_id: Int,
        name: String,
        desc: String,
        vendor_id: Int,
        product_id: Int,
        button_mask: Int,
        naxes: Int,
        axis_mask: Int,
        nhats: Int,
        can_rumble: Boolean,
        has_rgb_led: Boolean,
        has_accelerometer: Boolean,
        has_gyroscope: Boolean,
    )

    @JvmStatic
    external fun nativeRemoveJoystick(device_id: Int)

    @JvmStatic
    external fun nativeAddHaptic(device_id: Int, name: String)

    @JvmStatic
    external fun nativeRemoveHaptic(device_id: Int)

    @JvmStatic
    external fun onNativePadDown(device_id: Int, keycode: Int, scancode: Int): Boolean

    @JvmStatic
    external fun onNativePadUp(device_id: Int, keycode: Int, scancode: Int): Boolean

    @JvmStatic
    external fun onNativeJoy(device_id: Int, axis: Int, value: Float)

    @JvmStatic
    external fun onNativeHat(device_id: Int, hat_id: Int, x: Int, y: Int)

    @JvmStatic
    external fun onNativeJoySensor(
        device_id: Int,
        sensor_type: Int,
        sensor_timestamp: Long,
        x: Float,
        y: Float,
        z: Float,
    )

    @JvmField
    internal var mJoystickHandler: SDLJoystickHandler? = null

    @JvmField
    internal var mHapticHandler: SDLHapticHandler? = null

    @JvmStatic
    fun initialize() {
        if (mJoystickHandler == null) {
            mJoystickHandler = SDLJoystickHandler()
        }
        if (mHapticHandler == null) {
            mHapticHandler = if (Build.VERSION.SDK_INT >= 31) {
                SDLHapticHandler_API31()
            } else {
                SDLHapticHandler_API26()
            }
        }
    }

    @JvmStatic
    fun handleJoystickMotionEvent(event: MotionEvent): Boolean =
        mJoystickHandler?.handleMotionEvent(event) ?: false

    @JvmStatic
    fun pollInputDevices() {
        mJoystickHandler?.pollInputDevices()
    }

    @JvmStatic
    fun joystickSetLED(device_id: Int, red: Int, green: Int, blue: Int) {
        mJoystickHandler?.setLED(device_id, red, green, blue)
    }

    @JvmStatic
    fun joystickSetSensorsEnabled(device_id: Int, enabled: Boolean) {
        mJoystickHandler?.setSensorsEnabled(device_id, enabled)
    }

    @JvmStatic
    fun pollHapticDevices() {
        mHapticHandler?.pollHapticDevices()
    }

    @JvmStatic
    fun hapticRun(device_id: Int, intensity: Float, length: Int) {
        mHapticHandler?.run(device_id, intensity, length)
    }

    @JvmStatic
    fun hapticRumble(
        device_id: Int,
        low_frequency_intensity: Float,
        high_frequency_intensity: Float,
        length: Int,
    ) {
        mHapticHandler?.rumble(device_id, low_frequency_intensity, high_frequency_intensity, length)
    }

    @JvmStatic
    fun hapticStop(device_id: Int) {
        mHapticHandler?.stop(device_id)
    }

    @JvmStatic
    fun isDeviceSDLJoystick(deviceId: Int): Boolean {
        val device = InputDevice.getDevice(deviceId)
        if (device == null || deviceId < 0) return false
        val sources = device.sources
        return (sources and InputDevice.SOURCE_CLASS_JOYSTICK) != 0 ||
            (sources and InputDevice.SOURCE_DPAD) == InputDevice.SOURCE_DPAD ||
            (sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
    }
}

internal class SDLJoystickHandler {

    internal class SDLJoystick {
        var device_id: Int = 0
        var name: String = ""
        var desc: String = ""
        var axes: ArrayList<InputDevice.MotionRange> = ArrayList()
        var hats: ArrayList<InputDevice.MotionRange> = ArrayList()
        var lights: ArrayList<Light> = ArrayList()
        var lightsSession: LightsManager.LightsSession? = null
        var sensorManager: SensorManager? = null
        var sensorListener: SDLJoySensorListener? = null
        var accelerometerSensor: Sensor? = null
        var gyroscopeSensor: Sensor? = null
    }

    internal class RangeComparator : Comparator<InputDevice.MotionRange> {
        override fun compare(arg0: InputDevice.MotionRange, arg1: InputDevice.MotionRange): Int {
            var arg0Axis = arg0.axis
            var arg1Axis = arg1.axis
            if (arg0Axis == MotionEvent.AXIS_GAS) arg0Axis = MotionEvent.AXIS_BRAKE
            else if (arg0Axis == MotionEvent.AXIS_BRAKE) arg0Axis = MotionEvent.AXIS_GAS

            if (arg1Axis == MotionEvent.AXIS_GAS) arg1Axis = MotionEvent.AXIS_BRAKE
            else if (arg1Axis == MotionEvent.AXIS_BRAKE) arg1Axis = MotionEvent.AXIS_GAS

            if (arg0Axis == MotionEvent.AXIS_Z) arg0Axis = MotionEvent.AXIS_RZ - 1
            else if (arg0Axis > MotionEvent.AXIS_Z && arg0Axis < MotionEvent.AXIS_RZ) --arg0Axis

            if (arg1Axis == MotionEvent.AXIS_Z) arg1Axis = MotionEvent.AXIS_RZ - 1
            else if (arg1Axis > MotionEvent.AXIS_Z && arg1Axis < MotionEvent.AXIS_RZ) --arg1Axis

            return arg0Axis - arg1Axis
        }
    }

    private val mJoysticks = ArrayList<SDLJoystick>()

    @Synchronized
    fun pollInputDevices() {
        val deviceIds = InputDevice.getDeviceIds()

        for (deviceId in deviceIds) {
            if (SDLControllerManager.isDeviceSDLJoystick(deviceId)) {
                var joystick = getJoystick(deviceId)
                if (joystick == null) {
                    val joystickDevice = InputDevice.getDevice(deviceId) ?: continue
                    joystick = SDLJoystick().apply {
                        this.device_id = deviceId
                        this.name = joystickDevice.name
                        this.desc = getJoystickDescriptor(joystickDevice)
                    }
                    val axisSet = HashSet<Int>()
                    val ranges = ArrayList(joystickDevice.motionRanges)
                    ranges.sortWith(RangeComparator())
                    for (range in ranges) {
                        if ((range.source and InputDevice.SOURCE_CLASS_JOYSTICK) != 0 && axisSet.add(range.axis)) {
                            if (range.axis == MotionEvent.AXIS_HAT_X || range.axis == MotionEvent.AXIS_HAT_Y) {
                                joystick.hats.add(range)
                            } else {
                                joystick.axes.add(range)
                            }
                        }
                    }

                    var canRumble = false
                    var hasRgbLed = false
                    var hasAccelerometer = false
                    var hasGyroscope = false
                    if (Build.VERSION.SDK_INT >= 31) {
                        val vibratorManager = joystickDevice.vibratorManager
                        if (vibratorManager.vibratorIds.isNotEmpty()) {
                            canRumble = true
                        }
                        val lightsManager = joystickDevice.lightsManager
                        for (light in lightsManager.lights) {
                            if (light.hasRgbControl()) {
                                joystick.lights.add(light)
                            }
                        }
                        if (joystick.lights.isNotEmpty()) {
                            joystick.lightsSession = lightsManager.openSession()
                            hasRgbLed = true
                        }
                        val sensorManager = joystickDevice.sensorManager
                        joystick.sensorManager = sensorManager
                        joystick.sensorListener = SDLJoySensorListener(joystick.device_id)
                        joystick.accelerometerSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
                        if (joystick.accelerometerSensor != null) hasAccelerometer = true
                        joystick.gyroscopeSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
                        if (joystick.gyroscopeSensor != null) hasGyroscope = true
                    }

                    mJoysticks.add(joystick)
                    SDLControllerManager.nativeAddJoystick(
                        joystick.device_id,
                        joystick.name,
                        joystick.desc,
                        getVendorId(joystickDevice),
                        getProductId(joystickDevice),
                        getButtonMask(joystickDevice),
                        joystick.axes.size,
                        getAxisMask(joystick.axes),
                        joystick.hats.size / 2,
                        canRumble,
                        hasRgbLed,
                        hasAccelerometer,
                        hasGyroscope,
                    )
                }
            }
        }

        var removedDevices: ArrayList<Int>? = null
        for (joystick in mJoysticks) {
            if (joystick.device_id !in deviceIds) {
                if (removedDevices == null) removedDevices = ArrayList()
                removedDevices.add(joystick.device_id)
            }
        }

        if (removedDevices != null) {
            for (deviceId in removedDevices) {
                SDLControllerManager.nativeRemoveJoystick(deviceId)
                val idx = mJoysticks.indexOfFirst { it.device_id == deviceId }
                if (idx >= 0) {
                    if (Build.VERSION.SDK_INT >= 31) {
                        try {
                            mJoysticks[idx].lightsSession?.close()
                        } catch (_: Exception) {
                        }
                        mJoysticks[idx].lightsSession = null
                    }
                    mJoysticks.removeAt(idx)
                }
            }
        }
    }

    @Synchronized
    protected fun getJoystick(deviceId: Int): SDLJoystick? =
        mJoysticks.firstOrNull { it.device_id == deviceId }

    fun handleMotionEvent(event: MotionEvent): Boolean {
        val actionPointerIndex = event.actionIndex
        if (event.actionMasked == MotionEvent.ACTION_MOVE) {
            val joystick = getJoystick(event.deviceId)
            if (joystick != null) {
                for (i in joystick.axes.indices) {
                    val range = joystick.axes[i]
                    val value = (event.getAxisValue(range.axis, actionPointerIndex) - range.min) / range.range * 2.0f - 1.0f
                    SDLControllerManager.onNativeJoy(joystick.device_id, i, value)
                }
                for (i in 0 until joystick.hats.size / 2) {
                    val hatX = event.getAxisValue(joystick.hats[2 * i].axis, actionPointerIndex).roundToInt()
                    val hatY = event.getAxisValue(joystick.hats[2 * i + 1].axis, actionPointerIndex).roundToInt()
                    SDLControllerManager.onNativeHat(joystick.device_id, i, hatX, hatY)
                }
            }
        }
        return true
    }

    fun getJoystickDescriptor(joystickDevice: InputDevice): String {
        val desc = joystickDevice.descriptor
        return if (!desc.isNullOrEmpty()) desc else joystickDevice.name
    }

    fun getProductId(joystickDevice: InputDevice): Int = joystickDevice.productId

    fun getVendorId(joystickDevice: InputDevice): Int = joystickDevice.vendorId

    fun getAxisMask(ranges: List<InputDevice.MotionRange>): Int {
        var axisMask = 0
        if (ranges.size >= 2) axisMask = axisMask or 0x0003
        if (ranges.size >= 4) axisMask = axisMask or 0x000c
        if (ranges.size >= 6) axisMask = axisMask or 0x0030
        var haveZ = false
        var havePastZBeforeRz = false
        for (range in ranges) {
            val axis = range.axis
            if (axis == MotionEvent.AXIS_Z) haveZ = true
            else if (axis > MotionEvent.AXIS_Z && axis < MotionEvent.AXIS_RZ) havePastZBeforeRz = true
        }
        if (haveZ && havePastZBeforeRz) {
            axisMask = axisMask or 0x8000
        }
        return axisMask
    }

    fun getButtonMask(joystickDevice: InputDevice): Int {
        var buttonMask = 0
        val keys = intArrayOf(
            KeyEvent.KEYCODE_BUTTON_A,
            KeyEvent.KEYCODE_BUTTON_B,
            KeyEvent.KEYCODE_BUTTON_X,
            KeyEvent.KEYCODE_BUTTON_Y,
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_BUTTON_MODE,
            KeyEvent.KEYCODE_BUTTON_START,
            KeyEvent.KEYCODE_BUTTON_THUMBL,
            KeyEvent.KEYCODE_BUTTON_THUMBR,
            KeyEvent.KEYCODE_BUTTON_L1,
            KeyEvent.KEYCODE_BUTTON_R1,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_BUTTON_SELECT,
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_BUTTON_L2,
            KeyEvent.KEYCODE_BUTTON_R2,
            KeyEvent.KEYCODE_BUTTON_C,
            KeyEvent.KEYCODE_BUTTON_Z,
            KeyEvent.KEYCODE_BUTTON_1,
            KeyEvent.KEYCODE_BUTTON_2,
            KeyEvent.KEYCODE_BUTTON_3,
            KeyEvent.KEYCODE_BUTTON_4,
            KeyEvent.KEYCODE_BUTTON_5,
            KeyEvent.KEYCODE_BUTTON_6,
            KeyEvent.KEYCODE_BUTTON_7,
            KeyEvent.KEYCODE_BUTTON_8,
            KeyEvent.KEYCODE_BUTTON_9,
            KeyEvent.KEYCODE_BUTTON_10,
            KeyEvent.KEYCODE_BUTTON_11,
            KeyEvent.KEYCODE_BUTTON_12,
            KeyEvent.KEYCODE_BUTTON_13,
            KeyEvent.KEYCODE_BUTTON_14,
            KeyEvent.KEYCODE_BUTTON_15,
            KeyEvent.KEYCODE_BUTTON_16,
        )
        val masks = intArrayOf(
            1 shl 0,
            1 shl 1,
            1 shl 2,
            1 shl 3,
            1 shl 4,
            1 shl 6,
            1 shl 5,
            1 shl 6,
            1 shl 7,
            1 shl 8,
            1 shl 9,
            1 shl 10,
            1 shl 11,
            1 shl 12,
            1 shl 13,
            1 shl 14,
            1 shl 4,
            1 shl 0,
            1 shl 15,
            1 shl 16,
            1 shl 17,
            1 shl 18,
            1 shl 20,
            1 shl 21,
            1 shl 22,
            1 shl 23,
            1 shl 24,
            1 shl 25,
            1 shl 26,
            1 shl 27,
            1 shl 28,
            1 shl 29,
            1 shl 30,
            1 shl 31,
            -1,
            -1,
            -1,
            -1,
        )
        val hasKeys = joystickDevice.hasKeys(*keys)
        for (i in keys.indices) {
            if (hasKeys[i]) buttonMask = buttonMask or masks[i]
        }
        return buttonMask
    }

    fun setLED(deviceId: Int, red: Int, green: Int, blue: Int) {
        if (Build.VERSION.SDK_INT < 31) return
        val joystick = getJoystick(deviceId) ?: return
        if (joystick.lights.isEmpty()) return
        val session = joystick.lightsSession ?: return
        val lightsRequest = LightsRequest.Builder()
        val lightState = LightState.Builder().setColor(Color.rgb(red, green, blue)).build()
        for (light in joystick.lights) {
            if (light.hasRgbControl()) {
                lightsRequest.addLight(light, lightState)
            }
        }
        session.requestLights(lightsRequest.build())
    }

    fun setSensorsEnabled(deviceId: Int, enabled: Boolean) {
        if (Build.VERSION.SDK_INT < 31) return
        val joystick = getJoystick(deviceId) ?: return
        val sm = joystick.sensorManager ?: return
        val listener = joystick.sensorListener ?: return
        if (enabled) {
            joystick.accelerometerSensor?.let {
                SDLSensorManager.registerListener(sm, listener, it, SensorManager.SENSOR_DELAY_GAME)
            }
            joystick.gyroscopeSensor?.let {
                SDLSensorManager.registerListener(sm, listener, it, SensorManager.SENSOR_DELAY_GAME)
            }
        } else {
            joystick.accelerometerSensor?.let {
                SDLSensorManager.unregisterListener(sm, listener, it)
            }
            joystick.gyroscopeSensor?.let {
                SDLSensorManager.unregisterListener(sm, listener, it)
            }
        }
    }
}

@SuppressLint("MissingPermission")
internal open class SDLHapticHandler {

    internal class SDLHaptic {
        var device_id: Int = 0
        var name: String = ""
        lateinit var vib: Vibrator
    }

    private val mHaptics = ArrayList<SDLHaptic>()

    open fun run(deviceId: Int, intensity: Float, length: Int) {
        val haptic = getHaptic(deviceId)
        if (haptic != null) {
            @Suppress("DEPRECATION")
            haptic.vib.vibrate(length.toLong())
        }
    }

    open fun rumble(deviceId: Int, lowFrequencyIntensity: Float, highFrequencyIntensity: Float, length: Int) {}

    open fun stop(deviceId: Int) {
        getHaptic(deviceId)?.vib?.cancel()
    }

    @Synchronized
    fun pollHapticDevices() {
        val deviceIdVibratorService = 999999
        var hasVibratorService = false

        @Suppress("DEPRECATION")
        val vib = SDL.getContext()?.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        if (vib != null && vib.hasVibrator()) {
            hasVibratorService = true
            if (getHaptic(deviceIdVibratorService) == null) {
                val haptic = SDLHaptic().apply {
                    this.device_id = deviceIdVibratorService
                    this.name = "VIBRATOR_SERVICE"
                    this.vib = vib
                }
                mHaptics.add(haptic)
                SDLControllerManager.nativeAddHaptic(haptic.device_id, haptic.name)
            }
        }

        var removedDevices: ArrayList<Int>? = null
        for (haptic in mHaptics) {
            if (haptic.device_id != deviceIdVibratorService || !hasVibratorService) {
                if (removedDevices == null) removedDevices = ArrayList()
                removedDevices.add(haptic.device_id)
            }
        }

        if (removedDevices != null) {
            for (deviceId in removedDevices) {
                SDLControllerManager.nativeRemoveHaptic(deviceId)
                mHaptics.removeAll { it.device_id == deviceId }
            }
        }
    }

    @Synchronized
    protected fun getHaptic(deviceId: Int): SDLHaptic? =
        mHaptics.firstOrNull { it.device_id == deviceId }
}

@SuppressLint("MissingPermission")
internal open class SDLHapticHandler_API26 : SDLHapticHandler() {
    override fun run(deviceId: Int, intensity: Float, length: Int) {
        val haptic = getHaptic(deviceId) ?: return
        if (intensity == 0.0f) {
            stop(deviceId)
            return
        }
        val vibeValue = (intensity * 255f).roundToInt().coerceAtMost(255)
        if (vibeValue < 1) {
            stop(deviceId)
            return
        }
        try {
            haptic.vib.vibrate(VibrationEffect.createOneShot(length.toLong(), vibeValue))
        } catch (_: Exception) {
            @Suppress("DEPRECATION")
            haptic.vib.vibrate(length.toLong())
        }
    }
}

@SuppressLint("MissingPermission")
internal class SDLHapticHandler_API31 : SDLHapticHandler() {
    override fun run(deviceId: Int, intensity: Float, length: Int) {
        val haptic = getHaptic(deviceId) ?: return
        vibrate(haptic.vib, intensity, length)
    }

    override fun rumble(deviceId: Int, lowFrequencyIntensity: Float, highFrequencyIntensity: Float, length: Int) {
        if (Build.VERSION.SDK_INT < 31) return
        val device = InputDevice.getDevice(deviceId) ?: return
        val manager = device.vibratorManager
        val vibrators = manager.vibratorIds
        if (vibrators.size >= 2) {
            vibrate(manager.getVibrator(vibrators[0]), lowFrequencyIntensity, length)
            vibrate(manager.getVibrator(vibrators[1]), highFrequencyIntensity, length)
        } else if (vibrators.size == 1) {
            val intensity = lowFrequencyIntensity * 0.6f + highFrequencyIntensity * 0.4f
            vibrate(manager.getVibrator(vibrators[0]), intensity, length)
        }
    }

    private fun vibrate(vibrator: Vibrator, intensity: Float, length: Int) {
        if (Build.VERSION.SDK_INT < 31) return
        if (intensity == 0.0f) {
            vibrator.cancel()
            return
        }
        val value = (intensity * 255f).roundToInt().coerceAtMost(255)
        if (value < 1) {
            vibrator.cancel()
            return
        }
        try {
            vibrator.vibrate(VibrationEffect.createOneShot(length.toLong(), value))
        } catch (_: Exception) {
            @Suppress("DEPRECATION")
            vibrator.vibrate(length.toLong())
        }
    }
}

    open class SDLGenericMotionListener_API14 : View.OnGenericMotionListener {
    override fun onGenericMotion(v: View, event: MotionEvent): Boolean {
        if (event.source == InputDevice.SOURCE_JOYSTICK) {
            return SDLControllerManager.handleJoystickMotionEvent(event)
        }

        val action = event.actionMasked
        val pointerCount = event.pointerCount
        var consumed = false

        for (i in 0 until pointerCount) {
            val toolType = event.getToolType(i)
            if (toolType == MotionEvent.TOOL_TYPE_MOUSE) {
                when (action) {
                    MotionEvent.ACTION_SCROLL -> {
                        val x = event.getAxisValue(MotionEvent.AXIS_HSCROLL, i)
                        val y = event.getAxisValue(MotionEvent.AXIS_VSCROLL, i)
                        SDLActivity.onNativeMouse(0, action, x, y, false)
                        consumed = true
                    }
                    MotionEvent.ACTION_HOVER_MOVE -> {
                        val x = getEventX(event, i)
                        val y = getEventY(event, i)
                        SDLActivity.onNativeMouse(0, action, x, y, checkRelativeEvent(event))
                        consumed = true
                    }
                }
            } else if (toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER) {
                when (action) {
                    MotionEvent.ACTION_HOVER_ENTER,
                    MotionEvent.ACTION_HOVER_MOVE,
                    MotionEvent.ACTION_HOVER_EXIT,
                    -> {
                        val x = event.getX(i)
                        val y = event.getY(i)
                        val p = event.getPressure(i).coerceAtMost(1.0f)
                        var buttons = (event.buttonState shr 4) or
                            (1 shl (if (toolType == MotionEvent.TOOL_TYPE_STYLUS) 0 else 30))
                        if ((event.buttonState and MotionEvent.BUTTON_TERTIARY) != 0) {
                            buttons = buttons or 0x08
                        }
                        SDLActivity.onNativePen(
                            event.getPointerId(i),
                            getPenDeviceType(event.device),
                            buttons,
                            action,
                            x,
                            y,
                            p,
                        )
                        consumed = true
                    }
                }
            }
        }
        return consumed
    }

    open fun supportsRelativeMouse(): Boolean = false
    open fun inRelativeMode(): Boolean = false
    open fun setRelativeMouseEnabled(enabled: Boolean): Boolean = false
    open fun reclaimRelativeMouseModeIfNeeded() {}
    open fun checkRelativeEvent(event: MotionEvent): Boolean = inRelativeMode()
    open fun getEventX(event: MotionEvent, pointerIndex: Int): Float = event.getX(pointerIndex)
    open fun getEventY(event: MotionEvent, pointerIndex: Int): Float = event.getY(pointerIndex)
    open fun getPenDeviceType(penDevice: InputDevice?): Int = SDL_PEN_DEVICE_TYPE_UNKNOWN

    companion object {
        const val SDL_PEN_DEVICE_TYPE_UNKNOWN = 0
        const val SDL_PEN_DEVICE_TYPE_DIRECT = 1
        const val SDL_PEN_DEVICE_TYPE_INDIRECT = 2
    }
}

internal open class SDLGenericMotionListener_API24 : SDLGenericMotionListener_API14() {
    private var mRelativeModeEnabled = false

    override fun supportsRelativeMouse(): Boolean = true
    override fun inRelativeMode(): Boolean = mRelativeModeEnabled

    override fun setRelativeMouseEnabled(enabled: Boolean): Boolean {
        mRelativeModeEnabled = enabled
        return true
    }

    override fun getEventX(event: MotionEvent, pointerIndex: Int): Float =
        if (mRelativeModeEnabled && event.getToolType(pointerIndex) == MotionEvent.TOOL_TYPE_MOUSE) {
            event.getAxisValue(MotionEvent.AXIS_RELATIVE_X, pointerIndex)
        } else {
            event.getX(pointerIndex)
        }

    override fun getEventY(event: MotionEvent, pointerIndex: Int): Float =
        if (mRelativeModeEnabled && event.getToolType(pointerIndex) == MotionEvent.TOOL_TYPE_MOUSE) {
            event.getAxisValue(MotionEvent.AXIS_RELATIVE_Y, pointerIndex)
        } else {
            event.getY(pointerIndex)
        }
}

internal open class SDLGenericMotionListener_API26 : SDLGenericMotionListener_API24() {
    private var mRelativeModeEnabled = false

    override fun supportsRelativeMouse(): Boolean =
        !SDLActivity.isDeXMode() || Build.VERSION.SDK_INT >= 27

    override fun inRelativeMode(): Boolean = mRelativeModeEnabled

    override fun setRelativeMouseEnabled(enabled: Boolean): Boolean {
        if (!SDLActivity.isDeXMode() || Build.VERSION.SDK_INT >= 27) {
            val contentView = SDLActivity.getContentView()
            if (enabled) contentView?.requestPointerCapture() else contentView?.releasePointerCapture()
            mRelativeModeEnabled = enabled
            return true
        }
        return false
    }

    override fun reclaimRelativeMouseModeIfNeeded() {
        if (mRelativeModeEnabled && !SDLActivity.isDeXMode()) {
            SDLActivity.getContentView()?.requestPointerCapture()
        }
    }

    override fun checkRelativeEvent(event: MotionEvent): Boolean =
        event.source == InputDevice.SOURCE_MOUSE_RELATIVE

    override fun getEventX(event: MotionEvent, pointerIndex: Int): Float = event.getX(pointerIndex)
    override fun getEventY(event: MotionEvent, pointerIndex: Int): Float = event.getY(pointerIndex)
}

@TargetApi(29)
internal class SDLGenericMotionListener_API29 : SDLGenericMotionListener_API26() {
    override fun getPenDeviceType(penDevice: InputDevice?): Int {
        if (penDevice == null) return SDL_PEN_DEVICE_TYPE_UNKNOWN
        return if (penDevice.isExternal) SDL_PEN_DEVICE_TYPE_INDIRECT else SDL_PEN_DEVICE_TYPE_DIRECT
    }
}

internal class SDLJoySensorListener(private val device_id: Int) : SensorEventListener {
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onSensorChanged(event: SensorEvent) {
        SDLControllerManager.onNativeJoySensor(
            device_id,
            event.sensor.type,
            event.timestamp,
            event.values[0],
            event.values[1],
            event.values[2],
        )
    }
}
