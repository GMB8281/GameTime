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
import com.marinov.gametime.logic.bluetooth.ControllerState
import com.marinov.gametime.logic.root.RootAvailability
import com.marinov.gametime.logic.settings.SettingsRepository
import com.marinov.gametime.ui.overlay.GameOverlayController

/**
 * Intercepta o botão Home escolhido no controle para ABRIR o overlay (quando fechado).
 *
 * Com a tela desligada ou o dispositivo bloqueado, NADA deve acontecer: o Home é consumido
 * sem abrir overlay e sem deixar o sistema acordar/ir pro launcher (o que forçaria a
 * horizontal e perderia o app rastreado). O overlay também é fechado ao desligar a tela.
 *
 * Enquanto o overlay está aberto (e a tela ativa/desbloqueada), a própria janela focável
 * captura o gamepad; aqui deixamos tudo passar para não roubar os eventos da janela.
 */
@SuppressLint("AccessibilityPolicy")
class HomeKeyAccessibilityService : AccessibilityService() {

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
        unregisterScreenReceiver()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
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
        if (!settings.overlayEnabled ||
            !ControllerState.connected.value ||
            !RootAvailability.isAvailable
        ) {
            return false
        }

        val homeKey = settings.homeButtonKeyCode

        // 2) Tela desligada ou bloqueada: nada deve acontecer.
        if (!isScreenInteractive() || isKeyguardLocked()) {
            if (GameOverlayController.isShowing) GameOverlayController.dismiss()
            // Consome o Home (DOWN/UP/repeat) para não acordar/ir pro launcher;
            // as demais teclas (volume etc.) seguem para o sistema.
            return event.keyCode == homeKey
        }

        // 3) Overlay aberto: a janela focável trata o input. Não consumir nada aqui.
        if (GameOverlayController.isShowing) return false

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