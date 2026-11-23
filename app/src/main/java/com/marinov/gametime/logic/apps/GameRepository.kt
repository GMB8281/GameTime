package com.marinov.gametime.logic.apps

import android.content.Context
import android.content.SharedPreferences
import android.graphics.drawable.Drawable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import java.text.Collator
import java.util.Locale
import androidx.core.content.edit

data class GameApp(
    val packageName: String,
    val label: String,
    val icon: Drawable?,
    val isManual: Boolean,
    /** Detectado automaticamente como jogo (appCategory=game): protegido contra remoção. */
    val isAutoDetected: Boolean
)

/**
 * Memória da tela "Início": jogos autodeclarados + adicionados manualmente,
 * menos os removidos. Sincronizada com os apps instalados e com a ordem
 * definida pelo usuário (novos apps entram no fim, em ordem alfabética).
 */
object GameRepository {

    private const val PREFS = "gametime_games"
    private const val KEY_MANUAL = "manual_games"
    private const val KEY_HIDDEN = "hidden_auto_games"
    private const val KEY_ORDER = "game_order"

    @Volatile private var initialized = false
    private lateinit var appContext: Context
    private lateinit var prefs: SharedPreferences

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    private val manualGames = mutableSetOf<String>()
    private val hiddenAutoGames = mutableSetOf<String>()

    /** Último conjunto detectado como jogo (inclui os ocultos da grade). */
    @Volatile private var lastDetected: Set<String> = emptySet()

    private val _games = MutableStateFlow<List<GameApp>>(emptyList())
    val games: StateFlow<List<GameApp>> = _games.asStateFlow()

    private val collator = Collator.getInstance(Locale.forLanguageTag("pt-BR")).apply {
        strength = Collator.SECONDARY
    }

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            appContext = context.applicationContext
            prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            manualGames.addAll(prefs.getStringSet(KEY_MANUAL, emptySet()) ?: emptySet())
            hiddenAutoGames.addAll(prefs.getStringSet(KEY_HIDDEN, emptySet()) ?: emptySet())
            initialized = true
            scope.launch { refreshNow() }
        }
    }

    suspend fun refreshNow() {
        if (!initialized) return
        mutex.withLock {
            val pm = appContext.packageManager
            val installed = pm.getInstalledApplications(0).mapTo(HashSet()) { it.packageName }

            val manualSnapshot: Set<String>
            val hiddenSnapshot: Set<String>
            synchronized(this) {
                var changed = manualGames.retainAll(installed)
                changed = hiddenAutoGames.retainAll(installed) || changed
                if (changed) persist()
                manualSnapshot = HashSet(manualGames)
                hiddenSnapshot = HashSet(hiddenAutoGames)
            }

            val merged = LinkedHashMap<String, GameApp>()
            val detected = AppScanner.detectGames(appContext)
            val detectedPackages = detected.mapTo(HashSet()) { it.packageName }
            lastDetected = detectedPackages

            for ((packageName, label, icon) in detected) {
                if (packageName in hiddenSnapshot) continue
                merged[packageName] = GameApp(packageName, label, icon, false, true)
            }
            for (pkg in manualSnapshot) {
                val app = AppScanner.findApp(appContext, pkg) ?: continue
                merged[pkg] = GameApp(
                    app.packageName, app.label, app.icon,
                    isManual = true,
                    isAutoDetected = pkg in detectedPackages
                )
            }

            val alphabetical = merged.values.sortedWith(compareBy(collator) { it.label })
            val order = readOrder()
            val validOrder = order.filter { it in merged }
            if (validOrder.size != order.size) writeOrder(validOrder)
            val orderSet = order.toHashSet()

            _games.value = validOrder.mapNotNull { merged[it] } +
                    alphabetical.filter { it.packageName !in orderSet }
        }
    }

    fun refresh() {
        scope.launch { refreshNow() }
    }

    fun addManualGame(packageName: String) {
        if (!initialized) return
        synchronized(this) {
            manualGames.add(packageName)
            hiddenAutoGames.remove(packageName)
            persist()
        }
        refresh()
    }

    /** Jogos detectados automaticamente não podem ser removidos. */
    fun isRemovable(packageName: String): Boolean =
        _games.value.none { it.packageName == packageName && it.isAutoDetected }

    /** Retorna false (sem alterar nada) se o jogo é protegido ou o repositório não está pronto. */
    fun removeGame(packageName: String): Boolean {
        if (!initialized) return false
        if (!isRemovable(packageName)) return false
        synchronized(this) {
            manualGames.remove(packageName)
            hiddenAutoGames.add(packageName)
            persist()
        }
        refresh()
        return true
    }

    /** Persiste a ordem da grade (pacotes). */
    fun saveOrder(keys: List<String>) {
        if (!initialized) return
        synchronized(this) { writeOrder(keys) }
        scope.launch {
            mutex.withLock {
                val current = _games.value
                val byKey = current.associateBy { it.packageName }
                val keySet = keys.toHashSet()
                _games.value = keys.mapNotNull { byKey[it] } +
                        current.filter { it.packageName !in keySet }
            }
        }
    }

    /** Pacotes exibidos na grade (ordem atual). */
    fun currentGamePackages(): List<String> = _games.value.map { it.packageName }

    /**
     * TODOS os jogos a encerrar ao desconectar o controle: detectados (inclusive os ocultos
     * da grade) + cadastrados manualmente + os que estão na grade. Faz um refresh antes,
     * para não depender de o processo ter acabado de subir. Rodar em IO.
     */
    suspend fun allGamePackagesNow(): List<String> {
        if (!initialized) return emptyList()
        refreshNow()
        val result = LinkedHashSet<String>()
        synchronized(this) { result.addAll(manualGames) }
        result.addAll(lastDetected)
        result.addAll(_games.value.map { it.packageName })
        result.remove(appContext.packageName)
        return result.toList()
    }

    private fun persist() {
        prefs.edit {
            putStringSet(KEY_MANUAL, HashSet(manualGames))
            putStringSet(KEY_HIDDEN, HashSet(hiddenAutoGames))
        }
    }

    private fun readOrder(): List<String> {
        val raw = prefs.getString(KEY_ORDER, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).map { array.getString(it) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun writeOrder(keys: List<String>) {
        val array = JSONArray()
        keys.forEach { array.put(it) }
        prefs.edit { putString(KEY_ORDER, array.toString()) }
    }
}