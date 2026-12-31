package com.marinov.gametime.logic.bluetooth

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.annotation.RequiresPermission
import com.marinov.gametime.logic.apps.GameRepository
import com.marinov.gametime.logic.gaming.GamingActions
import com.marinov.gametime.logic.gaming.GamingMode
import com.marinov.gametime.logic.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Executa as ações configuradas para os eventos do controle.
 *
 * O estado do modo gaming (manual + controle + latch "manter ao desconectar") é
 * decidido pelo GamingMode; aqui só disparamos o pipeline correspondente — o mesmo
 * usado pelo tile da tela Início e pelo overlay.
 * Com a desconexão inibida, NADA é executado (brilho, energia, fechar jogos, rotação,
 * DND e launcher permanecem).
 */
class ControllerEventReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "GameTimeEvents"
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

    @RequiresPermission(Manifest.permission.POST_NOTIFICATIONS)
    private suspend fun handle(context: Context, intent: Intent) {
        SettingsRepository.init(context)
        GameRepository.init(context)
        GamingMode.start(context)
        val settings = SettingsRepository.settings.value
        when (intent.action) {
            ControllerService.ACTION_CONTROLLER_CONNECTED -> {
                GamingMode.noteControllerConnected()
                if (GamingMode.isActive) {
                    // Rotação, DND e overlay são reconciliados pelos coordenadores.
                    GamingActions.applyConnect(context, openApp = true)
                }
            }
            ControllerService.ACTION_CONTROLLER_DISCONNECTED -> {
                val inhibit = GamingMode.noteControllerDisconnected(
                    settings.keepGamingModeOnDisconnect
                )
                if (inhibit) {
                    Log.i(TAG, "Desconexão inibida: modo gaming mantido pelo usuário")
                    return
                }
                GamingActions.applyDisconnect(context)
            }
        }
    }
}