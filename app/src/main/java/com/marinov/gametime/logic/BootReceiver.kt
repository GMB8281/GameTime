package com.marinov.gametime.logic

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.marinov.gametime.logic.bluetooth.ControllerService

/** c — Retoma o serviço de monitoramento após reboot ou atualização do app. */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> ControllerService.start(context)
        }
    }
}