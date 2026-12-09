package com.marinov.gametime.ui.common

import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.widget.Toast
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.marinov.gametime.logic.settings.SettingsRepository

object UiUtils {

    /**
     * Ajusta o root quando edge-to-edge está ativo e impede que os mesmos insets sejam
     * reaplicados pelos componentes filhos. Em janelas tradicionais, apenas bloqueia a
     * redistribuição dos insets: o próprio decor já posicionou o conteúdo fora das barras.
     */
    fun applySystemBarInsets(root: View, applyInsetsAsPadding: Boolean = true) {
        val initialLeft = root.paddingLeft
        val initialTop = root.paddingTop
        val initialRight = root.paddingRight
        val initialBottom = root.paddingBottom
        val handledTypes = WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout()

        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(handledTypes)
            if (applyInsetsAsPadding) {
                view.updatePadding(
                    left = initialLeft + bars.left,
                    top = initialTop + bars.top,
                    right = initialRight + bars.right,
                    bottom = initialBottom + bars.bottom
                )
            }

            // Quando edge-to-edge está ativo, o root já reservou o espaço das barras.
            // Quando não está, o decor já o fez. Em ambos os casos os filhos não devem
            // reaplicar os mesmos insets (NavigationBarView duplicava o padding inferior).
            // Zere somente barras/recorte: IME e outros insets continuam sendo encaminhados.
            WindowInsetsCompat.Builder(insets)
                .setInsets(handledTypes, Insets.NONE)
                .build()
        }
        ViewCompat.requestApplyInsets(root)
    }

    fun isLandscape(context: Context): Boolean =
        context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    /**
     * Rótulos da grade: sempre visíveis em retrato; na horizontal dependem da preferência
     * do usuário (Configurações → Interface).
     */
    fun gridLabelsVisible(context: Context): Boolean =
        !isLandscape(context) || SettingsRepository.settings.value.showLabelsInLandscape

    fun toast(context: Context, text: String) {
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    }
}