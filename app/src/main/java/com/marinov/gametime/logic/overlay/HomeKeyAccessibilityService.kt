package com.marinov.gametime.logic.overlay

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import com.marinov.gametime.logic.gaming.GamingMode
import com.marinov.gametime.logic.root.RootAvailability
import com.marinov.gametime.logic.settings.SettingsRepository
import com.marinov.gametime.ui.overlay.GameOverlayController

/**
 * Intercepta o botão Home escolhido no controle para ABRIR o overlay (quando fechado).
 *
 * Além disso, este serviço é a "casa" da janela do overlay: o GameOverlayController usa
 * o WindowManager DESTE serviço para criar uma janela TYPE_ACCESSIBILITY_OVERLAY, que
 * fica acima de QUALQUER janela de aplicativo — inclusive SurfaceView de jogos com
 * setZOrderOnTop(true), que cobriam o overlay comum (o toque funcionava, mas a UI ficava
 * invisível: "navegar às cegas").
 *
 * Com o overlay aberto, as teclas são roteadas AQUI para o GameOverlayController
 * (a filtragem de acessibilidade acontece antes do despacho para a janela focada),
 * então a navegação funciona mesmo que a janela não receba foco de input.
 *
 * Com a tela desligada ou o dispositivo bloqueado, NADA deve acontecer: o Home é
 * consumido sem abrir overlay e sem acordar/ir pro launcher. O overlay também é
 * fechado ao desligar a tela.
 */
@SuppressLint("AccessibilityPolicy")
class HomeKeyAccessibilityService : AccessibilityService() {

    companion object {
        /** Instância viva do serviço; usada pelo overlay para criar a janela de acessibilidade. */
        @Volatile
        var instance: HomeKeyAccessibilityService? = null
            private set
    }

    private var screenReceiverRegistered = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                GameOverlayController.dismiss()
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        serviceInfo?.let { info ->
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
            serviceInfo = info
        }
        if (!screenReceiverRegistered) {
            ContextCompat.registerReceiver(
                this,
                screenReceiver,
                IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            screenReceiverRegistered = true
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        // A janela de acessibilidade morre com o serviço: fecha o overlay de forma limpa.
        GameOverlayController.dismiss()
        unregisterScreenReceiver()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        GameOverlayController.dismiss()
        unregisterScreenReceiver()
        super.onDestroy()
    }

    private fun unregisterScreenReceiver() {
        if (screenReceiverRegistered) {
            try {
                unregisterReceiver(screenReceiver)
            } catch (_: Exception) {
            }
            screenReceiverRegistered = false
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            // Não deixa a lock screen/launcher (ao acordar) sobrescrever o app rastreado.
            if (isScreenInteractive() && !isKeyguardLocked()) {
                ForegroundAppTracker.update(event.packageName?.toString())
            }
        }
    }

    override fun onInterrupt() {}

    override fun onKeyEvent(event: KeyEvent): Boolean {
        // 1) Modo captura (diálogo "Definir botão Home"): entrega a tecla ao diálogo.
        HomeKeyCapture.listener?.let { listener ->
            if (!HomeKeys.isCapturable(event.keyCode)) return false
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                listener(event.keyCode)
            }
            return true
        }

        val settings = SettingsRepository.settings.value
        val overlayShowing = GameOverlayController.isShowing

        if (!settings.overlayEnabled ||
            !GamingMode.isActive ||
            !RootAvailability.isAvailable
        ) {
            if (overlayShowing) GameOverlayController.dismiss()
            return false
        }

        val homeKey = settings.homeButtonKeyCode

        // 2) Tela desligada ou bloqueada: nada deve acontecer.
        if (!isScreenInteractive() || isKeyguardLocked()) {
            if (overlayShowing) GameOverlayController.dismiss()
            // Consome o Home (DOWN/UP/repeat) para não acordar/ir pro launcher;
            // as demais teclas (volume etc.) seguem para o sistema.
            return event.keyCode == homeKey
        }

        // 3) Overlay aberto: roteia as teclas diretamente para ele. A filtragem de
        //    acessibilidade vem ANTES do despacho à janela focada, então isto funciona
        //    mesmo quando a janela (TYPE_ACCESSIBILITY_OVERLAY) não tem foco de input.
        //    O que o overlay não consome (volume etc.) segue o fluxo normal.
        if (overlayShowing) {
            return GameOverlayController.handleKey(event)
        }

        // 4) Overlay fechado: o botão Home abre o overlay (exceto dentro do nosso app).
        if (event.keyCode == homeKey) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (ForegroundAppTracker.currentPackage != packageName) {
                    GameOverlayController.show(applicationContext)
                }
            }
            return true
        }
        return false
    }

    private fun isScreenInteractive(): Boolean = try {
        getSystemService(PowerManager::class.java)?.isInteractive ?: true
    } catch (_: Exception) {
        true
    }

    private fun isKeyguardLocked(): Boolean = try {
        getSystemService(KeyguardManager::class.java)?.isKeyguardLocked ?: false
    } catch (_: Exception) {
        false
    }
}