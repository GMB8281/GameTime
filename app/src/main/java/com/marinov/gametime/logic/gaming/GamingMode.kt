package com.marinov.gametime.logic.gaming

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.marinov.gametime.logic.bluetooth.ControllerState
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
 * Estado único do "Modo gaming" — fonte de verdade para rotação, DND, overlay/launcher,
 * orientação do app, acessibilidade e os tiles.
 *
 *   ativo = manual OU (controle conectado E não suprimido)
 *
 * REGRAS (simples e sem corrida):
 *  - Quem decide sobre eventos do controle é APENAS o ControllerEventReceiver.
 *    O espelho de ControllerState aqui só PUBLICA estado; nunca dispara ações.
 *  - Conectar: zera a supressão (conectar sempre reativa). A ativação manual preexistente
 *    é preservada — desconectar depois NÃO desfaz o modo manual.
 *  - Desconectar: inibe os efeitos se o modo pertence ao usuário (manual) ou já estava
 *    desativado (suprimido). Com "manter modo gaming" ligado, faz latch manual.
 *  - Toggle manual: ativa (manual = true) ou desativa (suprime até a próxima reconexão)
 *    e roda o MESMO pipeline do controle.
 *
 * A decisão de inibir usa somente [manual] e [suppressed] — nunca o valor derivado de
 * "ativo", que já teria virado false quando o receiver roda. Era essa a causa de os
 * jogos e o app não fecharem na desconexão.
 */
object GamingMode {

    /** Chave do tile fixo "Modo gaming" na grade e no overlay. */
    const val TILE_KEY = "gametime_gaming_mode_tile"

    private const val PREFS = "gametime_gaming_mode"
    private const val KEY_MANUAL = "manual_active"

    private val started = AtomicBoolean(false)
    private var prefs: SharedPreferences? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var manual = false

    /** Desativado manualmente com o controle ainda conectado: vale até reconectar. */
    @Volatile
    private var suppressed = false

    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    private val _known = MutableStateFlow(false)
    val known: StateFlow<Boolean> = _known.asStateFlow()

    /** Valor exato e síncrono (sem atraso de flow). */
    val isActive: Boolean
        get() = manual || (ControllerState.connected.value && !suppressed)

    /** Chamar depois de SettingsRepository.init(). Idempotente. */
    fun start(context: Context) {
        if (!started.compareAndSet(false, true)) return
        val app = context.applicationContext
        val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        manual = p.getBoolean(KEY_MANUAL, false)
        publish()
        // Espelho: só republica o estado para os coordenadores/UI. NÃO decide nada.
        scope.launch {
            combine(
                ControllerState.connected,
                ControllerState.synchronized
            ) { connected, known -> connected to known }
                .collect { publish() }
        }
    }

    /** Borda de conexão (chamada só pelo receiver). */
    @Synchronized
    fun onControllerConnected() {
        suppressed = false
        publish()
    }

    /**
     * Borda de desconexão (chamada só pelo receiver).
     * Retorna true = INIBIR todos os efeitos de desconexão.
     */
    @Synchronized
    fun onControllerDisconnected(keep: Boolean): Boolean {
        val inhibit = manual || suppressed
        suppressed = false
        if (!inhibit && keep) setManual(true) // latch: o modo passa a ser do usuário
        publish()
        return inhibit
    }

    /**
     * Toggle manual — tile da tela Início e opção do overlay usam esta mesma função.
     * Ao desativar, roda exatamente o pipeline da desconexão do controle.
     * Retorna o novo estado (true = ativado).
     */
    fun toggleFromUi(context: Context): Boolean {
        val app = context.applicationContext
        start(app)
        val activate: Boolean
        synchronized(this) {
            activate = !isActive
            if (activate) {
                suppressed = false
                setManual(true)
            } else {
                suppressed = ControllerState.connected.value
                setManual(false)
            }
            publish()
        }
        scope.launch {
            if (activate) {
                GamingActions.applyConnect(app, openApp = false)
            } else {
                GamingActions.applyDisconnect(app)
            }
        }
        return activate
    }

    private fun setManual(value: Boolean) {
        manual = value
        prefs?.edit { putBoolean(KEY_MANUAL, value) }
    }

    private fun publish() {
        _active.value = isActive
        _known.value = manual || ControllerState.synchronized.value
    }
}