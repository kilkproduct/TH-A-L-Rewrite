package org.libsdl.app

import android.hardware.Sensor
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Log
import java.util.ConcurrentModificationException

internal class SDLSensorManager {

    @Synchronized
    private fun RegisterListener(
        manager: SensorManager,
        listener: SensorEventListener,
        sensor: Sensor?,
        samplingPeriodUs: Int,
    ) {
        var retries = 0
        var complete = false
        while (!complete) {
            try {
                manager.registerListener(listener, sensor, samplingPeriodUs, null)
                complete = true
            } catch (_: ConcurrentModificationException) {
                ++retries
                if (retries <= RETRY_COUNT) {
                    try {
                        Thread.sleep(1)
                    } catch (_: Exception) {
                    }
                } else {
                    Log.v(
                        "SDL",
                        "Multiple ConcurrentModificationException caught while registering sensor listener, canceling operation",
                    )
                    complete = true
                }
            }
        }
    }

    @Synchronized
    private fun UnregisterListener(
        manager: SensorManager,
        listener: SensorEventListener,
        sensor: Sensor?,
    ) {
        var retries = 0
        var complete = false
        while (!complete) {
            try {
                manager.unregisterListener(listener, sensor)
                complete = true
            } catch (_: ConcurrentModificationException) {
                ++retries
                if (retries <= RETRY_COUNT) {
                    try {
                        Thread.sleep(1)
                    } catch (_: Exception) {
                    }
                } else {
                    Log.v(
                        "SDL",
                        "Multiple ConcurrentModificationException caught while unregistering sensor listener, canceling operation",
                    )
                    complete = true
                }
            }
        }
    }

    companion object {
        private val mManager = SDLSensorManager()
        const val RETRY_COUNT = 3

        @JvmStatic
        fun registerListener(
            manager: SensorManager,
            listener: SensorEventListener,
            sensor: Sensor?,
            samplingPeriodUs: Int,
        ) {
            mManager.RegisterListener(manager, listener, sensor, samplingPeriodUs)
        }

        @JvmStatic
        fun unregisterListener(
            manager: SensorManager,
            listener: SensorEventListener,
            sensor: Sensor?,
        ) {
            mManager.UnregisterListener(manager, listener, sensor)
        }
    }
}
