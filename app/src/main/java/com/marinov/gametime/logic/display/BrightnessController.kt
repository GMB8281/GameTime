package com.marinov.gametime.logic.display

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import com.marinov.gametime.logic.root.RootShell

/**
 * Brilho desejado para um evento do controle.
 * [auto] = brilho automático do sistema (o slider fica bloqueado na UI);
 * [levelPercent] = brilho manual, 0..100 (guardado mesmo quando auto está ligado).
 */
data class ScreenBrightness(
    val auto: Boolean,
    val levelPercent: Int
)

/**
 * Aplica o brilho no sistema (Settings.System), como fazem os apps de automação:
 *  1) com WRITE_SETTINGS concedido → escrita direta;
 *  2) sem WRITE_SETTINGS → mesma escrita via root (`settings put system ...`).
 * Escreve o valor inteiro (0..255) e o float (0..1) para cobrir Android 13+,
 * além do modo automático (screen_brightness_mode).
 * Todas as chamadas de aplicação devem rodar fora da main thread.
 */
object BrightnessController {

    private const val TAG = "GameTimeBrightness"

    private const val KEY_BRIGHTNESS = "screen_brightness"
    private const val KEY_BRIGHTNESS_FLOAT = "screen_brightness_float"
    private const val KEY_BRIGHTNESS_MODE = "screen_brightness_mode"

    private const val MODE_MANUAL = 0
    private const val MODE_AUTO = 1
    private const val MAX_INT_BRIGHTNESS = 255

    fun canWriteSettings(context: Context): Boolean = try {
        Settings.System.canWrite(context)
    } catch (_: Exception) {
        false
    }

    /** Tela do sistema "Modificar configurações do sistema" para este app. */
    fun writeSettingsIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_WRITE_SETTINGS,
            Uri.parse("package:${context.packageName}")
        )

    /** Estado atual do sistema, usado como ponto de partida do diálogo. */
    fun readSystem(context: Context): ScreenBrightness {
        val resolver = context.contentResolver
        val auto = try {
            Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE) == MODE_AUTO
        } catch (_: Exception) {
            false
        }
        val value = try {
            Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS)
        } catch (_: Exception) {
            MAX_INT_BRIGHTNESS / 2
        }
        val percent = (value * 100f / MAX_INT_BRIGHTNESS).toInt().coerceIn(1, 100)
        return ScreenBrightness(auto = auto, levelPercent = percent)
    }

    /** null = "não alterar" (nada configurado para o evento). */
    fun apply(context: Context, setting: ScreenBrightness?): Boolean {
        if (setting == null) return true

        val mode = if (setting.auto) MODE_AUTO else MODE_MANUAL
        val percent = setting.levelPercent.coerceIn(1, 100)
        val value = (percent * MAX_INT_BRIGHTNESS / 100f).toInt().coerceIn(1, MAX_INT_BRIGHTNESS)
        val floatValue = value.toFloat() / MAX_INT_BRIGHTNESS

        if (canWriteSettings(context) && writeWithSettingsApi(context, mode, value, floatValue)) {
            Log.i(TAG, "Brilho aplicado (auto=${setting.auto}, $percent%)")
            return true
        }

        if (RootShell.isRootAvailable()) {
            val result = RootShell.exec(
                listOf(
                    "settings put system $KEY_BRIGHTNESS_MODE $mode",
                    "settings put system $KEY_BRIGHTNESS $value",
                    "settings put system $KEY_BRIGHTNESS_FLOAT $floatValue"
                )
            )
            if (result.success) {
                Log.i(TAG, "Brilho aplicado via root (auto=${setting.auto}, $percent%)")
                return true
            }
        }

        Log.w(TAG, "Não foi possível aplicar o brilho (sem WRITE_SETTINGS e sem root)")
        return false
    }

    private fun writeWithSettingsApi(
        context: Context,
        mode: Int,
        value: Int,
        floatValue: Float
    ): Boolean {
        val resolver = context.contentResolver
        return try {
            Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, mode)
            Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, value)
            // Android 13+ usa o valor float; manter os dois coerentes.
            Settings.System.putFloat(resolver, KEY_BRIGHTNESS_FLOAT, floatValue)

            // putInt pode retornar false quando o valor já era o mesmo → confirma lendo.
            Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE) == mode &&
                    Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS) == value
        } catch (e: Exception) {
            Log.w(TAG, "Escrita direta do brilho falhou", e)
            false
        }
    }
}