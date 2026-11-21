package com.marinov.gametime.logic.apps

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.drawable.Drawable
import android.os.Build
import java.text.Collator
import java.util.Locale

data class AppEntry(
    val packageName: String,
    val label: String,
    val icon: Drawable?
)

/** Funções de detecção/listagem de apps e jogos. Chamadas pesadas rodam em Dispatchers.IO. */
object AppScanner {

    private val collator = Collator.getInstance(Locale.forLanguageTag("pt-BR")).apply {
        strength = Collator.SECONDARY
    }

    /** a4 — Detecta jogos declarados com android:appCategory="game" (ou flag legada). */
    fun isGame(info: ApplicationInfo): Boolean =
        if (Build.VERSION.SDK_INT >= 26) {
            info.category == ApplicationInfo.CATEGORY_GAME
        } else {
            @Suppress("DEPRECATION")
            (info.flags and ApplicationInfo.FLAG_IS_GAME) != 0
        }

    /** a6 — Apps do usuário + apps de sistema atualizados pelo usuário. */
    fun isUserApp(info: ApplicationInfo): Boolean {
        val system = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
        val updated = (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
        return !system || updated
    }

    fun detectGames(context: Context): List<AppEntry> {
        val pm = context.packageManager
        return pm.getInstalledApplications(0).asSequence()
            .filter { isGame(it) }
            .filter { it.packageName != context.packageName }
            .filter { pm.getLaunchIntentForPackage(it.packageName) != null }
            .map { toEntry(context, it) }
            .sortedWith(compareBy(collator) { it.label })
            .toList()
    }

    fun listUserApps(context: Context): List<AppEntry> {
        val pm = context.packageManager
        return pm.getInstalledApplications(0).asSequence()
            .filter { isUserApp(it) }
            .filter { it.packageName != context.packageName }
            .filter { pm.getLaunchIntentForPackage(it.packageName) != null }
            .map { toEntry(context, it) }
            .sortedWith(compareBy(collator) { it.label })
            .toList()
    }

    /** a5 — Nome e ícone de um app específico. */
    fun findApp(context: Context, packageName: String): AppEntry? = try {
        toEntry(context, context.packageManager.getApplicationInfo(packageName, 0))
    } catch (e: Exception) {
        null
    }

    fun appLabel(context: Context, packageName: String): String? = try {
        context.packageManager.getApplicationInfo(packageName, 0)
            .loadLabel(context.packageManager).toString()
    } catch (e: Exception) {
        null
    }

    fun appIcon(context: Context, packageName: String): Drawable? = try {
        context.packageManager.getApplicationInfo(packageName, 0).loadIcon(context.packageManager)
    } catch (e: Exception) {
        null
    }

    fun launchApp(context: Context, packageName: String): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        return try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (e: Exception) {
            false
        }
    }

    /** O ícone já sai rasterizado no tamanho da grade (evita redesenhar adaptive icons no scroll). */
    private fun toEntry(context: Context, info: ApplicationInfo): AppEntry {
        val pm = context.packageManager
        return AppEntry(
            packageName = info.packageName,
            label = info.loadLabel(pm).toString(),
            icon = IconRasterizer.rasterize(
                context,
                try { info.loadIcon(pm) } catch (e: Exception) { null }
            )
        )
    }
}