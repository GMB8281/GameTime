package com.marinov.gametime.logic.settings

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ConnectAction { OPEN_APP, NONE }
enum class DisconnectAction { CLOSE_GAMES, NONE }

data class ControllerSettings(
    val controllerMac: String? = null,
    val controllerName: String? = null,
    val onConnect: ConnectAction = ConnectAction.OPEN_APP,
    val onDisconnect: DisconnectAction = DisconnectAction.CLOSE_GAMES
)

/** Preferências do app (controle escolhido, ações e flags de onboarding). */
object SettingsRepository {

    private const val PREFS = "gametime_settings"
    private const val KEY_MAC = "controller_mac"
    private const val KEY_NAME = "controller_name"
    private const val KEY_ON_CONNECT = "on_connect"
    private const val KEY_ON_DISCONNECT = "on_disconnect"
    private const val KEY_ROOT_ASKED = "root_asked"

    @Volatile private var initialized = false
    private lateinit var prefs: SharedPreferences

    private val _settings = MutableStateFlow(ControllerSettings())
    val settings: StateFlow<ControllerSettings> = _settings.asStateFlow()

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            _settings.value = ControllerSettings(
                controllerMac = prefs.getString(KEY_MAC, null),
                controllerName = prefs.getString(KEY_NAME, null),
                onConnect = runCatching {
                    ConnectAction.valueOf(prefs.getString(KEY_ON_CONNECT, null) ?: "")
                }.getOrDefault(ConnectAction.OPEN_APP),
                onDisconnect = runCatching {
                    DisconnectAction.valueOf(prefs.getString(KEY_ON_DISCONNECT, null) ?: "")
                }.getOrDefault(DisconnectAction.CLOSE_GAMES)
            )
            initialized = true
        }
    }

    fun setController(name: String?, mac: String?) =
        update { it.copy(controllerName = name, controllerMac = mac) }

    fun setOnConnect(action: ConnectAction) = update { it.copy(onConnect = action) }

    fun setOnDisconnect(action: DisconnectAction) = update { it.copy(onDisconnect = action) }

    var rootAsked: Boolean
        get() = prefs.getBoolean(KEY_ROOT_ASKED, false)
        set(value) = prefs.edit().putBoolean(KEY_ROOT_ASKED, value).apply()

    private fun update(transform: (ControllerSettings) -> ControllerSettings) {
        val new = transform(_settings.value)
        _settings.value = new
        prefs.edit()
            .putString(KEY_MAC, new.controllerMac)
            .putString(KEY_NAME, new.controllerName)
            .putString(KEY_ON_CONNECT, new.onConnect.name)
            .putString(KEY_ON_DISCONNECT, new.onDisconnect.name)
            .apply()
    }
}