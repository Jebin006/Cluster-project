package com.visteon.vista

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
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import java.util.Locale
import java.util.UUID

class BleManager(private val context: Context) {

    companion object {
        const val DEVICE_NAME = "ClusterPi"
        private const val SCAN_TIMEOUT_MS = 10_000L
        private const val MTU_TIMEOUT_MS = 2_000L
        private const val REQUESTED_MTU = 128

        val SERVICE_UUID: UUID =
            UUID.fromString("12345678-1234-5678-1234-56789abcdef0")

        val FUEL_UUID: UUID =
            UUID.fromString("12345678-1234-5678-1234-56789abcdef1")

        val BATTERY_UUID: UUID =
            UUID.fromString("12345678-1234-5678-1234-56789abcdef2")

        val NAVIGATION_UUID: UUID =
            UUID.fromString("12345678-1234-5678-1234-56789abcdef3")

        val THEME_UUID: UUID =
            UUID.fromString("12345678-1234-5678-1234-56789abcdef4")

        val CCCD_UUID: UUID =
            UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }

    private val bluetoothManager =
        context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager

    private val adapter: BluetoothAdapter?
        get() = bluetoothManager.adapter

    private val mainHandler = Handler(Looper.getMainLooper())
    private val writeLock = Any()

    private var gatt: BluetoothGatt? = null
    private var activeScanner: BluetoothLeScanner? = null
    private var isScanning = false

    private var fuelCharacteristic: BluetoothGattCharacteristic? = null
    private var batteryCharacteristic: BluetoothGattCharacteristic? = null
    private var navigationCharacteristic: BluetoothGattCharacteristic? = null
    private var themeCharacteristic: BluetoothGattCharacteristic? = null

    private var isGattBusy = false
    private var servicesDiscoveryStarted = false
    private var pendingThemePayload: String? = null
    private var pendingNavigationPayload: String? = null
    private var pendingTelemetryPayload: String? = null

    var onConnectionChanged: ((Boolean) -> Unit)? = null
    var onFuelReceived: ((Float) -> Unit)? = null
    var onBatteryReceived: ((Float, String) -> Unit)? = null
    var onMessage: ((String) -> Unit)? = null
    var onServicesReady: (() -> Unit)? = null

    private val scanTimeoutRunnable = Runnable {
        if (isScanning) {
            stopScan()
            postMessage("$DEVICE_NAME not found (scan timed out)")
        }
    }

    private val mtuTimeoutRunnable = Runnable {
        val currentGatt = gatt ?: return@Runnable
        postMessage("MTU timeout, discovering services...")
        discoverServicesOnce(currentGatt)
    }

    fun hasBluetoothConnectPermission(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
    }

    fun hasBluetoothScanPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_SCAN
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun hasRequiredBluetoothPermissions(): Boolean {
        return hasBluetoothConnectPermission() && hasBluetoothScanPermission()
    }

