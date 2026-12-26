package com.marinov.gametime.logic.display

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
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
 *
 * Dois mecanismos extras garantem a reaplicação após acordar/desbloquear:
 *  - receiver de ACTION_USER_PRESENT (reaplica no unlock, com retries para vencer a keyguard);
 *  - watchdog (ContentObserver) em ACCELEROMETER_ROTATION/USER_ROTATION: enquanto a trava
 *    deveria estar ativa, reafirma o alvo persistido SEMPRE que o sistema o resetar,
 *    não importa em que momento isso aconteça.
 */
object SystemRotationCoordinator {
    private const val TAG = "GameTimeRotation"

    private val started = AtomicBoolean(false)
    private val refreshRequests = MutableStateFlow(0L)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var unlockReceiverRegistered = false
    private var rotationObserverRegistered = false
    private var reassertPending = false

    private val unlockRetry = Runnable { refresh() }
    private val reassertRunnable = Runnable {
        reassertPending = false
        refresh()
    }

    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_USER_PRESENT) onDeviceUnlocked()
        }
    }

    /** Watchdog: qualquer reset da rotação pelo sistema/OEM dispara uma reafirmação. */
    private val rotationObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            if (reassertPending) return
            reassertPending = true
            mainHandler.postDelayed(reassertRunnable, 150L)
        }
    }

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

        // USER_PRESENT é broadcast protegido do sistema → EXPORTED é seguro e garante a entrega.
        if (!unlockReceiverRegistered) {
            ContextCompat.registerReceiver(
                appContext,
                unlockReceiver,
                IntentFilter(Intent.ACTION_USER_PRESENT),
                ContextCompat.RECEIVER_EXPORTED
            )
            unlockReceiverRegistered = true
        }

        if (!rotationObserverRegistered) {
            val resolver = appContext.contentResolver
            resolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.ACCELEROMETER_ROTATION),
                true,
                rotationObserver
            )
            resolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.USER_ROTATION),
                true,
                rotationObserver
            )
            rotationObserverRegistered = true
        }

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

    /**
     * Dispositivo desbloqueado: reaplica a horizontal (se controle conectado + opção ligada).
     * A reconciliação já filtra o estado; os atrasos cobrem o reset de rotação da keyguard.
     * O watchdog cobre qualquer reset que aconteça depois destes atrasos.
     */
    private fun onDeviceUnlocked() {
        mainHandler.removeCallbacks(unlockRetry)
        refresh()
        mainHandler.postDelayed(unlockRetry, 300L)
        mainHandler.postDelayed(unlockRetry, 900L)
        mainHandler.postDelayed(unlockRetry, 1800L)
    }

    /** Reavalia após o usuário retornar das configurações especiais do Android. */
    fun refresh() {
        refreshRequests.value += 1L
    }
}