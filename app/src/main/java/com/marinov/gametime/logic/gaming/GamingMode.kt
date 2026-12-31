package com.marinov.gametime.logic.gaming

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.marinov.gametime.logic.bluetooth.ControllerState
import com.marinov.gametime.logic.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Estado único do "Modo gaming".
 *
 * ativo = ativação manual OU (controle conectado E não suprimido pelo usuário).
 *
 * - Conectar o controle ABSORVE a ativação manual (o controle passa a comandar o modo).
 * - Desconectar com "Manter modo gaming ao desconectar" ligado faz um LATCH manual:
 *   o modo continua ativo e NENHUM efeito de desconexão é executado.
 * - "Desativar modo gaming" com o controle ainda conectado suprime o modo até a
 *   próxima reconexão (a supressão é zerada em qualquer borda de conexão).
 *
 * Todas as transições são atômicas (@Synchronized + cópia única do estado), para que
 * os coordenadores (rotação/DND/overlay) nunca vejam um "false" intermediário durante
 * o latch — isso evita restaurar/reaplicar a trava de rotação e corromper o backup.
 *
 * [known] = manual OU estado do controle já sincronizado pelo serviço. Enquanto não
 * conhecido, os coordenadores aguardam (mesma proteção anti-flicker de antes).
 */
object GamingMode {

    /** Chave do tile fixo "Modo gaming" na grade e no overlay. */
    const val TILE_KEY = "gametime_gaming_mode_tile"

    private const val PREFS = "gametime_gaming_mode"
    private const val KEY_MANUAL = "manual_active"

    private data class Internal(
        val manual: Boolean = false,
        val controller: Boolean = false,
        val suppressed: Boolean = false
    ) {
        val active: Boolean get() = manual || (controller && !suppressed)
    }

    private val started = AtomicBoolean(false)
    private lateinit var prefs: SharedPreferences

    private var state = Internal()

    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    private val _known = MutableStateFlow(false)
    val known: StateFlow<Boolean> = _known.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val isActive: Boolean get() = _active.value

    /** Deve ser chamado depois de SettingsRepository.init(). Idempotente. */
    fun start(context: Context) {
        if (!started.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        synchronized(this) {
            state = state.copy(manual = prefs.getBoolean(KEY_MANUAL, false))
            publish()
        }
        // Espelha o estado real do controle (robustez após morte/recriação do processo:
        // o receiver pode não reemitir evento se o estado persistido já bater).
        scope.launch {
            var lastController: Boolean? = null
            combine(
                ControllerState.connected,
                ControllerState.synchronized
            ) { connected, known -> connected to known }
                .collect { (connected, known) ->
                    publish()
                    if (!known) return@collect
                    if (lastController != connected) {
                        lastController = connected
                        if (connected) {
                            noteControllerConnected()
                        } else {
                            noteControllerDisconnected(
                                SettingsRepository.settings.value.keepGamingModeOnDisconnect
                            )
                        }
                    }
                }
        }
    }

    /** Borda de conexão: o controle assume o comando (absorve o manual, limpa supressão). */
    @Synchronized
    fun noteControllerConnected() {
        state = Internal(manual = false, controller = true, suppressed = false)
        persistManual(false)
        publish()
    }

    /**
     * Borda de desconexão. Retorna true se os efeitos de desconexão devem ser INIBIDOS
     * (opção "manter modo gaming" ligada e o modo estava ativo → latch manual).
     * Idempotente: pode ser chamado pelo receiver e pelo espelho de ControllerState.
     */
    @Synchronized
    fun noteControllerDisconnected(keep: Boolean): Boolean {
        val wasActive = state.active
        val inhibit = keep && wasActive
        state = Internal(
            manual = state.manual || inhibit,
            controller = false,
            suppressed = false
        )
        persistManual(state.manual)
        publish()
        return inhibit
    }

    /**
     * Toggle manual (tile da tela Início / overlay). Atualiza o estado de forma síncrona
     * e dispara o mesmo pipeline dos eventos do controle em IO.
     * Retorna o novo estado (true = modo gaming ativado).
     */
    fun toggleFromUi(context: Context): Boolean {
        val appContext = context.applicationContext
        start(appContext)
        val activate: Boolean
        synchronized(this) {
            activate = !state.active
            state = if (activate) {
                state.copy(manual = true, suppressed = false)
            } else {
                // Se o controle segue conectado, suprime até a próxima reconexão.
                state.copy(manual = false, suppressed = state.controller)
            }
            persistManual(state.manual)
            publish()
        }
        scope.launch {
            if (activate) {
                GamingActions.applyConnect(appContext, openApp = false)
            } else {
                GamingActions.applyDisconnect(appContext, manual = true)
            }
        }
        return activate
    }

    private fun persistManual(value: Boolean) {
        if (!::prefs.isInitialized) return
        prefs.edit { putBoolean(KEY_MANUAL, value) }
    }

    private fun publish() {
        _active.value = state.active
        _known.value = state.manual || ControllerState.synchronized.value
    }
}