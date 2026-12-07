package org.libsdl.app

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
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import kotlin.math.max
import kotlin.math.min

/**
 * SDLSurface. This is what we draw on, so we need to know when it's created
 * in order to do anything useful.
 *
 * Because of this, that's where we set up the SDL thread.
 */
open class SDLSurface(context: Context) :
    SurfaceView(context),
    SurfaceHolder.Callback,
    View.OnApplyWindowInsetsListener,
    View.OnKeyListener,
    View.OnTouchListener,
    SensorEventListener,
    ScaleGestureDetector.OnScaleGestureListener {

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

    @JvmField
    protected var mKeyboardVisible: Boolean = false

    private val scaleGestureDetector: ScaleGestureDetector = ScaleGestureDetector(context, this)

    init {
        holder.addCallback(this)
        isFocusable = true
        isFocusableInTouchMode = true
        requestFocus()
        setOnApplyWindowInsetsListener(this)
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
        setOnApplyWindowInsetsListener(this)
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
        var density = 1.0f
        try {
            val realMetrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            mDisplay.getRealMetrics(realMetrics)
            nDeviceWidth = realMetrics.widthPixels
            nDeviceHeight = realMetrics.heightPixels
            density = realMetrics.densityDpi.toFloat() / 160.0f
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
        SDLActivity.nativeSetScreenResolution(
            width,
            height,
            nDeviceWidth,
            nDeviceHeight,
            density,
            mDisplay.refreshRate,
        )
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

        if (skip && Build.VERSION.SDK_INT >= 24) {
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

    override fun onApplyWindowInsets(v: View, insets: WindowInsets): WindowInsets {
        if (Build.VERSION.SDK_INT >= 30) {
            val combined = insets.getInsets(
                WindowInsets.Type.systemBars() or
                    WindowInsets.Type.systemGestures() or
                    WindowInsets.Type.mandatorySystemGestures() or
                    WindowInsets.Type.tappableElement() or
                    WindowInsets.Type.displayCutout(),
            )
            SDLActivity.onNativeInsetsChanged(combined.left, combined.right, combined.top, combined.bottom)

            if (insets.isVisible(WindowInsets.Type.ime())) {
                if (!mKeyboardVisible) {
                    mKeyboardVisible = true
                    SDLActivity.onNativeScreenKeyboardShown()
                }
            } else {
                if (mKeyboardVisible) {
                    mKeyboardVisible = false
                    SDLActivity.onNativeScreenKeyboardHidden()
                }
            }
        }
        return insets
    }

    override fun onKey(v: View, keyCode: Int, event: KeyEvent): Boolean =
        SDLActivity.handleKeyEvent(v, keyCode, event, null)

    private fun getNormalizedX(x: Float): Float =
        if (mWidth <= 1f) 0.5f else x / (mWidth - 1f)

    private fun getNormalizedY(y: Float): Float =
        if (mHeight <= 1f) 0.5f else y / (mHeight - 1f)

    override fun onTouch(v: View, event: MotionEvent): Boolean {
        val touchDevId = event.deviceId
        val pointerCount = event.pointerCount
        val action = event.actionMasked
        var i = if (action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_POINTER_DOWN) {
            event.actionIndex
        } else {
            0
        }

        do {
            val toolType = event.getToolType(i)
            when (toolType) {
                MotionEvent.TOOL_TYPE_MOUSE -> {
                    val buttonState = event.buttonState
                    val motionListener = SDLActivity.getMotionListener()
                    val x = motionListener.getEventX(event, i)
                    val y = motionListener.getEventY(event, i)
                    val relative = motionListener.inRelativeMode()
                    SDLActivity.onNativeMouse(buttonState, action, x, y, relative)
                }
                MotionEvent.TOOL_TYPE_STYLUS, MotionEvent.TOOL_TYPE_ERASER -> {
                    val pointerId = event.getPointerId(i)
                    val x = event.getX(i)
                    val y = event.getY(i)
                    val p = event.getPressure(i).coerceAtMost(1.0f)
                    var buttonState = (event.buttonState shr 4) or
                        (1 shl (if (toolType == MotionEvent.TOOL_TYPE_STYLUS) 0 else 30))
                    if ((event.buttonState and MotionEvent.BUTTON_TERTIARY) != 0) {
                        buttonState = buttonState or 0x08
                    }
                    SDLActivity.onNativePen(
                        pointerId,
                        SDLActivity.getMotionListener().getPenDeviceType(event.device),
                        buttonState,
                        action,
                        x,
                        y,
                        p,
                    )
                }
                else -> {
                    val pointerId = event.getPointerId(i)
                    val x = getNormalizedX(event.getX(i))
                    val y = getNormalizedY(event.getY(i))
                    val p = event.getPressure(i).coerceAtMost(1.0f)
                    SDLActivity.onNativeTouch(touchDevId, pointerId, action, x, y, p)
                }
            }

            if (action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_POINTER_DOWN) {
                break
            }
            ++i
        } while (i < pointerCount)

        scaleGestureDetector.onTouchEvent(event)
        return true
    }

    open fun enableSensor(sensortype: Int, enabled: Boolean) {
        if (enabled) {
            SDLSensorManager.registerListener(
                mSensorManager,
                this,
                mSensorManager.getDefaultSensor(sensortype),
                SensorManager.SENSOR_DELAY_GAME,
            )
        } else {
            SDLSensorManager.unregisterListener(
                mSensorManager,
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
            val newRotation: Int
            @Suppress("DEPRECATION")
            when (mDisplay.rotation) {
                Surface.ROTATION_90 -> {
                    x = -event.values[1]
                    y = event.values[0]
                    newRotation = 90
                }
                Surface.ROTATION_180 -> {
                    x = -event.values[0]
                    y = -event.values[1]
                    newRotation = 180
                }
                Surface.ROTATION_270 -> {
                    x = event.values[1]
                    y = -event.values[0]
                    newRotation = 270
                }
                else -> {
                    x = event.values[0]
                    y = event.values[1]
                    newRotation = 0
                }
            }

            if (newRotation != SDLActivity.mCurrentRotation) {
                SDLActivity.mCurrentRotation = newRotation
                SDLActivity.onNativeRotationChanged(newRotation)
            }

            SDLActivity.onNativeAccel(
                -x / SensorManager.GRAVITY_EARTH,
                y / SensorManager.GRAVITY_EARTH,
                event.values[2] / SensorManager.GRAVITY_EARTH,
            )
        }
    }

    override fun onResolvePointerIcon(event: MotionEvent, pointerIndex: Int): PointerIcon? = try {
        super.onResolvePointerIcon(event, pointerIndex)
    } catch (_: NullPointerException) {
        null
    }

    override fun onCapturedPointerEvent(event: MotionEvent): Boolean {
        var action = event.actionMasked
        val pointerCount = event.pointerCount

        for (i in 0 until pointerCount) {
            when (action) {
                MotionEvent.ACTION_SCROLL -> {
                    val x = event.getAxisValue(MotionEvent.AXIS_HSCROLL, i)
                    val y = event.getAxisValue(MotionEvent.AXIS_VSCROLL, i)
                    SDLActivity.onNativeMouse(0, action, x, y, false)
                    return true
                }
                MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_MOVE -> {
                    val x = event.getX(i)
                    val y = event.getY(i)
                    SDLActivity.onNativeMouse(0, action, x, y, true)
                    return true
                }
                MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_BUTTON_RELEASE -> {
                    action = if (action == MotionEvent.ACTION_BUTTON_PRESS) {
                        MotionEvent.ACTION_DOWN
                    } else {
                        MotionEvent.ACTION_UP
                    }
                    val x = event.getX(i)
                    val y = event.getY(i)
                    val button = event.buttonState
                    SDLActivity.onNativeMouse(button, action, x, y, true)
                    return true
                }
            }
        }
        return false
    }

    override fun onScale(detector: ScaleGestureDetector): Boolean {
        SDLActivity.onNativePinchUpdate(detector.scaleFactor)
        return true
    }

    override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
        SDLActivity.onNativePinchStart()
        return true
    }

    override fun onScaleEnd(detector: ScaleGestureDetector) {
        SDLActivity.onNativePinchEnd()
    }
}
