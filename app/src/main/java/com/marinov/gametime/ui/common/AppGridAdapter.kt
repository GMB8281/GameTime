package com.marinov.gametime.ui.common

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import com.marinov.gametime.R
import com.marinov.gametime.ui.widget.SquareCardView
import com.google.android.material.R as MaterialR

/** Item genérico da grade (jogos, atalhos, apps do picker e botão "Adicionar"). */
data class GridItem(
    val key: String,
    val title: String,
    val icon: Drawable?,
    val isAdd: Boolean = false,
    val payload: Any? = null
)

class AppGridAdapter(
    private val onClick: (GridItem) -> Unit,
    private val onLongClick: (GridItem, View) -> Unit,
    private val onKey: (GridItem, View, Int, KeyEvent) -> Boolean
) : RecyclerView.Adapter<AppGridAdapter.ViewHolder>() {

    /** Cores/tints resolvidos uma única vez (antes eram resolvidos em todo bind). */
    private class Palette(context: Context) {
        val addBackground = resolve(context, MaterialR.attr.colorSecondaryContainer)
        val addForeground = resolve(context, MaterialR.attr.colorOnSecondaryContainer)
        val itemBackground = resolve(context, MaterialR.attr.colorSurfaceContainerHigh)
        val itemForeground = resolve(context, MaterialR.attr.colorOnSurface)
        val addTint: ColorStateList = ColorStateList.valueOf(addForeground)
        val fallbackTint: ColorStateList =
            ColorStateList.valueOf(resolve(context, MaterialR.attr.colorOnSurfaceVariant))
        val movingElevation = 8f * context.resources.displayMetrics.density

        private fun resolve(context: Context, attr: Int): Int =
            MaterialColors.getColor(context, attr, 0)
    }

    private val items = mutableListOf<GridItem>()
    private var palette: Palette? = null
    private var fallbackIcon: Drawable.ConstantState? = null

    var movingKey: String? = null
        private set

    /** Atualização incremental (DiffUtil): só os itens alterados são rebindados. */
    fun submit(newItems: List<GridItem>) {
        val old = items.toList()
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = newItems.size
            override fun areItemsTheSame(oldPos: Int, newPos: Int) =
                old[oldPos].key == newItems[newPos].key

            override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean {
                val a = old[oldPos]
                val b = newItems[newPos]
                return a.title == b.title && a.icon === b.icon && a.isAdd == b.isAdd
            }
        })
        items.clear()
        items.addAll(newItems)
        diff.dispatchUpdatesTo(this)
    }

    fun currentItems(): List<GridItem> = items.toList()

    fun itemAt(position: Int): GridItem = items[position]

    fun indexOfKey(key: String): Int = items.indexOfFirst { it.key == key }

    /** Chaves apenas dos itens de dados (sem o botão "Adicionar"). */
    fun dataKeys(): List<String> = items.filter { !it.isAdd }.map { it.key }

    fun dataCount(): Int = items.count { !it.isAdd }

    fun moveItem(from: Int, to: Int) {
        val item = items.removeAt(from)
        items.add(to, item)
        notifyItemMoved(from, to)
    }

    fun setMovingKey(key: String?) {
        val old = movingKey
        movingKey = key
        if (old != null) {
            val pos = indexOfKey(old)
            if (pos >= 0) notifyItemChanged(pos)
        }
        if (key != null) {
            val pos = indexOfKey(key)
            if (pos >= 0) notifyItemChanged(pos)
        }
    }

    override fun getItemCount(): Int = items.size

    inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val card: SquareCardView = itemView as SquareCardView
        val icon: ImageView = itemView.findViewById(R.id.grid_icon)
        val label: TextView = itemView.findViewById(R.id.grid_label)

        // Estado já aplicado a esta view — evita trabalho repetido em rebinds.
        var hasBound = false
        var boundTitle: String? = null
        var boundIcon: Drawable? = null
        var boundIsAdd = false
        var boundElevated = false

        init {
            // Listeners criados uma vez por view; o item é lido da posição atual.
            card.setOnClickListener { currentItem()?.let(onClick) }
            card.setOnLongClickListener {
                currentItem()?.let { onLongClick(it, card) }
                true
            }
            card.setOnKeyListener { view, keyCode, event ->
                currentItem()?.let { onKey(it, view, keyCode, event) } ?: false
            }
        }

        private fun currentItem(): GridItem? {
            val position = bindingAdapterPosition
            return if (position in items.indices) items[position] else null
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        if (palette == null) palette = Palette(parent.context)
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_grid_app, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        val colors = palette ?: Palette(holder.itemView.context).also { palette = it }

        // Parte pesada (texto, ícone, cores) só quando o conteúdo exibido realmente mudou.
        val contentChanged = !holder.hasBound ||
                holder.boundTitle != item.title ||
                holder.boundIcon !== item.icon ||
                holder.boundIsAdd != item.isAdd
        if (contentChanged) {
            val styleChanged = !holder.hasBound || holder.boundIsAdd != item.isAdd
            holder.hasBound = true
            holder.boundTitle = item.title
            holder.boundIcon = item.icon
            holder.boundIsAdd = item.isAdd
            holder.label.text = item.title
            holder.icon.setImageDrawable(iconFor(holder, item))

            if (styleChanged) {
                if (item.isAdd) {
                    holder.card.setCardBackgroundColor(colors.addBackground)
                    holder.label.setTextColor(colors.addForeground)
                } else {
                    holder.card.setCardBackgroundColor(colors.itemBackground)
                    holder.label.setTextColor(colors.itemForeground)
                }
            }
            ImageViewCompat.setImageTintList(
                holder.icon,
                when {
                    item.isAdd -> colors.addTint
                    item.icon == null -> colors.fallbackTint
                    else -> null
                }
            )
        }

        // Destaque do item em modo mover (controle)
        val elevated = item.key == movingKey
        if (holder.boundElevated != elevated) {
            holder.boundElevated = elevated
            holder.card.cardElevation = if (elevated) colors.movingElevation else 0f
        }
    }

    private fun iconFor(holder: ViewHolder, item: GridItem): Drawable? {
        item.icon?.let { return it.constantState?.newDrawable() ?: it }
        val state = fallbackIcon
            ?: ContextCompat.getDrawable(holder.itemView.context, R.drawable.ic_gamepad)
                ?.constantState
                ?.also { fallbackIcon = it }
        return state?.newDrawable()
    }
}