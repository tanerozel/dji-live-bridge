package com.streammydrone.app.osmo

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import java.util.UUID

internal sealed interface OsmoBluetoothEvent {
    /** Nothing can be found or connected, for this reason. */
    data class Unavailable(val reason: OsmoFailure) : OsmoBluetoothEvent
    data class Found(val camera: OsmoFound) : OsmoBluetoothEvent

    /** Connected, and messages go both ways. */
    data object Ready : OsmoBluetoothEvent
    data class Received(val message: OsmoMessage) : OsmoBluetoothEvent
    data object Disconnected : OsmoBluetoothEvent
}

/** The Bluetooth side of a camera, so tests and the demo can stand in for a real one. Main thread only. */
internal interface OsmoBluetooth {
    var onEvent: (OsmoBluetoothEvent) -> Unit

    /** The longest message one write takes. */
    val maxMessage: Int
    fun scan()
    fun stopScan()
    fun connect(camera: OsmoFound)
    fun send(message: OsmoMessage)
    fun disconnect()
}

/**
 * What finding a camera needs. Android 12 has a permission for just that; before it, finding
 * Bluetooth devices counted as knowing the place, though the app never asks where the phone is.
 */
internal val OSMO_PERMISSIONS: List<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
    listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
} else {
    listOf(Manifest.permission.ACCESS_FINE_LOCATION)
}

internal fun hasOsmoPermissions(context: Context): Boolean = OSMO_PERMISSIONS.all {
    ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
}

/**
 * The phone's own Bluetooth. Android does one thing at a time per connection and forgets a request
 * made while another is under way, so [steps] holds the rest until its answer comes.
 */
@SuppressLint("MissingPermission") // [blocked] checks; one taken away meanwhile is caught in [guarded].
internal class OsmoGattBluetooth(context: Context) : OsmoBluetooth {
    override var onEvent: (OsmoBluetoothEvent) -> Unit = {}

    private val context = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val adapter: BluetoothAdapter? get() = context.getSystemService(BluetoothManager::class.java)?.adapter
    private var following = false
    private var scanning = false
    private var scanCallback: ScanCallback? = null

    /** The camera to connect to, while it is wanted. */
    private var wanted: OsmoFound? = null

    /** Cameras seen since the app opened: these connect without another search, also in the background. */
    private val seen = mutableMapOf<String, BluetoothDevice>()
    private var gatt: BluetoothGatt? = null
    private var writers = listOf<BluetoothGattCharacteristic>()
    private var announcedReady = false
    private var discovering = false
    private var attempts = 0
    private var mtu = DEFAULT_MTU
    private val steps = ArrayDeque<(BluetoothGatt) -> Boolean>()
    private var busy = false
    private val readers = mutableMapOf<UUID, OsmoFrameReader>()

    override val maxMessage: Int get() = mtu - WRITE_OVERHEAD

    override fun scan() {
        scanning = true
        run()
    }

    override fun stopScan() {
        scanning = false
        if (wanted == null || gatt != null) endScan()
    }

    override fun connect(camera: OsmoFound) {
        dropGatt()
        attempts = 0
        wanted = camera
        run()
    }

    override fun disconnect() {
        wanted = null
        dropGatt()
        if (!scanning) endScan()
    }

    override fun send(message: OsmoMessage) {
        val writer = writers.firstOrNull() ?: return
        // A phone and camera that agreed only on short writes get the message in parts; it says its own length.
        message.encoded().toList().chunked(maxMessage).forEach { part ->
            enqueue { it.write(writer, part.toByteArray()) }
        }
    }

    /** Why Bluetooth cannot be used now, if so. */
    private fun blocked(): OsmoFailure? {
        val adapter = adapter ?: return OsmoFailure.BLUETOOTH_UNSUPPORTED
        val beforeScanPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.S
        return when {
            !hasOsmoPermissions(context) -> if (beforeScanPermission) OsmoFailure.LOCATION_DENIED else OsmoFailure.BLUETOOTH_DENIED
            !adapter.isEnabled -> OsmoFailure.BLUETOOTH_OFF
            beforeScanPermission && !locationOn() -> OsmoFailure.LOCATION_OFF
            else -> null
        }
    }

