package com.marinov.gametime.ui.common

import android.util.DisplayMetrics
import android.view.KeyEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSmoothScroller
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs

/**
 * Navegação por controle (D-pad) com scroll guiado pelo FOCO — não pelo toque.
 *
 * O RecyclerView padrão decide o próximo foco pelo FocusFinder e depois tenta um scroll
 * genérico; isso deixa o item selecionado meio cortado na borda, ou foca um item que ainda
 * está fora da tela (parece que "perdeu o foco"). Aqui o caminho é determinístico:
 *
 *  1) a tecla vira um índice alvo (coluna/linha reais, sem cruzar linha no esquerda/direita);
 *  2) se o alvo já existe na tela, o foco vai para ele e a grade rola o MÍNIMO necessário
 *     para o card inteiro (com margens) caber na área útil — "descer aos poucos";
 *  3) se o alvo ainda não foi montado, a grade rola suavemente até ele e o foco é aplicado
 *     no instante em que o item aparece;
 *  4) a posição focada é lembrada antes de qualquer troca de dados/métricas e devolvida
 *     depois, então rebind, mudança de colunas ou troca de rótulos não derrubam o foco.
 *
 * Scroll por toque continua livre: nada aqui interfere em fling/arrasto.
 */
class GridNavigator(
    private val recycler: RecyclerView,
    private val spanCount: () -> Int,
    private val itemCount: () -> Int,
    /** Pickers: esquerda/direita nunca escapam da grade (a toolbar só é alcançada subindo). */
    private val blockHorizontalExit: Boolean = false
) {

    companion object {
        const val NO_POSITION = -1
        private const val SPEED_MS_PER_INCH = 30f
        private val SCROLL_INTERPOLATOR = DecelerateInterpolator()

        fun directionOf(keyCode: Int): Int = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
            KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
            KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
            else -> 0
        }

        fun isConfirmKey(keyCode: Int): Boolean =
            keyCode == KeyEvent.KEYCODE_BUTTON_A ||
                    keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                    keyCode == KeyEvent.KEYCODE_ENTER
    }

    /** Alvo aguardando o item ser montado durante o scroll. */
    private var pendingPosition = NO_POSITION

    /** Última posição focada — usada para devolver o foco após um rebind. */
    private var rememberedPosition = NO_POSITION
    private var shouldRestoreFocus = false
    private var attached = false

    private val scrollListener = object : RecyclerView.OnScrollListener() {
        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            resolvePendingFocus()
        }

        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                resolvePendingFocus()
                if (pendingPosition == NO_POSITION) {
                    recycler.focusedChild?.let { ensureChildVisible(it) }
                }
            }
        }
    }

    fun attach() {
        if (attached) return
        attached = true
        recycler.addOnScrollListener(scrollListener)
    }

    fun detach() {
        if (!attached) return
        attached = false
        recycler.removeOnScrollListener(scrollListener)
        clearMemory()
    }

    /** Esquece foco/alvo (ex.: troca de aba, que volta ao topo). */
    fun clearMemory() {
        pendingPosition = NO_POSITION
        rememberedPosition = NO_POSITION
        shouldRestoreFocus = false
    }

    // ---------------------------------------------------------------------------------------
    // Teclas direcionais
    // ---------------------------------------------------------------------------------------

    /** true = tecla consumida pela grade; false = deixa o sistema procurar foco fora dela. */
    fun moveFocus(from: Int, direction: Int): Boolean {
        val count = itemCount()
        if (from < 0 || from >= count) return false
        val span = spanCount().coerceAtLeast(1)
        val column = from % span

        val target = when (direction) {
            View.FOCUS_LEFT -> if (column == 0) NO_POSITION else from - 1
            View.FOCUS_RIGHT ->
                if (column == span - 1 || from + 1 >= count) NO_POSITION else from + 1
            View.FOCUS_UP -> if (from - span < 0) NO_POSITION else from - span
            View.FOCUS_DOWN -> if (from + span >= count) NO_POSITION else from + span
            else -> NO_POSITION
        }

        if (target == NO_POSITION) {
            // Sem alvo na grade: nos pickers o foco não sai pelas laterais.
            return blockHorizontalExit &&
                    (direction == View.FOCUS_LEFT || direction == View.FOCUS_RIGHT)
        }
        focusPosition(target)
        return true
    }

    /** Foca um índice garantindo que ele termine inteiro na área útil. */
    fun focusPosition(position: Int) {
        if (position < 0 || position >= itemCount()) return
        rememberedPosition = position
        shouldRestoreFocus = false

        val holder = recycler.findViewHolderForAdapterPosition(position)
        if (holder != null && holder.itemView.isLaidOut) {
            pendingPosition = NO_POSITION
            // O LayoutManager chama ensureChildVisible() ao receber o foco.
            // Em modo toque requestFocus() é no-op: nenhum scroll é forçado.
            holder.itemView.requestFocus()
        } else {
            pendingPosition = position
            smoothScrollTo(position)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Scroll mínimo para o item focado
    // ---------------------------------------------------------------------------------------

    /** Chamado pelo FocusGridLayoutManager sempre que um filho recebe foco. */
    fun ensureChildVisible(child: View) {
        val manager = recycler.layoutManager as? LinearLayoutManager ?: return
        if (!child.isLaidOut || recycler.height == 0) return

        val top = manager.getDecoratedTop(child)
        val bottom = manager.getDecoratedBottom(child)
        val min = recycler.paddingTop
        val max = recycler.height - recycler.paddingBottom
        if (max <= min) return

        val dy = when {
            bottom - top > max - min -> top - min          // item maior que a área: alinha no topo
            bottom > max -> bottom - max                   // desce só o que falta
            top < min -> top - min                         // sobe só o que falta
            else -> 0
        }
        if (dy == 0) return

        // Duração curta e limitada: o movimento acompanha o foco, sem saltos nem espera longa.
        val duration = (abs(dy) * 0.6f).toInt().coerceIn(120, 420)
        recycler.smoothScrollBy(0, dy, SCROLL_INTERPOLATOR, duration)
    }

    private fun smoothScrollTo(position: Int) {
        val manager = recycler.layoutManager as? LinearLayoutManager ?: return
        val scroller = object : LinearSmoothScroller(recycler.context) {
            // SNAP_TO_ANY = menor deslocamento que deixa o alvo totalmente visível.
            override fun getVerticalSnapPreference(): Int = SNAP_TO_ANY

            override fun calculateSpeedPerPixel(displayMetrics: DisplayMetrics): Float =
                SPEED_MS_PER_INCH / displayMetrics.densityDpi
        }
        scroller.targetPosition = position
        manager.startSmoothScroll(scroller)
    }

    private fun resolvePendingFocus() {
        if (pendingPosition == NO_POSITION) return
        val holder = recycler.findViewHolderForAdapterPosition(pendingPosition) ?: return
        if (!holder.itemView.isLaidOut) return
        val position = pendingPosition
        pendingPosition = NO_POSITION
        rememberedPosition = position
        holder.itemView.requestFocus()
    }

    // ---------------------------------------------------------------------------------------
    // Sobrevivência do foco (rebind, colunas novas, rótulos on/off)
    // ---------------------------------------------------------------------------------------

    /** Chamado ANTES de notifyDataSetChanged/remoções, enquanto o foco ainda existe. */
    fun rememberFocus() {
        if (!recycler.hasFocus()) return
        val focused = recycler.focusedChild ?: return
        val holder = recycler.findContainingViewHolder(focused) ?: return
        val position = holder.bindingAdapterPosition
        if (position != RecyclerView.NO_POSITION) {
            rememberedPosition = position
            shouldRestoreFocus = true
        }
    }

    /** Chamado depois de cada layout do RecyclerView. */
    fun onLayoutCompleted() {
        resolvePendingFocus()

        if (shouldRestoreFocus) {
            shouldRestoreFocus = false
            if (!recycler.hasFocus() &&
                rememberedPosition >= 0 &&
                rememberedPosition < itemCount()
            ) {
                focusPosition(rememberedPosition)
                return
            }
        }

        // Rede de segurança: nada de item focado meio cortado após um layout.
        if (pendingPosition == NO_POSITION &&
            recycler.scrollState == RecyclerView.SCROLL_STATE_IDLE
        ) {
            recycler.focusedChild?.let { ensureChildVisible(it) }
        }
    }
}