    fun requiredBluetoothPermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT
            )
        } else {
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun connectToClusterPi(): Boolean {
        if (!hasBluetoothConnectPermission()) {
            postMessage("Bluetooth connect permission not granted")
            return false
        }

        val bluetoothAdapter = adapter
        if (bluetoothAdapter == null || !bluetoothAdapter.isEnabled) {
            postMessage("Bluetooth is disabled or unavailable")
            return false
        }

        if (gatt != null) {
            postMessage("Already connected or connecting to $DEVICE_NAME")
            return true
        }

        val pairedDevice: BluetoothDevice? = try {
            bluetoothAdapter.bondedDevices?.firstOrNull {
                it.name == DEVICE_NAME
            }
        } catch (_: SecurityException) {
            postMessage("Bluetooth permission denied")
            return false
        }

        if (pairedDevice != null) {
            postMessage("Connecting to paired $DEVICE_NAME...")
            return connectGattDevice(pairedDevice)
        }

        return startBleScan(bluetoothAdapter)
    }

    @SuppressLint("MissingPermission")
    private fun startBleScan(bluetoothAdapter: BluetoothAdapter): Boolean {
        if (!hasBluetoothScanPermission()) {
            postMessage("Bluetooth scan permission not granted")
            return false
        }

        if (isScanning) {
            postMessage("Scanning for $DEVICE_NAME...")
            return true
        }

        val scanner = bluetoothAdapter.bluetoothLeScanner
        if (scanner == null) {
            postMessage("BLE scanner unavailable")
            return false
        }

        val filters = listOf(
            ScanFilter.Builder()
                .setDeviceName(DEVICE_NAME)
                .build(),
            ScanFilter.Builder()
                .setServiceUuid(ParcelUuid(SERVICE_UUID))
                .build()
        )

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        return try {
            activeScanner = scanner
            isScanning = true
            mainHandler.removeCallbacks(scanTimeoutRunnable)
            mainHandler.postDelayed(scanTimeoutRunnable, SCAN_TIMEOUT_MS)
            scanner.startScan(filters, settings, scanCallback)
            postMessage("Scanning for $DEVICE_NAME...")
            true
        } catch (_: SecurityException) {
            isScanning = false
            activeScanner = null
            mainHandler.removeCallbacks(scanTimeoutRunnable)
            postMessage("Bluetooth scan permission denied")
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        mainHandler.removeCallbacks(scanTimeoutRunnable)
        if (!isScanning) return
        isScanning = false

        val scanner = activeScanner ?: adapter?.bluetoothLeScanner
        activeScanner = null

        if (scanner != null && hasBluetoothScanPermission()) {
            try {
                scanner.stopScan(scanCallback)
            } catch (_: SecurityException) {
                // Ignore if permission was revoked during teardown
            }
        }
    }

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
            if (!isScanning) return

            stopScan()
            val name = try {
                device.name ?: DEVICE_NAME
            } catch (_: SecurityException) {
                DEVICE_NAME
            }
            postMessage("Found $name, connecting...")
            connectGattDevice(device)
        }

        override fun onScanFailed(errorCode: Int) {
            stopScan()
            postMessage("BLE scan failed (code $errorCode)")
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectGattDevice(device: BluetoothDevice): Boolean {
        if (!hasBluetoothConnectPermission()) {
            postMessage("Bluetooth connect permission not granted")
            return false
        }

        return try {
            resetGattState()
            gatt = device.connectGatt(
                context,
                false,
                gattCallback,
                BluetoothDevice.TRANSPORT_LE
            )
            gatt != null
        } catch (_: SecurityException) {
            postMessage("Bluetooth connection permission denied")
            false
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(
            bluetoothGatt: BluetoothGatt,
            status: Int,
            newState: Int
        ) {
            if (status == BluetoothGatt.GATT_SUCCESS &&
                newState == BluetoothProfile.STATE_CONNECTED
            ) {
                synchronized(writeLock) {
                    servicesDiscoveryStarted = false
                }
                postConnectionChanged(true)
                postMessage("Connected to $DEVICE_NAME")
                try {
                    mainHandler.removeCallbacks(mtuTimeoutRunnable)
                    val mtuRequested = bluetoothGatt.requestMtu(REQUESTED_MTU)
                    if (mtuRequested) {
                        mainHandler.postDelayed(mtuTimeoutRunnable, MTU_TIMEOUT_MS)
                    } else {
                        discoverServicesOnce(bluetoothGatt)
                    }
                } catch (_: SecurityException) {
                    postMessage("Bluetooth permission denied during MTU/service discovery")
                    discoverServicesOnce(bluetoothGatt)
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED ||
                status != BluetoothGatt.GATT_SUCCESS
            ) {
                resetGattState()
                try {
                    bluetoothGatt.close()
                } catch (_: SecurityException) {
                    // Ignore
                }
                if (gatt === bluetoothGatt) gatt = null
                postConnectionChanged(false)
                postMessage("Disconnected from $DEVICE_NAME")
            }
        }

        override fun onMtuChanged(
            bluetoothGatt: BluetoothGatt,
            mtu: Int,
            status: Int
        ) {
            mainHandler.removeCallbacks(mtuTimeoutRunnable)
            if (status == BluetoothGatt.GATT_SUCCESS) {
                postMessage("Connected (MTU $mtu)")
            } else {
                postMessage("MTU request fallback (status $status)")
            }
            discoverServicesOnce(bluetoothGatt)
        }

        override fun onServicesDiscovered(
            bluetoothGatt: BluetoothGatt,
            status: Int
        ) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                postMessage("BLE service discovery failed")
                return
            }

            val service = bluetoothGatt.getService(SERVICE_UUID)
            if (service == null) {
                postMessage("VISTA service not found")
                return
            }

            fuelCharacteristic = service.getCharacteristic(FUEL_UUID)
            batteryCharacteristic = service.getCharacteristic(BATTERY_UUID)
            navigationCharacteristic = service.getCharacteristic(NAVIGATION_UUID)
            themeCharacteristic = service.getCharacteristic(THEME_UUID)

            synchronized(writeLock) {
                isGattBusy = true
            }

            val subscribedFuel = if (fuelCharacteristic != null) {
                enableNotifications(bluetoothGatt, fuelCharacteristic)
            } else {
                false
            }

            if (subscribedFuel) {
                postMessage("Subscribing to VISTA sensors...")
                return
            }

            val subscribedBattery = if (batteryCharacteristic != null) {
                enableNotifications(bluetoothGatt, batteryCharacteristic)
            } else {
                false
            }

            if (!subscribedBattery) {
                finishServiceSetup()
            }
        }

        override fun onDescriptorWrite(
            bluetoothGatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            val charUuid = descriptor.characteristic?.uuid

            if (charUuid == FUEL_UUID) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    val subscribedBattery = if (batteryCharacteristic != null) {
                        enableNotifications(bluetoothGatt, batteryCharacteristic)
                    } else {
                        false
                    }
                    if (!subscribedBattery) {
                        finishServiceSetup()
                    }
                } else {
                    postMessage("Fuel notification setup failed")
                    finishServiceSetup()
                }
            } else if (charUuid == BATTERY_UUID) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    postMessage("Battery notification setup failed")
                }
                finishServiceSetup()
            } else {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    postMessage("Notification setup failed")
                }
                finishServiceSetup()
            }
        }

        override fun onCharacteristicWrite(
            bluetoothGatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            synchronized(writeLock) {
                isGattBusy = false
            }
            drainPendingWrite()
        }

        override fun onCharacteristicChanged(
            bluetoothGatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            handleSensorData(characteristic.uuid, value)
        }

        @Deprecated("Deprecated by Android API")
        override fun onCharacteristicChanged(
            bluetoothGatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            @Suppress("DEPRECATION")
            handleSensorData(
                characteristic.uuid,
                characteristic.value ?: return
            )
        }
    }

    private fun finishServiceSetup() {
        synchronized(writeLock) {
            isGattBusy = false
        }
        postMessage("VISTA sensors ready")
        mainHandler.post {
            onServicesReady?.invoke()
        }
        drainPendingWrite()
    }

    @SuppressLint("MissingPermission")
    private fun enableNotifications(
        bluetoothGatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic?
    ): Boolean {
        if (characteristic == null) return false

        if (!hasBluetoothConnectPermission()) {
            postMessage("Bluetooth permission not granted")
            return false
        }

        return try {
            val enabled = bluetoothGatt.setCharacteristicNotification(
                characteristic,
                true
            )
            if (!enabled) {
                postMessage("Could not enable sensor notifications")
                return false
            }

            val descriptor = characteristic.getDescriptor(CCCD_UUID) ?: return false

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val result = bluetoothGatt.writeDescriptor(
                    descriptor,
                    BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                )
                result == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                @Suppress("DEPRECATION")
                bluetoothGatt.writeDescriptor(descriptor)
            }
        } catch (_: SecurityException) {
            postMessage("Bluetooth permission denied")
            false
        }
    }

    fun sendTheme(mode: String): Boolean {
        if (gatt == null || themeCharacteristic == null) return false
        if (!hasBluetoothConnectPermission()) return false

        val payload = if (mode.equals("SPORT", ignoreCase = true)) "SPORT" else "ECO"
        synchronized(writeLock) {
            pendingThemePayload = payload
        }
        return drainPendingWrite()
    }

    fun sendTelemetry(
        speedKmh: Int,
        tripDistanceKm: Float,
        avgSpeedKmh: Int,
        leftIndicator: Boolean,
        rightIndicator: Boolean,
        speedLimitKmh: Int
    ): Boolean {
        if (gatt == null || navigationCharacteristic == null) return false
        if (!hasBluetoothConnectPermission()) return false

        val payload =
            "T|$speedKmh|${"%.1f".format(Locale.US, tripDistanceKm)}|$avgSpeedKmh|${if (leftIndicator) 1 else 0}|${if (rightIndicator) 1 else 0}|$speedLimitKmh"
        synchronized(writeLock) {
            pendingTelemetryPayload = payload
        }
        return drainPendingWrite()
    }

    fun sendNavigation(
        code: String,
        distanceText: String,
        roadOrInstruction: String
    ): Boolean {
        if (gatt == null || navigationCharacteristic == null) return false
        if (!hasBluetoothConnectPermission()) return false

        val payload = "N|$code|$distanceText|${roadOrInstruction.take(16)}"
        synchronized(writeLock) {
            pendingNavigationPayload = payload
        }
        return drainPendingWrite()
    }

    fun clearNavigation(): Boolean {
        return sendNavigation("X", "", "")
    }

    private fun drainPendingWrite(): Boolean {
        val targetGatt = gatt ?: return false
        if (!hasBluetoothConnectPermission()) return false

        while (true) {
            var busy = false
            var nextPair: Pair<BluetoothGattCharacteristic, String>? = null

            synchronized(writeLock) {
                if (isGattBusy) {
                    busy = true
                } else {
                    val themeChar = themeCharacteristic
                    val navChar = navigationCharacteristic

                    when {
                        pendingThemePayload != null && themeChar != null -> {
                            val payload = pendingThemePayload!!
                            pendingThemePayload = null
                            isGattBusy = true
                            nextPair = themeChar to payload
                        }

                        pendingNavigationPayload != null && navChar != null -> {
                            val payload = pendingNavigationPayload!!
                            pendingNavigationPayload = null
                            isGattBusy = true
                            nextPair = navChar to payload
                        }

                        pendingTelemetryPayload != null && navChar != null -> {
                            val payload = pendingTelemetryPayload!!
                            pendingTelemetryPayload = null
                            isGattBusy = true
                            nextPair = navChar to payload
                        }
                    }
                }
            }

            if (busy) return true
            val pair = nextPair ?: return true

            val started = writeCharacteristicCompat(
                targetGatt,
                pair.first,
                pair.second.toByteArray(Charsets.UTF_8)
            )
            if (started) {
                return true
            }

            var hasMore = false
            synchronized(writeLock) {
                isGattBusy = false
                hasMore = pendingThemePayload != null ||
                    pendingNavigationPayload != null ||
                    pendingTelemetryPayload != null
            }
            if (!hasMore) {
                return false
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun writeCharacteristicCompat(
        bluetoothGatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        bytes: ByteArray
    ): Boolean {
        return try {
            val writeType =
                if ((characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) {
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                } else {
                    BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                bluetoothGatt.writeCharacteristic(
                    characteristic,
                    bytes,
                    writeType
                ) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                characteristic.value = bytes
                characteristic.writeType = writeType
                @Suppress("DEPRECATION")
                bluetoothGatt.writeCharacteristic(characteristic)
            }
        } catch (_: SecurityException) {
            postMessage("Bluetooth write permission denied")
            false
        }
    }

    private fun handleSensorData(uuid: UUID, bytes: ByteArray) {
        val message = bytes.toString(Charsets.UTF_8).trim()

        when (uuid) {
            FUEL_UUID -> {
                val percentage = message
                    .removeSuffix("%")
                    .trim()
                    .toFloatOrNull()

                if (percentage != null) {
                    val clamped = percentage.coerceIn(0f, 100f)
                    mainHandler.post {
                        onFuelReceived?.invoke(clamped)
                    }
                }
            }

            BATTERY_UUID -> {
                val parts = message.split("|", limit = 2)

                val percentage = parts.getOrNull(0)
                    ?.trim()
                    ?.removeSuffix("%")
                    ?.removeSuffix("V")
                    ?.trim()
                    ?.toFloatOrNull()

                val status = parts.getOrNull(1)
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: "UNKNOWN"

                if (percentage != null) {
                    val clamped = percentage.coerceIn(0f, 100f)
                    mainHandler.post {
                        onBatteryReceived?.invoke(clamped, status)
                    }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun discoverServicesOnce(bluetoothGatt: BluetoothGatt) {
        val shouldDiscover = synchronized(writeLock) {
            if (servicesDiscoveryStarted) {
                false
            } else {
                servicesDiscoveryStarted = true
                true
            }
        }
        if (!shouldDiscover) return
        if (!hasBluetoothConnectPermission()) return

        try {
            if (!bluetoothGatt.discoverServices()) {
                postMessage("Failed to start service discovery")
            }
        } catch (_: SecurityException) {
            postMessage("Bluetooth permission denied during service discovery")
        }
    }

    private fun resetGattState() {
        mainHandler.removeCallbacks(mtuTimeoutRunnable)
        synchronized(writeLock) {
            isGattBusy = false
            servicesDiscoveryStarted = false
            pendingThemePayload = null
            pendingNavigationPayload = null
            pendingTelemetryPayload = null
        }
        fuelCharacteristic = null
        batteryCharacteristic = null
        navigationCharacteristic = null
        themeCharacteristic = null
    }

    private fun postConnectionChanged(connected: Boolean) {
        mainHandler.post {
            onConnectionChanged?.invoke(connected)
        }
    }

    private fun postMessage(message: String) {
        mainHandler.post {
            onMessage?.invoke(message)
        }
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        stopScan()
        if (!hasBluetoothConnectPermission()) return

        try {
            gatt?.disconnect()
        } catch (_: SecurityException) {
            // Ignore
        }
    }

    @SuppressLint("MissingPermission")
    fun close() {
        stopScan()
        resetGattState()
        if (!hasBluetoothConnectPermission()) {
            gatt = null
            return
        }

        try {
            gatt?.close()
        } catch (_: SecurityException) {
            // Ignore
        } finally {
            gatt = null
        }
    }
}