    private fun locationOn(): Boolean =
        context.getSystemService(LocationManager::class.java)?.let(LocationManagerCompat::isLocationEnabled) == true

    private fun run() {
        follow()
        val reason = blocked()
        if (reason != null) return onEvent(OsmoBluetoothEvent.Unavailable(reason))
        guarded {
            wanted?.takeIf { gatt == null }?.let { seen[it.id] }?.let(::open)
            if (scanning || (wanted != null && gatt == null)) beginScan()
        }
    }

    /** Goes on when Bluetooth or, on older phones, the location is turned on, and says when Bluetooth goes off. */
    private fun follow() {
        if (following) return
        following = true
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                    val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                    if (state != BluetoothAdapter.STATE_ON && state != BluetoothAdapter.STATE_OFF) return
                    // What Android had going on over Bluetooth is over either way.
                    scanCallback = null
                    seen.clear()
                    dropGatt()
                }
                if (scanning || wanted != null) run()
            }
        }
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) filter.addAction(LocationManager.MODE_CHANGED_ACTION)
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
    }

    private inline fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (error: SecurityException) {
            Log.w(TAG, "Bluetooth permission is gone", error)
            onEvent(OsmoBluetoothEvent.Unavailable(OsmoFailure.BLUETOOTH_DENIED))
        }
    }

    // Finding

    private fun beginScan() {
        if (scanCallback != null) return
        val scanner = adapter?.bluetoothLeScanner ?: return
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) = guarded { found(result) }
            override fun onScanFailed(errorCode: Int) {
                Log.w(TAG, "Bluetooth search failed: $errorCode")
            }
        }
        scanCallback = callback
        // Only DJI's own: without a filter Android stops the search when the screen goes dark.
        val filters = OsmoModel.COMPANIES.map { ScanFilter.Builder().setManufacturerData(it, ByteArray(0)).build() }
        scanner.startScan(filters, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
    }

    private fun endScan() {
        val callback = scanCallback ?: return
        scanCallback = null
        runCatching { adapter?.bluetoothLeScanner?.stopScan(callback) }
    }

    private fun found(result: ScanResult) {
        if (scanCallback == null) return
        val record = result.scanRecord ?: return
        val data = OsmoModel.COMPANIES.firstNotNullOfOrNull(record::getManufacturerSpecificData) ?: return
        val model = OsmoModel.fromAdvertisement(data) ?: return
        val camera = OsmoFound(result.device.address, record.deviceName ?: result.device.name.orEmpty(), model)
        seen[camera.id] = result.device
        if (scanning) onEvent(OsmoBluetoothEvent.Found(camera))
        val target = wanted ?: return
        // The number may have changed, such as after a reset of the camera; then its name still tells.
        val same = camera.id == target.id || (camera.name.isNotEmpty() && camera.name == target.name && model == target.model)
        if (gatt == null && same) {
            if (!scanning) endScan()
            open(result.device)
        }
    }

    // Connecting

    private fun open(device: BluetoothDevice) {
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
    }

    private fun dropGatt() {
        gatt?.let { runCatching { it.disconnect(); it.close() } }
        gatt = null
        writers = emptyList()
        announcedReady = false
        discovering = false
        mtu = DEFAULT_MTU
        steps.clear()
        busy = false
        readers.clear()
    }

    private fun ended(status: Int) {
        val before = announcedReady
        dropGatt()
        val target = wanted ?: return
        Log.i(TAG, "Camera disconnected: $status, was ready: $before")
        if (!before && ++attempts < MAX_ATTEMPTS) {
            // Android often fails the first try for no lasting reason; look for the camera afresh.
            seen.remove(target.id)
            handler.postDelayed({ if (wanted === target && gatt == null) run() }, RETRY_MS)
            return
        }
        wanted = null
        onEvent(OsmoBluetoothEvent.Disconnected)
    }

    /** Android calls these on threads of its own; what is about an older connection is dropped. */
    private fun on(from: BluetoothGatt, action: () -> Unit) {
        handler.post { if (from === gatt) guarded(action) }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(from: BluetoothGatt, status: Int, state: Int) = on(from) {
            if (state == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                // Without a longer one every write is 20 bytes at most.
                if (!from.requestMtu(WANTED_MTU)) discover(from)
                handler.postDelayed({ if (from === gatt) guarded { discover(from) } }, MTU_WAIT_MS)
            } else {
                ended(status)
            }
        }

        override fun onMtuChanged(from: BluetoothGatt, size: Int, status: Int) = on(from) {
            if (status == BluetoothGatt.GATT_SUCCESS) mtu = size
            discover(from)
        }

        override fun onServicesDiscovered(from: BluetoothGatt, status: Int) = on(from) { prepare(from) }

        override fun onDescriptorWrite(from: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) = on(from, ::stepDone)

        override fun onCharacteristicWrite(from: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) =
            on(from, ::stepDone)

        override fun onCharacteristicChanged(from: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) =
            arrived(from, characteristic.uuid, value.copyOf())

        @Deprecated("Android 12 and older call only this one")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(from: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                arrived(from, characteristic.uuid, characteristic.value?.copyOf() ?: return)
            }
        }
    }

    private fun arrived(from: BluetoothGatt, id: UUID, value: ByteArray) = on(from) {
        readers.getOrPut(id, ::OsmoFrameReader).read(value).forEach { onEvent(OsmoBluetoothEvent.Received(it)) }
    }

    private fun discover(from: BluetoothGatt) {
        if (discovering) return
        discovering = true
        if (!from.discoverServices()) ended(BluetoothGatt.GATT_FAILURE)
    }

    /** Asks for everything the camera has to say, then the conversation can begin. */
    private fun prepare(from: BluetoothGatt) {
        val all = from.services.flatMap { it.characteristics }
        writers = all.filter { it.uuid == WRITE_ID }
        if (writers.isEmpty() || all.none { it.uuid == NOTIFY_ID }) return ended(BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED)
        all.filter { it.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0 }
            .forEach { characteristic -> enqueue { it.follow(characteristic) } }
        enqueue {
            announcedReady = true
            onEvent(OsmoBluetoothEvent.Ready)
            false
        }
    }

    // One thing at a time

    /** [step] returns whether an answer from Android will follow; if not, the next one runs at once. */
    private fun enqueue(step: (BluetoothGatt) -> Boolean) {
        steps.addLast(step)
        nextStep()
    }

    private fun stepDone() {
        busy = false
        nextStep()
    }

    private fun nextStep() {
        while (!busy) {
            val gatt = gatt ?: return
            val step = steps.removeFirstOrNull() ?: return
            // Set first: a step may itself send, which must wait behind it.
            busy = true
            val waits = step(gatt)
            if (gatt !== this.gatt) return
            busy = waits
        }
    }

    @Suppress("DEPRECATION")
    private fun BluetoothGatt.follow(characteristic: BluetoothGattCharacteristic): Boolean {
        if (!setCharacteristicNotification(characteristic, true)) return false
        val descriptor = characteristic.getDescriptor(CLIENT_CONFIG_ID) ?: return false
        val value = if (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        } else {
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
        }
        descriptor.value = value
        return writeDescriptor(descriptor)
    }

    @Suppress("DEPRECATION")
    private fun BluetoothGatt.write(characteristic: BluetoothGattCharacteristic, part: ByteArray): Boolean {
        val type = if (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
        val sent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            writeCharacteristic(characteristic, part, type) == BluetoothStatusCodes.SUCCESS
        } else {
            characteristic.writeType = type
            characteristic.value = part
            writeCharacteristic(characteristic)
        }
        if (!sent) Log.w(TAG, "A message to the camera was not taken")
        return sent
    }

    private companion object {
        const val TAG = "OsmoBluetooth"
        val NOTIFY_ID: UUID = UUID.fromString("0000fff4-0000-1000-8000-00805f9b34fb")
        val WRITE_ID: UUID = UUID.fromString("0000fff5-0000-1000-8000-00805f9b34fb")
        val CLIENT_CONFIG_ID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val DEFAULT_MTU = 23
        const val WANTED_MTU = 517
        const val WRITE_OVERHEAD = 3
        const val MTU_WAIT_MS = 3_000L
        const val RETRY_MS = 700L
        const val MAX_ATTEMPTS = 4
    }
}
