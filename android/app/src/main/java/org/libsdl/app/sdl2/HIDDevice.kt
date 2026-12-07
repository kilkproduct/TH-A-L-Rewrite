package org.libsdl.app.sdl2

import android.hardware.usb.UsbDevice

internal interface HIDDevice {
    fun getId(): Int
    fun getVendorId(): Int
    fun getProductId(): Int
    fun getSerialNumber(): String
    fun getVersion(): Int
    fun getManufacturerName(): String
    fun getProductName(): String
    fun getDevice(): UsbDevice?
    fun open(): Boolean
    fun sendFeatureReport(report: ByteArray): Int
    fun sendOutputReport(report: ByteArray): Int
    fun getFeatureReport(report: ByteArray): Boolean
    fun setFrozen(frozen: Boolean)
    fun close()
    fun shutdown()
}
