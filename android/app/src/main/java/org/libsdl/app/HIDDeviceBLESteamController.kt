package org.libsdl.app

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
import java.util.regex.Pattern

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
    private val mIsChromebook: Boolean = SDLActivity.isChromebook()
    private var mIsReconnecting = false
    private var mHasEnabledNotifications = false
    private var mHasSeenInputUpdate = false
    private var mFrozen = false
    private val mOperations = LinkedList<GattOperation>()
    private var mCurrentOperation: GattOperation? = null
    private val mHandler = Handler(Looper.getMainLooper())
    private var mProductId = -1
    private var mReportId = 0
    private var mInputCharacteristic: UUID? = null
    private val mOutputReportChars = HashMap<Int, BluetoothGattCharacteristic>()

    internal class GattOperation private constructor(
        private val mGatt: BluetoothGatt?,
        private val mOp: Operation,
        private val mUuid: UUID,
        private val mValue: ByteArray? = null,
        val delayMs: Int = 0,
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
                    val chr = getCharacteristic(gatt, mUuid)
                    if (chr == null) {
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

            fun enableNotification(gatt: BluetoothGatt?, uuid: UUID, delayMs: Int = 0): GattOperation =
                GattOperation(gatt, Operation.ENABLE_NOTIFICATION, uuid, null, delayMs)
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

    protected fun checkConnectionForChromebookIssue() {
        if (!mIsChromebook) return
        when (getConnectionState()) {
            BluetoothProfile.STATE_CONNECTED -> {
                if (!mIsConnected) {
                    mIsReconnecting = true
                    mGatt?.disconnect()
                    mGatt = connectGatt(false)
                } else if (!isRegistered()) {
                    if ((mGatt?.services?.size ?: 0) > 0) {
                        probeService(this)
                    } else {
                        mIsReconnecting = true
                        mGatt?.disconnect()
                        mGatt = connectGatt(false)
                    }
                } else {
                    return
                }
            }
            BluetoothProfile.STATE_DISCONNECTED -> {
                mIsReconnecting = true
                mGatt?.disconnect()
                mGatt = connectGatt(false)
            }
            BluetoothProfile.STATE_CONNECTING -> {}
        }
        mHandler.postDelayed({ checkConnectionForChromebookIssue() }, CHROMEBOOK_CONNECTION_CHECK_INTERVAL.toLong())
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
                    when (chr.uuid) {
                        inputCharacteristicTriton_0x45 -> {
                            mProductId = TRITON_BLE_PID
                            mReportId = 0x45
                            mInputCharacteristic = chr.uuid
                        }
                        inputCharacteristicTriton_0x47 -> {
                            mProductId = TRITON_BLE_PID
                            mReportId = 0x47
                            mInputCharacteristic = chr.uuid
                        }
                        inputCharacteristicD0G -> {
                            mProductId = D0G_BLE2_PID
                            mReportId = 0x03
                            mInputCharacteristic = chr.uuid
                        }
                        else -> {
                            val reportPattern = Pattern.compile("100F6C([0-9A-Z]{2})", Pattern.CASE_INSENSITIVE)
                            val matcher = reportPattern.matcher(chr.uuid.toString())
                            if (matcher.find()) {
                                try {
                                    var reportId = matcher.group(1)!!.toInt(16)
                                    reportId -= 0x35
                                    if (reportId >= 0x80) {
                                        mOutputReportChars[reportId] = chr
                                    }
                                } catch (nfe: NumberFormatException) {
                                    Log.w(TAG, "Could not parse report characteristic ${chr.uuid}: $nfe")
                                }
                            }
                        }
                    }
                }

                for (chr in service.characteristics) {
                    if (chr.uuid == mInputCharacteristic) {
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
        val op: GattOperation
        synchronized(mOperations) {
            if (mCurrentOperation != null || mOperations.isEmpty()) return
            op = mOperations.removeFirst()
            mCurrentOperation = op
        }

        val runnable = Runnable {
            synchronized(mOperations) {
                val cur = mCurrentOperation ?: run {
                    Log.e(TAG, "Current operation null in executor?")
                    return@Runnable
                }
                cur.run()
            }
        }
        if (op.delayMs == 0) {
            mHandler.post(runnable)
        } else {
            mHandler.postDelayed(runnable, op.delayMs.toLong())
        }
    }

    private fun queueGattOperation(op: GattOperation) {
        synchronized(mOperations) {
            mOperations.add(op)
        }
        executeNextGattOperation()
    }

    private fun enableNotification(chrUuid: UUID) {
        queueGattOperation(GattOperation.enableNotification(mGatt, chrUuid, 500))
        mHandler.postDelayed({
            if (!mHasEnabledNotifications) {
                if (mHasSeenInputUpdate) {
                    mHasEnabledNotifications = true
                    enableValveMode()
                    return@postDelayed
                }
                queueGattOperation(GattOperation.enableNotification(mGatt, chrUuid, 500))
            }
        }, 1000)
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
                if (getProductId() == TRITON_BLE_PID) {
                    mGatt?.requestMtu(517)
                }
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
            mManager?.HIDDeviceReportResponse(getId(), characteristic.value)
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
                true,
                mReportId,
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
        if (characteristic.uuid == mInputCharacteristic && !mFrozen) {
            mHasSeenInputUpdate = true
            mManager?.HIDDeviceInputReport(getId(), characteristic.value)
        }
    }

    override fun onDescriptorRead(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {}

    @Suppress("DEPRECATION")
    private fun enableValveMode() {
        val gatt = mGatt ?: return
        val valveService = gatt.getService(steamControllerService) ?: return
        val reportChr = valveService.getCharacteristic(reportCharacteristic) ?: return
        if (getProductId() == TRITON_BLE_PID) {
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
                true,
                mReportId,
            )
            setRegistered()
        } else {
            reportChr.value = enterValveMode
            gatt.writeCharacteristic(reportChr)
        }
    }

    override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
        val chr = descriptor.characteristic
        if (chr.uuid == mInputCharacteristic) {
            mHasEnabledNotifications = true
            enableValveMode()
        }
        finishCurrentGattOperation()
    }

    override fun onReliableWriteCompleted(gatt: BluetoothGatt, status: Int) {}
    override fun onReadRemoteRssi(gatt: BluetoothGatt, rssi: Int, status: Int) {}
    override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {}

    override fun getId(): Int = mDeviceId

    override fun getVendorId(): Int = 0x28DE

    override fun getProductId(): Int {
        if (mProductId > 0) return mProductId
        mProductId = if (mDevice.name?.startsWith("Steam Ctrl") == true) TRITON_BLE_PID else D0G_BLE2_PID
        return mProductId
    }

    override fun getSerialNumber(): String = "12345"

    override fun getVersion(): Int = 0

    override fun getManufacturerName(): String = "Valve Corporation"

    override fun getProductName(): String = "Steam Controller"

    override fun getDevice(): UsbDevice? = null

    override fun open(): Boolean = true

    override fun writeReport(report: ByteArray, feature: Boolean): Int {
        if (!isRegistered()) {
            Log.e(TAG, "Attempted writeReport before Steam Controller is registered!")
            if (mIsConnected) probeService(this)
            return -1
        }
        if (feature) {
            val actualReport = report.copyOfRange(1, report.size - 1)
            writeCharacteristic(reportCharacteristic, actualReport)
            return report.size
        } else {
            if (getProductId() == D0G_BLE2_PID) {
                writeCharacteristic(reportCharacteristic, report)
                return report.size
            }
            if (report.isNotEmpty()) {
                val reportId = report[0].toInt() and 0xFF
                val targeted = mOutputReportChars[reportId]
                if (targeted != null) {
                    val actualReport = report.copyOfRange(1, report.size - 1)
                    writeCharacteristic(targeted.uuid, actualReport)
                    return report.size
                } else {
                    Log.w(TAG, "Got report write request for unknown report type 0x${reportId.toString(16)}")
                }
            }
        }
        return -1
    }

    override fun readReport(report: ByteArray, feature: Boolean): Boolean {
        if (!isRegistered()) {
            Log.e(TAG, "Attempted readReport before Steam Controller is registered!")
            if (mIsConnected) probeService(this)
            return false
        }
        return if (feature) {
            readCharacteristic(reportCharacteristic)
            true
        } else {
            false
        }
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
        private const val D0G_BLE2_PID = 0x1106
        private const val TRITON_BLE_PID = 0x1303
        private const val TRANSPORT_LE = 2
        private const val CHROMEBOOK_CONNECTION_CHECK_INTERVAL = 10000

        val steamControllerService: UUID = UUID.fromString("100F6C32-1735-4313-B402-38567131E5F3")
        val inputCharacteristicD0G: UUID = UUID.fromString("100F6C33-1735-4313-B402-38567131E5F3")
        val inputCharacteristicTriton_0x45: UUID = UUID.fromString("100F6C7A-1735-4313-B402-38567131E5F3")
        val inputCharacteristicTriton_0x47: UUID = UUID.fromString("100F6C7C-1735-4313-B402-38567131E5F3")
        val reportCharacteristic: UUID = UUID.fromString("100F6C34-1735-4313-B402-38567131E5F3")
        private val enterValveMode = byteArrayOf(0xC0.toByte(), 0x87.toByte(), 0x03, 0x08, 0x07, 0x00)
    }
}
