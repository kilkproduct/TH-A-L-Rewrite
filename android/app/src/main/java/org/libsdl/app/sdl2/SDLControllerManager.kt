package org.libsdl.app.sdl2

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import kotlin.math.roundToInt

object SDLControllerManager {

    @JvmStatic
    external fun nativeSetupJNI(): Int

    @JvmStatic
    external fun nativeAddJoystick(
        device_id: Int,
        name: String,
        desc: String,
        vendor_id: Int,
        product_id: Int,
        is_accelerometer: Boolean,
        button_mask: Int,
        naxes: Int,
        axis_mask: Int,
        nhats: Int,
        nballs: Int,
    ): Int

    @JvmStatic
    external fun nativeRemoveJoystick(device_id: Int): Int

    @JvmStatic
    external fun nativeAddHaptic(device_id: Int, name: String): Int

    @JvmStatic
    external fun nativeRemoveHaptic(device_id: Int): Int

    @JvmStatic
    external fun onNativePadDown(device_id: Int, keycode: Int): Int

    @JvmStatic
    external fun onNativePadUp(device_id: Int, keycode: Int): Int

    @JvmStatic
    external fun onNativeJoy(device_id: Int, axis: Int, value: Float)

    @JvmStatic
    external fun onNativeHat(device_id: Int, hat_id: Int, x: Int, y: Int)

    @JvmField
    internal var mJoystickHandler: SDLJoystickHandler? = null

    @JvmField
    internal var mHapticHandler: SDLHapticHandler? = null

