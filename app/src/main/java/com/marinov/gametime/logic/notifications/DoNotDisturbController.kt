package com.marinov.gametime.logic.notifications

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log

/**
 * Ativa Não Perturbe apenas quando o filtro estava em ALL antes da conexão.
 * A preferência de posse é persistida para que uma morte/recriação do processo não deixe
 * o dispositivo permanentemente em silêncio. Modos ativos antes da conexão nunca são alterados.
 */
object DoNotDisturbController {

    private const val TAG = "GameTimeDnd"
    private const val PREFS = "gametime_dnd"
    private const val KEY_OWNED = "dnd_enabled_by_gametime"

    fun hasPolicyAccess(context: Context): Boolean = try {
        notificationManager(context).isNotificationPolicyAccessGranted
    } catch (_: Exception) {
        false
    }

    fun policyAccessIntent(): Intent =
        Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)

    /** Reconcilia o estado desejado. Deve ser chamado fora da main thread. */
    @Synchronized
    fun reconcile(context: Context, connected: Boolean, enabled: Boolean) {
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val ownsDnd = prefs.getBoolean(KEY_OWNED, false)
        val manager = try {
            notificationManager(appContext)
        } catch (e: Exception) {
            Log.w(TAG, "NotificationManager indisponível", e)
            return
        }

        if (!manager.isNotificationPolicyAccessGranted) {
            Log.w(TAG, "Acesso à política de Não Perturbe não concedido")
            // Mantém a posse persistida caso seja necessário restaurar o estado mais tarde.
            return
        }

        if (connected && enabled) {
            val current = manager.currentInterruptionFilter

            if (ownsDnd) {
                // Se o filtro mudou enquanto conectado, respeita a alteração externa/manual.
                if (current != NotificationManager.INTERRUPTION_FILTER_NONE) {
                    clearOwnership(prefs)
                }
                return
            }

            // Não substitui PRIORITY, ALARMS, NONE ou qualquer outro estado já ativo.
            if (current != NotificationManager.INTERRUPTION_FILTER_ALL) {
                Log.i(TAG, "Modo Não Perturbe já ativo antes da conexão; mantendo-o")
                return
            }

            // Persiste a posse ANTES de alterar o sistema, para permitir restauração após crash.
            if (!prefs.edit().putBoolean(KEY_OWNED, true).commit()) {
                Log.w(TAG, "Não foi possível persistir a posse temporária de Não Perturbe")
                return
            }

            try {
                manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE)
                Log.i(TAG, "Não Perturbe ativado temporariamente pela conexão do controle")
            } catch (e: Exception) {
                clearOwnership(prefs)
                Log.w(TAG, "Falha ao ativar Não Perturbe", e)
            }
            return
        }

        if (!ownsDnd) return

        val current = manager.currentInterruptionFilter
        if (current == NotificationManager.INTERRUPTION_FILTER_NONE ||
            current == NotificationManager.INTERRUPTION_FILTER_ALL
        ) {
            try {
                // ALL também é seguro aqui: a chamada anterior pode ainda estar a caminho do
                // serviço de notificações quando o controle desconecta rapidamente.
                manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                clearOwnership(prefs)
                Log.i(TAG, "Não Perturbe temporário desativado após desconectar o controle")
            } catch (e: Exception) {
                Log.w(TAG, "Falha ao restaurar o filtro de notificações", e)
            }
        } else {
            // Outro modo passou a valer: não o desativa em nome do GameTime.
            clearOwnership(prefs)
            Log.i(TAG, "Outro filtro está ativo; restauração automática ignorada")
        }
    }

    private fun notificationManager(context: Context): NotificationManager =
        context.getSystemService(NotificationManager::class.java)
            ?: throw IllegalStateException("NotificationManager indisponível")

    private fun clearOwnership(prefs: android.content.SharedPreferences) {
        prefs.edit().remove(KEY_OWNED).commit()
    }
}
