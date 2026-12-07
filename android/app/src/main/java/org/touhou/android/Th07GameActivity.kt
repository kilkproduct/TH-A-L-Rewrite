package org.touhou.android

import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.RelativeLayout
import org.libsdl.app.SDLActivity

/** SDL3 activity delegates the render/event loop to native code and brokers Android audio focus. */
class Th07GameActivity : SDLActivity() {
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var hasAudioFocus: Boolean = false

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { change ->
        val focused = change == AudioManager.AUDIOFOCUS_GAIN
        hasAudioFocus = focused
        setNativeAudioFocus(focused)
    }

    override fun onCreate(state: Bundle?) {
        FontStore.installInto("th07", filesDir)
        BundledFont.installInto("th07", BundledFont.TH07_NAME, assets, filesDir)
        super.onCreate(state)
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

    private fun goFullscreen() {
        try {
            setWindowStyle(true)
        } catch (_: RuntimeException) {
        }
    }

    private fun attachTouchBoard() {
        val root = mLayout ?: return
        val board = Th07TouchBoard(this, handedness())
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
        val am = audioManager
        val req = audioFocusRequest
        if (am != null && req != null) {
            hasAudioFocus = am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            setNativeAudioFocus(hasAudioFocus)
        }
    }

    override fun onPause() {
        val root = mLayout
        if (root != null) {
            for (i in 0 until root.childCount) {
                (root.getChildAt(i) as? TouchBoardView)?.releaseAll()
            }
        }
        hasAudioFocus = false
        setNativeAudioFocus(false)
        val am = audioManager
        val req = audioFocusRequest
        if (am != null && req != null) am.abandonAudioFocusRequest(req)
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
        reportLaunchFailure()
    }

    private fun reportLaunchFailure() {
        val failure = try {
            nativeLastLaunchFailure()
        } catch (_: UnsatisfiedLinkError) {
            return
        } catch (_: NoClassDefFoundError) {
            return
        }
        if (failure.isNullOrEmpty()) return

        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_LAUNCH_FAILURE_TITLE, "TH07")
            .putExtra(
                MainActivity.EXTRA_LAUNCH_FAILURE_REASON,
                "The engine could not start. It reported: $failure",
            )
        startActivity(intent)
    }

    companion object {
        private var nativeInputAvailable: Boolean = true
        private var nativeAudioAvailable: Boolean = true

        @JvmStatic
        fun setNativeTouchVector(x: Float, y: Float) {
            if (!nativeInputAvailable) return
            try {
                nativeSetTouchVector(x, y)
            } catch (_: UnsatisfiedLinkError) {
                nativeInputAvailable = false
            } catch (_: NoClassDefFoundError) {
                nativeInputAvailable = false
            }
        }

        @JvmStatic
        fun isInPauseMenu(): Boolean {
            if (!nativeInputAvailable) return false
            return try {
                nativeIsInPauseMenu()
            } catch (_: UnsatisfiedLinkError) {
                nativeInputAvailable = false
                false
            } catch (_: NoClassDefFoundError) {
                nativeInputAvailable = false
                false
            }
        }

        private fun setNativeAudioFocus(focused: Boolean) {
            if (!nativeAudioAvailable) return
            try {
                nativeSetAudioFocus(focused)
            } catch (_: UnsatisfiedLinkError) {
                nativeAudioAvailable = false
            } catch (_: NoClassDefFoundError) {
                nativeAudioAvailable = false
            }
        }

        @JvmStatic private external fun nativeLastLaunchFailure(): String?
        @JvmStatic private external fun nativeSetTouchVector(x: Float, y: Float)
        @JvmStatic private external fun nativeIsInPauseMenu(): Boolean
        @JvmStatic private external fun nativeSetAudioFocus(focused: Boolean)
    }
}
