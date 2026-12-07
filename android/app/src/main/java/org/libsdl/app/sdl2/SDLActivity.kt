package org.libsdl.app.sdl2

import android.app.Activity
import android.app.AlertDialog
import android.app.UiModeManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PorterDuff
import android.hardware.Sensor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.text.Editable
import android.text.InputType
import android.util.DisplayMetrics
import android.util.Log
import android.util.SparseArray
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.PointerIcon
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import android.widget.Toast
import java.util.Hashtable
import java.util.Locale
import kotlin.math.min
import kotlin.math.sqrt

@Suppress("DEPRECATION")
open class SDLActivity : Activity(), View.OnSystemUiVisibilityChangeListener {

    enum class NativeState {
        INIT,
        RESUMED,
        PAUSED,
    }

    open fun getMainSharedObject(): String {
        val libraries = mSingleton?.getLibraries() ?: emptyArray()
        val library = if (libraries.isNotEmpty()) {
            "lib${libraries[libraries.size - 1]}.so"
        } else {
            "libmain.so"
        }
        return "${getContext()!!.applicationInfo.nativeLibraryDir}/$library"
    }

    open fun getMainFunction(): String = "SDL_main"

    protected open fun getLibraries(): Array<String> = arrayOf("SDL2", "main")

    open fun loadLibraries() {
        for (lib in getLibraries()) {
            SDL.loadLibrary(lib, this)
        }
    }

    open fun getArguments(): Array<String> = emptyArray()

    protected open fun createSDLSurface(context: Context): SDLSurface = SDLSurface(context)

    override fun onCreate(savedInstanceState: Bundle?) {
        Log.v(TAG, "Device: ${Build.DEVICE}")
        Log.v(TAG, "Model: ${Build.MODEL}")
        Log.v(TAG, "onCreate()")
        super.onCreate(savedInstanceState)

        try {
            Thread.currentThread().name = "SDLActivity"
        } catch (e: Exception) {
            Log.v(TAG, "modify thread properties failed $e")
        }

        var errorMsgBrokenLib = ""
        try {
            loadLibraries()
            mBrokenLibraries = false
        } catch (e: UnsatisfiedLinkError) {
            System.err.println(e.message)
            mBrokenLibraries = true
            errorMsgBrokenLib = e.message ?: ""
        } catch (e: Exception) {
            System.err.println(e.message)
            mBrokenLibraries = true
            errorMsgBrokenLib = e.message ?: ""
        }

        if (!mBrokenLibraries) {
            val expectedVersion = "$SDL_MAJOR_VERSION.$SDL_MINOR_VERSION.$SDL_MICRO_VERSION"
            val version = nativeGetVersion()
            if (version != expectedVersion) {
                mBrokenLibraries = true
                errorMsgBrokenLib = "SDL C/Java version mismatch (expected $expectedVersion, got $version)"
            }
        }

        if (mBrokenLibraries) {
            mSingleton = this
            val sep = System.lineSeparator()
            AlertDialog.Builder(this)
                .setMessage(
                    "An error occurred while trying to start the application. Please try again and/or reinstall." +
                        sep + sep + "Error: " + errorMsgBrokenLib
                )
                .setTitle("SDL Error")
                .setPositiveButton("Exit") { _, _ -> mSingleton?.finish() }
                .setCancelable(false)
                .create()
                .show()
            return
        }

        SDL.setupJNI()
        SDL.initialize()

        mSingleton = this
        SDL.setContext(this)

        mClipboardHandler = SDLClipboardHandler()
        mHIDDeviceManager = HIDDeviceManager.acquire(this)

        mSurface = createSDLSurface(this)
        mLayout = RelativeLayout(this).apply { addView(mSurface) }

        mCurrentOrientation = getCurrentOrientation()
        onNativeOrientationChanged(mCurrentOrientation)

        try {
            mCurrentLocale = getContext()!!.resources.configuration.locales.get(0)
        } catch (_: Exception) {
        }

        setContentView(mLayout)
        setWindowStyle(false)
        window.decorView.setOnSystemUiVisibilityChangeListener(this)

        val intent = intent
        if (intent != null && intent.data != null) {
            val filename = intent.data?.path
            if (filename != null) {
                Log.v(TAG, "Got filename: $filename")
                onNativeDropFile(filename)
            }
        }
    }

    protected open fun pauseNativeThread() {
        mNextNativeState = NativeState.PAUSED
        mIsResumedCalled = false
        if (mBrokenLibraries) return
        handleNativeState()
    }

    protected open fun resumeNativeThread() {
        mNextNativeState = NativeState.RESUMED
        mIsResumedCalled = true
        if (mBrokenLibraries) return
        handleNativeState()
    }

    override fun onPause() {
        Log.v(TAG, "onPause()")
        super.onPause()
        mHIDDeviceManager?.setFrozen(true)
        if (!mHasMultiWindow) {
            pauseNativeThread()
        }
    }

    override fun onResume() {
        Log.v(TAG, "onResume()")
        super.onResume()
        mHIDDeviceManager?.setFrozen(false)
        if (!mHasMultiWindow) {
            resumeNativeThread()
        }
    }

    override fun onStop() {
        Log.v(TAG, "onStop()")
        super.onStop()
        if (mHasMultiWindow) {
            pauseNativeThread()
        }
    }

