package com.marinov.gametime.logic.notifications

import android.content.Context
import android.util.Log
import com.marinov.gametime.logic.gaming.GamingMode
import com.marinov.gametime.logic.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/** Mantém o filtro de notificações sincronizado com o modo gaming e a preferência do usuário. */
object DoNotDisturbCoordinator {

    private const val TAG = "GameTimeDnd"

    private data class Inputs(
        val gamingActive: Boolean,
        val stateKnown: Boolean,
        val enabled: Boolean,
        val refreshVersion: Long
    )

    private val started = AtomicBoolean(false)
    private val refreshRequests = MutableStateFlow(0L)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Deve ser chamado depois de SettingsRepository.init() e GamingMode.start(). */
    fun start(context: Context) {
        if (!started.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        scope.launch {
            combine(
                GamingMode.active,
                GamingMode.known,
                SettingsRepository.settings,
                refreshRequests
            ) { gamingActive, stateKnown, settings, refreshVersion ->
                Inputs(
                    gamingActive = gamingActive,
                    stateKnown = stateKnown,
                    enabled = settings.autoDoNotDisturb,
                    refreshVersion = refreshVersion
                )
            }.distinctUntilChanged().collect { state ->
                if (!state.stateKnown) return@collect
                try {
                    DoNotDisturbController.reconcile(
                        appContext,
                        connected = state.gamingActive,
                        enabled = state.enabled
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "Falha ao reconciliar Não Perturbe", e)
                }
            }
        }
    }

    /** Reavalia após o usuário retornar das configurações especiais do Android. */
    fun refresh() {
        refreshRequests.value += 1L
    }
}