package org.libsdl.app.sdl2

import android.content.Context
import android.content.pm.ActivityInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import kotlin.math.max
import kotlin.math.min

/**
 * SDLSurface for SDL2.
 */
open class SDLSurface(context: Context) :
    SurfaceView(context),
    SurfaceHolder.Callback,
    View.OnKeyListener,
    View.OnTouchListener,
    SensorEventListener {

    @JvmField
    protected var mSensorManager: SensorManager

    @JvmField
    protected var mDisplay: Display

    @JvmField
    protected var mWidth: Float = 1.0f

    @JvmField
    protected var mHeight: Float = 1.0f

    @JvmField
    var mIsSurfaceReady: Boolean = false

    init {
        holder.addCallback(this)
        isFocusable = true
        isFocusableInTouchMode = true
        requestFocus()
        setOnKeyListener(this)
        setOnTouchListener(this)

        @Suppress("DEPRECATION")
        mDisplay = (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay
        mSensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager

        setOnGenericMotionListener(SDLActivity.getMotionListener())
    }

    open fun handlePause() {
        enableSensor(Sensor.TYPE_ACCELEROMETER, false)
    }

    open fun handleResume() {
        isFocusable = true
        isFocusableInTouchMode = true
        requestFocus()
        setOnKeyListener(this)
        setOnTouchListener(this)
        enableSensor(Sensor.TYPE_ACCELEROMETER, true)
    }

    open fun getNativeSurface(): Surface = holder.surface

    override fun surfaceCreated(holder: SurfaceHolder) {
        Log.v("SDL", "surfaceCreated()")
        SDLActivity.onNativeSurfaceCreated()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        Log.v("SDL", "surfaceDestroyed()")
        SDLActivity.mNextNativeState = SDLActivity.NativeState.PAUSED
        SDLActivity.handleNativeState()
        mIsSurfaceReady = false
        SDLActivity.onNativeSurfaceDestroyed()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        Log.v("SDL", "surfaceChanged()")
        val singleton = SDLActivity.mSingleton ?: return

        mWidth = width.toFloat()
        mHeight = height.toFloat()
        var nDeviceWidth = width
        var nDeviceHeight = height
        try {
            val realMetrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            mDisplay.getRealMetrics(realMetrics)
            nDeviceWidth = realMetrics.widthPixels
            nDeviceHeight = realMetrics.heightPixels
        } catch (_: Exception) {
        }

        SDLActivity.getContext()?.let { ctx ->
            synchronized(ctx) {
                (ctx as Object).notifyAll()
            }
        }

        Log.v("SDL", "Window size: ${width}x$height")
        Log.v("SDL", "Device size: ${nDeviceWidth}x$nDeviceHeight")
        @Suppress("DEPRECATION")
        SDLActivity.nativeSetScreenResolution(width, height, nDeviceWidth, nDeviceHeight, mDisplay.refreshRate)
        SDLActivity.onNativeResize()

        var skip = false
        val requestedOrientation = singleton.requestedOrientation
        if (requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT ||
            requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        ) {
            if (mWidth > mHeight) skip = true
        } else if (requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE ||
            requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        ) {
            if (mWidth < mHeight) skip = true
        }

        if (skip) {
            val minVal = min(mWidth, mHeight).toDouble()
            val maxVal = max(mWidth, mHeight).toDouble()
            if (maxVal / minVal < 1.20) {
                Log.v("SDL", "Don't skip on such aspect-ratio. Could be a square resolution.")
                skip = false
            }
        }

        if (skip && Build.VERSION.SDK_INT >= 24 && singleton.isInMultiWindowMode) {
            Log.v("SDL", "Don't skip in Multi-Window")
            skip = false
        }

        if (skip) {
            Log.v("SDL", "Skip .. Surface is not ready.")
            mIsSurfaceReady = false
            return
        }

        SDLActivity.onNativeSurfaceChanged()
        mIsSurfaceReady = true
        SDLActivity.mNextNativeState = SDLActivity.NativeState.RESUMED
        SDLActivity.handleNativeState()
    }

    override fun onKey(v: View, keyCode: Int, event: KeyEvent): Boolean =
        SDLActivity.handleKeyEvent(v, keyCode, event, null)

    override fun onTouch(v: View, event: MotionEvent): Boolean {
        var touchDevId = event.deviceId
        val pointerCount = event.pointerCount
        val action = event.actionMasked

        if (touchDevId < 0) {
            touchDevId -= 1
        }

        if (event.source == InputDevice.SOURCE_MOUSE ||
            event.source == (InputDevice.SOURCE_MOUSE or InputDevice.SOURCE_TOUCHSCREEN)
        ) {
            val mouseButton = try {
                event.buttonState.let { if (it == 0) 1 else it }
            } catch (_: Exception) {
                1
            }
            val motionListener = SDLActivity.getMotionListener()
            val x = motionListener.getEventX(event)
            val y = motionListener.getEventY(event)
            SDLActivity.onNativeMouse(mouseButton, action, x, y, motionListener.inRelativeMode())
        } else {
            when (action) {
                MotionEvent.ACTION_MOVE -> {
                    for (idx in 0 until pointerCount) {
                        val pointerFingerId = event.getPointerId(idx)
                        val x = event.getX(idx) / mWidth
                        val y = event.getY(idx) / mHeight
                        val p = event.getPressure(idx).coerceAtMost(1.0f)
                        SDLActivity.onNativeTouch(touchDevId, pointerFingerId, action, x, y, p)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_DOWN -> {
                    val pointerFingerId = event.getPointerId(0)
                    val x = event.getX(0) / mWidth
                    val y = event.getY(0) / mHeight
                    val p = event.getPressure(0).coerceAtMost(1.0f)
                    SDLActivity.onNativeTouch(touchDevId, pointerFingerId, action, x, y, p)
                }
                MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_POINTER_DOWN -> {
                    val idx = event.actionIndex
                    val pointerFingerId = event.getPointerId(idx)
                    val x = event.getX(idx) / mWidth
                    val y = event.getY(idx) / mHeight
                    val p = event.getPressure(idx).coerceAtMost(1.0f)
                    SDLActivity.onNativeTouch(touchDevId, pointerFingerId, action, x, y, p)
                }
                MotionEvent.ACTION_CANCEL -> {
                    for (idx in 0 until pointerCount) {
                        val pointerFingerId = event.getPointerId(idx)
                        val x = event.getX(idx) / mWidth
                        val y = event.getY(idx) / mHeight
                        val p = event.getPressure(idx).coerceAtMost(1.0f)
                        SDLActivity.onNativeTouch(touchDevId, pointerFingerId, MotionEvent.ACTION_UP, x, y, p)
                    }
                }
            }
        }
        return true
    }

    open fun enableSensor(sensortype: Int, enabled: Boolean) {
        if (enabled) {
            mSensorManager.registerListener(
                this,
                mSensorManager.getDefaultSensor(sensortype),
                SensorManager.SENSOR_DELAY_GAME,
                null,
            )
        } else {
            mSensorManager.unregisterListener(
                this,
                mSensorManager.getDefaultSensor(sensortype),
            )
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_ACCELEROMETER) {
            val x: Float
            val y: Float
            val newOrientation: Int
            @Suppress("DEPRECATION")
            when (mDisplay.rotation) {
                Surface.ROTATION_90 -> {
                    x = -event.values[1]
                    y = event.values[0]
                    newOrientation = SDLActivity.SDL_ORIENTATION_LANDSCAPE
                }
                Surface.ROTATION_270 -> {
                    x = event.values[1]
                    y = -event.values[0]
                    newOrientation = SDLActivity.SDL_ORIENTATION_LANDSCAPE_FLIPPED
                }
                Surface.ROTATION_180 -> {
                    x = -event.values[0]
                    y = -event.values[1]
                    newOrientation = SDLActivity.SDL_ORIENTATION_PORTRAIT_FLIPPED
                }
                else -> {
                    x = event.values[0]
                    y = event.values[1]
                    newOrientation = SDLActivity.SDL_ORIENTATION_PORTRAIT
                }
            }

            if (newOrientation != SDLActivity.mCurrentOrientation) {
                SDLActivity.mCurrentOrientation = newOrientation
                SDLActivity.onNativeOrientationChanged(newOrientation)
            }

            SDLActivity.onNativeAccel(
                -x / SensorManager.GRAVITY_EARTH,
                y / SensorManager.GRAVITY_EARTH,
                event.values[2] / SensorManager.GRAVITY_EARTH,
            )
        }
    }

    override fun onCapturedPointerEvent(event: MotionEvent): Boolean {
        var action = event.actionMasked
        when (action) {
            MotionEvent.ACTION_SCROLL -> {
                val x = event.getAxisValue(MotionEvent.AXIS_HSCROLL, 0)
                val y = event.getAxisValue(MotionEvent.AXIS_VSCROLL, 0)
                SDLActivity.onNativeMouse(0, action, x, y, false)
                return true
            }
            MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_MOVE -> {
                val x = event.getX(0)
                val y = event.getY(0)
                SDLActivity.onNativeMouse(0, action, x, y, true)
                return true
            }
            MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_BUTTON_RELEASE -> {
                action = if (action == MotionEvent.ACTION_BUTTON_PRESS) {
                    MotionEvent.ACTION_DOWN
                } else {
                    MotionEvent.ACTION_UP
                }
                val x = event.getX(0)
                val y = event.getY(0)
                val button = event.buttonState
                SDLActivity.onNativeMouse(button, action, x, y, true)
                return true
            }
        }
        return false
    }
}
