package com.marinov.gametime.logic.settings

import android.content.Context
import android.content.SharedPreferences
import com.marinov.gametime.logic.display.ScreenBrightness
import com.marinov.gametime.logic.overlay.HomeKeys
import com.marinov.gametime.logic.power.PowerMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import androidx.core.content.edit

enum class ConnectAction { OPEN_APP, NONE }
enum class DisconnectAction { CLOSE_GAMES, NONE }

data class ControllerSettings(
    /**
     * Identificador do controle monitorado: MAC para Bluetooth (formato legado)
     * ou "usb:vendorId:productId" para controles com fio. null = nenhum.
     */
    val controllerId: String? = null,
    val controllerName: String? = null,
    val onConnect: ConnectAction = ConnectAction.OPEN_APP,
    val onDisconnect: DisconnectAction = DisconnectAction.CLOSE_GAMES,
    /**
     * Inibe TODO o efeito da desconexão: o modo gaming continua ativo (brilho, energia,
     * rotação, DND, launcher e overlay permanecem) até o usuário desativá-lo manualmente.
     */
    val keepGamingModeOnDisconnect: Boolean = false,
    /** Interface: mostrar o nome dos apps abaixo dos ícones quando a tela está na horizontal. */
    val showLabelsInLandscape: Boolean = true,
    /** Rotação: girar o próprio GameTime para a horizontal com o modo gaming ativo (padrão ON). */
    val forceLandscapeApp: Boolean = true,
    /** Rotação: travar o dispositivo inteiro na horizontal com o modo gaming ativo (padrão ON). */
    val forceLandscapeSystem: Boolean = true,
    /** Ativa Não Perturbe temporariamente quando o modo gaming ativa (opt-in). */
    val autoDoNotDisturb: Boolean = false,
    /** Modos de energia (perfis do SmartPack) aplicados nos eventos do modo gaming. */
    val powerModeOnConnect: PowerMode? = null,
    val powerModeOnDisconnect: PowerMode? = null,
    /** Brilho da tela nos eventos do modo gaming (null = não alterar). */
    val brightnessOnConnect: ScreenBrightness? = null,
    val brightnessOnDisconnect: ScreenBrightness? = null,
    /** Overlay sobre jogos: vira launcher + intercepta o botão Home com o modo gaming ativo. */
    val overlayEnabled: Boolean = false,
    /** Botão Home do controle ATUAL (resolvido do mapa por id; padrão BUTTON_MODE). */
    val homeButtonKeyCode: Int = HomeKeys.DEFAULT
)

/**
 * Preferências do app (controle, ações, interface, rotação, energia, brilho e overlay).
 * O botão Home é guardado POR CONTROLE (mapa id → keyCode em JSON); ao trocar o
 * controle monitorado, o valor exibido/usado muda automaticamente.
 */
object SettingsRepository {

    private const val PREFS = "gametime_settings"

    // Chave mantida como "controller_mac" por compatibilidade: seleções de Bluetooth
    // salvas por versões antigas continuam válidas (o valor agora pode ser um id USB).
    private const val KEY_MAC = "controller_mac"
    private const val KEY_NAME = "controller_name"
    private const val KEY_ON_CONNECT = "on_connect"
    private const val KEY_ON_DISCONNECT = "on_disconnect"
    private const val KEY_KEEP_GAMING = "keep_gaming_on_disconnect"
    private const val KEY_LABELS_LANDSCAPE = "labels_in_landscape"
    private const val KEY_FORCE_LANDSCAPE_APP = "force_landscape_app"
    private const val KEY_FORCE_LANDSCAPE_SYSTEM = "force_landscape_system"
    private const val KEY_AUTO_DND = "auto_do_not_disturb"
    private const val KEY_POWER_CONNECT = "power_mode_connect"
    private const val KEY_POWER_DISCONNECT = "power_mode_disconnect"
    private const val KEY_BRIGHTNESS_CONNECT = "brightness_connect"
    private const val KEY_BRIGHTNESS_DISCONNECT = "brightness_disconnect"
    private const val KEY_OVERLAY_ENABLED = "overlay_enabled"
    private const val KEY_HOME_BUTTONS = "home_button_by_controller"

