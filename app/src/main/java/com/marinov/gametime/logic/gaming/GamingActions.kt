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
 * Pipeline de ações do modo gaming — o MESMO para o controle e para o toggle manual
 * (tile da tela Início e opção do overlay). Rodar em IO.
 *
 * Rotação global, Não Perturbe e overlay são reconciliados pelos coordenadores a partir
 * de GamingMode.active; aqui ficam as ações de evento.
 */
object GamingActions {

    private const val TAG = "GameTimeActions"
    private const val EVENT_NOTIFICATION_ID = 1002

    /** Ativação. [openApp] = false no toggle manual (o usuário já está no app/overlay). */
    suspend fun applyConnect(context: Context, openApp: Boolean) {
        val settings = SettingsRepository.settings.value
        applyBrightness(context, settings.brightnessOnConnect)
        applyPowerMode(context, settings.powerModeOnConnect)
        if (openApp && settings.onConnect == ConnectAction.OPEN_APP) {
            openGameTime(context)
        }
    }

    /**
     * Desativação — caminho ÚNICO para desconexão do controle, tile da Início e overlay:
     *  1) brilho/energia configurados para a desconexão;
     *  2) fecha TODOS os jogos (root) ou vai para a home (sem root), se a ação estiver ligada;
     *  3) restaura o launcher anterior (antes de fechar, senão o sistema nos relança);
     *  4) fecha o nosso app.
     * Os passos 3 e 4 acontecem SEMPRE que o modo gaming é desativado.
     */
    suspend fun applyDisconnect(context: Context) {
        val settings = SettingsRepository.settings.value
        applyBrightness(context, settings.brightnessOnDisconnect)
        applyPowerMode(context, settings.powerModeOnDisconnect)

        if (settings.onDisconnect == DisconnectAction.CLOSE_GAMES) {
            if (RootShell.isRootAvailable()) {
                closeAllGames(context)
            } else {
                goHome(context)
            }
        }

        // Devolve o launcher ANTES de fechar a UI (idempotente com OverlayLauncherCoordinator).
        if (LauncherController.isOurHome(context)) {
            if (!LauncherController.restorePrevious(context)) {
                Log.w(TAG, "Launcher anterior não restaurado agora; coordenador tentará de novo")
            }
        }

        GameTimeActions.closeApp(context)
    }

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
     * Encerra de verdade TODOS os jogos (os da grade + detectados + cadastrados),
     * com `am force-stop` por pacote via root.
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
        }
    }

    private fun openGameTime(context: Context) {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
        if (isAppInForeground() && launchIntent != null) {
            try {
                context.startActivity(launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: Exception) {
            }
        }
        if (RootShell.isRootAvailable()) {
            val component = ComponentName(context.packageName, GameTimeActions.MAIN_ACTIVITY)
            if (RootShell.launchActivity(component.flattenToString())) return
        }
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
        }
    }
}