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
 * Isolated SDL2 host Activity for Touhou 17: Wily Beast and Weakest Creature (`:th17`).
 */
class Th17GameActivity : SDLActivity() {
    private var touchBoard: Th17TouchBoard? = null
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        val focused = focusChange == AudioManager.AUDIOFOCUS_GAIN ||
            focusChange == AudioManager.AUDIOFOCUS_GAIN_TRANSIENT ||
            focusChange == AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        try {
            nativeSetAudioFocus(focused)
        } catch (_: UnsatisfiedLinkError) {
        }
    }

    override fun getLibraries(): Array<String> = arrayOf("SDL2", "SDL2_ttf", "th17")

    override fun getMainSharedObject(): String =
        "${getContext()!!.applicationInfo.nativeLibraryDir}/libth17.so"

    override fun onCreate(state: Bundle?) {
        val dataDir = File(filesDir, Th17LaunchConfig.DATA_RELATIVE_DIR)
        val saveDir = File(filesDir, Th17LaunchConfig.SAVE_RELATIVE_DIR)

        FontStore.installInto("th17", filesDir)
        BundledFont.installInto("th17", BundledFont.TH17_NAME, assets, filesDir)
        if (!saveDir.isDirectory) {
            saveDir.mkdirs()
        }

        try {
            System.loadLibrary("SDL2")
            System.loadLibrary("SDL2_ttf")
            System.loadLibrary("th17")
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
        applyImmersiveFullscreen()

        audioManager = getSystemService(AUDIO_SERVICE) as? AudioManager
        requestAudioFocus()
        attachTouchBoard()
    }

    override fun onResume() {
        super.onResume()
        applyImmersiveFullscreen()
        requestAudioFocus()
    }

    override fun onPause() {
        touchBoard?.releaseAll()
        abandonAudioFocus()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersiveFullscreen()
        } else {
            touchBoard?.releaseAll()
        }
    }

    override fun onDestroy() {
        abandonAudioFocus()
        super.onDestroy()
    }

    private fun attachTouchBoard() {
        val root = mLayout ?: return
        val board = Th17TouchBoard(this, readHandedness())
        board.id = View.generateViewId()
        touchBoard = board
        root.addView(
            board,
            RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
    }

    private fun readHandedness(): TouchBoard.Handedness {
        val stored = getSharedPreferences(TouchPreferences.FILE, MODE_PRIVATE)
            .getString(TouchPreferences.HANDEDNESS, null)
        return if (TouchPreferences.isLeftHanded(stored)) {
            TouchBoard.Handedness.LEFT
        } else {
            TouchBoard.Handedness.RIGHT
        }
    }

    private fun requestAudioFocus() {
        val am = audioManager ?: return
        if (audioFocusRequest == null) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            audioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener(audioFocusListener)
                .build()
        }
        val result = am.requestAudioFocus(audioFocusRequest!!)
        try {
            nativeSetAudioFocus(result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        } catch (_: UnsatisfiedLinkError) {
        }
    }

    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
        try {
            nativeSetAudioFocus(false)
        } catch (_: UnsatisfiedLinkError) {
        }
    }

    @Suppress("DEPRECATION")
    private fun applyImmersiveFullscreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val controller = window.insetsController
            if (controller != null) {
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
    }

    companion object {
        @JvmStatic
        fun setNativeTouchVector(x: Float, y: Float) {
            nativeSetTouchVector(x, y)
        }

        @JvmStatic
        fun isInPauseMenu(): Boolean = nativeIsInPauseMenu()

        @JvmStatic
        fun isInGameplay(): Boolean = nativeIsInGameplay()

        @JvmStatic private external fun nativeSetPaths(dataDir: String, saveDir: String)
        @JvmStatic private external fun nativeSetAudioFocus(focused: Boolean)
        @JvmStatic private external fun nativeSetTouchVector(x: Float, y: Float)
        @JvmStatic private external fun nativeIsInPauseMenu(): Boolean
        @JvmStatic private external fun nativeIsInGameplay(): Boolean
    }
}
