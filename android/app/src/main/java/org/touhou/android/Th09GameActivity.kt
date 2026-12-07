package org.touhou.android

import android.app.AlertDialog
import android.content.pm.ActivityInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File
import org.libsdl.app.SDLActivity

/**
 * Isolated SDL3 host Activity for Touhou 9: Phantasmagoria of Flower View (`:th09`).
 */
class Th09GameActivity : SDLActivity() {
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var hasAudioFocus: Boolean = false
    private var netplayClient: Th09NetplayClient? = null

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { change ->
        val focused = change == AudioManager.AUDIOFOCUS_GAIN
        hasAudioFocus = focused
        setNativeAudioFocus(focused)
    }

    override fun getLibraries(): Array<String> = arrayOf("SDL3", "SDL3_ttf", "th09")

    override fun getMainSharedObject(): String =
        "${getContext()!!.applicationInfo.nativeLibraryDir}/libth09.so"

    override fun onCreate(state: Bundle?) {
        val dataDir = File(filesDir, Th09LaunchConfig.DATA_RELATIVE_DIR)
        val saveDir = File(filesDir, Th09LaunchConfig.SAVE_RELATIVE_DIR)
        FontStore.installInto("th09", filesDir)
        BundledFont.installInto("th09", BundledFont.TH09_NAME, assets, filesDir)
        Th09Cp932Table.ensureGenerated(dataDir)
        if (!saveDir.isDirectory) {
            saveDir.mkdirs()
        }

        try {
            System.loadLibrary("SDL3")
            System.loadLibrary("SDL3_ttf")
            System.loadLibrary("th09")
            nativeSetPaths(dataDir.absolutePath, saveDir.absolutePath)
        } catch (_: UnsatisfiedLinkError) {
        }

        netplayClient = Th09NetplayClient(object : Th09NetplayClient.Listener {
            override fun onStatus(status: String) {
                runOnUiThread {
                    Toast.makeText(this@Th09GameActivity, status, Toast.LENGTH_LONG).show()
                }
            }

            override fun onRoomAssigned(code: String, side: Int) {
                runOnUiThread {
                    val role = if (side == 0) "1P Left" else "2P Right"
                    AlertDialog.Builder(this@Th09GameActivity)
                        .setTitle("TH09 Netplay Room Ready")
                        .setMessage(
                            "Room code: $code\nRole: $role" +
                                "\n\nShare this 12-character code with your opponent on the same relay server."
                        )
                        .setPositiveButton("Wait for Opponent", null)
                        .setNegativeButton("Cancel Room") { _, _ ->
                            netplayClient?.disconnect(true)
                            setNativePausedForNetplay(false)
                        }
                        .show()
                }
            }

            override fun onPrepare(seed: Int, side: Int, unlocked: Int, difficulty: Int, focus: Int) {
                try {
                    nativeNetworkBegin(seed, side, unlocked, difficulty, focus)
                } catch (_: UnsatisfiedLinkError) {
                }
            }

            override fun onStart(side: Int) {
                setNativePausedForNetplay(false)
            }

            override fun onRemoteInput(frame: Int, keys: Int, moving: Int, x: Float, y: Float) {
                try {
                    nativeNetworkReceive(frame, keys, moving, x, y)
                } catch (_: UnsatisfiedLinkError) {
                }
            }

            override fun onClosed() {
                try {
                    nativeNetworkEnd()
                } catch (_: UnsatisfiedLinkError) {
                }
                setNativePausedForNetplay(false)
            }
        })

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
        val board = Th09TouchBoard(this, handedness())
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
        netplayClient?.shutdown()
        netplayClient = null
        val am = audioManager
        val req = audioFocusRequest
        if (hasAudioFocus && am != null && req != null) {
            am.abandonAudioFocusRequest(req)
        }
        hasAudioFocus = false
        super.onDestroy()
    }

    @Suppress("unused")
    fun onNativeNetworkRequest() {
        runOnUiThread { showNetplayDialog() }
    }

    @Suppress("unused")
    fun onNativeNetworkSend(frame: Int, keys: Int, moving: Int, x: Float, y: Float) {
        netplayClient?.sendInput(frame, keys, moving, x, y)
    }

    @Suppress("unused")
    fun onNativeNetworkResult() {
        netplayClient?.sendResult()
    }

    @Suppress("unused")
    fun onNativeNetworkHash(frame: Int, hashUnsigned: Long) {
        netplayClient?.sendHash(frame, hashUnsigned)
    }

