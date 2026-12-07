package org.libsdl.app.sdl2

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.hardware.usb.UsbDevice
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.LinkedList
import java.util.UUID

@SuppressLint("MissingPermission")
internal class HIDDeviceBLESteamController(
    manager: HIDDeviceManager,
    device: BluetoothDevice,
) : BluetoothGattCallback(), HIDDevice {

    private var mManager: HIDDeviceManager? = manager
    private val mDevice: BluetoothDevice = device
    private val mDeviceId: Int
    private var mGatt: BluetoothGatt?
    private var mIsRegistered = false
    private var mIsConnected = false
    private val mIsChromebook: Boolean =
        manager.getContext().packageManager.hasSystemFeature("org.chromium.arc.device_management")
    private var mIsReconnecting = false
    private var mFrozen = false
    private val mOperations = LinkedList<GattOperation>()
    private var mCurrentOperation: GattOperation? = null
    private val mHandler = Handler(Looper.getMainLooper())

    internal class GattOperation private constructor(
        private val mGatt: BluetoothGatt?,
        private val mOp: Operation,
        private val mUuid: UUID,
        private val mValue: ByteArray? = null,
    ) {
        private enum class Operation {
            CHR_READ,
            CHR_WRITE,
            ENABLE_NOTIFICATION,
        }

        private var mResult = true

        @Suppress("DEPRECATION")
        fun run() {
            val gatt = mGatt ?: run {
                mResult = false
                return
            }
            when (mOp) {
                Operation.CHR_READ -> {
                    val chr = getCharacteristic(gatt, mUuid)
                    if (chr == null || !gatt.readCharacteristic(chr)) {
                        Log.e(TAG, "Unable to read characteristic $mUuid")
                        mResult = false
                    } else {
                        mResult = true
                    }
                }
                Operation.CHR_WRITE -> {
                    val chr = getCharacteristic(gatt, mUuid) ?: run {
                        mResult = false
                        return
                    }
                    chr.value = mValue
                    if (!gatt.writeCharacteristic(chr)) {
                        Log.e(TAG, "Unable to write characteristic $mUuid")
                        mResult = false
                    } else {
                        mResult = true
                    }
                }
                Operation.ENABLE_NOTIFICATION -> {
                    val chr = getCharacteristic(gatt, mUuid) ?: return
                    val cccd = chr.getDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")) ?: return
                    val properties = chr.properties
                    val value = when {
                        (properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) == BluetoothGattCharacteristic.PROPERTY_NOTIFY ->
                            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        (properties and BluetoothGattCharacteristic.PROPERTY_INDICATE) == BluetoothGattCharacteristic.PROPERTY_INDICATE ->
                            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                        else -> {
                            Log.e(TAG, "Unable to start notifications on input characteristic")
                            mResult = false
                            return
                        }
                    }
                    gatt.setCharacteristicNotification(chr, true)
                    cccd.value = value
                    if (!gatt.writeDescriptor(cccd)) {
                        Log.e(TAG, "Unable to write descriptor $mUuid")
                        mResult = false
                        return
                    }
                    mResult = true
                }
            }
        }

        fun finish(): Boolean = mResult

        private fun getCharacteristic(gatt: BluetoothGatt, uuid: UUID): BluetoothGattCharacteristic? =
            gatt.getService(steamControllerService)?.getCharacteristic(uuid)

        companion object {
            fun readCharacteristic(gatt: BluetoothGatt?, uuid: UUID): GattOperation =
                GattOperation(gatt, Operation.CHR_READ, uuid)

            fun writeCharacteristic(gatt: BluetoothGatt?, uuid: UUID, value: ByteArray): GattOperation =
                GattOperation(gatt, Operation.CHR_WRITE, uuid, value)

            fun enableNotification(gatt: BluetoothGatt?, uuid: UUID): GattOperation =
                GattOperation(gatt, Operation.ENABLE_NOTIFICATION, uuid)
        }
    }

    init {
        mDeviceId = manager.getDeviceIDForIdentifier(getIdentifier())
        mGatt = connectGatt()
    }

    fun getIdentifier(): String = String.format("SteamController.%s", mDevice.address)

    fun getGatt(): BluetoothGatt? = mGatt

    private fun connectGatt(managed: Boolean = false): BluetoothGatt? {
        val ctx = mManager?.getContext() ?: return null
        return try {
            mDevice.connectGatt(ctx, managed, this, TRANSPORT_LE)
        } catch (_: Exception) {
            mDevice.connectGatt(ctx, managed, this)
        }
    }

    private fun getConnectionState(): Int {
        val context = mManager?.getContext() ?: return BluetoothProfile.STATE_DISCONNECTED
        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            ?: return BluetoothProfile.STATE_DISCONNECTED
        return btManager.getConnectionState(mDevice, BluetoothProfile.GATT)
    }

    fun reconnect() {
        if (getConnectionState() != BluetoothProfile.STATE_CONNECTED) {
            mGatt?.disconnect()
            mGatt = connectGatt()
        }
    }

    private fun isRegistered(): Boolean = mIsRegistered

    private fun setRegistered() {
        mIsRegistered = true
    }

    private fun probeService(controller: HIDDeviceBLESteamController): Boolean {
        if (isRegistered()) return true
        if (!mIsConnected) return false
        val gatt = mGatt ?: return false

        Log.v(TAG, "probeService controller=$controller")
        for (service in gatt.services) {
            if (service.uuid == steamControllerService) {
                for (chr in service.characteristics) {
                    if (chr.uuid == inputCharacteristic) {
                        val cccd = chr.getDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb"))
                        if (cccd != null) {
                            enableNotification(chr.uuid)
                        }
                    }
                }
                return true
            }
        }

        if (gatt.services.isEmpty() && mIsChromebook && !mIsReconnecting) {
            mIsConnected = false
            mIsReconnecting = true
            gatt.disconnect()
            mGatt = connectGatt(false)
        }
        return false
    }

    private fun finishCurrentGattOperation() {
        var op: GattOperation? = null
        synchronized(mOperations) {
            if (mCurrentOperation != null) {
                op = mCurrentOperation
                mCurrentOperation = null
            }
        }
        if (op != null && !op!!.finish()) {
            synchronized(mOperations) {
                mOperations.addFirst(op!!)
            }
        }
        executeNextGattOperation()
    }

    private fun executeNextGattOperation() {
        synchronized(mOperations) {
            if (mCurrentOperation != null || mOperations.isEmpty()) return
            mCurrentOperation = mOperations.removeFirst()
        }
        mHandler.post {
            synchronized(mOperations) {
                mCurrentOperation?.run() ?: Log.e(TAG, "Current operation null in executor?")
            }
        }
    }

    private fun queueGattOperation(op: GattOperation) {
        synchronized(mOperations) {
            mOperations.add(op)
        }
        executeNextGattOperation()
    }

    private fun enableNotification(chrUuid: UUID) {
        queueGattOperation(GattOperation.enableNotification(mGatt, chrUuid))
    }

    fun writeCharacteristic(uuid: UUID, value: ByteArray) {
        queueGattOperation(GattOperation.writeCharacteristic(mGatt, uuid, value))
    }

    fun readCharacteristic(uuid: UUID) {
        queueGattOperation(GattOperation.readCharacteristic(mGatt, uuid))
    }

    override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
        mIsReconnecting = false
        if (newState == 2) {
            mIsConnected = true
            if (!isRegistered()) {
                mHandler.post { mGatt?.discoverServices() }
            }
        } else if (newState == 0) {
            mIsConnected = false
        }
    }

    override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
        if (status == 0) {
            if (gatt.services.isEmpty()) {
                mIsReconnecting = true
                mIsConnected = false
                gatt.disconnect()
                mGatt = connectGatt(false)
            } else {
                probeService(this)
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onCharacteristicRead(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        status: Int,
    ) {
        if (characteristic.uuid == reportCharacteristic && !mFrozen) {
            mManager?.HIDDeviceFeatureReport(getId(), characteristic.value)
        }
        finishCurrentGattOperation()
    }

    override fun onCharacteristicWrite(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        status: Int,
    ) {
        if (characteristic.uuid == reportCharacteristic && !isRegistered()) {
            mManager?.HIDDeviceConnected(
                getId(),
                getIdentifier(),
                getVendorId(),
                getProductId(),
                getSerialNumber(),
                getVersion(),
                getManufacturerName(),
                getProductName(),
                0,
                0,
                0,
                0,
            )
            setRegistered()
        }
        finishCurrentGattOperation()
    }

    @Suppress("DEPRECATION")
    override fun onCharacteristicChanged(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
    ) {
        if (characteristic.uuid == inputCharacteristic && !mFrozen) {
            mManager?.HIDDeviceInputReport(getId(), characteristic.value)
        }
    }

    override fun onDescriptorRead(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {}

    @Suppress("DEPRECATION")
    override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
        val chr = descriptor.characteristic
        if (chr.uuid == inputCharacteristic) {
            val reportChr = chr.service?.getCharacteristic(reportCharacteristic)
            if (reportChr != null) {
                reportChr.value = enterValveMode
                gatt.writeCharacteristic(reportChr)
            }
        }
        finishCurrentGattOperation()
    }

    override fun onReliableWriteCompleted(gatt: BluetoothGatt, status: Int) {}
    override fun onReadRemoteRssi(gatt: BluetoothGatt, rssi: Int, status: Int) {}
    override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {}

    override fun getId(): Int = mDeviceId

    override fun getVendorId(): Int = 0x28DE

    override fun getProductId(): Int = 0x1106

    override fun getSerialNumber(): String = "12345"

    override fun getVersion(): Int = 0

    override fun getManufacturerName(): String = "Valve Corporation"

    override fun getProductName(): String = "Steam Controller"

    override fun getDevice(): UsbDevice? = null

    override fun open(): Boolean = true

    override fun sendFeatureReport(report: ByteArray): Int {
        if (!isRegistered()) {
            Log.e(TAG, "Attempted sendFeatureReport before Steam Controller is registered!")
            if (mIsConnected) probeService(this)
            return -1
        }
        val actualReport = report.copyOfRange(1, report.size - 1)
        writeCharacteristic(reportCharacteristic, actualReport)
        return report.size
    }

    override fun sendOutputReport(report: ByteArray): Int {
        if (!isRegistered()) {
            Log.e(TAG, "Attempted sendOutputReport before Steam Controller is registered!")
            if (mIsConnected) probeService(this)
            return -1
        }
        writeCharacteristic(reportCharacteristic, report)
        return report.size
    }

    override fun getFeatureReport(report: ByteArray): Boolean {
        if (!isRegistered()) {
            Log.e(TAG, "Attempted getFeatureReport before Steam Controller is registered!")
            if (mIsConnected) probeService(this)
            return false
        }
        readCharacteristic(reportCharacteristic)
        return true
    }

    override fun close() {}

    override fun setFrozen(frozen: Boolean) {
        mFrozen = frozen
    }

    override fun shutdown() {
        close()
        mGatt?.let {
            it.disconnect()
            it.close()
        }
        mGatt = null
        mManager = null
        mIsRegistered = false
        mIsConnected = false
        mOperations.clear()
    }

    companion object {
        private const val TAG = "hidapi"
        private const val TRANSPORT_LE = 2

        @JvmField
        val steamControllerService: UUID = UUID.fromString("100F6C32-1735-4313-B402-38567131E5F3")

        @JvmField
        val inputCharacteristic: UUID = UUID.fromString("100F6C33-1735-4313-B402-38567131E5F3")

        @JvmField
        val reportCharacteristic: UUID = UUID.fromString("100F6C34-1735-4313-B402-38567131E5F3")

        private val enterValveMode = byteArrayOf(0xC0.toByte(), 0x87.toByte(), 0x03, 0x08, 0x07, 0x00)
    }
}
