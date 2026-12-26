package com.marinov.gametime.logic.display

import android.content.Context
import android.util.Log
import com.marinov.gametime.logic.bluetooth.ControllerState
import com.marinov.gametime.logic.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Mantém a trava global de rotação sincronizada com o controle, a preferência e WRITE_SETTINGS.
 * Vive no processo da aplicação e não depende de root.
 */
object SystemRotationCoordinator {

    private const val TAG = "GameTimeRotation"

    private val started = AtomicBoolean(false)
    private val refreshRequests = MutableStateFlow(0L)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private data class Inputs(
        val controllerConnected: Boolean,
        val controllerStateKnown: Boolean,
        val forceLandscape: Boolean,
        val refreshVersion: Long
    )

    /** Deve ser chamado depois de SettingsRepository.init(). */
    fun start(context: Context) {
        if (!started.compareAndSet(false, true)) return

        val appContext = context.applicationContext
        scope.launch {
            combine(
                ControllerState.connected,
                ControllerState.synchronized,
                SettingsRepository.settings,
                refreshRequests
            ) { connected, controllerStateKnown, settings, refreshVersion ->
                Inputs(
                    controllerConnected = connected,
                    controllerStateKnown = controllerStateKnown,
                    forceLandscape = settings.forceLandscapeSystem,
                    refreshVersion = refreshVersion
                )
            }.distinctUntilChanged().collect { state ->
                // O false inicial não representa uma desconexão: aguardamos a consulta Bluetooth.
                if (!state.controllerStateKnown) return@collect

                try {
                    if (state.controllerConnected && state.forceLandscape) {
                        // Não cria backup nem altera nada sem WRITE_SETTINGS. Se a permissão chegar
                        // depois, refresh() reaplica a trava usando o estado real do sistema.
                        if (SystemRotation.canWrite(appContext) || SystemRotation.hasBackup(appContext)) {
                            SystemRotation.forceLandscape(appContext)
                        }
                    } else if (SystemRotation.hasBackup(appContext)) {
                        // O backup só é removido depois que a restauração for confirmada.
                        SystemRotation.restoreIfNeeded(appContext)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Falha na reconciliação da rotação global", e)
                }
            }
        }
    }

    /** Reavalia após o usuário retornar das configurações especiais do Android. */
    fun refresh() {
        refreshRequests.value += 1L
    }
}
