package org.libsdl.app

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Process
import android.util.Log

object SDLAudioManager {
    private const val TAG = "SDLAudio"

    @JvmField
    var mContext: Context? = null

    private var mAudioDeviceCallback: AudioDeviceCallback? = null

    @JvmStatic
    fun initialize() {
        mAudioDeviceCallback = null
        if (Build.VERSION.SDK_INT >= 24) {
            mAudioDeviceCallback = object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<AudioDeviceInfo>) {
                    for (deviceInfo in addedDevices) {
                        nativeAddAudioDevice(
                            deviceInfo.isSink,
                            deviceInfo.productName.toString(),
                            deviceInfo.id,
                        )
                    }
                }

                override fun onAudioDevicesRemoved(removedDevices: Array<AudioDeviceInfo>) {
                    for (deviceInfo in removedDevices) {
                        nativeRemoveAudioDevice(deviceInfo.isSink, deviceInfo.id)
                    }
                }
            }
        }
    }

    @JvmStatic
    fun setContext(context: Context?) {
        mContext = context
    }

    @JvmStatic
    fun release(@Suppress("UNUSED_PARAMETER") context: Context?) {
        // no-op atm
    }

    @JvmStatic
    @Suppress("unused")
    private fun getInputAudioDeviceInfo(deviceId: Int): AudioDeviceInfo? {
        if (Build.VERSION.SDK_INT >= 24) {
            val audioManager = mContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
            for (deviceInfo in audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
                if (deviceInfo.id == deviceId) {
                    return deviceInfo
                }
            }
        }
        return null
    }

    @JvmStatic
    @Suppress("unused")
    private fun getPlaybackAudioDeviceInfo(deviceId: Int): AudioDeviceInfo? {
        if (Build.VERSION.SDK_INT >= 24) {
            val audioManager = mContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
            for (deviceInfo in audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                if (deviceInfo.id == deviceId) {
                    return deviceInfo
                }
            }
        }
        return null
    }

    @JvmStatic
    fun registerAudioDeviceCallback() {
        if (Build.VERSION.SDK_INT >= 24) {
            val audioManager = mContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            for (dev in audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                if (dev.type == AudioDeviceInfo.TYPE_TELEPHONY) {
                    continue
                }
                nativeAddAudioDevice(dev.isSink, dev.productName.toString(), dev.id)
            }
            for (dev in audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
                nativeAddAudioDevice(dev.isSink, dev.productName.toString(), dev.id)
            }
            mAudioDeviceCallback?.let { audioManager.registerAudioDeviceCallback(it, null) }
        }
    }

    @JvmStatic
    fun unregisterAudioDeviceCallback() {
        if (Build.VERSION.SDK_INT >= 24) {
            val audioManager = mContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            mAudioDeviceCallback?.let { audioManager.unregisterAudioDeviceCallback(it) }
        }
    }

    /** This method is called by SDL using JNI. */
    @JvmStatic
    fun audioSetThreadPriority(recording: Boolean, deviceId: Int) {
        try {
            if (recording) {
                Thread.currentThread().name = "SDLAudioC$deviceId"
            } else {
                Thread.currentThread().name = "SDLAudioP$deviceId"
            }
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        } catch (e: Exception) {
            Log.v(TAG, "modify thread properties failed $e")
        }
    }

    @JvmStatic
    external fun nativeSetupJNI()

    @JvmStatic
    external fun nativeRemoveAudioDevice(recording: Boolean, deviceId: Int)

    @JvmStatic
    external fun nativeAddAudioDevice(recording: Boolean, name: String, deviceId: Int)
}
