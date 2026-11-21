package com.marinov.gametime.logic.bluetooth

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import java.util.Locale

data class BluetoothDeviceInfo(val name: String, val mac: String)

/** a1 — Detecção de dispositivos bluetooth pareados (nome + MAC). */
object BluetoothUtils {

    fun hasConnectPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < 31 || ContextCompat.checkSelfPermission(
            context, Manifest.permission.BLUETOOTH_CONNECT
        ) == PackageManager.PERMISSION_GRANTED

    fun adapter(context: Context): BluetoothAdapter? = try {
        context.getSystemService(BluetoothManager::class.java)?.adapter
    } catch (e: Exception) {
        null
    }

    fun isEnabled(context: Context): Boolean = try {
        adapter(context)?.isEnabled == true
    } catch (e: Exception) {
        false
    }

    fun pairedDevices(context: Context): List<BluetoothDeviceInfo> {
        if (!hasConnectPermission(context)) return emptyList()
        return try {
            adapter(context)?.bondedDevices
                ?.map { device ->
                    val name = try { device.name } catch (e: Exception) { null }
                    BluetoothDeviceInfo(name ?: device.address, device.address)
                }
                ?.sortedBy { it.name.lowercase(Locale.getDefault()) }
                ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }
}