package com.marinov.gametime.logic.actions

import android.content.Context
import android.content.Intent

object GameTimeActions {

    const val ACTION_CLOSE_APP = "com.marinov.gametime.action.CLOSE_APP"
    const val MAIN_ACTIVITY = "com.marinov.gametime.ui.MainActivity"

    /** Pede à MainActivity para fechar a UI sem forçar encerramento do processo. */
    fun broadcastCloseApp(context: Context) {
        context.sendBroadcast(Intent(ACTION_CLOSE_APP).setPackage(context.packageName))
    }
}