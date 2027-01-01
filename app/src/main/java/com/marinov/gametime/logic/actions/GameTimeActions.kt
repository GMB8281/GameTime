package com.marinov.gametime.logic.actions

import android.content.Context
import android.content.Intent

object GameTimeActions {

    const val ACTION_CLOSE_APP = "com.marinov.gametime.action.CLOSE_APP"
    const val MAIN_ACTIVITY = "com.marinov.gametime.ui.MainActivity"

    /**
     * Fecha a UI do GameTime sem forçar encerramento do processo.
     *
     * O fechamento é feito pelo AppCloseController (tasks + Activities vivas + pedido
     * pendente reaplicado em onCreate/onResume), então funciona mesmo com a Activity
     * destruída ou sendo recriada pela restauração da rotação.
     * O broadcast é mantido como caminho adicional para a MainActivity já aberta.
     */
    fun closeApp(context: Context) {
        AppCloseController.requestClose(context)
        broadcastCloseApp(context)
    }

    /** Caminho legado: pede à MainActivity aberta para fechar a UI. */
    fun broadcastCloseApp(context: Context) {
        try {
            context.sendBroadcast(Intent(ACTION_CLOSE_APP).setPackage(context.packageName))
        } catch (_: Exception) {
            // Sem receiver vivo o AppCloseController já cuida do fechamento.
        }
    }
}