package com.marinov.gametime.logic.root

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Estado global de root, persistido e observável pela UI.
 *
 * - A abertura do app solicita uma verificação forçada enquanto está em primeiro plano.
 * - Em segundo plano, as demais funções usam o último estado conhecido, sem abrir prompts.
 * - Verificações concorrentes são coalescidas para que duas respostas de `su` não sobrescrevam
 *   uma à outra e façam a disponibilidade parecer alternar aleatoriamente.
 */
object RootAvailability {

    private const val PREFS = "gametime_root"
    private const val KEY_AVAILABLE = "root_available"

    @Volatile
    private var initialized = false

    private lateinit var prefs: SharedPreferences

    private val _available = MutableStateFlow(false)
    val available: StateFlow<Boolean> = _available.asStateFlow()

    val isAvailable: Boolean
        get() = _available.value

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val refreshing = AtomicBoolean(false)

    fun init(context: Context) {
        if (initialized) return

        synchronized(this) {
            if (initialized) return

            prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            _available.value = prefs.getBoolean(KEY_AVAILABLE, false)
            initialized = true
        }
    }

    /**
     * Atualiza o estado de root de forma assíncrona.
     * Com [force] = true, executa `su id -u` novamente (pode abrir o prompt do gerenciador).
     * Uma segunda solicitação enquanto a primeira está em andamento não inicia outra sessão `su`.
     */
    fun refresh(force: Boolean = false) {
        if (!initialized || !refreshing.compareAndSet(false, true)) return

        scope.launch {
            try {
                refreshNow(force)
            } finally {
                refreshing.set(false)
            }
        }
    }

    /** Versão suspend para uso explícito em corrotina. */
    suspend fun refreshNow(force: Boolean): Boolean {
        if (!initialized) return false

        return mutex.withLock {
            if (!force) {
                return@withLock _available.value
            }

            val available = try {
                RootShell.requestRootAccessNow()
            } catch (_: Exception) {
                false
            }

            prefs.edit()
                .putBoolean(KEY_AVAILABLE, available)
                .apply()

            _available.value = available
            available
        }
    }
}
