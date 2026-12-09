package com.marinov.gametime.logic.bluetooth

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Estado de conexão do controle escolhido nas configurações.
 * Escrito pelo ControllerService; lido pela UI e pela reconciliação da rotação do sistema.
 */
object ControllerState {

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    /**
     * Indica que o serviço já consultou o perfil Bluetooth e reconciliou o estado real.
     * Evita interpretar o valor inicial false (antes de o proxy responder) como desconexão.
     */
    private val _synchronized = MutableStateFlow(false)
    val synchronized: StateFlow<Boolean> = _synchronized.asStateFlow()

    internal fun setConnected(value: Boolean) {
        _connected.value = value
    }

    internal fun setSynchronized(value: Boolean) {
        _synchronized.value = value
    }
}
