package com.marinov.gametime.ui.widget

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.annotation.DrawableRes
import com.marinov.gametime.R

/**
 * Popup de contexto ancorado ao ícone, no estilo do menu de long-press dos launchers.
 * Navegável por D-pad/controle; B fecha.
 *
 * Trava de soltura ([requireRelease] = true, usada quando o popup foi aberto segurando A/Enter):
 * enquanto o botão do long-press não for solto, nenhum item pode ser acionado.
 *  - Os eventos DOWN de auto-repeat (repeatCount > 0) gerados pelo botão ainda pressionado são
 *    ignorados: eles não contam como um clique.
 *  - O primeiro UP recebido é a soltura do long-press e só destrava o popup (não clica).
 *  - Se esse UP não chegar ao popup, um DOWN novo (repeatCount == 0) também destrava, pois só
 *    pode existir depois de o botão ter sido solto.
 *  - Um clique só dispara com DOWN novo + UP no mesmo item, já destravado.
 */
class ItemMenuPopup(
    private val anchor: View,
    entries: List<Entry>,
    private val requireRelease: Boolean = false,
    onSelected: (Entry) -> Unit
) {

    companion object {
        const val ACTION_OPEN = 0
        const val ACTION_MOVE = 1
        const val ACTION_REMOVE = 2

        private fun isConfirmKey(keyCode: Int): Boolean =
            keyCode == KeyEvent.KEYCODE_BUTTON_A ||
                    keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                    keyCode == KeyEvent.KEYCODE_ENTER
    }

    data class Entry(val id: Int, @DrawableRes val iconRes: Int, val label: String)

    private val content: View =
        LayoutInflater.from(anchor.context).inflate(R.layout.popup_item_menu, null)
    private val popupWindow: PopupWindow

    /** true enquanto o botão que abriu o popup (long-press) ainda não foi solto. */
    private var locked = requireRelease

    /** Item em que um DOWN novo (válido) foi recebido e aguarda o UP. */
    private var pressedRow: View? = null

    init {
        val container = content.findViewById<LinearLayout>(R.id.menu_container)
        entries.forEach { entry ->
            val row = LayoutInflater.from(anchor.context)
                .inflate(R.layout.item_popup_menu_row, container, false)
            row.findViewById<ImageView>(R.id.menu_row_icon).setImageResource(entry.iconRes)
            row.findViewById<TextView>(R.id.menu_row_label).text = entry.label
            row.setOnClickListener {
                dismiss()
                onSelected(entry)
            }
            row.setOnKeyListener { _, keyCode, event ->
                when {
                    isConfirmKey(keyCode) -> {
                        handleConfirmKey(row, event)
                        true
                    }
                    keyCode == KeyEvent.KEYCODE_BUTTON_B -> {
                        if (event.action == KeyEvent.ACTION_UP) dismiss()
                        true
                    }
                    else -> false
                }
            }
            container.addView(row)
        }
        popupWindow = PopupWindow(
            content,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true
        ).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }
    }

    private fun handleConfirmKey(row: View, event: KeyEvent) {
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                // Auto-repeat do botão ainda segurado nunca arma um clique.
                if (event.repeatCount == 0) {
                    locked = false
                    pressedRow = row
                }
            }
            KeyEvent.ACTION_UP -> {
                val validPress = pressedRow === row && !event.isCanceled
                pressedRow = null
                if (locked) {
                    // Soltura do botão do long-press: apenas destrava.
                    locked = false
                } else if (validPress) {
                    row.performClick()
                }
            }
        }
    }

    fun show() {
        val unspecified = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        content.measure(unspecified, unspecified)
        val width = content.measuredWidth
        val height = content.measuredHeight
        popupWindow.width = width
        popupWindow.height = height

        val location = IntArray(2)
        anchor.getLocationOnScreen(location)
        val metrics = anchor.resources.displayMetrics
        val margin = dp(8)
        val gap = dp(4)

        // Centralizado horizontalmente sobre o ícone, clampado à tela
        var x = location[0] + anchor.width / 2 - width / 2
        x = x.coerceIn(margin, (metrics.widthPixels - width - margin).coerceAtLeast(margin))

        // Prefere acima do ícone (como nos launchers); senão, abaixo
        var y = location[1] - height - gap
        if (y < margin) y = location[1] + anchor.height + gap
        y = y.coerceIn(margin, (metrics.heightPixels - height - margin).coerceAtLeast(margin))

        popupWindow.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)
        content.findViewById<LinearLayout>(R.id.menu_container).getChildAt(0)?.requestFocus()
    }

    fun dismiss() {
        if (popupWindow.isShowing) popupWindow.dismiss()
    }

    private fun dp(value: Int): Int =
        (value * anchor.resources.displayMetrics.density).toInt()
}