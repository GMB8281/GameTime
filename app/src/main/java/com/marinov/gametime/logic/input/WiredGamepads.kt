package com.marinov.gametime.logic.input

import android.content.Context
import android.hardware.input.InputManager
import android.hardware.usb.UsbManager
import android.view.InputDevice
import com.marinov.gametime.R
import java.util.Locale

/**
 * Controles com fio (USB/OTG — inclui dongles 2,4 GHz, que o sistema enxerga como USB).
 *
 * Um controle é "com fio" quando existe um InputDevice de gamepad cujo par
 * vendorId/productId corresponde a um UsbDevice anexado agora (UsbManager.deviceList,
 * que não exige permissão). Isso separa com fio dos gamepads Bluetooth HID, que também
 * aparecem como InputDevice mas não estão na lista USB.
 *
 * Nenhuma permissão de USB é necessária: apenas enumeramos dispositivos, nunca os abrimos.
 */
object WiredGamepads {

    /** Controles com fio conectados agora, prontos para o diálogo de seleção. */
    fun connected(context: Context): List<ControllerDevice> {
        val usbDevices = try {
            context.getSystemService(UsbManager::class.java)?.deviceList?.values?.toList()
        } catch (_: Exception) {
            null
        } ?: return emptyList()
        if (usbDevices.isEmpty()) return emptyList()

        val im = context.getSystemService(InputManager::class.java) ?: return emptyList()
        val result = LinkedHashMap<String, ControllerDevice>()
        for (deviceId in im.inputDeviceIds) {
            val device = try {
                InputDevice.getDevice(deviceId)
            } catch (_: Exception) {
                null
            } ?: continue
            if (!isGamepad(device)) continue
            val usb = usbDevices.firstOrNull {
                it.vendorId == device.vendorId && it.productId == device.productId
            } ?: continue
            val id = ControllerId.forUsb(device.vendorId, device.productId)
            if (result.containsKey(id)) continue
            val name = device.name?.takeIf { it.isNotBlank() }
                ?: try {
                    usb.productName?.takeIf { it.isNotBlank() }
                } catch (_: Exception) {
                    null
                }
                ?: context.getString(R.string.controller_wired_fallback_name)
            result[id] = ControllerDevice(id, name, ControllerTransport.WIRED)
        }
        return result.values.sortedBy { it.name.lowercase(Locale.getDefault()) }
    }

    /**
     * O controle USB selecionado está conectado agora?
     * Exige as duas confirmações: presença no barramento USB (some imediatamente ao unplugar)
     * e o InputDevice de gamepad correspondente (só existe quando o driver HID terminou de bindar).
     */
    fun isConnected(context: Context, id: String?): Boolean {
        val (vendor, product) = ControllerId.usbVendorAndProduct(id) ?: return false
        val usbPresent = try {
            context.getSystemService(UsbManager::class.java)?.deviceList?.values
                ?.any { it.vendorId == vendor && it.productId == product } == true
        } catch (_: Exception) {
            false
        }
        if (!usbPresent) return false
        val im = context.getSystemService(InputManager::class.java) ?: return false
        return im.inputDeviceIds.any { deviceId ->
            val device = try {
                InputDevice.getDevice(deviceId)
            } catch (_: Exception) {
                null
            }
            device != null && isGamepad(device) &&
                    device.vendorId == vendor && device.productId == product
        }
    }

    /** Gamepad/joystick real (descarta teclados puros, touch, virtuais e botões internos). */
    fun isGamepad(device: InputDevice): Boolean {
        if (device.isVirtual) return false
        val sources = device.sources
        val gamepad = (sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
        val joystick = (sources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
        return gamepad || joystick
    }
}