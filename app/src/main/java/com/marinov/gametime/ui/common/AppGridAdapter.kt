package com.marinov.gametime.ui.common

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.util.TypedValue
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.updatePadding
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import com.marinov.gametime.R
import com.marinov.gametime.ui.widget.SquareCardView
import com.google.android.material.R as MaterialR

/**
 * Item genérico da grade (jogos, atalhos, apps do picker, botão "Adicionar" e o tile
 * fixo "Modo gaming").
 *
 * [isFixed] = item de cabeçalho fixo (tile do modo gaming): sempre na mesma posição,
 * fora da ordenação persistida, sem arrastar/mover/remover.
 */
data class GridItem(
    val key: String,
    val title: String,
    val icon: Drawable?,
    val isAdd: Boolean = false,
    val isFixed: Boolean = false,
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

    /** Medidas da célula (ícone, rótulo, paddings) — nada é cortado. */
    private var metrics: GridMetrics? = null

    /** true depois do 1º bind: antes disso não há view alguma para invalidar. */
    private var hasBoundAny = false

    // Pintura real do TextView, capturada no 1º ViewHolder (typeface/letterSpacing corretos).
    private var labelPaint: TextPaint? = null
    private var labelSpacingExtra = 0f
    private var labelSpacingMultiplier = 1f
    private var labelIncludePad = true
    private var labelTextSizePx = 0f

    var movingKey: String? = null
        private set

    /**
     * Aplica novas medidas. Chamado pelo GridRecyclerView ANTES de super.onMeasure(),
     * então no primeiro passe nada é invalidado: os itens já nascem no tamanho certo.
     */
    @SuppressLint("NotifyDataSetChanged")
    fun setMetrics(value: GridMetrics) {
        if (value == metrics) return
        metrics = value
        labelTextSizePx = computeLabelTextSize()
        if (hasBoundAny) notifyDataSetChanged()
    }

    /** Atualização incremental (DiffUtil): só os itens alterados são rebindados. */
    @SuppressLint("NotifyDataSetChanged")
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
                return a.title == b.title && a.icon === b.icon &&
                        a.isAdd == b.isAdd && a.isFixed == b.isFixed
            }
        })
        items.clear()
        items.addAll(newItems)
        // Um nome novo e comprido pode exigir corpo menor para TODOS os rótulos.
        val newSize = computeLabelTextSize()
        if (newSize != labelTextSizePx) {
            labelTextSizePx = newSize
            notifyDataSetChanged()
        } else {
            diff.dispatchUpdatesTo(this)
        }
    }

    fun currentItems(): List<GridItem> = items.toList()

    fun itemAt(position: Int): GridItem = items[position]

    fun indexOfKey(key: String): Int = items.indexOfFirst { it.key == key }

    /** Chaves apenas dos itens de dados ordenáveis (sem "Adicionar" nem o tile fixo). */
    fun dataKeys(): List<String> = items.filter { !it.isAdd && !it.isFixed }.map { it.key }

    /** Faixa de posições dos itens ordenáveis (o tile fixo ocupa o início; "Adicionar", o fim). */
    fun dataBounds(): IntRange {
        val first = items.indexOfFirst { !it.isAdd && !it.isFixed }
        val last = items.indexOfLast { !it.isAdd && !it.isFixed }
        return if (first < 0) IntRange.EMPTY else first..last
    }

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
        val content: LinearLayout = itemView.findViewById(R.id.grid_content)
        val icon: ImageView = itemView.findViewById(R.id.grid_icon)
        val label: TextView = itemView.findViewById(R.id.grid_label)

        // Estado já aplicado a esta view — evita trabalho repetido em rebinds.
        var hasBound = false
        var boundTitle: String? = null
        var boundIcon: Drawable? = null
        var boundIsAdd = false
        var boundElevated = false
        var boundMetrics: GridMetrics? = null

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
        val holder = ViewHolder(view)
        if (labelPaint == null) {
            // 1º holder: ainda não há nada bindado, então podemos calcular sem notificar.
            labelPaint = TextPaint(holder.label.paint)
            labelSpacingExtra = holder.label.lineSpacingExtra
            labelSpacingMultiplier = holder.label.lineSpacingMultiplier
            labelIncludePad = holder.label.includeFontPadding
            labelTextSizePx = computeLabelTextSize()
        }
        return holder
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        val colors = palette ?: Palette(holder.itemView.context).also { palette = it }
        hasBoundAny = true

        // ---- Geometria (só quando as medidas mudam) ----
        val m = metrics
        if (m != null && holder.boundMetrics != m) {
            holder.boundMetrics = m
            holder.content.updatePadding(m.contentPaddingPx)
            (holder.icon.layoutParams as LinearLayout.LayoutParams).let { lp ->
                lp.width = m.iconSizePx
                lp.height = m.iconSizePx
                holder.icon.layoutParams = lp
            }
            (holder.label.layoutParams as LinearLayout.LayoutParams).let { lp ->
                lp.width = LinearLayout.LayoutParams.MATCH_PARENT
                lp.height = if (m.showLabels) m.labelHeightPx else 0
                lp.topMargin = if (m.showLabels) m.gapPx else 0
                holder.label.layoutParams = lp
            }
        }
        val showLabels = m?.showLabels ?: true
        val visibility = if (showLabels) View.VISIBLE else View.GONE
        if (holder.label.visibility != visibility) holder.label.visibility = visibility
        holder.card.contentDescription = if (showLabels) null else item.title
        if (showLabels && labelTextSizePx > 0f && holder.label.textSize != labelTextSizePx) {
            holder.label.setTextSize(TypedValue.COMPLEX_UNIT_PX, labelTextSizePx)
        }

        // ---- Conteúdo (só quando muda) ----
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

    private fun computeLabelTextSize(): Float {
        val m = metrics ?: return labelTextSizePx
        if (!m.showLabels) return 0f
        val paint = labelPaint ?: return labelTextSizePx
        return GridSizing.fitLabelTextSize(
            paint = paint,
            titles = items.map { it.title },
            metrics = m,
            lineSpacingExtra = labelSpacingExtra,
            lineSpacingMultiplier = labelSpacingMultiplier,
            includeFontPadding = labelIncludePad
        )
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