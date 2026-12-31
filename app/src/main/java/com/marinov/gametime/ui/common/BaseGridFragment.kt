package com.marinov.gametime.ui.common

import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.snackbar.Snackbar
import com.marinov.gametime.R
import com.marinov.gametime.logic.settings.SettingsRepository
import com.marinov.gametime.ui.widget.GridRecyclerView
import com.marinov.gametime.ui.widget.ItemMenuPopup
import kotlinx.coroutines.launch

/**
 * Base das grades (Início e Atalhos):
 * - Toque: clique abre, long-press abre o popup, "Mover" arrasta (ItemTouchHelper).
 * - Controle: o D-pad anda por índice (GridNavigator) e a grade rola o mínimo para o item
 *   selecionado ficar INTEIRO na tela; segurar A/Enter abre o popup (MENU/SELECT abre direto);
 *   "Mover" entra no modo mover (setas movem, A confirma, B cancela).
 * - A ordem é persistida via persistOrder() — apenas itens ordenáveis.
 * - Itens fixos (isFixed, ex.: tile "Modo gaming"): sem popup, sem arrasto, fora da ordem.
 * - Itens protegidos (canRemoveItem = false) não mostram a opção "Remover".
 * - Colunas/ícone/rótulo são dimensionados dentro de onMeasure (GridRecyclerView).
 * - Trocar de seção volta ao topo; voltar do picker mantém a posição.
 */
abstract class BaseGridFragment : Fragment(), ScrollResettable {

    companion object {
        private const val KEY_ADD = "add_button"
    }

    protected lateinit var gridAdapter: AppGridAdapter
    private lateinit var recycler: GridRecyclerView
    private lateinit var navigator: GridNavigator
    private lateinit var touchHelper: ItemTouchHelper

    private var spanCount = 3
    private var movingKey: String? = null
    private var moveSnapshot: List<String>? = null
    private var dragging = false
    private var pendingItems: List<GridItem>? = null
    private var moveHint: Snackbar? = null
    private var popup: ItemMenuPopup? = null
    private var longPressRunnable: Runnable? = null
    private var longPressFired = false

    @StringRes
    abstract fun sectionTitle(): Int
    abstract fun observeData()
    abstract fun openItem(item: GridItem)
    abstract fun removeItem(item: GridItem)
    abstract fun startAddFlow()
    abstract fun persistOrder(keys: List<String>)

