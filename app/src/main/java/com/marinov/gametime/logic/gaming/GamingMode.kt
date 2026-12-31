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
 * Estado único do "Modo gaming" — fonte de verdade para TODO o código
 * (rotação, DND, overlay/launcher, orientação do app, acessibilidade, tiles).
 *
 * ativo = ativação manual OU (controle conectado E não suprimido pelo usuário).
 *
 * Regras de transição (atômicas e idempotentes — o receiver e o espelho de
 * ControllerState podem processar o mesmo evento sem divergir):
 *
 * - CONECTAR: o controle entra como mais uma fonte de ativação, mas NÃO absorve a
 *   ativação manual. Se o modo já estava ativo manualmente, ele continua
 *   "pertencendo" ao usuário. A supressão é zerada (conectar sempre reativa).
 *
 * - DESCONECTAR: os efeitos de desconexão são INIBIDOS quando:
 *     a) o modo já estava desativado (nada a reverter — evita reverter duas vezes
 *        depois de uma desativação manual com o controle ainda conectado); OU
 *     b) havia ativação manual (o modo não pertence ao controle: conectar e
 *        desconectar o controle nunca desfaz o modo manual); OU
 *     c) a opção "Manter modo gaming ao desconectar" está ligada (latch manual).
 *   Só há reversão quando o modo era ativo EXCLUSIVAMENTE pelo controle e a opção
 *   "manter" está desligada.
 *
 * - TOGGLE MANUAL (tile da tela Início OU overlay): ativa (manual = true) ou desativa.
 *   Desativar executa SEMPRE o mesmo pipeline da desconexão do controle, inclusive
 *   fechar o próprio GameTime por último. Com o controle ainda conectado, o modo
 *   fica suprimido até a próxima reconexão.
 *
 * Todas as transições são @Synchronized com cópia única do estado, para que os
 * coordenadores nunca vejam um "false" intermediário durante um latch.
 *
 * [known] = manual OU estado do controle já sincronizado pelo serviço. Enquanto não
 * conhecido, os coordenadores aguardam (proteção anti-flicker em recriações).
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
        // As transições são idempotentes: processar a mesma borda duas vezes (aqui e
        // no receiver) produz exatamente o mesmo estado e a mesma decisão de inibição.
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

    /**
     * Borda de conexão. O controle passa a ser uma fonte de ativação, mas a ativação
     * manual preexistente é PRESERVADA (a desconexão posterior não a reverterá).
     * A supressão é zerada: conectar sempre reativa o modo.
     */
    @Synchronized
    fun noteControllerConnected() {
        state = state.copy(controller = true, suppressed = false)
        publish()
    }

    /**
     * Borda de desconexão. Retorna true se os efeitos de desconexão devem ser INIBIDOS:
     *  - modo já estava desativado (nada a reverter);
     *  - havia ativação manual (o modo não pertence ao controle);
     *  - opção "manter modo gaming" ligada com o modo ativo (latch manual).
     * Idempotente: pode ser chamado pelo receiver e pelo espelho de ControllerState.
     */
    @Synchronized
    fun noteControllerDisconnected(keep: Boolean): Boolean {
        val wasActive = state.active
        val wasManual = state.manual
        val inhibit = !wasActive || wasManual || keep
        val latch = keep && wasActive
        state = Internal(
            manual = wasManual || latch,
            controller = false,
            suppressed = false
        )
        persistManual(state.manual)
        publish()
        return inhibit
    }

    /**
     * Toggle manual — tile da tela Início e opção do overlay usam exatamente esta função.
     * Atualiza o estado de forma síncrona e dispara o pipeline correspondente em IO.
     *
     * Ao DESATIVAR, executa o MESMO pipeline da desconexão do controle: brilho/energia,
     * fecha os jogos (ou vai para a home sem root) e, por último, fecha o próprio GameTime.
     *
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
                GamingActions.applyDisconnect(appContext)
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