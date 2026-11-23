package com.marinov.gametime.ui.common

import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.marinov.gametime.logic.bluetooth.ControllerState
import com.marinov.gametime.logic.settings.SettingsRepository
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Rotação do PRÓPRIO GameTime (Configurações → Rotação → "GameTime na horizontal").
 * Com a opção ligada e o controle conectado, força a horizontal mesmo com a rotação automática
 * do aparelho travada (SENSOR_LANDSCAPE ignora o bloqueio do usuário e aceita os dois sentidos).
 * A trava do sistema inteiro é outra opção, feita por SystemRotation.
 *
 * Receita anti-"flash" nas telas secundárias:
 *  1) android:screenOrientation="behind" no manifest;
 *  2) [applyControllerOrientationEarly] ANTES de super.onCreate();
 *  3) [bindControllerOrientation] depois de super.onCreate() para seguir o estado ao vivo.
 */
fun Activity.applyControllerOrientationEarly() {
    try {
        applyControllerOrientation(
            ControllerState.connected.value &&
                    SettingsRepository.settings.value.forceLandscapeApp
        )
    } catch (_: Exception) {
        // Nunca impedir a criação da Activity por causa da orientação.
    }
}

/** Chamar em onCreate() de cada Activity do app, logo após super.onCreate(). */
fun AppCompatActivity.bindControllerOrientation() {
    applyControllerOrientationEarly()
    lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.STARTED) {
            combine(
                ControllerState.connected,
                SettingsRepository.settings
            ) { connected, settings ->
                connected && settings.forceLandscapeApp
            }.collect { force -> applyControllerOrientation(force) }
        }
    }
}

private fun Activity.applyControllerOrientation(forceLandscape: Boolean) {
    val target = if (forceLandscape) {
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    } else {
        ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
    if (requestedOrientation != target) requestedOrientation = target
}