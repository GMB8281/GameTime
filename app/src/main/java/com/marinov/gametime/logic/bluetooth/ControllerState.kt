package com.marinov.gametime.logic.bluetooth

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Estado de conexão do controle escolhido nas configurações.
 * Escrito pelo ControllerService; lido pela UI (ex.: para forçar a orientação horizontal).
 */
object ControllerState {

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    internal fun setConnected(value: Boolean) {
        _connected.value = value
    }
}