    @Volatile
    private var initialized = false
    private lateinit var prefs: SharedPreferences

    /** id do controle (MAC, "usb:VID:PID" ou "*" sem controle) → keyCode do botão Home. */
    private val homeButtons = mutableMapOf<String, Int>()

    private val _settings = MutableStateFlow(ControllerSettings())
    val settings: StateFlow<ControllerSettings> = _settings.asStateFlow()

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            homeButtons.clear()
            homeButtons.putAll(readHomeButtons())
            val id = prefs.getString(KEY_MAC, null)
            _settings.value = ControllerSettings(
                controllerId = id,
                controllerName = prefs.getString(KEY_NAME, null),
                onConnect = runCatching {
                    ConnectAction.valueOf(prefs.getString(KEY_ON_CONNECT, null) ?: "")
                }.getOrDefault(ConnectAction.OPEN_APP),
                onDisconnect = runCatching {
                    DisconnectAction.valueOf(prefs.getString(KEY_ON_DISCONNECT, null) ?: "")
                }.getOrDefault(DisconnectAction.CLOSE_GAMES),
                keepGamingModeOnDisconnect = prefs.getBoolean(KEY_KEEP_GAMING, false),
                showLabelsInLandscape = prefs.getBoolean(KEY_LABELS_LANDSCAPE, true),
                forceLandscapeApp = prefs.getBoolean(KEY_FORCE_LANDSCAPE_APP, true),
                forceLandscapeSystem = prefs.getBoolean(KEY_FORCE_LANDSCAPE_SYSTEM, true),
                autoDoNotDisturb = prefs.getBoolean(KEY_AUTO_DND, false),
                powerModeOnConnect = readPowerMode(KEY_POWER_CONNECT),
                powerModeOnDisconnect = readPowerMode(KEY_POWER_DISCONNECT),
                brightnessOnConnect = readBrightness(KEY_BRIGHTNESS_CONNECT),
                brightnessOnDisconnect = readBrightness(KEY_BRIGHTNESS_DISCONNECT),
                overlayEnabled = prefs.getBoolean(KEY_OVERLAY_ENABLED, false),
                homeButtonKeyCode = homeKeyFor(id)
            )
            initialized = true
        }
    }

    /** [id] = MAC (Bluetooth) ou "usb:VID:PID" (com fio). */
    fun setController(name: String?, id: String?) =
        update {
            it.copy(
                controllerName = name,
                controllerId = id,
                homeButtonKeyCode = homeKeyFor(id)
            )
        }

    fun setOnConnect(action: ConnectAction) =
        update { it.copy(onConnect = action) }

    fun setOnDisconnect(action: DisconnectAction) =
        update { it.copy(onDisconnect = action) }

    fun setKeepGamingModeOnDisconnect(enabled: Boolean) =
        update { it.copy(keepGamingModeOnDisconnect = enabled) }

    fun setShowLabelsInLandscape(show: Boolean) =
        update { it.copy(showLabelsInLandscape = show) }

    fun setForceLandscapeApp(enabled: Boolean) =
        update { it.copy(forceLandscapeApp = enabled) }

    fun setForceLandscapeSystem(enabled: Boolean) =
        update { it.copy(forceLandscapeSystem = enabled) }

    fun setAutoDoNotDisturb(enabled: Boolean) =
        update { it.copy(autoDoNotDisturb = enabled) }

    fun setPowerModeOnConnect(mode: PowerMode?) =
        update { it.copy(powerModeOnConnect = mode) }

    fun setPowerModeOnDisconnect(mode: PowerMode?) =
        update { it.copy(powerModeOnDisconnect = mode) }

    fun setBrightnessOnConnect(value: ScreenBrightness?) =
        update { it.copy(brightnessOnConnect = value) }

    fun setBrightnessOnDisconnect(value: ScreenBrightness?) =
        update { it.copy(brightnessOnDisconnect = value) }

    fun setOverlayEnabled(enabled: Boolean) =
        update { it.copy(overlayEnabled = enabled) }

    /** Salva o botão Home para o controle atual (ou no slot global se não houver controle). */
    fun setHomeButtonKeyCode(keyCode: Int) {
        synchronized(this) {
            val slot = _settings.value.controllerId ?: HomeKeys.FALLBACK_SLOT
            homeButtons[slot] = keyCode
        }
        update { it.copy(homeButtonKeyCode = homeKeyFor(it.controllerId)) }
    }

    private fun homeKeyFor(id: String?): Int =
        homeButtons[id ?: HomeKeys.FALLBACK_SLOT]
            ?: homeButtons[HomeKeys.FALLBACK_SLOT]
            ?: HomeKeys.DEFAULT

    private fun update(transform: (ControllerSettings) -> ControllerSettings) {
        val new = transform(_settings.value)
        _settings.value = new
        prefs.edit {
            putString(KEY_MAC, new.controllerId)
            putString(KEY_NAME, new.controllerName)
            putString(KEY_ON_CONNECT, new.onConnect.name)
            putString(KEY_ON_DISCONNECT, new.onDisconnect.name)
                .putBoolean(KEY_KEEP_GAMING, new.keepGamingModeOnDisconnect)
                .putBoolean(KEY_LABELS_LANDSCAPE, new.showLabelsInLandscape)
                .putBoolean(KEY_FORCE_LANDSCAPE_APP, new.forceLandscapeApp)
                .putBoolean(KEY_FORCE_LANDSCAPE_SYSTEM, new.forceLandscapeSystem)
                .putBoolean(KEY_AUTO_DND, new.autoDoNotDisturb)
            putString(KEY_POWER_CONNECT, writePowerMode(new.powerModeOnConnect))
            putString(KEY_POWER_DISCONNECT, writePowerMode(new.powerModeOnDisconnect))
            putString(KEY_BRIGHTNESS_CONNECT, writeBrightness(new.brightnessOnConnect))
            putString(KEY_BRIGHTNESS_DISCONNECT, writeBrightness(new.brightnessOnDisconnect))
                .putBoolean(KEY_OVERLAY_ENABLED, new.overlayEnabled)
            putString(KEY_HOME_BUTTONS, writeHomeButtons())
        }
    }

    // ---- Botão Home por controle (JSON em SharedPreferences) ----

    private fun readHomeButtons(): Map<String, Int> {
        val raw = prefs.getString(KEY_HOME_BUTTONS, null) ?: return emptyMap()
        return try {
            val obj = JSONObject(raw)
            val result = mutableMapOf<String, Int>()
            obj.keys().forEach { key -> result[key] = obj.optInt(key, HomeKeys.DEFAULT) }
            result
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun writeHomeButtons(): String {
        val obj = JSONObject()
        synchronized(this) {
            homeButtons.forEach { (key, value) -> obj.put(key, value) }
        }
        return obj.toString()
    }

    // ---- Modos de energia (JSON em SharedPreferences) ----

    private fun readPowerMode(key: String): PowerMode? {
        val raw = prefs.getString(key, null)
        if (raw.isNullOrEmpty()) return null
        return try {
            val obj = JSONObject(raw)
            val message = obj.optString("message")
            if (message.isEmpty()) {
                null
            } else {
                PowerMode(
                    blurb = obj.optString("blurb"),
                    message = message,
                    versionCode = obj.optInt("version", 1)
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun writePowerMode(mode: PowerMode?): String? {
        if (mode == null) return null
        return JSONObject()
            .put("blurb", mode.blurb)
            .put("message", mode.message)
            .put("version", mode.versionCode)
            .toString()
    }

    // ---- Brilho (JSON em SharedPreferences) ----

    private fun readBrightness(key: String): ScreenBrightness? {
        val raw = prefs.getString(key, null)
        if (raw.isNullOrEmpty()) return null
        return try {
            val obj = JSONObject(raw)
            ScreenBrightness(
                auto = obj.optBoolean("auto", false),
                levelPercent = obj.optInt("level", 70).coerceIn(1, 100)
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun writeBrightness(value: ScreenBrightness?): String? {
        if (value == null) return null
        return JSONObject()
            .put("auto", value.auto)
            .put("level", value.levelPercent)
            .toString()
    }
}