    private fun showNetplayDialog() {
        val prefs = getSharedPreferences(Th09LaunchConfig.NETPLAY_PREFS_FILE, MODE_PRIVATE)
        val savedUrl = prefs.getString(Th09LaunchConfig.KEY_RELAY_URL, "") ?: ""
        val savedBuild = prefs.getString(
            Th09LaunchConfig.KEY_BUILD_ID,
            Th09LaunchConfig.DEFAULT_BUILD_ID,
        ) ?: Th09LaunchConfig.DEFAULT_BUILD_ID

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (18 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad / 2)
        }

        val hint = TextView(this).apply {
            text = "Connect to a Ritosa2333/th09 /netplay WebSocket relay server. Leave Room Code empty to create a new room."
        }
        container.addView(hint)

        val urlInput = EditText(this).apply {
            setHint("Relay URL (e.g. wss://example.com/netplay)")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(savedUrl)
        }
        container.addView(urlInput)

        val codeInput = EditText(this).apply {
            setHint("Room code to join (12 hex chars, optional)")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
        }
        container.addView(codeInput)

        setNativePausedForNetplay(true)
        AlertDialog.Builder(this)
            .setTitle("TH09 Online Versus (Relay Netplay)")
            .setView(container)
            .setPositiveButton("Connect") { _, _ ->
                val relayUrl = urlInput.text.toString().trim()
                val code = codeInput.text.toString().trim()
                prefs.edit().putString(Th09LaunchConfig.KEY_RELAY_URL, relayUrl).apply()
                val info = safeNetworkInfo()
                netplayClient?.connect(relayUrl, code, savedBuild, info[0], info[1], info[2])
            }
            .setNegativeButton("Cancel") { _, _ -> setNativePausedForNetplay(false) }
            .setOnCancelListener { setNativePausedForNetplay(false) }
            .show()
    }

    private fun safeNetworkInfo(): IntArray {
        try {
            val info = nativeNetworkInfo()
            if (info != null && info.size >= 6) return info
        } catch (_: UnsatisfiedLinkError) {
        }
        return intArrayOf(31, 1, 0, 0, 0, 0)
    }

    private external fun nativeSetPaths(dataDir: String, saveDir: String)

    companion object {
        private var nativeAvailable: Boolean = true

        @JvmStatic
        fun setNativeTouchVector(x: Float, y: Float) {
            if (!nativeAvailable) return
            try {
                nativeSetTouchVector(x, y)
            } catch (_: UnsatisfiedLinkError) {
                nativeAvailable = false
            } catch (_: NoClassDefFoundError) {
                nativeAvailable = false
            }
        }

        @JvmStatic
        fun isInPauseMenu(): Boolean {
            if (!nativeAvailable) return false
            return try {
                nativeIsInPauseMenu()
            } catch (_: UnsatisfiedLinkError) {
                nativeAvailable = false
                false
            } catch (_: NoClassDefFoundError) {
                nativeAvailable = false
                false
            }
        }

        @JvmStatic
        fun isInGameplay(): Boolean {
            if (!nativeAvailable) return false
            return try {
                nativeIsInGameplay()
            } catch (_: UnsatisfiedLinkError) {
                nativeAvailable = false
                false
            } catch (_: NoClassDefFoundError) {
                nativeAvailable = false
                false
            }
        }

        private fun setNativeAudioFocus(focused: Boolean) {
            if (!nativeAvailable) return
            try {
                nativeSetAudioFocus(focused)
            } catch (_: UnsatisfiedLinkError) {
                nativeAvailable = false
            } catch (_: NoClassDefFoundError) {
                nativeAvailable = false
            }
        }

        private fun setNativePausedForNetplay(paused: Boolean) {
            if (!nativeAvailable) return
            try {
                nativeSetPausedForNetplay(paused)
            } catch (_: UnsatisfiedLinkError) {
                nativeAvailable = false
            } catch (_: NoClassDefFoundError) {
                nativeAvailable = false
            }
        }

        @JvmStatic private external fun nativeSetAudioFocus(focused: Boolean)
        @JvmStatic private external fun nativeSetTouchVector(x: Float, y: Float)
        @JvmStatic private external fun nativeIsInPauseMenu(): Boolean
        @JvmStatic private external fun nativeIsInGameplay(): Boolean
        @JvmStatic private external fun nativeSetPausedForNetplay(paused: Boolean)
        @JvmStatic private external fun nativeNetworkBegin(seed: Int, side: Int, unlocked: Int, difficulty: Int, focus: Int)
        @JvmStatic private external fun nativeNetworkReceive(frame: Int, keys: Int, moving: Int, x: Float, y: Float)
        @JvmStatic private external fun nativeNetworkEnd()
        @JvmStatic private external fun nativeNetworkInfo(): IntArray?
    }
}