    override fun onStart() {
        Log.v(TAG, "onStart()")
        super.onStart()
        if (mHasMultiWindow) {
            resumeNativeThread()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        Log.v(TAG, "onWindowFocusChanged(): $hasFocus")
        if (mBrokenLibraries) return

        mHasFocus = hasFocus
        if (hasFocus) {
            mNextNativeState = NativeState.RESUMED
            getMotionListener().reclaimRelativeMouseModeIfNeeded()
            handleNativeState()
            nativeFocusChanged(true)
        } else {
            nativeFocusChanged(false)
            if (!mHasMultiWindow) {
                mNextNativeState = NativeState.PAUSED
                handleNativeState()
            }
        }
    }

    override fun onLowMemory() {
        Log.v(TAG, "onLowMemory()")
        super.onLowMemory()
        if (mBrokenLibraries) return
        nativeLowMemory()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        Log.v(TAG, "onConfigurationChanged()")
        super.onConfigurationChanged(newConfig)
        if (mBrokenLibraries) return

        if (mCurrentLocale == null || mCurrentLocale != newConfig.locale) {
            mCurrentLocale = newConfig.locale
            onNativeLocaleChanged()
        }
    }

    override fun onDestroy() {
        Log.v(TAG, "onDestroy()")

        mHIDDeviceManager?.let {
            HIDDeviceManager.release(it)
            mHIDDeviceManager = null
        }

        SDLAudioManager.release(this)

        if (mBrokenLibraries) {
            super.onDestroy()
            return
        }

        mSDLThread?.let { thread ->
            nativeSendQuit()
            try {
                thread.join()
            } catch (e: Exception) {
                Log.v(TAG, "Problem stopping SDLThread: $e")
            }
        }

        nativeQuit()
        super.onDestroy()
    }

    override fun onBackPressed() {
        val trapBack = nativeGetHintBoolean("SDL_ANDROID_TRAP_BACK_BUTTON", false)
        if (trapBack) return
        if (!isFinishing) {
            super.onBackPressed()
        }
    }

    fun pressBackButton() {
        runOnUiThread {
            if (!isFinishing) {
                superOnBackPressed()
            }
        }
    }

    fun superOnBackPressed() {
        super.onBackPressed()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (mBrokenLibraries) return false

        when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_CAMERA,
            KeyEvent.KEYCODE_ZOOM_IN,
            KeyEvent.KEYCODE_ZOOM_OUT,
            -> return false
        }
        return super.dispatchKeyEvent(event)
    }

    protected open fun onUnhandledMessage(command: Int, param: Any?): Boolean = false

