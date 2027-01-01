package com.marinov.gametime.logic.gaming

import android.app.ActivityManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.marinov.gametime.R
import com.marinov.gametime.logic.actions.GameTimeActions
import com.marinov.gametime.logic.apps.GameRepository
import com.marinov.gametime.logic.display.BrightnessController
import com.marinov.gametime.logic.display.ScreenBrightness
import com.marinov.gametime.logic.notifications.NotificationChannels
import com.marinov.gametime.logic.overlay.LauncherController
import com.marinov.gametime.logic.power.PowerMode
import com.marinov.gametime.logic.power.SmartPack
import com.marinov.gametime.logic.root.RootShell
import com.marinov.gametime.logic.settings.ConnectAction
import com.marinov.gametime.logic.settings.DisconnectAction
import com.marinov.gametime.logic.settings.SettingsRepository

/**
 * Pipeline de ações do modo gaming — o MESMO para eventos do controle e para o
 * toggle manual (tile da tela Início e opção do overlay).
 *
 * A rotação global, o Não Perturbe e o overlay/launcher são reconciliados por
 * coordenadores a partir de GamingMode.active; aqui ficam apenas as ações de evento
 * (brilho, modos de energia, abrir o app, fechar jogos, fechar a nossa UI). Rodar em IO.
 */
object GamingActions {

    private const val TAG = "GameTimeActions"
    private const val EVENT_NOTIFICATION_ID = 1002

    /**
     * Ações de ativação do modo gaming.
     * [openApp] = false no toggle manual (o usuário já está no app/overlay).
     */
    suspend fun applyConnect(context: Context, openApp: Boolean) {
        val settings = SettingsRepository.settings.value
        applyBrightness(context, settings.brightnessOnConnect)
        applyPowerMode(context, settings.powerModeOnConnect)
        if (openApp && settings.onConnect == ConnectAction.OPEN_APP) {
            openGameTime(context)
        }
    }

    /**
     * Ações de desativação do modo gaming — caminho ÚNICO, idêntico para:
     *  - desconexão real do controle;
     *  - "Desativar modo gaming" no overlay;
     *  - "Desativar modo gaming" na tela Início.
     *
     * Ordem: brilho/energia → fecha todos os jogos (root) ou vai para a home (sem root)
     * → restaura o launcher anterior (se ainda formos o Home) → POR ÚLTIMO fecha a nossa
     * UI, de forma robusta (tasks + Activities), sem encerrar o processo/serviço.
     * Tudo respeita a ação configurada para desconexão.
     */
    suspend fun applyDisconnect(context: Context) {
        val settings = SettingsRepository.settings.value
        applyBrightness(context, settings.brightnessOnDisconnect)
        applyPowerMode(context, settings.powerModeOnDisconnect)
        if (settings.onDisconnect != DisconnectAction.CLOSE_GAMES) return
        if (RootShell.isRootAvailable()) {
            closeAllGames(context)
        } else {
            goHome(context)
        }
        // Se ainda somos o launcher padrão, o sistema relançaria o GameTime imediatamente
        // após o finish (era por isso que o app "não fechava"). Devolvemos o launcher
        // ANTES de fechar a UI — idempotente com o OverlayLauncherCoordinator.
        if (LauncherController.isOurHome(context)) {
            if (!LauncherController.restorePrevious(context)) {
                Log.w(TAG, "Launcher anterior não restaurado; o fechamento da UI ficará adiado")
            }
        }
        // Fecha o próprio GameTime DEPOIS que os jogos foram encerrados.
        GameTimeActions.closeApp(context)
    }

    /** Modos de energia são independentes das ações de abrir/fechar apps. */
    private fun applyPowerMode(context: Context, mode: PowerMode?) {
        if (mode == null) return
        if (!SmartPack.applyMode(context, mode)) {
            Log.w(TAG, "Modo de energia \"${mode.displayName}\" não pôde ser aplicado")
        }
    }

    private fun applyBrightness(context: Context, brightness: ScreenBrightness?) {
        if (brightness == null) return
        if (!BrightnessController.apply(context, brightness)) {
            Log.w(TAG, "Brilho não pôde ser aplicado")
        }
    }

    /**
     * Encerra de verdade TODOS os jogos (detectados + cadastrados), listando os pacotes
     * e executando `am force-stop` para cada um com root. O próprio GameTime nunca entra
     * na lista (allGamePackagesNow remove o nosso pacote).
     */
    private suspend fun closeAllGames(context: Context) {
        val packages = GameRepository.allGamePackagesNow()
        if (packages.isEmpty()) {
            Log.i(TAG, "Nenhum jogo para encerrar")
            return
        }
        Log.i(TAG, "Encerrando ${packages.size} jogo(s): ${packages.joinToString()}")
        val result = RootShell.forceStopAll(packages)
        Log.i(
            TAG,
            "Encerrados ${result.stopped.size}/${result.requested.size}" +
                    if (result.failed.isEmpty()) "" else " — falhas: ${result.failed.joinToString()}"
        )
    }

    private fun goHome(context: Context) {
        val homeIntent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_HOME)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(homeIntent)
        } catch (_: Exception) {
            // Sem root e em background, o Android pode bloquear. Segue sem crash.
        }
    }

    private fun openGameTime(context: Context) {
        // 1) App em primeiro plano → startActivity normal.
        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
        if (isAppInForeground() && launchIntent != null) {
            try {
                context.startActivity(launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: Exception) {
            }
        }
        // 2) Background → via root (am start), contornando o bloqueio do Android 10+.
        if (RootShell.isRootAvailable()) {
            val component = ComponentName(context.packageName, GameTimeActions.MAIN_ACTIVITY)
            if (RootShell.launchActivity(component.flattenToString())) return
        }
        // 3) Sem root → notificação clicável.
        showOpenNotification(context)
    }

    private fun isAppInForeground(): Boolean {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        return info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    private fun showOpenNotification(context: Context) {
        val intent = Intent().setComponent(
            ComponentName(context.packageName, GameTimeActions.MAIN_ACTIVITY)
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pendingIntent = PendingIntent.getActivity(
            context,
            1,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, NotificationChannels.CHANNEL_EVENTS)
            .setSmallIcon(R.drawable.ic_gamepad)
            .setContentTitle(context.getString(R.string.notification_connected_title))
            .setContentText(context.getString(R.string.notification_connected_text))
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(EVENT_NOTIFICATION_ID, notification)
        } catch (_: Exception) {
            // Permissão de notificação negada — segue sem crashar.
        }
    }
}