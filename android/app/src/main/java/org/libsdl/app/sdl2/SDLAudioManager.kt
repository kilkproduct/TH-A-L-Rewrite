package org.libsdl.app.sdl2

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.Process
import android.util.Log

@SuppressLint("MissingPermission")
object SDLAudioManager {
    private const val TAG = "SDLAudio"

    @JvmField
    var mAudioTrack: AudioTrack? = null

    @JvmField
    var mAudioRecord: AudioRecord? = null

    @JvmField
    var mContext: Context? = null

    private val NO_DEVICES = IntArray(0)

    private var mAudioDeviceCallback: AudioDeviceCallback? = null

    @JvmStatic
    fun initialize() {
        mAudioTrack = null
        mAudioRecord = null
        mAudioDeviceCallback = null

        if (Build.VERSION.SDK_INT >= 24) {
            mAudioDeviceCallback = object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<AudioDeviceInfo>) {
                    for (deviceInfo in addedDevices) {
                        addAudioDevice(deviceInfo.isSink, deviceInfo.id)
                    }
                }

                override fun onAudioDevicesRemoved(removedDevices: Array<AudioDeviceInfo>) {
                    for (deviceInfo in removedDevices) {
                        removeAudioDevice(deviceInfo.isSink, deviceInfo.id)
                    }
                }
            }
        }
    }

    @JvmStatic
    fun setContext(context: Context?) {
        mContext = context
        if (context != null) {
            registerAudioDeviceCallback()
        }
    }

    @JvmStatic
    fun release(context: Context?) {
        if (context != null) {
            unregisterAudioDeviceCallback(context)
        }
    }

    @JvmStatic
    fun getAudioFormatString(audioFormat: Int): String = when (audioFormat) {
        AudioFormat.ENCODING_PCM_8BIT -> "8-bit"
        AudioFormat.ENCODING_PCM_16BIT -> "16-bit"
        AudioFormat.ENCODING_PCM_FLOAT -> "float"
        else -> audioFormat.toString()
    }

    @JvmStatic
    fun open(
        isCapture: Boolean,
        sampleRate: Int,
        requestedAudioFormat: Int,
        requestedDesiredChannels: Int,
        requestedDesiredFrames: Int,
        deviceId: Int,
    ): IntArray? {
        var audioFormat = requestedAudioFormat
        var desiredChannels = requestedDesiredChannels
        var desiredFrames = requestedDesiredFrames

        Log.v(
            TAG,
            "Opening ${if (isCapture) "capture" else "playback"}, requested $desiredFrames frames of $desiredChannels channel ${getAudioFormatString(audioFormat)} audio at $sampleRate Hz",
        )

        val sampleSize: Int = when (audioFormat) {
            AudioFormat.ENCODING_PCM_8BIT -> 1
            AudioFormat.ENCODING_PCM_16BIT -> 2
            AudioFormat.ENCODING_PCM_FLOAT -> 4
            else -> {
                Log.v(TAG, "Requested format $audioFormat, getting ENCODING_PCM_16BIT")
                audioFormat = AudioFormat.ENCODING_PCM_16BIT
                2
            }
        }

        val channelConfig: Int = if (isCapture) {
            when (desiredChannels) {
                1 -> AudioFormat.CHANNEL_IN_MONO
                2 -> AudioFormat.CHANNEL_IN_STEREO
                else -> {
                    Log.v(TAG, "Requested $desiredChannels channels, getting stereo")
                    desiredChannels = 2
                    AudioFormat.CHANNEL_IN_STEREO
                }
            }
        } else {
            when (desiredChannels) {
                1 -> AudioFormat.CHANNEL_OUT_MONO
                2 -> AudioFormat.CHANNEL_OUT_STEREO
                3 -> AudioFormat.CHANNEL_OUT_STEREO or AudioFormat.CHANNEL_OUT_FRONT_CENTER
                4 -> AudioFormat.CHANNEL_OUT_QUAD
                5 -> AudioFormat.CHANNEL_OUT_QUAD or AudioFormat.CHANNEL_OUT_FRONT_CENTER
                6 -> AudioFormat.CHANNEL_OUT_5POINT1
                7 -> AudioFormat.CHANNEL_OUT_5POINT1 or AudioFormat.CHANNEL_OUT_BACK_CENTER
                8 -> AudioFormat.CHANNEL_OUT_7POINT1_SURROUND
                else -> {
                    Log.v(TAG, "Requested $desiredChannels channels, getting stereo")
                    desiredChannels = 2
                    AudioFormat.CHANNEL_OUT_STEREO
                }
            }
        }

        val frameSize = sampleSize * desiredChannels
        val minBufferSize = if (isCapture) {
            AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat)
        } else {
            AudioTrack.getMinBufferSize(sampleRate, channelConfig, audioFormat)
        }
        desiredFrames = maxOf(desiredFrames, (minBufferSize + frameSize - 1) / frameSize)

        val results = IntArray(4)
        if (isCapture) {
            if (mAudioRecord == null) {
                val rec = AudioRecord(
                    MediaRecorder.AudioSource.DEFAULT,
                    sampleRate,
                    channelConfig,
                    audioFormat,
                    desiredFrames * frameSize,
                )
                if (rec.state != AudioRecord.STATE_INITIALIZED) {
                    Log.e(TAG, "Failed during initialization of AudioRecord")
                    rec.release()
                    return null
                }
                if (Build.VERSION.SDK_INT >= 24 && deviceId != 0) {
                    rec.preferredDevice = getOutputAudioDeviceInfo(deviceId)
                }
                rec.startRecording()
                mAudioRecord = rec
            }
            val rec = mAudioRecord!!
            results[0] = rec.sampleRate
            results[1] = rec.audioFormat
            results[2] = rec.channelCount
        } else {
            if (mAudioTrack == null) {
                @Suppress("DEPRECATION")
                val track = AudioTrack(
                    AudioManager.STREAM_MUSIC,
                    sampleRate,
                    channelConfig,
                    audioFormat,
                    desiredFrames * frameSize,
                    AudioTrack.MODE_STREAM,
                )
                if (track.state != AudioTrack.STATE_INITIALIZED) {
                    Log.e(TAG, "Failed during initialization of Audio Track")
                    track.release()
                    return null
                }
                if (Build.VERSION.SDK_INT >= 24 && deviceId != 0) {
                    track.preferredDevice = getInputAudioDeviceInfo(deviceId)
                }
                track.play()
                mAudioTrack = track
            }
            val track = mAudioTrack!!
            results[0] = track.sampleRate
            results[1] = track.audioFormat
            results[2] = track.channelCount
        }
        results[3] = desiredFrames

        Log.v(
            TAG,
            "Opening ${if (isCapture) "capture" else "playback"}, got ${results[3]} frames of ${results[2]} channel ${getAudioFormatString(results[1])} audio at ${results[0]} Hz",
        )
        return results
    }

    private fun getInputAudioDeviceInfo(deviceId: Int): AudioDeviceInfo? {
        if (Build.VERSION.SDK_INT >= 24) {
            val audioManager = mContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
            return audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.id == deviceId }
        }
        return null
    }

    private fun getOutputAudioDeviceInfo(deviceId: Int): AudioDeviceInfo? {
        if (Build.VERSION.SDK_INT >= 24) {
            val audioManager = mContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
            return audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.id == deviceId }
        }
        return null
    }

    private fun registerAudioDeviceCallback() {
        if (Build.VERSION.SDK_INT >= 24) {
            val audioManager = mContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            mAudioDeviceCallback?.let { audioManager.registerAudioDeviceCallback(it, null) }
        }
    }

    private fun unregisterAudioDeviceCallback(context: Context) {
        if (Build.VERSION.SDK_INT >= 24) {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            mAudioDeviceCallback?.let { audioManager.unregisterAudioDeviceCallback(it) }
        }
    }

    @JvmStatic
    fun getAudioOutputDevices(): IntArray {
        if (Build.VERSION.SDK_INT >= 24) {
            val audioManager = mContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return NO_DEVICES
            return audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.id }.toIntArray()
        }
        return NO_DEVICES
    }

    @JvmStatic
    fun getAudioInputDevices(): IntArray {
        if (Build.VERSION.SDK_INT >= 24) {
            val audioManager = mContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return NO_DEVICES
            return audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).map { it.id }.toIntArray()
        }
        return NO_DEVICES
    }

    @JvmStatic
    fun audioOpen(
        sampleRate: Int,
        audioFormat: Int,
        desiredChannels: Int,
        desiredFrames: Int,
        deviceId: Int,
    ): IntArray? = open(false, sampleRate, audioFormat, desiredChannels, desiredFrames, deviceId)

    @JvmStatic
    fun audioWriteFloatBuffer(buffer: FloatArray?) {
        val buf = buffer ?: return
        val track = mAudioTrack
        if (track == null) {
            Log.e(TAG, "Attempted to make audio call with uninitialized audio!")
            return
        }
        var i = 0
        while (i < buf.size) {
            val result = track.write(buf, i, buf.size - i, AudioTrack.WRITE_BLOCKING)
            when {
                result > 0 -> i += result
                result == 0 -> try {
                    Thread.sleep(1)
                } catch (_: InterruptedException) {
                }
                else -> {
                    Log.w(TAG, "SDL audio: error return from write(float)")
                    return
                }
            }
        }
    }

    @JvmStatic
    fun audioWriteShortBuffer(buffer: ShortArray?) {
        val buf = buffer ?: return
        val track = mAudioTrack
        if (track == null) {
            Log.e(TAG, "Attempted to make audio call with uninitialized audio!")
            return
        }
        var i = 0
        while (i < buf.size) {
            val result = track.write(buf, i, buf.size - i)
            when {
                result > 0 -> i += result
                result == 0 -> try {
                    Thread.sleep(1)
                } catch (_: InterruptedException) {
                }
                else -> {
                    Log.w(TAG, "SDL audio: error return from write(short)")
                    return
                }
            }
        }
    }

    @JvmStatic
    fun audioWriteByteBuffer(buffer: ByteArray?) {
        val buf = buffer ?: return
        val track = mAudioTrack
        if (track == null) {
            Log.e(TAG, "Attempted to make audio call with uninitialized audio!")
            return
        }
        var i = 0
        while (i < buf.size) {
            val result = track.write(buf, i, buf.size - i)
            when {
                result > 0 -> i += result
                result == 0 -> try {
                    Thread.sleep(1)
                } catch (_: InterruptedException) {
                }
                else -> {
                    Log.w(TAG, "SDL audio: error return from write(byte)")
                    return
                }
            }
        }
    }

    @JvmStatic
    fun captureOpen(
        sampleRate: Int,
        audioFormat: Int,
        desiredChannels: Int,
        desiredFrames: Int,
        deviceId: Int,
    ): IntArray? = open(true, sampleRate, audioFormat, desiredChannels, desiredFrames, deviceId)

    @JvmStatic
    fun captureReadFloatBuffer(buffer: FloatArray?, blocking: Boolean): Int {
        val buf = buffer ?: return 0
        val rec = mAudioRecord ?: return 0
        return rec.read(
            buf,
            0,
            buf.size,
            if (blocking) AudioRecord.READ_BLOCKING else AudioRecord.READ_NON_BLOCKING,
        )
    }

    @JvmStatic
    fun captureReadShortBuffer(buffer: ShortArray?, blocking: Boolean): Int {
        val buf = buffer ?: return 0
        val rec = mAudioRecord ?: return 0
        return rec.read(
            buf,
            0,
            buf.size,
            if (blocking) AudioRecord.READ_BLOCKING else AudioRecord.READ_NON_BLOCKING,
        )
    }

    @JvmStatic
    fun captureReadByteBuffer(buffer: ByteArray?, blocking: Boolean): Int {
        val buf = buffer ?: return 0
        val rec = mAudioRecord ?: return 0
        return rec.read(
            buf,
            0,
            buf.size,
            if (blocking) AudioRecord.READ_BLOCKING else AudioRecord.READ_NON_BLOCKING,
        )
    }

    @JvmStatic
    fun audioClose() {
        mAudioTrack?.let {
            it.stop()
            it.release()
        }
        mAudioTrack = null
    }

    @JvmStatic
    fun captureClose() {
        mAudioRecord?.let {
            it.stop()
            it.release()
        }
        mAudioRecord = null
    }

    @JvmStatic
    fun audioSetThreadPriority(iscapture: Boolean, deviceId: Int) {
        try {
            Thread.currentThread().name = if (iscapture) "SDLAudioC$deviceId" else "SDLAudioP$deviceId"
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        } catch (e: Exception) {
            Log.v(TAG, "modify thread properties failed $e")
        }
    }

    @JvmStatic
    external fun nativeSetupJNI(): Int

    @JvmStatic
    external fun removeAudioDevice(isCapture: Boolean, deviceId: Int)

    @JvmStatic
    external fun addAudioDevice(isCapture: Boolean, deviceId: Int)
}
