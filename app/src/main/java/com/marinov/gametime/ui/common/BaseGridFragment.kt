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
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.snackbar.Snackbar
import com.marinov.gametime.R
import com.marinov.gametime.ui.widget.ItemMenuPopup

/**
 * Base das grades (Início e Atalhos):
 * - Toque: clique abre, long-press abre o popup, "Mover" arrasta (ItemTouchHelper).
 * - Controle: segurar A/Enter/DPAD_CENTER abre o popup (MENU/SELECT abre direto);
 *   "Mover" entra no modo mover (setas movem, A confirma, B cancela).
 * - A ordem é persistida via persistOrder().
 */
abstract class BaseGridFragment : Fragment() {

    companion object {
        private const val KEY_ADD = "add_button"
    }

    protected lateinit var gridAdapter: AppGridAdapter
    private lateinit var recycler: RecyclerView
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

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_grid, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        view.findViewById<TextView>(R.id.section_title).setText(sectionTitle())
        spanCount = UiUtils.gridSpanCount(requireContext())

        gridAdapter = AppGridAdapter(::onItemClick, ::onItemLongClick, ::onItemKey)
        recycler = view.findViewById(R.id.grid_recycler)
        recycler.layoutManager = GridLayoutManager(requireContext(), spanCount)
        recycler.adapter = gridAdapter

        touchHelper = ItemTouchHelper(DragCallback())
        touchHelper.attachToRecyclerView(recycler)

        observeData()
    }

    override fun onDestroyView() {
        cancelPendingLongPress()
        popup?.dismiss()
        popup = null
        moveHint?.dismiss()
        moveHint = null
        super.onDestroyView()
    }

    /** Subclasses chamam com os itens de dados; o botão "Adicionar" é anexado aqui. */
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
        if (item.isAdd || movingKey != null) return
        showPopup(item, anchor, byKey = false, confirmKeyHeld = false)
    }

    /**
     * [confirmKeyHeld] = true quando o popup abre por long-press de A/Enter: o botão ainda está
     * pressionado, então o popup fica travado até a soltura (ver ItemMenuPopup).
     */
    private fun showPopup(item: GridItem, anchor: View, byKey: Boolean, confirmKeyHeld: Boolean) {
        cancelPendingLongPress()
        val entries = listOf(
            ItemMenuPopup.Entry(ItemMenuPopup.ACTION_OPEN, R.drawable.ic_play, getString(R.string.menu_open)),
            ItemMenuPopup.Entry(ItemMenuPopup.ACTION_MOVE, R.drawable.ic_move, getString(R.string.menu_move)),
            ItemMenuPopup.Entry(ItemMenuPopup.ACTION_REMOVE, R.drawable.ic_delete, getString(R.string.menu_remove))
        )
        popup = ItemMenuPopup(anchor, entries, requireRelease = confirmKeyHeld) { entry ->
            popup = null
            when (entry.id) {
                ItemMenuPopup.ACTION_OPEN -> openItem(item)
                ItemMenuPopup.ACTION_MOVE -> startReorder(item, byKey)
                ItemMenuPopup.ACTION_REMOVE -> removeItem(item)
            }
        }
        popup?.show()
    }

    private fun startReorder(item: GridItem, byKey: Boolean) {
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
            val snapshot = moveSnapshot ?: emptyList()
            val snapSet = snapshot.toHashSet()
            val current = gridAdapter.currentItems()
            val byKey = current.associateBy { it.key }
            val restored = snapshot.mapNotNull { byKey[it] } +
                    current.filter { it.key !in snapSet }
            gridAdapter.submit(restored)
        } else {
            persistOrder(gridAdapter.dataKeys())
        }
        moveSnapshot = null
        focusItem(key)
    }

    private fun focusItem(key: String) {
        recycler.post {
            val pos = gridAdapter.indexOfKey(key)
            if (pos >= 0) {
                recycler.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus()
            }
        }
    }

    private fun handleMoveKey(keyCode: Int, event: KeyEvent): Boolean {
        val key = movingKey ?: return false
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    val from = gridAdapter.indexOfKey(key)
                    val max = gridAdapter.dataCount() - 1
                    if (from >= 0 && max >= 0) {
                        val delta = when (keyCode) {
                            KeyEvent.KEYCODE_DPAD_LEFT -> -1
                            KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                            KeyEvent.KEYCODE_DPAD_UP -> -spanCount
                            else -> spanCount
                        }
                        val to = (from + delta).coerceIn(0, max)
                        if (to != from) {
                            gridAdapter.moveItem(from, to)
                            focusItem(key)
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

    // ---- Teclas nos itens (long-press por controle) ----

    private fun onItemKey(item: GridItem, view: View, keyCode: Int, event: KeyEvent): Boolean {
        if (item.isAdd) return false
        if (movingKey == item.key) return handleMoveKey(keyCode, event)
        if (movingKey != null) return false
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
            if (gridAdapter.itemAt(pos).isAdd) return 0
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
            if (gridAdapter.itemAt(to).isAdd) return false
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