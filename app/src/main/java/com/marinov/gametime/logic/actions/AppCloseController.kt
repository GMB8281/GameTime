package com.marinov.gametime.logic.actions

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.marinov.gametime.logic.overlay.LauncherController
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Fecha a UI do GameTime de forma CONFIÁVEL, sem encerrar o processo (o foreground
 * service e os coordenadores de rotação/DND/launcher continuam rodando).
 *
 * Por que um broadcast para a MainActivity não bastava:
 *  - a Activity pode ter sido destruída pelo sistema (processo vivo pelo serviço): não há
 *    receiver registrado e o pedido se perdia — a task continuava em Recentes;
 *  - a restauração da rotação RECREIA a Activity: o receiver antigo já foi desregistrado e
 *    o novo ainda não existe — o pedido caía no meio da recriação;
 *  - se o GameTime ainda é o launcher padrão, um finish simples é seguido de relançamento
 *    imediato pelo sistema (parecia que o app nunca fechava).
 *
 * Como funciona agora:
 *  - ActivityManager.appTasks + AppTask.finishAndRemoveTask() fecham e REMOVEM as tasks
 *    mesmo sem nenhuma Activity viva;
 *  - as Activities vivas também recebem finishAndRemoveTask();
 *  - o pedido fica PENDENTE por uma janela curta e é reaplicado em onCreate/onResume,
 *    então uma recriação no meio do caminho não escapa;
 *  - o fechamento é ADIADO enquanto formos o Home (evita loop de relançamento);
 *  - assim que não resta nenhuma Activity/task, o pedido é concluído e limpo (reabrir o
 *    app manualmente depois funciona normalmente).
 */
object AppCloseController {

    private const val TAG = "GameTimeClose"

    /** Janela máxima de tentativas a partir do pedido de fechamento. */
    private const val CLOSE_WINDOW_MS = 6_000L
    private const val RETRY_INTERVAL_MS = 250L

    private val main = Handler(Looper.getMainLooper())
    private val activities = CopyOnWriteArrayList<Activity>()
    private val initialized = AtomicBoolean(false)

    private lateinit var appContext: Context

    @Volatile
    private var deadline = 0L

    private val attempt = object : Runnable {
        override fun run() {
            if (!isClosePending()) return
            if (closeNow()) {
                // Nada aberto: fechamento concluído.
                deadline = 0L
                return
            }
            main.postDelayed(this, RETRY_INTERVAL_MS)
        }
    }

    /** Chamar em Application.onCreate(). Idempotente. */
    fun init(application: Application) {
        if (!initialized.compareAndSet(false, true)) return
        appContext = application
        application.registerActivityLifecycleCallbacks(
            object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                    activities.add(activity)
                    // Recriação (ex.: rotação restaurada) durante um fechamento em andamento:
                    // a nova janela nasce e é fechada no mesmo passe.
                    if (isClosePending()) schedule()
                }

                override fun onActivityStarted(activity: Activity) {}

                override fun onActivityResumed(activity: Activity) {
                    if (isClosePending()) schedule()
                }

                override fun onActivityPaused(activity: Activity) {}
                override fun onActivityStopped(activity: Activity) {}
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}

                override fun onActivityDestroyed(activity: Activity) {
                    activities.remove(activity)
                }
            }
        )
    }

    /**
     * Pede o fechamento da UI (todas as tasks do app). Pode ser chamado de qualquer thread.
     * Não encerra o processo nem o serviço de monitoramento.
     */
    fun requestClose(context: Context) {
        val app = context.applicationContext
        (app as? Application)?.let { init(it) }
        if (!::appContext.isInitialized) appContext = app
        deadline = SystemClock.elapsedRealtime() + CLOSE_WINDOW_MS
        schedule()
    }

    /** Há um fechamento em andamento (janela ainda válida)? */
    fun isClosePending(): Boolean =
        deadline > 0L && SystemClock.elapsedRealtime() < deadline

    /** Cancela um fechamento pendente (não usado pelos fluxos automáticos). */
    fun cancel() {
        deadline = 0L
        main.removeCallbacks(attempt)
    }

    private fun schedule() {
        main.removeCallbacks(attempt)
        main.post(attempt)
    }

    /** true = não resta nenhuma Activity/task do app (fechamento concluído). */
    private fun closeNow(): Boolean {
        val context = appContext

        // Enquanto o GameTime for o launcher padrão, fechar faria o sistema nos relançar
        // em loop. O launcher é restaurado antes (GamingActions / OverlayLauncherCoordinator);
        // até lá, apenas adiamos e tentamos de novo.
        if (LauncherController.isOurHome(context)) {
            Log.i(TAG, "Fechamento adiado: o GameTime ainda é o launcher padrão")
            return false
        }

        // 1) Activities vivas (caminho normal, com animação de saída).
        activities.forEach { activity ->
            if (activity.isFinishing) return@forEach
            try {
                activity.finishAndRemoveTask()
            } catch (_: Exception) {
                try {
                    activity.finish()
                } catch (_: Exception) {
                }
            }
        }

        // 2) Tasks do app — funciona MESMO sem Activity viva (remove de Recentes e não
        //    permite que o app "volte" com o estado anterior).
        val manager = try {
            context.getSystemService(ActivityManager::class.java)
        } catch (_: Exception) {
            null
        }
        tasks(manager).forEach { task ->
            try {
                task.finishAndRemoveTask()
            } catch (_: Exception) {
            }
        }

        val tasksLeft = tasks(manager).size
        val activitiesLeft = activities.count { !it.isFinishing }
        if (tasksLeft == 0 && activitiesLeft == 0) {
            Log.i(TAG, "UI do GameTime fechada (tasks removidas)")
            return true
        }
        return false
    }

    private fun tasks(manager: ActivityManager?): List<ActivityManager.AppTask> = try {
        manager?.appTasks ?: emptyList()
    } catch (_: Exception) {
        emptyList()
    }
}