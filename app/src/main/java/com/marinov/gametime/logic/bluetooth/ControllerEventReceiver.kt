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
import com.marinov.gametime.logic.notifications.NotificationChannels
import com.marinov.gametime.logic.root.RootShell
import com.marinov.gametime.logic.settings.ConnectAction
import com.marinov.gametime.logic.settings.DisconnectAction
import com.marinov.gametime.logic.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Executa as ações configuradas para os eventos do controle. */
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

    private fun handle(context: Context, intent: Intent) {
        val settings = SettingsRepository.settings.value
        when (intent.action) {
            ControllerService.ACTION_CONTROLLER_CONNECTED -> {
                if (settings.onConnect == ConnectAction.OPEN_APP) openGameTime(context)
            }
            ControllerService.ACTION_CONTROLLER_DISCONNECTED -> {
                if (settings.onDisconnect != DisconnectAction.CLOSE_GAMES) return
                val packages = GameRepository.currentGamePackages()
                if (packages.isNotEmpty()) {
                    val ok = RootShell.forceStopPackages(packages)
                    if (!ok) Log.w(TAG, "Não foi possível fechar os jogos (root indisponível?)")
                }
                // Fecha o próprio GameTime sem forçar encerramento.
                GameTimeActions.broadcastCloseApp(context)
            }
        }
    }

    private fun openGameTime(context: Context) {
        // 1) App em primeiro plano → startActivity normal.
        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
        if (isAppInForeground() && launchIntent != null) {
            try {
                context.startActivity(launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: Exception) {}
        }
        // 2) Background → via root (am start), contornando o bloqueio do Android 10+.
        if (RootShell.isRootAvailable()) {
            val component = ComponentName(context.packageName, GameTimeActions.MAIN_ACTIVITY)
            if (RootShell.launchActivity(component.flattenToString())) return
        }
        // 3) Sem root → notificação clicável (não crasha sem permissão de notificação).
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
            context, 1, intent,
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