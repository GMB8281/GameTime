package com.marinov.gametime.logic.overlay

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.util.Log
import com.marinov.gametime.logic.root.RootShell

/**
 * Liga/desliga o serviço de acessibilidade via root, preservando os demais
 * serviços que o usuário já tenha ativos. Leituras usam Settings.Secure (sem root);
 * escritas usam root. Rodar fora da main thread.
 */
object HomeKeyServiceController {
    private const val TAG = "GameTimeHomeKey"

    private fun component(context: Context): ComponentName =
        ComponentName(context, HomeKeyAccessibilityService::class.java)

    fun isEnabled(context: Context): Boolean {
        val flat = component(context).flattenToString()
        val list = Settings.Secure.getString(
            context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        val enabled = try {
            Settings.Secure.getInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED) == 1
        } catch (_: Exception) {
            false
        }
        return enabled && list.split(':').any { it.equals(flat, ignoreCase = true) }
    }

    fun enable(context: Context): Boolean {
        if (isEnabled(context)) return true
        if (!RootShell.isRootAvailable()) return false
        val flat = component(context).flattenToString()
        val current = Settings.Secure.getString(
            context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        val parts = current.split(':').filter { it.isNotBlank() && !it.equals(flat, true) }
        val newList = (parts + flat).joinToString(":")
        RootShell.exec(
            listOf(
                // Best-effort: libera a "configuração restrita" do Android 13+ para sideload.
                "appops set ${context.packageName} ACCESS_RESTRICTED_SETTINGS allow",
                "settings put secure enabled_accessibility_services '$newList'",
                "settings put secure accessibility_enabled 1"
            )
        )
        val ok = isEnabled(context)
        if (!ok) Log.w(TAG, "Não foi possível ativar o serviço de acessibilidade via root")
        return ok
    }

    fun disable(context: Context): Boolean {
        val flat = component(context).flattenToString()
        val current = Settings.Secure.getString(
            context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        val parts = current.split(':').filter { it.isNotBlank() }
        if (parts.none { it.equals(flat, true) }) return true
        if (!RootShell.isRootAvailable()) return false
        val remaining = parts.filterNot { it.equals(flat, true) }
        val commands = mutableListOf(
            "settings put secure enabled_accessibility_services '${remaining.joinToString(":")}'"
        )
        if (remaining.isEmpty()) commands += "settings put secure accessibility_enabled 0"
        RootShell.exec(commands)
        return !isEnabled(context)
    }
}