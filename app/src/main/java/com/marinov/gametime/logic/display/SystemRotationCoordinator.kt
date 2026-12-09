package com.marinov.gametime.logic.display

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import com.marinov.gametime.logic.bluetooth.ControllerState
import com.marinov.gametime.logic.root.RootAvailability
import com.marinov.gametime.logic.settings.SettingsRepository
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Mantém a trava global de rotação sincronizada com o controle, a preferência e a disponibilidade
 * de root. Vive no processo da aplicação, não na Activity: continua funcionando quando o usuário
 * abre um jogo ou quando a Activity principal é destruída/recriada.
 */
object SystemRotationCoordinator {

    private const val TAG = "GameTimeRotation"

    private val started = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private data class Inputs(
        val rootAvailable: Boolean,
        val controllerConnected: Boolean,
        val controllerStateKnown: Boolean,
        val forceLandscape: Boolean
    )

    /** Deve ser chamado depois de RootAvailability.init() e SettingsRepository.init(). */
    fun start(context: Context) {
        if (!started.compareAndSet(false, true)) return

        val appContext = context.applicationContext
        scope.launch {
            combine(
                RootAvailability.available,
                ControllerState.connected,
                ControllerState.synchronized,
                SettingsRepository.settings
            ) { rootAvailable, connected, controllerStateKnown, settings ->
                Inputs(
                    rootAvailable = rootAvailable,
                    controllerConnected = connected,
                    controllerStateKnown = controllerStateKnown,
                    forceLandscape = settings.forceLandscapeSystem
                )
            }.distinctUntilChanged().collect { state ->
                // O false inicial não representa uma desconexão: aguardamos o serviço consultar o
                // perfil Bluetooth (ou receber um evento ACL real) antes de restaurar qualquer coisa.
                if (!state.controllerStateKnown) return@collect

                try {
                    if (state.controllerConnected && state.forceLandscape) {
                        // Na primeira tentativa, guarda o backup mesmo sem root. Se a permissão de root
                        // chegar depois, a mudança de RootAvailability dispara automaticamente a reaplicação.
                        val hasBackup = SystemRotation.hasBackup(appContext)
                        val canWriteSettings = SystemRotation.canWrite(appContext)
                        if (state.rootAvailable || canWriteSettings || !hasBackup) {
                            SystemRotation.forceLandscape(appContext)
                        }
                    } else if (SystemRotation.hasBackup(appContext)) {
                        // Repetir uma restauração que tenha falhado durante a desconexão sem root.
                        // O backup só é removido depois que a escrita realmente for confirmada.
                        SystemRotation.restoreIfNeeded(appContext)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Falha na reconciliação da rotação global", e)
                }
            }
        }
    }
}
