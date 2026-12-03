package com.jarvis.app.platform

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

object SplendorBleConnector {
    private const val TAG = "SplendorBleConnector"
    
    // Default Hero Splendor XTEC 2.0 MAC address provided by user
    private const val DEFAULT_BIKE_MAC = "88:54:6B:40:CF:F6"

    private val _connectionState = MutableStateFlow<BleConnectionState>(BleConnectionState.Disconnected)
    val connectionState: StateFlow<BleConnectionState> = _connectionState.asStateFlow()

    private val _connectedDeviceName = MutableStateFlow("Splendor XTEC 2.0")
    val connectedDeviceName: StateFlow<String> = _connectedDeviceName.asStateFlow()

    private var bluetoothGatt: BluetoothGatt? = null

    sealed class BleConnectionState {
        object Disconnected : BleConnectionState()
        object Connecting : BleConnectionState()
        object Connected : BleConnectionState()
        data class Error(val message: String) : BleConnectionState()
    }

    @SuppressLint("MissingPermission")
    fun connect(context: Context, macAddress: String = DEFAULT_BIKE_MAC) {
        val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val bluetoothAdapter = bluetoothManager?.adapter
        if (bluetoothAdapter == null || !bluetoothAdapter.isEnabled) {
            _connectionState.value = BleConnectionState.Error("Bluetooth is disabled or unavailable.")
            return
        }

        val targetMac = if (macAddress.isBlank()) DEFAULT_BIKE_MAC else macAddress
        val device: BluetoothDevice = try {
            bluetoothAdapter.getRemoteDevice(targetMac)
        } catch (e: Exception) {
            _connectionState.value = BleConnectionState.Error("Invalid MAC address: ${e.message}")
            return
        }

        disconnect()
        _connectionState.value = BleConnectionState.Connecting
        _connectedDeviceName.value = device.name ?: "Splendor XTEC 2.0"

        bluetoothGatt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } else {
            device.connectGatt(context, false, gattCallback)
        }
        Log.i(TAG, "Initiated BLE connection to Splendor XTEC at $targetMac")
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        try {
            bluetoothGatt?.disconnect()
            bluetoothGatt?.close()
        } catch (e: Exception) {
            Log.e(TAG, "Error disconnecting BLE", e)
        } finally {
            bluetoothGatt = null
            _connectionState.value = BleConnectionState.Disconnected
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                Log.i(TAG, "Connected to Splendor XTEC GATT server.")
                _connectionState.value = BleConnectionState.Connected
                // Discover services
                gatt.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                Log.i(TAG, "Disconnected from Splendor XTEC GATT server.")
                _connectionState.value = BleConnectionState.Disconnected
                bluetoothGatt?.close()
                bluetoothGatt = null
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                Log.i(TAG, "GATT services discovered successfully for Splendor XTEC.")
                // Enumerate and log discovered services for Hero cluster
                gatt.services.forEach { service ->
                    Log.d(TAG, "Discovered Service UUID: ${service.uuid}")
                }
            } else {
                Log.w(TAG, "GATT service discovery failed with status: $status")
            }
        }

        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                Log.d(TAG, "Characteristic read: ${characteristic.uuid}")
            }
        }
    }
}