    /** Sobrescreva para esconder "Remover" de itens protegidos (jogos autodetectados). */
    protected open fun canRemoveItem(item: GridItem): Boolean = true

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_grid, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        view.findViewById<TextView>(R.id.section_title).setText(sectionTitle())
        gridAdapter = AppGridAdapter(::onItemClick, ::onItemLongClick, ::onItemKey)
        // Contexto da view (configuração real da Activity), sem depender do ciclo do Fragment.
        val viewContext = view.context
        spanCount = GridSizing.compute(
            viewContext,
            GridSizing.estimateAvailableWidthPx(viewContext),
            UiUtils.gridLabelsVisible(viewContext)
        ).spanCount
        recycler = view.findViewById(R.id.grid_recycler)
        navigator = GridNavigator(
            recycler = recycler,
            spanCount = { spanCount },
            itemCount = { gridAdapter.itemCount }
        )
        val manager = FocusGridLayoutManager(requireContext(), spanCount)
        manager.onChildFocused = { child -> navigator.ensureChildVisible(child) }
        recycler.layoutManager = manager
        recycler.metricsProvider = { widthPx ->
            GridSizing.compute(viewContext, widthPx, UiUtils.gridLabelsVisible(viewContext))
        }
        recycler.onMetricsChanged = { metrics ->
            spanCount = metrics.spanCount
            gridAdapter.setMetrics(metrics)
        }
        recycler.onDatasetChanging = { navigator.rememberFocus() }
        recycler.onAfterLayout = { navigator.onLayoutCompleted() }
        recycler.adapter = gridAdapter
        navigator.attach()
        touchHelper = ItemTouchHelper(DragCallback())
        touchHelper.attachToRecyclerView(recycler)
        observeData()
        // Preferência de rótulos mudou → remede na próxima passagem (sem flicker).
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                SettingsRepository.settings.collect { recycler.requestMetricsUpdate() }
            }
        }
    }

    override fun resetScrollToTop() {
        if (!::recycler.isInitialized) return
        navigator.clearMemory()
        recycler.stopScroll()
        (recycler.layoutManager as? GridLayoutManager)?.scrollToPositionWithOffset(0, 0)
    }

    override fun onDestroyView() {
        cancelPendingLongPress()
        if (::navigator.isInitialized) navigator.detach()
        if (::recycler.isInitialized) recycler.clearHooks()
        popup?.dismissImmediately()
        popup = null
        moveHint?.dismiss()
        moveHint = null
        super.onDestroyView()
    }

    /** Subclasses chamam com os itens de dados (incluindo itens fixos); "Adicionar" entra aqui. */
    protected fun submitData(items: List<GridItem>) {
        val full = items + GridItem(
            key = KEY_ADD,
            title = getString(R.string.add),
            icon = ContextCompat.getDrawable(requireContext(), R.drawable.ic_add_app_shortcut),
            isAdd = true
        )
        // Durante drag/modo mover, a lista local é a fonte da verdade.
        if (movingKey != null || dragging) {
            pendingItems = full
            return
        }
        gridAdapter.submit(full)
    }

    private fun onItemClick(item: GridItem) {
        if (movingKey != null) return
        if (item.isAdd) startAddFlow() else openItem(item)
    }

    private fun onItemLongClick(item: GridItem, anchor: View) {
        // Tile fixo ("Modo gaming") não tem menu: não abre, não move, não remove.
        if (item.isAdd || item.isFixed || movingKey != null) return
        showPopup(item, anchor, byKey = false, confirmKeyHeld = false)
    }

    /**
     * [confirmKeyHeld] = true quando o popup abre por long-press de A/Enter: o botão ainda está
     * pressionado, então o popup fica travado até a soltura (ver ItemMenuPopup).
     */
    private fun showPopup(item: GridItem, anchor: View, byKey: Boolean, confirmKeyHeld: Boolean) {
        cancelPendingLongPress()
        val entries = buildList {
            add(
                ItemMenuPopup.Entry(
                    ItemMenuPopup.ACTION_OPEN, R.drawable.ic_play, getString(R.string.menu_open)
                )
            )
            add(
                ItemMenuPopup.Entry(
                    ItemMenuPopup.ACTION_MOVE, R.drawable.ic_move, getString(R.string.menu_move)
                )
            )
            // Jogos detectados automaticamente são protegidos: a opção nem aparece.
            if (canRemoveItem(item)) {
                add(
                    ItemMenuPopup.Entry(
                        ItemMenuPopup.ACTION_REMOVE,
                        R.drawable.ic_delete,
                        getString(R.string.menu_remove)
                    )
                )
            }
        }
        popup = ItemMenuPopup(anchor, entries, requireRelease = confirmKeyHeld) { entry ->
            popup = null
            when (entry.id) {
                ItemMenuPopup.ACTION_OPEN -> openItem(item)
                ItemMenuPopup.ACTION_MOVE -> startReorder(item, byKey)
                ItemMenuPopup.ACTION_REMOVE -> if (canRemoveItem(item)) removeItem(item)
            }
        }
        popup?.show()
    }

    private fun startReorder(item: GridItem, byKey: Boolean) {
        if (item.isFixed || item.isAdd) return
        val position = gridAdapter.indexOfKey(item.key)
        if (position < 0) return
        val holder = recycler.findViewHolderForAdapterPosition(position) ?: return
        if (byKey) enterMoveMode(item) else touchHelper.startDrag(holder)
    }

    // ---- Modo mover (controle) ----

    private fun enterMoveMode(item: GridItem) {
        movingKey = item.key
        moveSnapshot = gridAdapter.dataKeys()
        gridAdapter.setMovingKey(item.key)
        moveHint = Snackbar.make(requireView(), R.string.move_hint, Snackbar.LENGTH_INDEFINITE)
        moveHint?.show()
        focusItem(item.key)
    }

    private fun finishMoveMode(cancel: Boolean) {
        val key = movingKey ?: return
        movingKey = null
        gridAdapter.setMovingKey(null)
        moveHint?.dismiss()
        moveHint = null
        pendingItems = null
        if (cancel) {
            // Reconstrói preservando os itens fixos no início e o "Adicionar" no fim.
            val snapshot = moveSnapshot ?: emptyList()
            val snapSet = snapshot.toHashSet()
            val current = gridAdapter.currentItems()
            val byKey = current.associateBy { it.key }
            val orderedData = snapshot.mapNotNull { byKey[it] } +
                    current.filter { !it.isAdd && !it.isFixed && it.key !in snapSet }
            val headers = current.filter { it.isFixed }
            val adds = current.filter { it.isAdd }
            gridAdapter.submit(headers + orderedData + adds)
        } else {
            persistOrder(gridAdapter.dataKeys())
        }
        moveSnapshot = null
        focusItem(key)
    }

    private fun focusItem(key: String) {
        val position = gridAdapter.indexOfKey(key)
        if (position >= 0) navigator.focusPosition(position)
    }

    private fun handleMoveKey(keyCode: Int, event: KeyEvent): Boolean {
        val key = movingKey ?: return false
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    val from = gridAdapter.indexOfKey(key)
                    val bounds = gridAdapter.dataBounds()
                    if (from >= 0 && !bounds.isEmpty()) {
                        val delta = when (keyCode) {
                            KeyEvent.KEYCODE_DPAD_LEFT -> -1
                            KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                            KeyEvent.KEYCODE_DPAD_UP -> -spanCount
                            else -> spanCount
                        }
                        // Nunca invade o tile fixo (início) nem o botão "Adicionar" (fim).
                        val to = (from + delta).coerceIn(bounds.first, bounds.last)
                        if (to != from) {
                            gridAdapter.moveItem(from, to)
                            focusItem(key)
                        } else {
                            navigator.focusPosition(from)
                        }
                    }
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BUTTON_A -> {
                if (event.action == KeyEvent.ACTION_UP) finishMoveMode(cancel = false)
                return true
            }
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_BUTTON_B -> {
                if (event.action == KeyEvent.ACTION_UP) finishMoveMode(cancel = true)
                return true
            }
        }
        return false
    }

    // ---- Teclas nos itens ----

    private fun positionOf(view: View): Int =
        recycler.findContainingViewHolder(view)?.bindingAdapterPosition ?: RecyclerView.NO_POSITION

    private fun onItemKey(item: GridItem, view: View, keyCode: Int, event: KeyEvent): Boolean {
        // 1) Direcionais: sempre pelo navegador (scroll acompanha a seleção).
        val direction = GridNavigator.directionOf(keyCode)
        if (direction != 0) {
            if (movingKey != null) {
                return movingKey == item.key && handleMoveKey(keyCode, event)
            }
            if (event.action == KeyEvent.ACTION_DOWN) {
                val position = positionOf(view)
                if (position != RecyclerView.NO_POSITION) {
                    return navigator.moveFocus(position, direction)
                }
                return false
            }
            return true
        }
        // 2) "Adicionar" e tile fixo ("Modo gaming"): A/Enter aciona direto, sem popup.
        if (item.isAdd || item.isFixed) {
            if (GridNavigator.isConfirmKey(keyCode)) {
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) view.performClick()
                return true
            }
            return false
        }
        if (movingKey == item.key) return handleMoveKey(keyCode, event)
        if (movingKey != null) return false
        // 3) Long-press por controle abre o popup.
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BUTTON_A -> {
                when (event.action) {
                    KeyEvent.ACTION_DOWN -> {
                        if (event.repeatCount == 0) {
                            longPressFired = false
                            view.isPressed = true
                            cancelPendingLongPress()
                            val runnable = Runnable {
                                longPressFired = true
                                view.isPressed = false
                                showPopup(item, view, byKey = true, confirmKeyHeld = true)
                            }
                            longPressRunnable = runnable
                            recycler.postDelayed(
                                runnable, ViewConfiguration.getLongPressTimeout().toLong()
                            )
                        }
                        return true
                    }
                    KeyEvent.ACTION_UP -> {
                        view.isPressed = false
                        val fired = longPressFired
                        cancelPendingLongPress()
                        if (!fired && !event.isCanceled) view.performClick()
                        return true
                    }
                }
                return true
            }
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_BUTTON_SELECT -> {
                if (event.action == KeyEvent.ACTION_UP) {
                    showPopup(item, view, byKey = true, confirmKeyHeld = false)
                }
                return true
            }
        }
        return false
    }

    private fun cancelPendingLongPress() {
        longPressRunnable?.let { recycler.removeCallbacks(it) }
        longPressRunnable = null
    }

    // ---- Drag & drop (toque) ----

    private inner class DragCallback : ItemTouchHelper.Callback() {
        override fun isLongPressDragEnabled(): Boolean = false

        override fun getMovementFlags(
            recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder
        ): Int {
            val pos = viewHolder.bindingAdapterPosition
            if (pos == RecyclerView.NO_POSITION || movingKey != null) return 0
            val item = gridAdapter.itemAt(pos)
            if (item.isAdd || item.isFixed) return 0
            return makeMovementFlags(
                ItemTouchHelper.UP or ItemTouchHelper.DOWN or
                        ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT,
                0
            )
        }

        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder
        ): Boolean {
            val from = viewHolder.bindingAdapterPosition
            val to = target.bindingAdapterPosition
            if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
            val targetItem = gridAdapter.itemAt(to)
            if (targetItem.isAdd || targetItem.isFixed) return false
            gridAdapter.moveItem(from, to)
            return true
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}

        override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
            super.onSelectedChanged(viewHolder, actionState)
            if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && viewHolder != null) {
                dragging = true
                viewHolder.itemView.scaleX = 1.06f
                viewHolder.itemView.scaleY = 1.06f
                (viewHolder.itemView as? MaterialCardView)?.cardElevation = dp(8)
            }
        }

        override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, viewHolder)
            viewHolder.itemView.scaleX = 1f
            viewHolder.itemView.scaleY = 1f
            (viewHolder.itemView as? MaterialCardView)?.cardElevation = 0f
            dragging = false
            pendingItems = null
            persistOrder(gridAdapter.dataKeys())
        }
    }

    private fun dp(value: Int): Float = value * resources.displayMetrics.density
}