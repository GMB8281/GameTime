package com.marinov.gametime.logic.input

/** Transporte físico do controle monitorado. */
enum class ControllerTransport { WIRED }

/**
 * Um controle selecionável no diálogo "Controle" das configurações.
 * [id] é o identificador estável:
 *  - Bluetooth: o MAC do dispositivo (formato legado, sem prefixo);
 *  - Com fio (USB/OTG/dongle): "usb:vendorId:productId" (decimal).
 */
data class ControllerDevice(
    val id: String,
    val name: String,
    val transport: ControllerTransport
)

/**
 * Identificadores de controle. O MAC puro é mantido para Bluetooth por compatibilidade
 * com seleções salvas por versões antigas do app; controles USB usam o prefixo "usb:".
 * O InputDevice.id NÃO é usado como identidade: ele muda a cada reconexão/reboot.
 * Dois controles idênticos (mesmo VID/PID) são tratados como o mesmo controle selecionado.
 */
object ControllerId {
    private const val USB_PREFIX = "usb:"

    fun forUsb(vendorId: Int, productId: Int): String = "$USB_PREFIX$vendorId:$productId"

    fun isUsb(id: String?): Boolean = id != null && id.startsWith(USB_PREFIX)

    /** vendorId to productId, ou null se o id não for um id USB válido. */
    fun usbVendorAndProduct(id: String?): Pair<Int, Int>? {
        if (!isUsb(id)) return null
        val parts = id!!.split(':')
        if (parts.size != 3) return null
        val vendor = parts[1].toIntOrNull() ?: return null
        val product = parts[2].toIntOrNull() ?: return null
        return vendor to product
    }
}