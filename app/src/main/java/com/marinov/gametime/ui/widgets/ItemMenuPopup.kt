package com.marinov.gametime.ui.widget

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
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
 * Largura: o card abraça exatamente a linha mais larga (sem minWidth), então a área clicável
 * de cada linha ocupa toda a largura visível do popup.
 *
 * Animação: escala + fade a partir do ícone (cresce de baixo para cima quando está acima do
 * ícone), com as linhas entrando em cascata; saída curta e reversa.
 *
 * Trava de soltura ([requireRelease] = true, usada quando o popup foi aberto segurando A/Enter):
 * enquanto o botão do long-press não for solto, nenhum item pode ser acionado.
 */
class ItemMenuPopup(
    private val anchor: View,
    entries: List<Entry>,
    private val requireRelease: Boolean = false,
    private val onSelected: (Entry) -> Unit
) {

    companion object {
        const val ACTION_OPEN = 0
        const val ACTION_MOVE = 1
        const val ACTION_REMOVE = 2

        private const val ENTER_DURATION = 200L
        private const val EXIT_DURATION = 110L
        private val ENTERInterpolator = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
        private val EXIT_INTERPOLATOR = PathInterpolator(0.3f, 0f, 0.8f, 0.15f)

        private fun isConfirmKey(keyCode: Int): Boolean =
            keyCode == KeyEvent.KEYCODE_BUTTON_A ||
                    keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                    keyCode == KeyEvent.KEYCODE_ENTER
    }

    data class Entry(val id: Int, @DrawableRes val iconRes: Int, val label: String)

    private val content: View =
        LayoutInflater.from(anchor.context).inflate(R.layout.popup_item_menu, null)
    private val container: LinearLayout = content.findViewById(R.id.menu_container)
    private val popupWindow: PopupWindow

    /** true enquanto o botão que abriu o popup (long-press) ainda não foi solto. */
    private var locked = requireRelease

    /** Item em que um DOWN novo (válido) foi recebido e aguarda o UP. */
    private var pressedRow: View? = null

    /** Saída em andamento: ignora novos cliques até fechar de vez. */
    private var dismissing = false

    init {
        entries.forEach { entry ->
            val row = LayoutInflater.from(anchor.context)
                .inflate(R.layout.item_popup_menu_row, container, false)
            row.findViewById<ImageView>(R.id.menu_row_icon).setImageResource(entry.iconRes)
            row.findViewById<TextView>(R.id.menu_row_label).text = entry.label
            row.setOnClickListener {
                if (dismissing) return@setOnClickListener
                // Fecha na hora: a ação (ex.: modo mover) precisa do foco de volta na grade.
                dismissImmediately()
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
            setOnDismissListener { dismissing = false }
        }
    }

    private fun handleConfirmKey(row: View, event: KeyEvent) {
        if (dismissing) return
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
        if (popupWindow.isShowing) return
        val metrics = anchor.resources.displayMetrics
        val margin = dp(8)
        val gap = dp(4)

        // AT_MOST (e não UNSPECIFIED): o card abraça o conteúdo e todas as linhas ficam
        // com a mesma largura — a do item mais largo.
        val maxWidth = (metrics.widthPixels - 2 * margin).coerceAtLeast(dp(120))
        content.measure(
            View.MeasureSpec.makeMeasureSpec(maxWidth, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val width = content.measuredWidth
        val height = content.measuredHeight
        popupWindow.width = width
        popupWindow.height = height

        val location = IntArray(2)
        anchor.getLocationOnScreen(location)
        val anchorCenterX = location[0] + anchor.width / 2

        // Centralizado horizontalmente sobre o ícone, clampado à tela.
        var x = anchorCenterX - width / 2
        x = x.coerceIn(margin, (metrics.widthPixels - width - margin).coerceAtLeast(margin))

        // Prefere acima do ícone (como nos launchers); senão, abaixo.
        var y = location[1] - height - gap
        val above = y >= margin
        if (!above) y = location[1] + anchor.height + gap
        y = y.coerceIn(margin, (metrics.heightPixels - height - margin).coerceAtLeast(margin))

        popupWindow.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)
        playEnterAnimation(anchorCenterX - x, above, width, height)
        container.getChildAt(0)?.requestFocus()
    }

    /** Saída animada (B / cancelar). */
    fun dismiss() {
        if (!popupWindow.isShowing || dismissing) return
        dismissing = true
        cancelAnimations()
        content.animate()
            .alpha(0f)
            .scaleX(0.92f)
            .scaleY(0.92f)
            .setDuration(EXIT_DURATION)
            .setInterpolator(EXIT_INTERPOLATOR)
            .withEndAction { dismissNow() }
            .start()
    }

    /** Saída imediata (seleção de item / destruição da tela). */
    fun dismissImmediately() {
        cancelAnimations()
        dismissNow()
    }

    private fun dismissNow() {
        dismissing = false
        pressedRow = null
        if (popupWindow.isShowing) popupWindow.dismiss()
    }

    private fun playEnterAnimation(pivotX: Int, above: Boolean, width: Int, height: Int) {
        cancelAnimations()
        content.pivotX = pivotX.toFloat().coerceIn(0f, width.toFloat())
        content.pivotY = if (above) height.toFloat() else 0f
        content.alpha = 0f
        content.scaleX = 0.88f
        content.scaleY = 0.88f
        content.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(ENTER_DURATION)
            .setInterpolator(ENTERInterpolator)
            .start()

        val shift = dp(6).toFloat() * if (above) 1f else -1f
        for (i in 0 until container.childCount) {
            val row = container.getChildAt(i)
            row.alpha = 0f
            row.translationY = shift
            row.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(30L + i * 25L)
                .setDuration(170L)
                .setInterpolator(ENTERInterpolator)
                .start()
        }
    }

    private fun cancelAnimations() {
        content.animate().cancel()
        for (i in 0 until container.childCount) {
            val row = container.getChildAt(i)
            row.animate().cancel()
            row.alpha = 1f
            row.translationY = 0f
        }
    }

    private fun dp(value: Int): Int =
        (value * anchor.resources.displayMetrics.density).toInt()
}