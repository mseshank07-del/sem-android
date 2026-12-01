@file:Suppress("DEPRECATION")

package com.mseshank.sem.data.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.mseshank.sem.protocol.WireFrame
import java.io.Closeable
import java.util.UUID

data class NearbyDevice(val address: String, val name: String, val rssi: Int)
data class BleState(
    val phase: String = "Disconnected", val detail: String = "Scan for a compatible SEM node",
    val devices: List<NearbyDevice> = emptyList(), val ready: Boolean = false,
)

/** Native GATT client. Every operation/callback is serialised on the main handler. */
@SuppressLint("MissingPermission") // Permission checks precede public operations; revocation is caught too.
class BleTransport(private val context: Context) : Closeable {
    companion object {
        val SERVICE: UUID = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e")
        val WRITE: UUID = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e")
        val NOTIFY: UUID = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e")
        private val CCC = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        fun permissions(): Array<String> = if (Build.VERSION.SDK_INT >= 31)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    private val handler = Handler(Looper.getMainLooper())
    private val adapter get() = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val mutableState = MutableStateFlow(BleState())
    val state = mutableState.asStateFlow()
    var onBytes: (ByteArray) -> Unit = {}
    var onReset: () -> Unit = {}
    var onReady: () -> Unit = {}
    private var scanner: BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null
    private var gatt: BluetoothGatt? = null
    private var writeCharacteristic: BluetoothGattCharacteristic? = null
    private var payloadSize = 20
    private data class Write(val bytes: ByteArray, val onWritten: (() -> Unit)? = null)
    private val writes = ArrayDeque<Write>()
    private var writing = false
    private var reconnectAddress: String? = null
    private var retries = 0
    private var operationTimeout: Runnable? = null
    private var retryTask: Runnable? = null
    private var closed = false

    private fun publish(phase: String, detail: String, ready: Boolean = false) {
        mutableState.value = mutableState.value.copy(phase = phase, detail = detail, ready = ready)
    }

    fun available(): Boolean {
        if (closed) return false
        if (permissions().any { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) {
            publish("Permission needed", "Allow Nearby devices (or Location on older Android) to scan")
            return false
        }
        return try {
            if (adapter == null) { publish("Unavailable", "This device has no Bluetooth adapter"); false }
            else if (adapter?.isEnabled != true) { publish("Bluetooth off", "Turn on Bluetooth in phone settings"); false }
            else if (Build.VERSION.SDK_INT < 31 && !legacyLocationEnabled()) {
                publish("Location off", "Enable phone Location for BLE scanning on this Android version"); false
            } else true
        } catch (error: SecurityException) { publish("Permission needed", "Bluetooth permission was revoked"); false }
    }

    private fun legacyLocationEnabled(): Boolean {
        val manager = context.getSystemService(LocationManager::class.java) ?: return false
        return if (Build.VERSION.SDK_INT >= 28) manager.isLocationEnabled
        else manager.isProviderEnabled(LocationManager.GPS_PROVIDER) || manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }

    fun scan() {
        if (!available()) return
        disconnect()
        mutableState.value = BleState("Scanning", "Scanning for 10 seconds…")
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                handler.post {
                    if (scanCallback !== this) return@post
                    try {
                        val device = NearbyDevice(result.device.address, result.scanRecord?.deviceName ?: "SEM node", result.rssi)
                        val devices = (mutableState.value.devices.filterNot { it.address == device.address } + device).sortedByDescending { it.rssi }
                        mutableState.value = mutableState.value.copy(devices = devices)
                    } catch (error: SecurityException) { stopScan(); publish("Permission needed", "Scan permission changed") }
                }
            }
            override fun onScanFailed(errorCode: Int) { handler.post { if (scanCallback === this) { stopScan(); publish("Scan failed", "Bluetooth scan error $errorCode. Wait briefly and retry.") } } }
        }
        scanCallback = callback
        try {
            scanner = adapter?.bluetoothLeScanner
            if (scanner == null) { stopScan(); publish("Bluetooth off", "Enable Bluetooth then retry"); return }
            scanner?.startScan(listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE)).build()),
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
            handler.postDelayed({ if (scanCallback === callback) {
                stopScan()
                publish("Scan finished", if (mutableState.value.devices.isEmpty()) "No compatible node found. Keep it powered, nearby and advertising the SEM service." else "Choose a node below")
            } }, 10_000)
        } catch (error: Exception) { stopScan(); publish("Scan failed", "Bluetooth is unavailable; check permissions and retry") }
    }

    private fun stopScan() {
        try { scanCallback?.let { scanner?.stopScan(it) } } catch (_: SecurityException) { }
        scanCallback = null; scanner = null
    }

    fun connect(address: String) {
        if (!available()) return
        disconnect()
        reconnectAddress = address; retries = 0
        open(address)
    }

    private fun open(address: String) {
        if (!available()) return
        stopScan(); closeGatt()
        publish("Connecting", "Connecting to the selected node…")
        try {
            gatt = adapter?.getRemoteDevice(address)?.connectGatt(context, false, callbacks, BluetoothDevice.TRANSPORT_LE,
                BluetoothDevice.PHY_LE_1M_MASK, handler)
            armTimeout("Connection timed out", 15_000)
        } catch (error: Exception) { failed("Could not connect. Check Bluetooth and permissions.") }
    }

    private val callbacks = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(device: BluetoothGatt, status: Int, newState: Int) {
            if (device !== gatt) return
            if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                failed("Node disconnected (status $status). Saved readings remain available."); return
            }
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                publish("Preparing", "Negotiating transfer size and discovering services…")
                try { if (!device.requestMtu(247)) discover(device) else armTimeout("MTU negotiation timed out", 10_000) }
                catch (_: SecurityException) { failed("Bluetooth permission changed") }
            }
        }
        override fun onMtuChanged(device: BluetoothGatt, mtu: Int, status: Int) {
            if (device !== gatt || state.value.phase != "Preparing") return
            payloadSize = if (status == BluetoothGatt.GATT_SUCCESS) (mtu - 3).coerceIn(20, 180) else 20
            discover(device)
        }
        override fun onServicesDiscovered(device: BluetoothGatt, status: Int) {
            if (device !== gatt) return
            clearTimeout()
            val service = device.getService(SERVICE)
            val notify = service?.getCharacteristic(NOTIFY)
            val writer = service?.getCharacteristic(WRITE)
            val descriptor = notify?.getDescriptor(CCC)
            if (status != BluetoothGatt.GATT_SUCCESS || notify == null || writer == null || descriptor == null ||
                notify.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY == 0 ||
                writer.properties and BluetoothGattCharacteristic.PROPERTY_WRITE == 0) {
                reconnectAddress = null; failed("Incompatible firmware: SEM notify/write service is missing"); return
            }
            writeCharacteristic = writer
            try {
                if (!device.setCharacteristicNotification(notify, true)) { failed("Could not enable notifications"); return }
                val ok = if (Build.VERSION.SDK_INT >= 33)
                    device.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
                else { descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; device.writeDescriptor(descriptor) }
                if (ok) armTimeout("Notification setup timed out", 10_000) else failed("Notification setup was refused")
            } catch (_: SecurityException) { failed("Bluetooth permission changed") }
        }
        override fun onDescriptorWrite(device: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (device !== gatt || descriptor.uuid != CCC) return
            clearTimeout()
            if (status != BluetoothGatt.GATT_SUCCESS) { failed("Notification subscription failed"); return }
            retries = 0
            publish("Connected", "Saving SD-confirmed readings in the background", true)
            onReady()
        }
        override fun onCharacteristicChanged(device: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            if (device === gatt && characteristic.uuid == NOTIFY && state.value.ready) onBytes(value.copyOf())
        }
        override fun onCharacteristicChanged(device: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) onCharacteristicChanged(device, characteristic, characteristic.value ?: byteArrayOf())
        }
        override fun onCharacteristicWrite(device: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (device !== gatt || characteristic.uuid != WRITE || !writing) return
            clearTimeout(); writing = false
            if (status != BluetoothGatt.GATT_SUCCESS) { failed("Command write failed ($status)"); return }
            writes.removeFirstOrNull()?.onWritten?.invoke()
            writeNext()
        }
    }

    private fun discover(device: BluetoothGatt) {
        try { if (device.discoverServices()) armTimeout("Service discovery timed out", 10_000) else failed("Could not discover services") }
        catch (_: SecurityException) { failed("Bluetooth permission changed") }
    }

    fun send(message: String, requireIdle: Boolean = false, onWritten: (() -> Unit)? = null): Boolean {
        if (!state.value.ready) return false
        if (requireIdle && (writing || writes.isNotEmpty())) return false
        val chunks = WireFrame.encode(message).toList().chunked(payloadSize).map { it.toByteArray() }
        if (writes.size + chunks.size > 1_024) { failed("Command queue full; reconnect to retry history"); return false }
        val connection = gatt ?: return false
        chunks.forEachIndexed { index, bytes -> writes.addLast(Write(bytes, onWritten.takeIf { index == chunks.lastIndex })) }
        writeNext()
        return gatt === connection
    }

    private fun writeNext() {
        if (writing || writes.isEmpty() || !state.value.ready) return
        val device = gatt ?: return
        val characteristic = writeCharacteristic ?: return
        try {
            val bytes = writes.first().bytes
            val ok = if (Build.VERSION.SDK_INT >= 33)
                device.writeCharacteristic(characteristic, bytes, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
            else { characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT; characteristic.value = bytes; device.writeCharacteristic(characteristic) }
            if (ok) { writing = true; armTimeout("Command response timed out", 5_000) } else failed("Bluetooth command was refused")
        } catch (_: SecurityException) { failed("Bluetooth permission changed") }
    }

    private fun armTimeout(reason: String, delayMs: Long) {
        clearTimeout()
        operationTimeout = Runnable { failed(reason) }.also { handler.postDelayed(it, delayMs) }
    }
    private fun clearTimeout() { operationTimeout?.let(handler::removeCallbacks); operationTimeout = null }
    private fun failed(reason: String) {
        closeGatt(); onReset()
        val address = reconnectAddress
        if (address != null && !closed && retries < 3) {
            retries++
            publish("Reconnecting", "$reason Retry $retries of 3…")
            retryTask?.let(handler::removeCallbacks)
            retryTask = Runnable { open(address) }.also { handler.postDelayed(it, 2_000L shl (retries - 1)) }
        } else { publish("Disconnected", reason + " Tap Scan or Connect to retry.") }
    }
    private fun closeGatt() {
        clearTimeout(); writes.clear(); writing = false; payloadSize = 20; writeCharacteristic = null
        val old = gatt; gatt = null
        try { old?.disconnect() } catch (_: SecurityException) { }
        try { old?.close() } catch (_: SecurityException) { }
    }
    fun disconnect() {
        stopScan(); reconnectAddress = null; retryTask?.let(handler::removeCallbacks); retryTask = null
        closeGatt(); onReset(); publish("Disconnected", "Receiver stopped. Saved history remains on the phone.")
    }
    override fun close() { closed = true; disconnect(); handler.removeCallbacksAndMessages(null) }
}
