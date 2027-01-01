package com.marinov.gametime.logic.actions

import android.content.Context
import android.content.Intent
import android.os.SystemClock

object GameTimeActions {

    const val ACTION_CLOSE_APP = "com.marinov.gametime.action.CLOSE_APP"
    const val MAIN_ACTIVITY = "com.marinov.gametime.ui.MainActivity"

    /** Janela curta em que uma Activity que (re)aparecer deve fechar imediatamente. */
    private const val CLOSE_WINDOW_MS = 5_000L

    @Volatile
    private var closeUntil = 0L

    /**
     * Fecha a UI sem encerrar o processo (o foreground service continua monitorando).
     * Cobre os três casos: Activity viva (receiver), Activity sendo recriada pela
     * restauração da rotação e relançamento pelo sistema enquanto ainda somos o Home.
     */
    fun closeApp(context: Context) {
        closeUntil = SystemClock.elapsedRealtime() + CLOSE_WINDOW_MS
        broadcastCloseApp(context)
    }

    fun broadcastCloseApp(context: Context) {
        try {
            context.sendBroadcast(Intent(ACTION_CLOSE_APP).setPackage(context.packageName))
        } catch (_: Exception) {
        }
    }

    /** Consultado em onCreate/onResume da MainActivity. */
    fun shouldCloseOnStart(): Boolean = SystemClock.elapsedRealtime() < closeUntil

    /** Chamado quando a UI efetivamente fechou (evita fechar uma reabertura manual). */
    fun markClosed() {
        closeUntil = 0L
    }
}