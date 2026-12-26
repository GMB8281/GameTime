package com.marinov.gametime.logic.overlay

import com.marinov.gametime.ui.overlay.GameOverlayController

/**
 * Último app em primeiro plano, visto pelos eventos de janela da acessibilidade
 * (e semeado pela MainActivity). Usado para:
 *  - "Home no nosso app não faz nada";
 *  - saber qual app o overlay deve oferecer para fechar.
 */
object ForegroundAppTracker {
    @Volatile
    var currentPackage: String? = null
        private set

    fun update(packageName: String?) {
        if (packageName.isNullOrEmpty()) return
        if (packageName == "com.android.systemui") return
        // Janelas do próprio overlay não podem sobrescrever o app alvo.
        if (GameOverlayController.isShowing) return
        currentPackage = packageName
    }
}