    @JvmStatic
    fun initialize() {
        if (mJoystickHandler == null) {
            mJoystickHandler = SDLJoystickHandler_API19()
        }
        if (mHapticHandler == null) {
            mHapticHandler = SDLHapticHandler_API26()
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
    fun pollHapticDevices() {
        mHapticHandler?.pollHapticDevices()
    }

    @JvmStatic
    fun hapticRun(device_id: Int, intensity: Float, length: Int) {
        mHapticHandler?.run(device_id, intensity, length)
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

internal open class SDLJoystickHandler {
    open fun handleMotionEvent(event: MotionEvent): Boolean = false
    open fun pollInputDevices() {}
}

internal open class SDLJoystickHandler_API16 : SDLJoystickHandler() {

    internal class SDLJoystick {
        var device_id: Int = 0
        var name: String = ""
        var desc: String = ""
        var axes: ArrayList<InputDevice.MotionRange> = ArrayList()
        var hats: ArrayList<InputDevice.MotionRange> = ArrayList()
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

    override fun pollInputDevices() {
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
                    val ranges = ArrayList(joystickDevice.motionRanges)
                    ranges.sortWith(RangeComparator())
                    for (range in ranges) {
                        if ((range.source and InputDevice.SOURCE_CLASS_JOYSTICK) != 0) {
                            if (range.axis == MotionEvent.AXIS_HAT_X || range.axis == MotionEvent.AXIS_HAT_Y) {
                                joystick.hats.add(range)
                            } else {
                                joystick.axes.add(range)
                            }
                        }
                    }

                    mJoysticks.add(joystick)
                    SDLControllerManager.nativeAddJoystick(
                        joystick.device_id,
                        joystick.name,
                        joystick.desc,
                        getVendorId(joystickDevice),
                        getProductId(joystickDevice),
                        false,
                        getButtonMask(joystickDevice),
                        joystick.axes.size,
                        getAxisMask(joystick.axes),
                        joystick.hats.size / 2,
                        0,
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
                mJoysticks.removeAll { it.device_id == deviceId }
            }
        }
    }

    protected fun getJoystick(deviceId: Int): SDLJoystick? =
        mJoysticks.firstOrNull { it.device_id == deviceId }

    override fun handleMotionEvent(event: MotionEvent): Boolean {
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

    open fun getJoystickDescriptor(joystickDevice: InputDevice): String {
        val desc = joystickDevice.descriptor
        return if (!desc.isNullOrEmpty()) desc else joystickDevice.name
    }

    open fun getProductId(joystickDevice: InputDevice): Int = 0
    open fun getVendorId(joystickDevice: InputDevice): Int = 0
    open fun getAxisMask(ranges: List<InputDevice.MotionRange>): Int = -1
    open fun getButtonMask(joystickDevice: InputDevice): Int = -1
}

internal class SDLJoystickHandler_API19 : SDLJoystickHandler_API16() {
    override fun getProductId(joystickDevice: InputDevice): Int = joystickDevice.productId
    override fun getVendorId(joystickDevice: InputDevice): Int = joystickDevice.vendorId

    override fun getAxisMask(ranges: List<InputDevice.MotionRange>): Int {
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

    override fun getButtonMask(joystickDevice: InputDevice): Int {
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
}

internal open class SDLHapticHandler {

    internal class SDLHaptic {
        var device_id: Int = 0
        var name: String = ""
        lateinit var vib: Vibrator
    }

    private val mHaptics = ArrayList<SDLHaptic>()

    @SuppressLint("MissingPermission")
    open fun run(deviceId: Int, intensity: Float, length: Int) {
        val haptic = getHaptic(deviceId)
        if (haptic != null) {
            @Suppress("DEPRECATION")
            haptic.vib.vibrate(length.toLong())
        }
    }

    @SuppressLint("MissingPermission")
    open fun stop(deviceId: Int) {
        getHaptic(deviceId)?.vib?.cancel()
    }

    fun pollHapticDevices() {
        val deviceIdVibratorService = 999999
        var hasVibratorService = false
        val deviceIds = InputDevice.getDeviceIds()

        for (i in deviceIds.size - 1 downTo 0) {
            val haptic = getHaptic(deviceIds[i])
            if (haptic == null) {
                val device = InputDevice.getDevice(deviceIds[i]) ?: continue
                @Suppress("DEPRECATION")
                val vib = device.vibrator
                if (vib != null && vib.hasVibrator()) {
                    val added = SDLHaptic().apply {
                        this.device_id = deviceIds[i]
                        this.name = device.name
                        this.vib = vib
                    }
                    mHaptics.add(added)
                    SDLControllerManager.nativeAddHaptic(added.device_id, added.name)
                }
            }
        }

        @Suppress("DEPRECATION")
        val vib = SDL.getContext()?.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        if (vib != null && vib.hasVibrator()) {
            hasVibratorService = true
            if (getHaptic(deviceIdVibratorService) == null) {
                val added = SDLHaptic().apply {
                    this.device_id = deviceIdVibratorService
                    this.name = "VIBRATOR_SERVICE"
                    this.vib = vib
                }
                mHaptics.add(added)
                SDLControllerManager.nativeAddHaptic(added.device_id, added.name)
            }
        }

        var removedDevices: ArrayList<Int>? = null
        for (haptic in mHaptics) {
            val deviceId = haptic.device_id
            if (deviceId != deviceIdVibratorService || !hasVibratorService) {
                if (deviceId !in deviceIds) {
                    if (removedDevices == null) removedDevices = ArrayList()
                    removedDevices.add(deviceId)
                }
            }
        }

        if (removedDevices != null) {
            for (deviceId in removedDevices) {
                SDLControllerManager.nativeRemoveHaptic(deviceId)
                mHaptics.removeAll { it.device_id == deviceId }
            }
        }
    }

    protected fun getHaptic(deviceId: Int): SDLHaptic? =
        mHaptics.firstOrNull { it.device_id == deviceId }
}

internal class SDLHapticHandler_API26 : SDLHapticHandler() {
    @SuppressLint("MissingPermission")
    override fun run(deviceId: Int, intensity: Float, length: Int) {
        val haptic = getHaptic(deviceId) ?: return
        Log.d("SDL", "Rtest: Vibe with intensity $intensity for $length")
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

open class SDLGenericMotionListener_API12 : View.OnGenericMotionListener {
    override fun onGenericMotion(v: View, event: MotionEvent): Boolean {
        when (event.source) {
            InputDevice.SOURCE_JOYSTICK -> return SDLControllerManager.handleJoystickMotionEvent(event)
            InputDevice.SOURCE_MOUSE -> {
                val action = event.actionMasked
                when (action) {
                    MotionEvent.ACTION_SCROLL -> {
                        val x = event.getAxisValue(MotionEvent.AXIS_HSCROLL, 0)
                        val y = event.getAxisValue(MotionEvent.AXIS_VSCROLL, 0)
                        SDLActivity.onNativeMouse(0, action, x, y, false)
                        return true
                    }
                    MotionEvent.ACTION_HOVER_MOVE -> {
                        val x = event.getX(0)
                        val y = event.getY(0)
                        SDLActivity.onNativeMouse(0, action, x, y, false)
                        return true
                    }
                }
            }
        }
        return false
    }

    open fun supportsRelativeMouse(): Boolean = false
    open fun inRelativeMode(): Boolean = false
    open fun setRelativeMouseEnabled(enabled: Boolean): Boolean = false
    open fun reclaimRelativeMouseModeIfNeeded() {}
    open fun getEventX(event: MotionEvent): Float = event.getX(0)
    open fun getEventY(event: MotionEvent): Float = event.getY(0)
}

internal open class SDLGenericMotionListener_API24 : SDLGenericMotionListener_API12() {
    private var mRelativeModeEnabled = false

    override fun onGenericMotion(v: View, event: MotionEvent): Boolean {
        if (mRelativeModeEnabled && event.source == InputDevice.SOURCE_MOUSE) {
            val action = event.actionMasked
            if (action == MotionEvent.ACTION_HOVER_MOVE) {
                val x = event.getAxisValue(MotionEvent.AXIS_RELATIVE_X)
                val y = event.getAxisValue(MotionEvent.AXIS_RELATIVE_Y)
                SDLActivity.onNativeMouse(0, action, x, y, true)
                return true
            }
        }
        return super.onGenericMotion(v, event)
    }

    override fun supportsRelativeMouse(): Boolean = true
    override fun inRelativeMode(): Boolean = mRelativeModeEnabled

    override fun setRelativeMouseEnabled(enabled: Boolean): Boolean {
        mRelativeModeEnabled = enabled
        return true
    }

    override fun getEventX(event: MotionEvent): Float =
        if (mRelativeModeEnabled) event.getAxisValue(MotionEvent.AXIS_RELATIVE_X) else event.getX(0)

    override fun getEventY(event: MotionEvent): Float =
        if (mRelativeModeEnabled) event.getAxisValue(MotionEvent.AXIS_RELATIVE_Y) else event.getY(0)
}

internal class SDLGenericMotionListener_API26 : SDLGenericMotionListener_API24() {
    private var mRelativeModeEnabled = false

    override fun onGenericMotion(v: View, event: MotionEvent): Boolean {
        when (event.source) {
            InputDevice.SOURCE_JOYSTICK -> return SDLControllerManager.handleJoystickMotionEvent(event)
            InputDevice.SOURCE_MOUSE,
            InputDevice.SOURCE_MOUSE or InputDevice.SOURCE_TOUCHSCREEN,
            -> {
                val action = event.actionMasked
                when (action) {
                    MotionEvent.ACTION_SCROLL -> {
                        val x = event.getAxisValue(MotionEvent.AXIS_HSCROLL, 0)
                        val y = event.getAxisValue(MotionEvent.AXIS_VSCROLL, 0)
                        SDLActivity.onNativeMouse(0, action, x, y, false)
                        return true
                    }
                    MotionEvent.ACTION_HOVER_MOVE -> {
                        val x = event.getX(0)
                        val y = event.getY(0)
                        SDLActivity.onNativeMouse(0, action, x, y, false)
                        return true
                    }
                }
            }
            InputDevice.SOURCE_MOUSE_RELATIVE -> {
                val action = event.actionMasked
                when (action) {
                    MotionEvent.ACTION_SCROLL -> {
                        val x = event.getAxisValue(MotionEvent.AXIS_HSCROLL, 0)
                        val y = event.getAxisValue(MotionEvent.AXIS_VSCROLL, 0)
                        SDLActivity.onNativeMouse(0, action, x, y, false)
                        return true
                    }
                    MotionEvent.ACTION_HOVER_MOVE -> {
                        val x = event.getX(0)
                        val y = event.getY(0)
                        SDLActivity.onNativeMouse(0, action, x, y, true)
                        return true
                    }
                }
            }
        }
        return false
    }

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

    override fun getEventX(event: MotionEvent): Float = event.getX(0)
    override fun getEventY(event: MotionEvent): Float = event.getY(0)
}
