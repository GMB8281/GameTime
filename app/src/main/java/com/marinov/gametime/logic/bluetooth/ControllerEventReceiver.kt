package com.marinov.gametime.logic.bluetooth

import android.app.ActivityManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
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
import com.marinov.gametime.logic.display.SystemRotation
import com.marinov.gametime.logic.notifications.NotificationChannels
import com.marinov.gametime.logic.power.PowerMode
import com.marinov.gametime.logic.power.SmartPack
import com.marinov.gametime.logic.root.RootShell
import com.marinov.gametime.logic.settings.ConnectAction
import com.marinov.gametime.logic.settings.DisconnectAction
import com.marinov.gametime.logic.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Executa as ações configuradas para os eventos do controle.
 *
 * Sem root:
 * - Não tenta fechar jogos com force-stop.
 * - Não aplica brilho/rotação de sistema que dependam de root.
 * - No disconnect, tenta ir para a home e fecha o próprio GameTime.
 */
class ControllerEventReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "GameTimeEvents"
        private const val EVENT_NOTIFICATION_ID = 1002
    }

    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val appContext = context.applicationContext

        CoroutineScope(Dispatchers.IO).launch {
            try {
                handle(appContext, intent)
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun handle(context: Context, intent: Intent) {
        SettingsRepository.init(context)
        GameRepository.init(context)

        val settings = SettingsRepository.settings.value
        val rootAvailable = RootShell.isRootAvailable()

        when (intent.action) {
            ControllerService.ACTION_CONTROLLER_CONNECTED -> {
                // SystemRotation tenta primeiro WRITE_SETTINGS e só usa su se a autorização
                // já estiver confirmada. Não bloqueamos a tentativa pelo cache de root: ele pode
                // ainda estar sendo atualizado durante a primeira conexão.
                if (settings.forceLandscapeSystem && !SystemRotation.forceLandscape(context)) {
                    Log.w(TAG, "Trava horizontal pendente: root/WRITE_SETTINGS indisponível ou escrita falhou")
                }

                if (rootAvailable) {
                    applyBrightness(context, settings.brightnessOnConnect)
                }

                applyPowerMode(context, settings.powerModeOnConnect)

                if (settings.onConnect == ConnectAction.OPEN_APP) {
                    openGameTime(context)
                }
            }

            ControllerService.ACTION_CONTROLLER_DISCONNECTED -> {
                // Restaura mesmo que a opção tenha sido desligada com o controle conectado,
                // para o aparelho nunca ficar travado na horizontal.
                SystemRotation.restoreIfNeeded(context)

                if (rootAvailable) {
                    applyBrightness(context, settings.brightnessOnDisconnect)
                }

                applyPowerMode(context, settings.powerModeOnDisconnect)

                if (settings.onDisconnect != DisconnectAction.CLOSE_GAMES) return

                if (rootAvailable) {
                    closeAllGames(context)
                } else {
                    goHome(context)
                }

                // Fecha o próprio GameTime sem forçar encerramento.
                GameTimeActions.broadcastCloseApp(context)
            }
        }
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
     * e executando `am force-stop` para cada um com root.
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