    protected class SDLCommandHandler : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            val context = SDL.getContext()
            if (context == null) {
                Log.e(TAG, "error handling message, getContext() returned null")
                return
            }
            when (msg.arg1) {
                COMMAND_CHANGE_TITLE -> {
                    if (context is Activity) {
                        context.title = msg.obj as? String
                    } else {
                        Log.e(TAG, "error handling message, getContext() returned no Activity")
                    }
                }
                COMMAND_CHANGE_WINDOW_STYLE -> {
                    if (context is Activity) {
                        val window = context.window
                        if (window != null) {
                            if (msg.obj is Int && msg.obj as Int != 0) {
                                val flags = View.SYSTEM_UI_FLAG_FULLSCREEN or
                                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                                window.decorView.systemUiVisibility = flags
                                window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
                                window.clearFlags(WindowManager.LayoutParams.FLAG_FORCE_NOT_FULLSCREEN)
                                mFullscreenModeActive = true
                            } else {
                                val flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_VISIBLE
                                window.decorView.systemUiVisibility = flags
                                window.addFlags(WindowManager.LayoutParams.FLAG_FORCE_NOT_FULLSCREEN)
                                window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
                                mFullscreenModeActive = false
                            }
                        }
                    } else {
                        Log.e(TAG, "error handling message, getContext() returned no Activity")
                    }
                }
                COMMAND_TEXTEDIT_HIDE -> {
                    val edit = mTextEdit
                    if (edit != null) {
                        edit.layoutParams = RelativeLayout.LayoutParams(0, 0)
                        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                        imm.hideSoftInputFromWindow(edit.windowToken, 0)
                        mScreenKeyboardShown = false
                        mSurface?.requestFocus()
                    }
                }
                COMMAND_SET_KEEP_SCREEN_ON -> {
                    if (context is Activity) {
                        val window = context.window
                        if (window != null) {
                            if (msg.obj is Int && msg.obj as Int != 0) {
                                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                            } else {
                                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                            }
                        }
                    }
                }
                else -> {
                    if (context is SDLActivity && !context.onUnhandledMessage(msg.arg1, msg.obj)) {
                        Log.e(TAG, "error handling message, command is ${msg.arg1}")
                    }
                }
            }
        }
    }

    @JvmField
    val commandHandler: Handler = SDLCommandHandler()

    open fun sendCommand(command: Int, data: Any?): Boolean {
        val msg = commandHandler.obtainMessage()
        msg.arg1 = command
        msg.obj = data
        val result = commandHandler.sendMessage(msg)

        if (command == COMMAND_CHANGE_WINDOW_STYLE) {
            var shouldWait = false
            val surface = mSurface
            if (data is Int && surface != null) {
                val display = (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay
                val realMetrics = DisplayMetrics()
                display.getRealMetrics(realMetrics)
                val fullscreenLayout = realMetrics.widthPixels == surface.width &&
                    realMetrics.heightPixels == surface.height
                shouldWait = if (data == 1) !fullscreenLayout else fullscreenLayout
            }

            val ctx = getContext() as? Object
            if (shouldWait && ctx != null) {
                synchronized(ctx) {
                    try {
                        ctx.wait(500)
                    } catch (ie: InterruptedException) {
                        ie.printStackTrace()
                    }
                }
            }
        }

        return result
    }

    open fun setOrientationBis(w: Int, h: Int, resizable: Boolean, hint: String?) {
        val hStr = hint ?: ""
        var orientationLandscape = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        var orientationPortrait = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

        if (hStr.contains("LandscapeRight") && hStr.contains("LandscapeLeft")) {
            orientationLandscape = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else if (hStr.contains("LandscapeLeft")) {
            orientationLandscape = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        } else if (hStr.contains("LandscapeRight")) {
            orientationLandscape = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
        }

        val containsPortrait = hStr.contains("Portrait ") || hStr.endsWith("Portrait")
        if (containsPortrait && hStr.contains("PortraitUpsideDown")) {
            orientationPortrait = ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        } else if (containsPortrait) {
            orientationPortrait = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else if (hStr.contains("PortraitUpsideDown")) {
            orientationPortrait = ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
        }

        val isLandscapeAllowed = orientationLandscape != ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        val isPortraitAllowed = orientationPortrait != ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

        val req = if (!isPortraitAllowed && !isLandscapeAllowed) {
            if (resizable) {
                ActivityInfo.SCREEN_ORIENTATION_FULL_USER
            } else if (w > h) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            }
        } else if (resizable) {
            if (isPortraitAllowed && isLandscapeAllowed) {
                ActivityInfo.SCREEN_ORIENTATION_FULL_USER
            } else if (isLandscapeAllowed) {
                orientationLandscape
            } else {
                orientationPortrait
            }
        } else if (isPortraitAllowed && isLandscapeAllowed) {
            if (w > h) orientationLandscape else orientationPortrait
        } else if (isLandscapeAllowed) {
            orientationLandscape
        } else {
            orientationPortrait
        }

        Log.v(TAG, "setOrientation() requestedOrientation=$req width=$w height=$h resizable=$resizable hint=$hint")
        mSingleton?.requestedOrientation = req
    }

    @JvmField
    protected val messageboxSelection = IntArray(1)

    fun messageboxShowMessageBox(
        flags: Int,
        title: String?,
        message: String?,
        buttonFlags: IntArray?,
        buttonIds: IntArray?,
        buttonTexts: Array<String?>?,
        colors: IntArray?,
    ): Int {
        messageboxSelection[0] = -1
        if (buttonFlags == null || buttonIds == null || buttonTexts == null) {
            return -1
        }
        if (buttonFlags.size != buttonIds.size && buttonIds.size != buttonTexts.size) {
            return -1
        }

        val args = Bundle().apply {
            putInt("flags", flags)
            putString("title", title)
            putString("message", message)
            putIntArray("buttonFlags", buttonFlags)
            putIntArray("buttonIds", buttonIds)
            putStringArray("buttonTexts", buttonTexts)
            putIntArray("colors", colors)
        }

        runOnUiThread { messageboxCreateAndShow(args) }

        val lock = messageboxSelection as Object
        synchronized(lock) {
            try {
                lock.wait()
            } catch (ex: InterruptedException) {
                ex.printStackTrace()
                return -1
            }
        }
        return messageboxSelection[0]
    }

    protected open fun messageboxCreateAndShow(args: Bundle) {
        val colors = args.getIntArray("colors")
        val backgroundColor: Int
        val textColor: Int
        val buttonBorderColor: Int
        val buttonBackgroundColor: Int
        val buttonSelectedColor: Int
        if (colors != null) {
            backgroundColor = colors[0]
            textColor = colors[1]
            buttonBorderColor = colors[2]
            buttonBackgroundColor = colors[3]
            buttonSelectedColor = colors[4]
        } else {
            backgroundColor = Color.TRANSPARENT
            textColor = Color.TRANSPARENT
            buttonBorderColor = Color.TRANSPARENT
            buttonBackgroundColor = Color.TRANSPARENT
            buttonSelectedColor = Color.TRANSPARENT
        }
        @Suppress("UNUSED_VARIABLE")
        val unused = buttonBorderColor xor buttonSelectedColor

        val dialog = AlertDialog.Builder(this).create()
        dialog.setTitle(args.getString("title"))
        dialog.setCancelable(false)
        dialog.setOnDismissListener {
            val lock = messageboxSelection as Object
            synchronized(lock) { lock.notify() }
        }

        val messageView = TextView(this).apply {
            gravity = Gravity.CENTER
            text = args.getString("message")
            if (textColor != Color.TRANSPARENT) setTextColor(textColor)
        }

        val buttonFlags = args.getIntArray("buttonFlags") ?: IntArray(0)
        val buttonIds = args.getIntArray("buttonIds") ?: IntArray(0)
        val buttonTexts = args.getStringArray("buttonTexts") ?: emptyArray()
        val mapping = SparseArray<Button>()

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        for (i in buttonTexts.indices) {
            val button = Button(this)
            val id = buttonIds[i]
            button.setOnClickListener {
                messageboxSelection[0] = id
                dialog.dismiss()
            }
            if (buttonFlags[i] != 0) {
                if ((buttonFlags[i] and 0x00000001) != 0) mapping.put(KeyEvent.KEYCODE_ENTER, button)
                if ((buttonFlags[i] and 0x00000002) != 0) mapping.put(KeyEvent.KEYCODE_ESCAPE, button)
            }
            button.text = buttonTexts[i]
            if (textColor != Color.TRANSPARENT) button.setTextColor(textColor)
            if (buttonBackgroundColor != Color.TRANSPARENT) {
                val drawable = button.background
                if (drawable == null) {
                    button.setBackgroundColor(buttonBackgroundColor)
                } else {
                    drawable.setColorFilter(buttonBackgroundColor, PorterDuff.Mode.MULTIPLY)
                }
            }
            buttons.addView(button)
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(messageView)
            addView(buttons)
            if (backgroundColor != Color.TRANSPARENT) setBackgroundColor(backgroundColor)
        }

        dialog.setView(content)
        dialog.setOnKeyListener { _, keyCode, event ->
            val button = mapping.get(keyCode)
            if (button != null) {
                if (event.action == KeyEvent.ACTION_UP) button.performClick()
                true
            } else {
                false
            }
        }
        dialog.show()
    }

    private val rehideSystemUi = Runnable {
        val flags = View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.INVISIBLE
        window.decorView.systemUiVisibility = flags
    }

    override fun onSystemUiVisibilityChange(visibility: Int) {
        if (mFullscreenModeActive &&
            ((visibility and View.SYSTEM_UI_FLAG_FULLSCREEN) == 0 ||
                (visibility and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION) == 0)
        ) {
            val handler = window.decorView.handler
            if (handler != null) {
                handler.removeCallbacks(rehideSystemUi)
                handler.postDelayed(rehideSystemUi, 2000)
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        val result = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        nativePermissionResult(requestCode, result)
    }

    internal class ShowTextInputTask(
        @JvmField var x: Int,
        @JvmField var y: Int,
        @JvmField var w: Int,
        @JvmField var h: Int,
    ) : Runnable {
        init {
            if (this.w <= 0) this.w = 1
            if (this.h + HEIGHT_PADDING <= 0) this.h = 1 - HEIGHT_PADDING
        }

        override fun run() {
            val params = RelativeLayout.LayoutParams(w, h + HEIGHT_PADDING).apply {
                leftMargin = x
                topMargin = y
            }
            val ctx = SDL.getContext() ?: return
            var edit = mTextEdit
            if (edit == null) {
                edit = DummyEdit(ctx)
                mTextEdit = edit
                mLayout?.addView(edit, params)
            } else {
                edit.layoutParams = params
            }

            edit.visibility = View.VISIBLE
            edit.requestFocus()

            val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(edit, 0)
            mScreenKeyboardShown = true
        }

        companion object {
            const val HEIGHT_PADDING = 15
        }
    }

    companion object {
        private const val TAG = "SDL"
        private const val SDL_MAJOR_VERSION = 2
        private const val SDL_MINOR_VERSION = 30
        private const val SDL_MICRO_VERSION = 9

        @JvmField var mIsResumedCalled: Boolean = false
        @JvmField var mHasFocus: Boolean = false
        @JvmField val mHasMultiWindow: Boolean = Build.VERSION.SDK_INT >= 24

        private const val SDL_SYSTEM_CURSOR_ARROW = 0
        private const val SDL_SYSTEM_CURSOR_IBEAM = 1
        private const val SDL_SYSTEM_CURSOR_WAIT = 2
        private const val SDL_SYSTEM_CURSOR_CROSSHAIR = 3
        private const val SDL_SYSTEM_CURSOR_WAITARROW = 4
        private const val SDL_SYSTEM_CURSOR_SIZENWSE = 5
        private const val SDL_SYSTEM_CURSOR_SIZENESW = 6
        private const val SDL_SYSTEM_CURSOR_SIZEWE = 7
        private const val SDL_SYSTEM_CURSOR_SIZENS = 8
        private const val SDL_SYSTEM_CURSOR_SIZEALL = 9
        private const val SDL_SYSTEM_CURSOR_NO = 10
        private const val SDL_SYSTEM_CURSOR_HAND = 11

        const val SDL_ORIENTATION_UNKNOWN = 0
        const val SDL_ORIENTATION_LANDSCAPE = 1
        const val SDL_ORIENTATION_LANDSCAPE_FLIPPED = 2
        const val SDL_ORIENTATION_PORTRAIT = 3
        const val SDL_ORIENTATION_PORTRAIT_FLIPPED = 4

        @JvmField var mCurrentOrientation: Int = 0
        @JvmField var mCurrentLocale: Locale? = null

        @JvmField var mNextNativeState: NativeState? = null
        @JvmField var mCurrentNativeState: NativeState? = null
        @JvmField var mBrokenLibraries: Boolean = true

        @JvmField var mSingleton: SDLActivity? = null
        @JvmField var mSurface: SDLSurface? = null
        @JvmField internal var mTextEdit: DummyEdit? = null
        @JvmField var mScreenKeyboardShown: Boolean = false
        @JvmField var mLayout: ViewGroup? = null
        @JvmField internal var mClipboardHandler: SDLClipboardHandler? = null
        @JvmField var mCursors: Hashtable<Int, PointerIcon>? = null
        @JvmField var mLastCursorID: Int = 0
        @JvmField var mMotionListener: SDLGenericMotionListener_API12? = null
        @JvmField var mHIDDeviceManager: HIDDeviceManager? = null

        @JvmField var mSDLThread: Thread? = null

        const val COMMAND_CHANGE_TITLE = 1
        const val COMMAND_CHANGE_WINDOW_STYLE = 2
        const val COMMAND_TEXTEDIT_HIDE = 3
        const val COMMAND_SET_KEEP_SCREEN_ON = 5
        protected const val COMMAND_USER = 0x8000

        @JvmField var mFullscreenModeActive: Boolean = false

        @JvmStatic
        fun getMotionListener(): SDLGenericMotionListener_API12 {
            var listener = mMotionListener
            if (listener == null) {
                listener = SDLGenericMotionListener_API26()
                mMotionListener = listener
            }
            return listener
        }

        @JvmStatic
        fun initialize() {
            mSingleton = null
            mSurface = null
            mTextEdit = null
            mLayout = null
            mClipboardHandler = null
            mCursors = Hashtable()
            mLastCursorID = 0
            mSDLThread = null
            mIsResumedCalled = false
            mHasFocus = true
            mNextNativeState = NativeState.INIT
            mCurrentNativeState = NativeState.INIT
        }

        @JvmStatic
        fun getCurrentOrientation(): Int {
            val activity = getContext() as? Activity ?: return SDL_ORIENTATION_UNKNOWN
            return when (activity.windowManager.defaultDisplay.rotation) {
                Surface.ROTATION_0 -> SDL_ORIENTATION_PORTRAIT
                Surface.ROTATION_90 -> SDL_ORIENTATION_LANDSCAPE
                Surface.ROTATION_180 -> SDL_ORIENTATION_PORTRAIT_FLIPPED
                Surface.ROTATION_270 -> SDL_ORIENTATION_LANDSCAPE_FLIPPED
                else -> SDL_ORIENTATION_UNKNOWN
            }
        }

        @JvmStatic
        fun manualBackButton() {
            mSingleton?.pressBackButton()
        }

        @JvmStatic
        fun handleNativeState() {
            if (mNextNativeState == mCurrentNativeState) return

            if (mNextNativeState == NativeState.INIT) {
                mCurrentNativeState = mNextNativeState
                return
            }

            if (mNextNativeState == NativeState.PAUSED) {
                if (mSDLThread != null) {
                    nativePause()
                }
                mSurface?.handlePause()
                mCurrentNativeState = mNextNativeState
                return
            }

            if (mNextNativeState == NativeState.RESUMED) {
                val surface = mSurface
                if (surface != null && surface.mIsSurfaceReady && mHasFocus && mIsResumedCalled) {
                    if (mSDLThread == null) {
                        val thread = Thread(SDLMain(), "SDLThread")
                        mSDLThread = thread
                        surface.enableSensor(Sensor.TYPE_ACCELEROMETER, true)
                        thread.start()
                    } else {
                        nativeResume()
                    }
                    surface.handleResume()
                    mCurrentNativeState = mNextNativeState
                }
            }
        }

        @JvmStatic external fun nativeGetVersion(): String
        @JvmStatic external fun nativeSetupJNI(): Int
        @JvmStatic external fun nativeRunMain(library: String, function: String, arguments: Any?): Int
        @JvmStatic external fun nativeLowMemory()
        @JvmStatic external fun nativeSendQuit()
        @JvmStatic external fun nativeQuit()
        @JvmStatic external fun nativePause()
        @JvmStatic external fun nativeResume()
        @JvmStatic external fun nativeFocusChanged(hasFocus: Boolean)
        @JvmStatic external fun onNativeDropFile(filename: String)
        @JvmStatic external fun nativeSetScreenResolution(
            surfaceWidth: Int,
            surfaceHeight: Int,
            deviceWidth: Int,
            deviceHeight: Int,
            rate: Float,
        )
        @JvmStatic external fun onNativeResize()
        @JvmStatic external fun onNativeKeyDown(keycode: Int)
        @JvmStatic external fun onNativeKeyUp(keycode: Int)
        @JvmStatic external fun onNativeSoftReturnKey(): Boolean
        @JvmStatic external fun onNativeKeyboardFocusLost()
        @JvmStatic external fun onNativeMouse(button: Int, action: Int, x: Float, y: Float, relative: Boolean)
        @JvmStatic external fun onNativeTouch(
            touchDevId: Int,
            pointerFingerId: Int,
            action: Int,
            x: Float,
            y: Float,
            p: Float,
        )
        @JvmStatic external fun onNativeAccel(x: Float, y: Float, z: Float)
        @JvmStatic external fun onNativeClipboardChanged()
        @JvmStatic external fun onNativeSurfaceCreated()
        @JvmStatic external fun onNativeSurfaceChanged()
        @JvmStatic external fun onNativeSurfaceDestroyed()
        @JvmStatic external fun nativeGetHint(name: String): String?
        @JvmStatic external fun nativeGetHintBoolean(name: String, default_value: Boolean): Boolean
        @JvmStatic external fun nativeSetenv(name: String, value: String)
        @JvmStatic external fun onNativeOrientationChanged(orientation: Int)
        @JvmStatic external fun nativeAddTouch(touchId: Int, name: String)
        @JvmStatic external fun nativePermissionResult(requestCode: Int, result: Boolean)
        @JvmStatic external fun onNativeLocaleChanged()

        @JvmStatic
        fun setActivityTitle(title: String?): Boolean =
            mSingleton?.sendCommand(COMMAND_CHANGE_TITLE, title) ?: false

        @JvmStatic
        fun setWindowStyle(fullscreen: Boolean) {
            mSingleton?.sendCommand(COMMAND_CHANGE_WINDOW_STYLE, if (fullscreen) 1 else 0)
        }

        @JvmStatic
        fun setOrientation(w: Int, h: Int, resizable: Boolean, hint: String?) {
            mSingleton?.setOrientationBis(w, h, resizable, hint)
        }

        @JvmStatic
        fun minimizeWindow() {
            val singleton = mSingleton ?: return
            val startMain = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            singleton.startActivity(startMain)
        }

        @JvmStatic
        fun shouldMinimizeOnFocusLoss(): Boolean = false

        @JvmStatic
        fun isScreenKeyboardShown(): Boolean {
            if (mTextEdit == null || !mScreenKeyboardShown) return false
            val imm = SDL.getContext()?.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            return imm?.isAcceptingText ?: false
        }

        @JvmStatic
        fun supportsRelativeMouse(): Boolean {
            if (Build.VERSION.SDK_INT < 27 && isDeXMode()) return false
            return getMotionListener().supportsRelativeMouse()
        }

        @JvmStatic
        fun setRelativeMouseEnabled(enabled: Boolean): Boolean {
            if (enabled && !supportsRelativeMouse()) return false
            return getMotionListener().setRelativeMouseEnabled(enabled)
        }

        @JvmStatic
        fun sendMessage(command: Int, param: Int): Boolean =
            mSingleton?.sendCommand(command, param) ?: false

        @JvmStatic
        fun getContext(): Context? = SDL.getContext()

        @JvmStatic
        fun isAndroidTV(): Boolean {
            val ctx = getContext() ?: return false
            val uiModeManager = ctx.getSystemService(UI_MODE_SERVICE) as UiModeManager
            if (uiModeManager.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION) return true
            if (Build.MANUFACTURER == "MINIX" && Build.MODEL == "NEO-U1") return true
            if (Build.MANUFACTURER == "Amlogic" && Build.MODEL == "X96-W") return true
            return Build.MANUFACTURER == "Amlogic" && Build.MODEL.startsWith("TV")
        }

        @JvmStatic
        fun getDiagonal(): Double {
            val activity = getContext() as? Activity ?: return 0.0
            val metrics = DisplayMetrics()
            activity.windowManager.defaultDisplay.getMetrics(metrics)
            val widthInches = metrics.widthPixels / metrics.xdpi.toDouble()
            val heightInches = metrics.heightPixels / metrics.ydpi.toDouble()
            return sqrt(widthInches * widthInches + heightInches * heightInches)
        }

        @JvmStatic
        fun isTablet(): Boolean = getDiagonal() >= 7.0

        @JvmStatic
        fun isChromebook(): Boolean {
            val ctx = getContext() ?: return false
            return ctx.packageManager.hasSystemFeature("org.chromium.arc.device_management")
        }

        @JvmStatic
        fun isDeXMode(): Boolean {
            try {
                val config = getContext()?.resources?.configuration ?: return false
                val configClass = config.javaClass
                return configClass.getField("SEM_DESKTOP_MODE_ENABLED").getInt(configClass) ==
                    configClass.getField("semDesktopModeEnabled").getInt(config)
            } catch (_: Exception) {
                return false
            }
        }

        @JvmStatic
        fun getDisplayDPI(): DisplayMetrics = getContext()!!.resources.displayMetrics

        @JvmStatic
        fun getManifestEnvironmentVariables(): Boolean {
            try {
                val ctx = getContext() ?: return false
                val applicationInfo = ctx.packageManager.getApplicationInfo(
                    ctx.packageName,
                    PackageManager.GET_META_DATA,
                )
                val bundle = applicationInfo.metaData ?: return false
                val prefix = "SDL_ENV."
                for (key in bundle.keySet()) {
                    if (key.startsWith(prefix)) {
                        val name = key.substring(prefix.length)
                        val value = bundle.get(key).toString()
                        nativeSetenv(name, value)
                    }
                }
                return true
            } catch (e: Exception) {
                Log.v(TAG, "exception $e")
            }
            return false
        }

        @JvmStatic
        fun getContentView(): View? = mLayout

        @JvmStatic
        fun showTextInput(x: Int, y: Int, w: Int, h: Int): Boolean =
            mSingleton?.commandHandler?.post(ShowTextInputTask(x, y, w, h)) ?: false

        @JvmStatic
        fun isTextInputEvent(event: KeyEvent): Boolean {
            if (event.isCtrlPressed) return false
            return event.isPrintingKey || event.keyCode == KeyEvent.KEYCODE_SPACE
        }

        @JvmStatic
        fun handleKeyEvent(v: View?, keyCode: Int, event: KeyEvent, ic: InputConnection?): Boolean {
            val deviceId = event.deviceId
            var source = event.source
            if (source == InputDevice.SOURCE_UNKNOWN) {
                val device = InputDevice.getDevice(deviceId)
                if (device != null) source = device.sources
            }

            if (SDLControllerManager.isDeviceSDLJoystick(deviceId)) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    if (SDLControllerManager.onNativePadDown(deviceId, keyCode) == 0) {
                        return true
                    }
                } else if (event.action == KeyEvent.ACTION_UP) {
                    if (SDLControllerManager.onNativePadUp(deviceId, keyCode) == 0) {
                        return true
                    }
                }
            }

            if ((source and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE) {
                if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_FORWARD) {
                    if (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP) {
                        return true
                    }
                }
            }

            if (event.action == KeyEvent.ACTION_DOWN) {
                if (isTextInputEvent(event)) {
                    val ch = event.unicodeChar.toChar().toString()
                    if (ic != null) {
                        ic.commitText(ch, 1)
                    } else {
                        SDLInputConnection.nativeCommitText(ch, 1)
                    }
                }
                onNativeKeyDown(keyCode)
                return true
            } else if (event.action == KeyEvent.ACTION_UP) {
                onNativeKeyUp(keyCode)
                return true
            }

            return false
        }

        @JvmStatic
        fun getNativeSurface(): Surface? = mSurface?.getNativeSurface()

        @JvmStatic
        fun initTouch() {
            for (id in InputDevice.getDeviceIds()) {
                val device = InputDevice.getDevice(id)
                if (device != null &&
                    ((device.sources and InputDevice.SOURCE_TOUCHSCREEN) == InputDevice.SOURCE_TOUCHSCREEN ||
                        device.isVirtual)
                ) {
                    var touchDevId = device.id
                    if (touchDevId < 0) touchDevId -= 1
                    nativeAddTouch(touchDevId, device.name)
                }
            }
        }

        @JvmStatic
        fun clipboardHasText(): Boolean = mClipboardHandler?.clipboardHasText() ?: false

        @JvmStatic
        fun clipboardGetText(): String? = mClipboardHandler?.clipboardGetText()

        @JvmStatic
        fun clipboardSetText(string: String?) {
            if (string != null) {
                mClipboardHandler?.clipboardSetText(string)
            }
        }

        @JvmStatic
        fun createCustomCursor(colors: IntArray?, width: Int, height: Int, hotSpotX: Int, hotSpotY: Int): Int {
            if (colors == null) return 0
            val bitmap = Bitmap.createBitmap(colors, width, height, Bitmap.Config.ARGB_8888)
            ++mLastCursorID
            return try {
                mCursors?.put(mLastCursorID, PointerIcon.create(bitmap, hotSpotX.toFloat(), hotSpotY.toFloat()))
                mLastCursorID
            } catch (_: Exception) {
                0
            }
        }

        @JvmStatic
        fun destroyCustomCursor(cursorID: Int) {
            try {
                mCursors?.remove(cursorID)
            } catch (_: Exception) {
            }
        }

        @JvmStatic
        fun setCustomCursor(cursorID: Int): Boolean =
            try {
                mSurface?.pointerIcon = mCursors?.get(cursorID)
                true
            } catch (_: Exception) {
                false
            }

        @JvmStatic
        fun setSystemCursor(cursorID: Int): Boolean {
            val cursorType = when (cursorID) {
                SDL_SYSTEM_CURSOR_ARROW -> 1000
                SDL_SYSTEM_CURSOR_IBEAM -> 1008
                SDL_SYSTEM_CURSOR_WAIT -> 1004
                SDL_SYSTEM_CURSOR_CROSSHAIR -> 1007
                SDL_SYSTEM_CURSOR_WAITARROW -> 1004
                SDL_SYSTEM_CURSOR_SIZENWSE -> 1017
                SDL_SYSTEM_CURSOR_SIZENESW -> 1016
                SDL_SYSTEM_CURSOR_SIZEWE -> 1014
                SDL_SYSTEM_CURSOR_SIZENS -> 1015
                SDL_SYSTEM_CURSOR_SIZEALL -> 1020
                SDL_SYSTEM_CURSOR_NO -> 1012
                SDL_SYSTEM_CURSOR_HAND -> 1002
                else -> 0
            }
            return try {
                mSurface?.pointerIcon = PointerIcon.getSystemIcon(SDL.getContext()!!, cursorType)
                true
            } catch (_: Exception) {
                false
            }
        }

        @JvmStatic
        fun requestPermission(permission: String?, requestCode: Int) {
            val activity = getContext() as? Activity ?: return
            if (permission == null) {
                nativePermissionResult(requestCode, false)
                return
            }
            if (activity.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
                activity.requestPermissions(arrayOf(permission), requestCode)
            } else {
                nativePermissionResult(requestCode, true)
            }
        }

        @JvmStatic
        fun openURL(url: String?): Int {
            if (url == null) return -1
            return try {
                val i = Intent(Intent.ACTION_VIEW).apply {
                    data = Uri.parse(url)
                    addFlags(
                        Intent.FLAG_ACTIVITY_NO_HISTORY or
                            Intent.FLAG_ACTIVITY_MULTIPLE_TASK or
                            Intent.FLAG_ACTIVITY_NEW_DOCUMENT
                    )
                }
                mSingleton!!.startActivity(i)
                0
            } catch (_: Exception) {
                -1
            }
        }

        @JvmStatic
        fun showToast(message: String?, duration: Int, gravity: Int, xOffset: Int, yOffset: Int): Int {
            val singleton = mSingleton ?: return -1
            return try {
                singleton.runOnUiThread {
                    try {
                        val toast = Toast.makeText(singleton, message ?: "", duration)
                        if (gravity >= 0) {
                            toast.setGravity(gravity, xOffset, yOffset)
                        }
                        toast.show()
                    } catch (ex: Exception) {
                        Log.e(TAG, ex.message ?: "")
                    }
                }
                0
            } catch (_: Exception) {
                -1
            }
        }
    }
}

internal class SDLMain : Runnable {
    override fun run() {
        val singleton = SDLActivity.mSingleton ?: return
        val library = singleton.getMainSharedObject()
        val function = singleton.getMainFunction()
        val arguments = singleton.getArguments()

        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY)
        } catch (e: Exception) {
            Log.v("SDL", "modify thread properties failed $e")
        }

        Log.v("SDL", "Running main function $function from library $library")
        SDLActivity.nativeRunMain(library, function, arguments)
        Log.v("SDL", "Finished main function")

        val current = SDLActivity.mSingleton
        if (current != null && !current.isFinishing) {
            SDLActivity.mSDLThread = null
            current.finish()
        }
    }
}

