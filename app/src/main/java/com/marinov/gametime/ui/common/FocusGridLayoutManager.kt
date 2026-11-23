package com.marinov.gametime.ui.common

import android.content.Context
import android.view.FocusFinder
import android.view.View
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * GridLayoutManager que entrega o "scroll até o foco" ao GridNavigator.
 *
 * Ao devolver true em onRequestChildFocus, o scroll genérico do RecyclerView é suprimido:
 * quem rola é o navegador, com o deslocamento mínimo para o card inteiro aparecer. Isso vale
 * para qualquer origem do foco — tecla, retorno da toolbar/rail ou restauração após rebind.
 */
class FocusGridLayoutManager(
    context: Context,
    spanCount: Int,
    private val blockHorizontalExit: Boolean = false
) : GridLayoutManager(context, spanCount) {

    var onChildFocused: ((View) -> Unit)? = null

    private var host: RecyclerView? = null

    override fun onAttachedToWindow(view: RecyclerView) {
        super.onAttachedToWindow(view)
        host = view
    }

    override fun onDetachedFromWindow(view: RecyclerView, recycler: RecyclerView.Recycler) {
        super.onDetachedFromWindow(view, recycler)
        host = null
        onChildFocused = null
    }

    override fun onRequestChildFocus(
        parent: RecyclerView,
        state: RecyclerView.State,
        child: View,
        focused: View?
    ): Boolean {
        onChildFocused?.invoke(child)
        return true
    }

    override fun onInterceptFocusSearch(focused: View, direction: Int): View? {
        if (!blockHorizontalExit) return null
        if (direction != View.FOCUS_LEFT && direction != View.FOCUS_RIGHT) return null
        val recycler = host ?: return null
        val inside = FocusFinder.getInstance().findNextFocus(recycler, focused, direction)
        return if (inside == null) focused else null
    }
}