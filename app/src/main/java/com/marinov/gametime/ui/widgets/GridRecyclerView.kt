package com.marinov.gametime.ui.widget

import android.content.Context
import android.util.AttributeSet
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.marinov.gametime.ui.common.GridMetrics

/**
 * RecyclerView que dimensiona a grade ANTES de medir os filhos.
 *
 * O GridLayoutManager (auto-measure) mede e binda os itens dentro de onMeasure(); por isso as
 * métricas (colunas, tamanho do ícone, altura/corpo do rótulo) são calculadas aqui, com a largura
 * REAL recebida do pai, antes de super.onMeasure(). O primeiro frame já sai correto em qualquer
 * orientação — sem estimativa, sem correção tardia e sem flicker.
 *
 * Também expõe dois ganchos para a navegação por controle:
 *  - onDatasetChanging: instante anterior a um rebind (hora de lembrar o item focado);
 *  - onAfterLayout: depois do layout (hora de devolver o foco e conferir a visibilidade).
 */
class GridRecyclerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : RecyclerView(context, attrs, defStyleAttr) {

    /** Recebe a largura útil em px (sem paddings) e devolve as métricas da célula. */
    var metricsProvider: ((Int) -> GridMetrics)? = null

    /** Chamado antes de os itens serem medidos, sempre que as métricas mudam. */
    var onMetricsChanged: ((GridMetrics) -> Unit)? = null

    /** Chamado antes de notifyDataSetChanged/remoções, com o foco ainda vivo. */
    var onDatasetChanging: (() -> Unit)? = null

    /** Chamado após o layout, fora da passagem de layout. */
    var onAfterLayout: (() -> Unit)? = null

    private var current: GridMetrics? = null

    private val afterLayoutRunnable = Runnable { onAfterLayout?.invoke() }

    private val dataObserver = object : AdapterDataObserver() {
        override fun onChanged() {
            onDatasetChanging?.invoke()
        }

        override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) {
            onDatasetChanging?.invoke()
        }
    }

    override fun setAdapter(adapter: Adapter<*>?) {
        this.adapter?.let { previous ->
            try { previous.unregisterAdapterDataObserver(dataObserver) } catch (_: Exception) {}
        }
        super.setAdapter(adapter)
        adapter?.registerAdapterDataObserver(dataObserver)
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        applyMetrics(widthSpec)
        super.onMeasure(widthSpec, heightSpec)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (onAfterLayout != null) {
            removeCallbacks(afterLayoutRunnable)
            post(afterLayoutRunnable)
        }
    }

    /** Preferência de rótulos mudou: recalcula na próxima medição (comparando com a atual). */
    fun requestMetricsUpdate() {
        requestLayout()
    }

    fun clearHooks() {
        removeCallbacks(afterLayoutRunnable)
        metricsProvider = null
        onMetricsChanged = null
        onDatasetChanging = null
        onAfterLayout = null
        let { rv ->
            rv.adapter?.let { previous ->
                try { previous.unregisterAdapterDataObserver(dataObserver) } catch (_: Exception) {}
            }
        }
    }

    private fun applyMetrics(widthSpec: Int) {
        val provider = metricsProvider ?: return
        if (MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED) return
        val usable = MeasureSpec.getSize(widthSpec) - paddingLeft - paddingRight
        if (usable <= 0) return

        val metrics = provider(usable)
        if (metrics == current) return
        current = metrics

        (layoutManager as? GridLayoutManager)?.let { manager ->
            if (manager.spanCount != metrics.spanCount) manager.spanCount = metrics.spanCount
        }

        // Antes de super.onMeasure() o RecyclerView ainda não está "computing layout",
        // então a atualização é aplicada neste mesmo passe de medição.
        if (isComputingLayout) {
            post { onMetricsChanged?.invoke(metrics) }
        } else {
            onMetricsChanged?.invoke(metrics)
        }
    }
}