package org.libsdl.app.sdl2

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log

@SuppressLint("MissingPermission", "UnspecifiedRegisterReceiverFlag")
class HIDDeviceManager private constructor(private val mContext: Context) {

    private val mDevicesById = HashMap<Int, HIDDevice>()
    private val mBluetoothDevices = HashMap<BluetoothDevice, HIDDeviceBLESteamController>()
    private var mNextDeviceId = 0
    private val mSharedPreferences: SharedPreferences
    private val mIsChromebook: Boolean
    private var mUsbManager: UsbManager? = null
    private var mHandler: Handler? = null
    private var mBluetoothManager: BluetoothManager? = null
    private var mLastBluetoothDevices: List<BluetoothDevice>? = null

    private val mUsbBroadcast = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    val usbDevice = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
                    if (usbDevice != null) handleUsbDeviceAttached(usbDevice)
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val usbDevice = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
                    if (usbDevice != null) handleUsbDeviceDetached(usbDevice)
                }
                ACTION_USB_PERMISSION -> {
                    val usbDevice = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
                    if (usbDevice != null) {
                        handleUsbDevicePermission(
                            usbDevice,
                            intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false),
                        )
                    }
                }
            }
        }
    }

    private val mBluetoothBroadcast = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                    Log.d(TAG, "Bluetooth device connected: $device")
                    if (isSteamController(device)) {
                        connectBluetoothDevice(device!!)
                    }
                }
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                    Log.d(TAG, "Bluetooth device disconnected: $device")
                    if (device != null) {
                        disconnectBluetoothDevice(device)
                    }
                }
            }
        }
    }

    init {
        HIDDeviceRegisterCallback()
        mSharedPreferences = mContext.getSharedPreferences("hidapi", Context.MODE_PRIVATE)
        mIsChromebook = mContext.packageManager.hasSystemFeature("org.chromium.arc.device_management")
        mNextDeviceId = mSharedPreferences.getInt("next_device_id", 0)
    }

    fun getContext(): Context = mContext

    fun getDeviceIDForIdentifier(identifier: String): Int {
        val spedit = mSharedPreferences.edit()
        var result = mSharedPreferences.getInt(identifier, 0)
        if (result == 0) {
            result = mNextDeviceId++
            spedit.putInt("next_device_id", mNextDeviceId)
        }
        spedit.putInt(identifier, result)
        spedit.commit()
        return result
    }

    private fun initializeUSB() {
        val usbMgr = mContext.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return
        mUsbManager = usbMgr

        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(ACTION_USB_PERMISSION)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            mContext.registerReceiver(mUsbBroadcast, filter, Context.RECEIVER_EXPORTED)
        } else {
            mContext.registerReceiver(mUsbBroadcast, filter)
        }

        for (usbDevice in usbMgr.deviceList.values) {
            handleUsbDeviceAttached(usbDevice)
        }
    }

    fun getUSBManager(): UsbManager? = mUsbManager

    private fun shutdownUSB() {
        try {
            mContext.unregisterReceiver(mUsbBroadcast)
        } catch (_: Exception) {
        }
    }

    private fun isHIDDeviceInterface(usbDevice: UsbDevice, usbInterface: UsbInterface): Boolean {
        if (usbInterface.interfaceClass == UsbConstants.USB_CLASS_HID) return true
        return isXbox360Controller(usbDevice, usbInterface) || isXboxOneController(usbDevice, usbInterface)
    }

    private fun isXbox360Controller(usbDevice: UsbDevice, usbInterface: UsbInterface): Boolean {
        val supportedVendors = intArrayOf(
            0x0079, 0x044f, 0x045e, 0x046d, 0x056e, 0x06a3, 0x0738, 0x07ff,
            0x0e6f, 0x0f0d, 0x1038, 0x11c9, 0x12ab, 0x1430, 0x146b, 0x1532,
            0x15e4, 0x162e, 0x1689, 0x1949, 0x1bad, 0x20d6, 0x24c6, 0x2c22,
            0x2dc8, 0x9886,
        )
        return usbInterface.interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC &&
            usbInterface.interfaceSubclass == 93 &&
            (usbInterface.interfaceProtocol == 1 || usbInterface.interfaceProtocol == 129) &&
            usbDevice.vendorId in supportedVendors
    }

    private fun isXboxOneController(usbDevice: UsbDevice, usbInterface: UsbInterface): Boolean {
        val supportedVendors = intArrayOf(
            0x03f0, 0x044f, 0x045e, 0x0738, 0x0b05, 0x0e6f, 0x0f0d, 0x10f5,
            0x1532, 0x20d6, 0x24c6, 0x2dc8, 0x2e24, 0x3537,
        )
        return usbInterface.id == 0 &&
            usbInterface.interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC &&
            usbInterface.interfaceSubclass == 71 &&
            usbInterface.interfaceProtocol == 208 &&
            usbDevice.vendorId in supportedVendors
    }

    private fun handleUsbDeviceAttached(usbDevice: UsbDevice) {
        connectHIDDeviceUSB(usbDevice)
    }

    private fun handleUsbDeviceDetached(usbDevice: UsbDevice) {
        val devices = ArrayList<Int>()
        for (device in mDevicesById.values) {
            if (usbDevice == device.getDevice()) {
                devices.add(device.getId())
            }
        }
        for (id in devices) {
            val device = mDevicesById.remove(id)
            device?.shutdown()
            HIDDeviceDisconnected(id)
        }
    }

    private fun handleUsbDevicePermission(usbDevice: UsbDevice, permissionGranted: Boolean) {
        for (device in mDevicesById.values) {
            if (usbDevice == device.getDevice()) {
                val opened = if (permissionGranted) device.open() else false
                HIDDeviceOpenResult(device.getId(), opened)
            }
        }
    }

    private fun connectHIDDeviceUSB(usbDevice: UsbDevice) {
        synchronized(this) {
            var interfaceMask = 0
            for (interfaceIndex in 0 until usbDevice.interfaceCount) {
                val usbInterface = usbDevice.getInterface(interfaceIndex)
                if (isHIDDeviceInterface(usbDevice, usbInterface)) {
                    val interfaceId = usbInterface.id
                    if ((interfaceMask and (1 shl interfaceId)) != 0) continue
                    interfaceMask = interfaceMask or (1 shl interfaceId)

                    val device = HIDDeviceUSB(this, usbDevice, interfaceIndex)
                    val id = device.getId()
                    mDevicesById[id] = device
                    HIDDeviceConnected(
                        id,
                        device.getIdentifier(),
                        device.getVendorId(),
                        device.getProductId(),
                        device.getSerialNumber(),
                        device.getVersion(),
                        device.getManufacturerName(),
                        device.getProductName(),
                        usbInterface.id,
                        usbInterface.interfaceClass,
                        usbInterface.interfaceSubclass,
                        usbInterface.interfaceProtocol,
                    )
                }
            }
        }
    }

    private fun initializeBluetooth() {
        Log.d(TAG, "Initializing Bluetooth")
        if (Build.VERSION.SDK_INT >= 31 &&
            mContext.packageManager.checkPermission(Manifest.permission.BLUETOOTH_CONNECT, mContext.packageName) != PackageManager.PERMISSION_GRANTED
        ) {
            Log.d(TAG, "Couldn't initialize Bluetooth, missing android.permission.BLUETOOTH_CONNECT")
            return
        }
        if (Build.VERSION.SDK_INT <= 30 &&
            mContext.packageManager.checkPermission(Manifest.permission.BLUETOOTH, mContext.packageName) != PackageManager.PERMISSION_GRANTED
        ) {
            Log.d(TAG, "Couldn't initialize Bluetooth, missing android.permission.BLUETOOTH")
            return
        }
        if (!mContext.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) {
            Log.d(TAG, "Couldn't initialize Bluetooth, this version of Android does not support Bluetooth LE")
            return
        }

        val btMgr = mContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return
        mBluetoothManager = btMgr
        val btAdapter = btMgr.adapter ?: return

        for (device in btAdapter.bondedDevices) {
            Log.d(TAG, "Bluetooth device available: $device")
            if (isSteamController(device)) {
                connectBluetoothDevice(device)
            }
        }

        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            mContext.registerReceiver(mBluetoothBroadcast, filter, Context.RECEIVER_EXPORTED)
        } else {
            mContext.registerReceiver(mBluetoothBroadcast, filter)
        }

        if (mIsChromebook) {
            mHandler = Handler(Looper.getMainLooper())
            mLastBluetoothDevices = ArrayList()
        }
    }

    private fun shutdownBluetooth() {
        try {
            mContext.unregisterReceiver(mBluetoothBroadcast)
        } catch (_: Exception) {
        }
    }

    fun chromebookConnectionHandler() {
        if (!mIsChromebook) return
        val btMgr = mBluetoothManager ?: return
        val last = mLastBluetoothDevices ?: emptyList()

        val disconnected = ArrayList<BluetoothDevice>()
        val connected = ArrayList<BluetoothDevice>()
        val currentConnected = btMgr.getConnectedDevices(BluetoothProfile.GATT)

        for (bluetoothDevice in currentConnected) {
            if (!last.contains(bluetoothDevice)) connected.add(bluetoothDevice)
        }
        for (bluetoothDevice in last) {
            if (!currentConnected.contains(bluetoothDevice)) disconnected.add(bluetoothDevice)
        }

        mLastBluetoothDevices = currentConnected
        for (bluetoothDevice in disconnected) disconnectBluetoothDevice(bluetoothDevice)
        for (bluetoothDevice in connected) connectBluetoothDevice(bluetoothDevice)

        mHandler?.postDelayed({ chromebookConnectionHandler() }, 10000)
    }

    fun connectBluetoothDevice(bluetoothDevice: BluetoothDevice): Boolean {
        Log.v(TAG, "connectBluetoothDevice device=$bluetoothDevice")
        synchronized(this) {
            val existing = mBluetoothDevices[bluetoothDevice]
            if (existing != null) {
                Log.v(TAG, "Steam controller with address $bluetoothDevice already exists, attempting reconnect")
                existing.reconnect()
                return false
            }
            val device = HIDDeviceBLESteamController(this, bluetoothDevice)
            val id = device.getId()
            mBluetoothDevices[bluetoothDevice] = device
            mDevicesById[id] = device
        }
        return true
    }

    fun disconnectBluetoothDevice(bluetoothDevice: BluetoothDevice) {
        synchronized(this) {
            val device = mBluetoothDevices.remove(bluetoothDevice) ?: return
            val id = device.getId()
            mDevicesById.remove(id)
            device.shutdown()
            HIDDeviceDisconnected(id)
        }
    }

    fun isSteamController(bluetoothDevice: BluetoothDevice?): Boolean {
        if (bluetoothDevice == null) return false
        val name = bluetoothDevice.name ?: return false
        return name == "SteamController" && ((bluetoothDevice.type and BluetoothDevice.DEVICE_TYPE_LE) != 0)
    }

    private fun close() {
        shutdownUSB()
        shutdownBluetooth()
        synchronized(this) {
            for (device in mDevicesById.values) {
                device.shutdown()
            }
            mDevicesById.clear()
            mBluetoothDevices.clear()
            HIDDeviceReleaseCallback()
        }
    }

    fun setFrozen(frozen: Boolean) {
        synchronized(this) {
            for (device in mDevicesById.values) {
                device.setFrozen(frozen)
            }
        }
    }

    private fun getDevice(id: Int): HIDDevice? {
        synchronized(this) {
            val result = mDevicesById[id]
            if (result == null) {
                Log.v(TAG, "No device for id: $id")
                Log.v(TAG, "Available devices: ${mDevicesById.keys}")
            }
            return result
        }
    }

    // JNI interface functions
    fun initialize(usb: Boolean, bluetooth: Boolean): Boolean {
        Log.v(TAG, "initialize($usb, $bluetooth)")
        if (usb) initializeUSB()
        if (bluetooth) initializeBluetooth()
        return true
    }

    fun openDevice(deviceID: Int): Boolean {
        Log.v(TAG, "openDevice deviceID=$deviceID")
        val device = getDevice(deviceID)
        if (device == null) {
            HIDDeviceDisconnected(deviceID)
            return false
        }

        val usbDevice = device.getDevice()
        val usbMgr = mUsbManager
        if (usbDevice != null && usbMgr != null && !usbMgr.hasPermission(usbDevice)) {
            HIDDeviceOpenPending(deviceID)
            try {
                val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                if (Build.VERSION.SDK_INT >= 33) {
                    val intent = Intent(ACTION_USB_PERMISSION).setPackage(mContext.packageName)
                    usbMgr.requestPermission(usbDevice, PendingIntent.getBroadcast(mContext, 0, intent, flags))
                } else {
                    usbMgr.requestPermission(
                        usbDevice,
                        PendingIntent.getBroadcast(mContext, 0, Intent(ACTION_USB_PERMISSION), flags),
                    )
                }
            } catch (_: Exception) {
                Log.v(TAG, "Couldn't request permission for USB device $usbDevice")
                HIDDeviceOpenResult(deviceID, false)
            }
            return false
        }

        return try {
            device.open()
        } catch (e: Exception) {
            Log.e(TAG, "Got exception: ${Log.getStackTraceString(e)}")
            false
        }
    }

    fun sendOutputReport(deviceID: Int, report: ByteArray?): Int {
        if (report == null) return -1
        return try {
            val device = getDevice(deviceID)
            if (device == null) {
                HIDDeviceDisconnected(deviceID)
                -1
            } else {
                device.sendOutputReport(report)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Got exception: ${Log.getStackTraceString(e)}")
            -1
        }
    }

    fun sendFeatureReport(deviceID: Int, report: ByteArray?): Int {
        if (report == null) return -1
        return try {
            val device = getDevice(deviceID)
            if (device == null) {
                HIDDeviceDisconnected(deviceID)
                -1
            } else {
                device.sendFeatureReport(report)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Got exception: ${Log.getStackTraceString(e)}")
            -1
        }
    }

    fun getFeatureReport(deviceID: Int, report: ByteArray?): Boolean {
        if (report == null) return false
        return try {
            val device = getDevice(deviceID)
            if (device == null) {
                HIDDeviceDisconnected(deviceID)
                false
            } else {
                device.getFeatureReport(report)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Got exception: ${Log.getStackTraceString(e)}")
            false
        }
    }

    fun closeDevice(deviceID: Int) {
        try {
            Log.v(TAG, "closeDevice deviceID=$deviceID")
            val device = getDevice(deviceID)
            if (device == null) {
                HIDDeviceDisconnected(deviceID)
            } else {
                device.close()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Got exception: ${Log.getStackTraceString(e)}")
        }
    }

    // Native methods (bound via SDL_JAVA_PREFIX = org_libsdl_app_sdl2 in th06_engine.cmake)
    private external fun HIDDeviceRegisterCallback()
    private external fun HIDDeviceReleaseCallback()

    external fun HIDDeviceConnected(
        deviceID: Int,
        identifier: String,
        vendorId: Int,
        productId: Int,
        serial_number: String,
        release_number: Int,
        manufacturer_string: String,
        product_string: String,
        interface_number: Int,
        interface_class: Int,
        interface_subclass: Int,
        interface_protocol: Int,
    )

    external fun HIDDeviceOpenPending(deviceID: Int)
    external fun HIDDeviceOpenResult(deviceID: Int, opened: Boolean)
    external fun HIDDeviceDisconnected(deviceID: Int)
    external fun HIDDeviceInputReport(deviceID: Int, report: ByteArray)
    external fun HIDDeviceFeatureReport(deviceID: Int, report: ByteArray)

    companion object {
        private const val TAG = "hidapi"
        private const val ACTION_USB_PERMISSION = "org.libsdl.app.USB_PERMISSION"

        private var sManager: HIDDeviceManager? = null
        private var sManagerRefCount = 0

        @JvmStatic
        fun acquire(context: Context): HIDDeviceManager {
            if (sManagerRefCount == 0) {
                sManager = HIDDeviceManager(context)
            }
            ++sManagerRefCount
            return sManager!!
        }

        @JvmStatic
        fun release(manager: HIDDeviceManager?) {
            if (manager != null && manager === sManager) {
                --sManagerRefCount
                if (sManagerRefCount == 0) {
                    sManager?.close()
                    sManager = null
                }
            }
        }
    }
}
