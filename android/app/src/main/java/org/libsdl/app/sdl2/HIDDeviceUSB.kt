package org.libsdl.app.sdl2

import android.annotation.SuppressLint
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.util.Log

@SuppressLint("MissingPermission")
internal open class HIDDeviceUSB(
    manager: HIDDeviceManager,
    usbDevice: UsbDevice,
    interfaceIndex: Int,
) : HIDDevice {

    protected var mManager: HIDDeviceManager? = manager
    protected var mDevice: UsbDevice = usbDevice
    protected var mInterfaceIndex: Int = interfaceIndex
    protected var mInterface: Int = mDevice.getInterface(mInterfaceIndex).id
    protected var mDeviceId: Int = manager.getDeviceIDForIdentifier(getIdentifier())
    protected var mConnection: UsbDeviceConnection? = null
    protected var mInputEndpoint: UsbEndpoint? = null
    protected var mOutputEndpoint: UsbEndpoint? = null
    protected var mInputThread: InputThread? = null
    protected var mRunning: Boolean = false
    protected var mFrozen: Boolean = false

    fun getIdentifier(): String = String.format(
        "%s/%x/%x/%d",
        mDevice.deviceName,
        mDevice.vendorId,
        mDevice.productId,
        mInterfaceIndex,
    )

    override fun getId(): Int = mDeviceId

    override fun getVendorId(): Int = mDevice.vendorId

    override fun getProductId(): Int = mDevice.productId

    override fun getSerialNumber(): String {
        var result: String? = null
        try {
            result = mDevice.serialNumber
        } catch (_: SecurityException) {
        }
        return result ?: ""
    }

    override fun getVersion(): Int = 0

    override fun getManufacturerName(): String =
        mDevice.manufacturerName ?: String.format("%x", getVendorId())

    override fun getProductName(): String =
        mDevice.productName ?: String.format("%x", getProductId())

    override fun getDevice(): UsbDevice = mDevice

    fun getDeviceName(): String =
        "${getManufacturerName()} ${getProductName()}(0x${String.format("%x", getVendorId())}/0x${String.format("%x", getProductId())})"

    override fun open(): Boolean {
        val mgr = mManager ?: return false
        val conn = mgr.getUSBManager()?.openDevice(mDevice)
        mConnection = conn
        if (conn == null) {
            Log.w(TAG, "Unable to open USB device ${getDeviceName()}")
            return false
        }

        val iface = mDevice.getInterface(mInterfaceIndex)
        if (!conn.claimInterface(iface, true)) {
            Log.w(TAG, "Failed to claim interfaces on USB device ${getDeviceName()}")
            close()
            return false
        }

        for (j in 0 until iface.endpointCount) {
            val endpt = iface.getEndpoint(j)
            when (endpt.direction) {
                UsbConstants.USB_DIR_IN -> if (mInputEndpoint == null) mInputEndpoint = endpt
                UsbConstants.USB_DIR_OUT -> if (mOutputEndpoint == null) mOutputEndpoint = endpt
            }
        }

        if (mInputEndpoint == null || mOutputEndpoint == null) {
            Log.w(TAG, "Missing required endpoint on USB device ${getDeviceName()}")
            close()
            return false
        }

        mRunning = true
        mInputThread = InputThread().also { it.start() }
        return true
    }

    override fun sendFeatureReport(report: ByteArray): Int {
        val conn = mConnection ?: return -1
        var offset = 0
        var length = report.size
        var skippedReportId = false
        val reportNumber = report[0].toInt() and 0xFF

        if (reportNumber == 0) {
            ++offset
            --length
            skippedReportId = true
        }

        val res = conn.controlTransfer(
            UsbConstants.USB_TYPE_CLASS or 0x01 or UsbConstants.USB_DIR_OUT,
            0x09,
            (3 shl 8) or reportNumber,
            mInterface,
            report,
            offset,
            length,
            1000,
        )
        if (res < 0) {
            Log.w(TAG, "sendFeatureReport() returned $res on device ${getDeviceName()}")
            return -1
        }
        if (skippedReportId) {
            ++length
        }
        return length
    }

    override fun sendOutputReport(report: ByteArray): Int {
        val conn = mConnection ?: return -1
        val outEp = mOutputEndpoint ?: return -1
        val r = conn.bulkTransfer(outEp, report, report.size, 1000)
        if (r != report.size) {
            Log.w(TAG, "sendOutputReport() returned $r on device ${getDeviceName()}")
        }
        return r
    }

    override fun getFeatureReport(report: ByteArray): Boolean {
        val conn = mConnection ?: return false
        var offset = 0
        var length = report.size
        var skippedReportId = false
        val reportNumber = report[0].toInt() and 0xFF

        if (reportNumber == 0) {
            ++offset
            --length
            skippedReportId = true
        }

        var res = conn.controlTransfer(
            UsbConstants.USB_TYPE_CLASS or 0x01 or UsbConstants.USB_DIR_IN,
            0x01,
            (3 shl 8) or reportNumber,
            mInterface,
            report,
            offset,
            length,
            1000,
        )
        if (res < 0) {
            Log.w(TAG, "getFeatureReport() returned $res on device ${getDeviceName()}")
            return false
        }
        if (skippedReportId) {
            ++res
            ++length
        }

        val data = if (res == length) report else report.copyOfRange(0, res)
        mManager?.HIDDeviceFeatureReport(mDeviceId, data)
        return true
    }

    override fun close() {
        mRunning = false
        val thread = mInputThread
        if (thread != null) {
            while (thread.isAlive) {
                thread.interrupt()
                try {
                    thread.join()
                } catch (_: InterruptedException) {
                }
            }
            mInputThread = null
        }
        val conn = mConnection
        if (conn != null) {
            val iface = mDevice.getInterface(mInterfaceIndex)
            conn.releaseInterface(iface)
            conn.close()
            mConnection = null
        }
    }

    override fun shutdown() {
        close()
        mManager = null
    }

    override fun setFrozen(frozen: Boolean) {
        mFrozen = frozen
    }

    protected inner class InputThread : Thread() {
        override fun run() {
            val ep = mInputEndpoint ?: return
            val packetSize = ep.maxPacketSize
            val packet = ByteArray(packetSize)
            while (mRunning) {
                val r = try {
                    val conn = mConnection ?: break
                    conn.bulkTransfer(ep, packet, packetSize, 1000)
                } catch (e: Exception) {
                    Log.v(TAG, "Exception in UsbDeviceConnection bulktransfer: $e")
                    break
                }
                if (r > 0 && !mFrozen) {
                    val data = if (r == packetSize) packet else packet.copyOfRange(0, r)
                    mManager?.HIDDeviceInputReport(mDeviceId, data)
                }
            }
        }
    }

    companion object {
        private const val TAG = "hidapi"
    }
}
