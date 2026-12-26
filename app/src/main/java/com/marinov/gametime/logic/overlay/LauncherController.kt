package com.marinov.gametime.logic.overlay

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log
import com.marinov.gametime.logic.root.RootShell
import com.marinov.gametime.ui.MainActivity
import androidx.core.content.edit

/**
 * Troca/restaura o launcher padrão via root.
 * O launcher atual é SEMPRE lido e persistido antes de virarmos o Home,
 * para poder ser devolvido depois (mesmo após morte do processo).
 * Todas as chamadas de escrita devem rodar fora da main thread.
 */
object LauncherController {
    private const val TAG = "GameTimeLauncher"
    private const val PREFS = "gametime_launcher"
    private const val KEY_BACKUP = "previous_launcher"

    private fun homeIntent() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)

    /** Launcher padrão atual; null = sem padrão (chooser) ou resolver do sistema. */
    fun defaultHome(context: Context): ComponentName? {
        val info = context.packageManager
            .resolveActivity(homeIntent(), PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo ?: return null
        if (info.packageName == "android") return null
        return ComponentName(info.packageName, info.name)
    }

    fun isOurHome(context: Context): Boolean =
        defaultHome(context)?.packageName == context.packageName

    @Synchronized
    fun becomeDefault(context: Context): Boolean {
        if (!RootShell.isRootAvailable()) {
            Log.w(TAG, "Sem root; não é possível definir o GameTime como launcher")
            return false
        }
        val current = defaultHome(context)
        if (current?.packageName == context.packageName) return true

        // Sempre lê e guarda o launcher atual ANTES da troca (nunca faz backup de nós mesmos).
        if (current != null) {
            val saved = prefs(context).edit()
                .putString(KEY_BACKUP, current.flattenToString())
                .commit()
            if (!saved) {
                Log.e(TAG, "Falha ao persistir o launcher anterior; troca cancelada")
                return false
            }
        }

        val target = ComponentName(context, MainActivity::class.java)
        val ok = setHome(context, target)
        if (ok) Log.i(TAG, "GameTime definido como launcher padrão")
        else Log.w(TAG, "Não foi possível definir o GameTime como launcher")
        return ok
    }

    @Synchronized
    fun restorePrevious(context: Context): Boolean {
        if (!isOurHome(context)) {
            prefs(context).edit(commit = true) { remove(KEY_BACKUP) }
            return true
        }
        if (!RootShell.isRootAvailable()) return false

        val backup = prefs(context).getString(KEY_BACKUP, null)
            ?.let { ComponentName.unflattenFromString(it) }
        val target = backup ?: alternativeHome(context)
        if (target == null) {
            Log.w(TAG, "Nenhum launcher alternativo encontrado para restaurar")
            return false
        }
        val ok = setHome(context, target)
        if (ok) {
            prefs(context).edit(commit = true) {remove(KEY_BACKUP)}
            Log.i(TAG, "Launcher restaurado: ${target.flattenToString()}")
        } else {
            Log.w(TAG, "Falha ao restaurar o launcher anterior; backup mantido")
        }
        return ok
    }

    /** Outro launcher instalado (prefere o de sistema), excluindo o GameTime. */
    fun alternativeHome(context: Context): ComponentName? {
        val candidates = context.packageManager.queryIntentActivities(homeIntent(), 0)
            .mapNotNull { it.activityInfo }
            .filter { it.packageName != context.packageName && it.packageName != "android" }
        val preferred = candidates.firstOrNull {
            (it.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
        } ?: candidates.firstOrNull()
        return preferred?.let { ComponentName(it.packageName, it.name) }
    }

    fun openHomeSettings(context: Context) {
        try {
            context.startActivity(
                Intent(Settings.ACTION_HOME_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) {
        }
    }

    private fun setHome(context: Context, target: ComponentName): Boolean {
        val flat = target.flattenToString()
        // Android 10+: cmd package; fallback pm para builds antigas.
        RootShell.exec(listOf("cmd package set-home-activity '$flat'"))
        if (isHome(context, target)) return true
        RootShell.exec(listOf("pm set-home-activity '$flat'"))
        return isHome(context, target)
    }

    private fun isHome(context: Context, target: ComponentName): Boolean =
        defaultHome(context)?.packageName == target.packageName

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}