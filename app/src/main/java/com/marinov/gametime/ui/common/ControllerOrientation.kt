package com.marinov.gametime.ui.common

import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.marinov.gametime.logic.bluetooth.ControllerState
import kotlinx.coroutines.launch

/**
 * Com o controle conectado, força a tela na horizontal — mesmo com a rotação automática
 * do aparelho travada (SENSOR_LANDSCAPE ignora o bloqueio de rotação do usuário e permite
 * os dois sentidos da horizontal). Ao desconectar, volta ao comportamento normal do sistema.
 *
 * Chamar em onCreate() de cada Activity do app.
 */
fun AppCompatActivity.bindControllerOrientation() {
    // Aplica já o estado atual, antes do primeiro frame, para evitar um "pulo" de orientação.
    applyControllerOrientation(ControllerState.connected.value)
    lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.STARTED) {
            ControllerState.connected.collect { connected ->
                applyControllerOrientation(connected)
            }
        }
    }
}

private fun Activity.applyControllerOrientation(connected: Boolean) {
    val target = if (connected) {
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    } else {
        ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
    if (requestedOrientation != target) requestedOrientation = target
}