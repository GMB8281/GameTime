package com.marinov.gametime.logic.overlay

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.net.toUri
import com.marinov.gametime.R
import com.marinov.gametime.logic.gaming.GamingMode
import com.marinov.gametime.logic.root.RootAvailability
import com.marinov.gametime.logic.root.RootShell
import com.marinov.gametime.logic.settings.SettingsRepository
import com.marinov.gametime.ui.overlay.GameOverlayController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds

/**
 * Mantém o recurso "Overlay sobre jogos" reconciliado com o estado real:
 *  - modo gaming ativo (controle conectado OU manual/latch) + opção ligada + root →
 *    GameTime vira launcher (backup do anterior), acessibilidade ligada e permissão
 *    de sobreposição concedida;
 *  - modo gaming desativado / opção desligada / sem root → overlay fechado, launcher
 *    restaurado, interceptação encerrada.
 *  - Proteção: se somos o launcher sem root, abre a escolha de launcher com toast.
 */
object OverlayLauncherCoordinator {

    private const val TAG = "GameTimeOverlay"
    private const val WARNING_COOLDOWN_MS = 30_000L

    private val started = AtomicBoolean(false)
    private val refreshRequests = MutableStateFlow(0L)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())

    private var lastNoRootWarningAt = 0L
    private var lastA11yWarningAt = 0L
    private var lastOverlayPermWarningAt = 0L

    private data class Inputs(
        val gamingActive: Boolean,
        val stateKnown: Boolean,
        val overlayEnabled: Boolean,
        val rootAvailable: Boolean,
        val refreshVersion: Long
    )

    /** Deve ser chamado depois de SettingsRepository.init(), RootAvailability.init() e GamingMode.start(). */
    @OptIn(FlowPreview::class)
    fun start(context: Context) {
        if (!started.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        scope.launch {
            combine(
                GamingMode.active,
                GamingMode.known,
                SettingsRepository.settings,
                RootAvailability.available,
                refreshRequests
            ) { gamingActive, known, settings, root, version ->
                Inputs(
                    gamingActive = gamingActive,
                    stateKnown = known,
                    overlayEnabled = settings.overlayEnabled,
                    rootAvailable = root,
                    refreshVersion = version
                )
            }.distinctUntilChanged()
                .debounce(300L.milliseconds) // evita flicker em recriações rápidas do serviço
                .collect { state ->
                    try {
                        reconcile(appContext, state)
                    } catch (e: Exception) {
                        Log.e(TAG, "Falha na reconciliação do overlay/launcher", e)
                    }
                }
        }
    }

    fun refresh() {
        refreshRequests.value += 1L
    }

    private fun reconcile(context: Context, state: Inputs) {
        // Estado do controle ainda não confirmado: espera o sync para não desfazer
        // a trava durante uma recriação do serviço (ativação manual já é conhecida).
        if (state.gamingActive && !state.stateKnown) return
        val want = state.gamingActive && state.overlayEnabled && state.rootAvailable
        if (want) {
            ensureOverlayPermission(context)
            if (!HomeKeyServiceController.isEnabled(context)) {
                if (!HomeKeyServiceController.enable(context)) warnAccessibility(context)
            }
            if (!LauncherController.isOurHome(context)) {
                if (!LauncherController.becomeDefault(context)) {
                    toast(context, R.string.launcher_switch_failed)
                }
            }
        } else {
            GameOverlayController.dismiss()
            if (LauncherController.isOurHome(context)) {
                if (state.rootAvailable) {
                    if (!LauncherController.restorePrevious(context)) {
                        toast(context, R.string.launcher_restore_failed)
                        LauncherController.openHomeSettings(context)
                    }
                } else {
                    warnNoRoot(context)
                }
            }
            if (state.rootAvailable) HomeKeyServiceController.disable(context)
        }
    }

    private fun ensureOverlayPermission(context: Context) {
        if (Settings.canDrawOverlays(context)) return
        if (RootShell.isRootAvailable()) {
            RootShell.exec(listOf("appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow"))
        }
        if (Settings.canDrawOverlays(context)) return
        val now = System.currentTimeMillis()
        if (now - lastOverlayPermWarningAt < WARNING_COOLDOWN_MS) return
        lastOverlayPermWarningAt = now
        toast(context, R.string.overlay_permission_failed)
        try {
            context.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    "package:${context.packageName}".toUri()
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) {
        }
    }

    private fun warnNoRoot(context: Context) {
        val now = System.currentTimeMillis()
        if (now - lastNoRootWarningAt < WARNING_COOLDOWN_MS) return
        lastNoRootWarningAt = now
        toast(context, R.string.choose_other_launcher)
        LauncherController.openHomeSettings(context)
    }

    private fun warnAccessibility(context: Context) {
        val now = System.currentTimeMillis()
        if (now - lastA11yWarningAt < WARNING_COOLDOWN_MS) return
        lastA11yWarningAt = now
        toast(context, R.string.accessibility_enable_failed)
        try {
            context.startActivity(
                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) {
        }
    }

    private fun toast(context: Context, @StringRes res: Int) {
        main.post { Toast.makeText(context, res, Toast.LENGTH_LONG).show() }
    }
}