package org.touhou.android

import android.content.pm.ActivityInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.RelativeLayout
import java.io.File
import org.libsdl.app.sdl2.SDLActivity

/**
 * Isolated SDL2 host Activity for Touhou 12: Undefined Fantastic Object (`:th12`).
 */
class Th12GameActivity : SDLActivity() {
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var hasAudioFocus: Boolean = false

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { change ->
        val focused = change == AudioManager.AUDIOFOCUS_GAIN
        hasAudioFocus = focused
        setNativeAudioFocus(focused)
    }

    override fun getLibraries(): Array<String> = arrayOf("SDL2", "th12")

    override fun getMainSharedObject(): String =
        "${getContext()!!.applicationInfo.nativeLibraryDir}/libth12.so"

    override fun onCreate(state: Bundle?) {
        val dataDir = File(filesDir, Th12LaunchConfig.DATA_RELATIVE_DIR)
        val saveDir = File(filesDir, Th12LaunchConfig.SAVE_RELATIVE_DIR)

        FontStore.installInto("th12", filesDir)
        BundledFont.installInto("th12", BundledFont.TH12_NAME, assets, filesDir)
        if (!saveDir.isDirectory) {
            saveDir.mkdirs()
        }

        try {
            System.loadLibrary("SDL2")
            System.loadLibrary("th12")
            nativeSetPaths(dataDir.absolutePath, saveDir.absolutePath)
        } catch (_: UnsatisfiedLinkError) {
        }

        super.onCreate(state)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val w = window
        if (w != null) {
            w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val lp = w.attributes
                lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                w.attributes = lp
            }
        }
        goFullscreen()
        attachTouchBoard()

        audioManager = getSystemService(AUDIO_SERVICE) as? AudioManager
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        audioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(audioFocusListener)
            .build()
    }

    override fun setOrientationBis(w: Int, h: Int, resizable: Boolean, hint: String?) {
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    @Suppress("DEPRECATION")
    private fun goFullscreen() {
        try {
            setWindowStyle(true)
        } catch (_: RuntimeException) {
        }
        val w = window ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            w.setDecorFitsSystemWindows(false)
            val controller = w.insetsController
            if (controller != null) {
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            w.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_FULLSCREEN
        }
    }

    private fun attachTouchBoard() {
        val root = mLayout ?: return
        val board = Th12TouchBoard(this, handedness())
        board.id = View.generateViewId()
        root.addView(
            board,
            RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
    }

    private fun handedness(): TouchBoard.Handedness {
        val stored = getSharedPreferences(TouchPreferences.FILE, MODE_PRIVATE)
            .getString(TouchPreferences.HANDEDNESS, null)
        return if (TouchPreferences.isLeftHanded(stored)) {
            TouchBoard.Handedness.LEFT
        } else {
            TouchBoard.Handedness.RIGHT
        }
    }

    override fun onResume() {
        super.onResume()
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        goFullscreen()
        val am = audioManager
        val req = audioFocusRequest
        if (am != null && req != null) {
            hasAudioFocus = am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            setNativeAudioFocus(hasAudioFocus)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            goFullscreen()
        }
    }

    override fun onPause() {
        val root = mLayout
        if (root != null) {
            for (i in 0 until root.childCount) {
                (root.getChildAt(i) as? TouchBoardView)?.releaseAll()
            }
        }
        setNativeTouchVector(0f, 0f)
        hasAudioFocus = false
        setNativeAudioFocus(false)
        val am = audioManager
        val req = audioFocusRequest
        if (am != null && req != null) {
            am.abandonAudioFocusRequest(req)
        }
        super.onPause()
    }

    override fun onDestroy() {
        val am = audioManager
        val req = audioFocusRequest
        if (hasAudioFocus && am != null && req != null) {
            am.abandonAudioFocusRequest(req)
        }
        hasAudioFocus = false
        super.onDestroy()
    }

    companion object {
        @JvmStatic
        fun setNativeAudioFocus(focused: Boolean) {
            try {
                nativeSetAudioFocus(focused)
            } catch (_: UnsatisfiedLinkError) {
            }
        }

        @JvmStatic
        fun setNativeTouchVector(x: Float, y: Float) {
            try {
                nativeSetTouchVector(x, y)
            } catch (_: UnsatisfiedLinkError) {
            }
        }

        @JvmStatic
        fun isInPauseMenu(): Boolean =
            try {
                nativeIsInPauseMenu()
            } catch (_: UnsatisfiedLinkError) {
                false
            }

        @JvmStatic
        fun isInGameplay(): Boolean =
            try {
                nativeIsInGameplay()
            } catch (_: UnsatisfiedLinkError) {
                false
            }

        @JvmStatic private external fun nativeSetPaths(dataDir: String, saveDir: String)
        @JvmStatic private external fun nativeSetAudioFocus(focused: Boolean)
        @JvmStatic private external fun nativeSetTouchVector(x: Float, y: Float)
        @JvmStatic private external fun nativeIsInPauseMenu(): Boolean
        @JvmStatic private external fun nativeIsInGameplay(): Boolean
    }
}
