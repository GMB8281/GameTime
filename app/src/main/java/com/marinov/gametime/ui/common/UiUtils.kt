package com.marinov.gametime.ui.common

import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.marinov.gametime.logic.settings.SettingsRepository

object UiUtils {

    /** Edge-to-edge (obrigatório no target 35+): aplica insets das barras do sistema. */
    fun applySystemBarInsets(root: View) {
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.updatePadding(left = bars.left, top = bars.top, right = bars.right, bottom = bars.bottom)
            insets
        }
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