internal class DummyEdit(context: Context) : View(context), View.OnKeyListener {
    private var ic: InputConnection? = null

    init {
        isFocusableInTouchMode = true
        isFocusable = true
        setOnKeyListener(this)
    }

    override fun onCheckIsTextEditor(): Boolean = true

    override fun onKey(v: View, keyCode: Int, event: KeyEvent): Boolean =
        SDLActivity.handleKeyEvent(v, keyCode, event, ic)

    override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_UP && keyCode == KeyEvent.KEYCODE_BACK) {
            if (SDLActivity.mTextEdit != null && SDLActivity.mTextEdit?.visibility == VISIBLE) {
                SDLActivity.onNativeKeyboardFocusLost()
            }
        }
        return super.onKeyPreIme(keyCode, event)
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        val conn = SDLInputConnection(this, true)
        ic = conn
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        return conn
    }
}

internal open class SDLInputConnection(targetView: View, fullEditor: Boolean) :
    BaseInputConnection(targetView, fullEditor) {

    protected var mEditText: EditText = EditText(SDL.getContext())
    protected var mCommittedText: String = ""

    override fun getEditable(): Editable = mEditText.editableText

    override fun sendKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_ENTER) {
            if (SDLActivity.onNativeSoftReturnKey()) {
                return true
            }
        }
        return super.sendKeyEvent(event)
    }

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
        if (!super.commitText(text, newCursorPosition)) return false
        updateText()
        return true
    }

    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
        if (!super.setComposingText(text, newCursorPosition)) return false
        updateText()
        return true
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        if (Build.VERSION.SDK_INT <= 29) {
            if (beforeLength > 0 && afterLength == 0) {
                repeat(beforeLength) {
                    nativeGenerateScancodeForUnichar('\b')
                }
                return true
            }
        }
        if (!super.deleteSurroundingText(beforeLength, afterLength)) return false
        updateText()
        return true
    }

    protected open fun updateText() {
        val content = editable ?: return
        val text = content.toString()
        val compareLength = min(text.length, mCommittedText.length)
        var matchLength = 0

        while (matchLength < compareLength) {
            val codePoint = mCommittedText.codePointAt(matchLength)
            if (codePoint != text.codePointAt(matchLength)) break
            matchLength += Character.charCount(codePoint)
        }

        var offset = matchLength
        while (offset < mCommittedText.length) {
            val codePoint = mCommittedText.codePointAt(offset)
            nativeGenerateScancodeForUnichar('\b')
            offset += Character.charCount(codePoint)
        }

        if (matchLength < text.length) {
            val pendingText = text.subSequence(matchLength, text.length).toString()
            offset = 0
            while (offset < pendingText.length) {
                val codePoint = pendingText.codePointAt(offset)
                if (codePoint == '\n'.code) {
                    if (SDLActivity.onNativeSoftReturnKey()) return
                }
                if (codePoint < 128) {
                    nativeGenerateScancodeForUnichar(codePoint.toChar())
                }
                offset += Character.charCount(codePoint)
            }
            nativeCommitText(pendingText, 0)
        }
        mCommittedText = text
    }

    companion object {
        @JvmStatic external fun nativeCommitText(text: String, newCursorPosition: Int)
        @JvmStatic external fun nativeGenerateScancodeForUnichar(c: Char)
    }
}

internal class SDLClipboardHandler : ClipboardManager.OnPrimaryClipChangedListener {
    private val mClipMgr: ClipboardManager =
        SDL.getContext()!!.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    init {
        mClipMgr.addPrimaryClipChangedListener(this)
    }

    fun clipboardHasText(): Boolean = mClipMgr.hasPrimaryClip()

    fun clipboardGetText(): String? {
        val clip = mClipMgr.primaryClip ?: return null
        val item = clip.getItemAt(0) ?: return null
        return item.text?.toString()
    }

    fun clipboardSetText(string: String) {
        mClipMgr.removePrimaryClipChangedListener(this)
        mClipMgr.setPrimaryClip(ClipData.newPlainText(null, string))
        mClipMgr.addPrimaryClipChangedListener(this)
    }

    override fun onPrimaryClipChanged() {
        SDLActivity.onNativeClipboardChanged()
    }
}
