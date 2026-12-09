package com.marinov.gametime.ui.picker

import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.doOnLayout
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.marinov.gametime.R
import com.marinov.gametime.ui.common.AppGridAdapter
import com.marinov.gametime.ui.common.FocusGridLayoutManager
import com.marinov.gametime.ui.common.GridItem
import com.marinov.gametime.ui.common.GridNavigator
import com.marinov.gametime.ui.common.GridSizing
import com.marinov.gametime.ui.common.UiUtils
import com.marinov.gametime.ui.common.applyControllerOrientationEarly
import com.marinov.gametime.ui.common.bindControllerOrientation
import com.marinov.gametime.ui.widget.GridRecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Base dos pickers em grade (sem busca): lista apenas o que ainda pode ser adicionado.
 *
 * Controle: o D-pad anda por índice e a grade rola o mínimo para o item selecionado ficar
 * inteiro na tela; a toolbar só é alcançada subindo a partir da primeira linha. O foco inicial
 * vai para o primeiro item (em modo toque, requestFocus é no-op e nada é forçado).
 */
abstract class BasePickerActivity : AppCompatActivity() {

    private lateinit var adapter: AppGridAdapter
    private lateinit var recycler: GridRecyclerView
    private lateinit var navigator: GridNavigator
    private lateinit var emptyText: TextView
    private lateinit var loading: View

    @StringRes
    abstract fun pickerTitle(): Int

    @StringRes
    abstract fun emptyMessage(): Int

    /** Roda em IO. Deve devolver apenas itens ainda não adicionados. */
    abstract suspend fun loadItems(): List<GridItem>

    abstract fun onPick(item: GridItem)

    override fun onCreate(savedInstanceState: Bundle?) {
        // Orientação antes do super + android:screenOrientation="behind" no manifest.
        applyControllerOrientationEarly()
        super.onCreate(savedInstanceState)
        bindControllerOrientation()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            enableEdgeToEdge()
        }
        setContentView(R.layout.activity_picker)
        UiUtils.applySystemBarInsets(
            findViewById(R.id.picker_root),
            applyInsetsAsPadding = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        )

        findViewById<MaterialToolbar>(R.id.picker_toolbar).apply {
            setTitle(pickerTitle())
            setNavigationOnClickListener { finish() }
        }

        emptyText = findViewById(R.id.empty_text)
        emptyText.setText(emptyMessage())
        loading = findViewById(R.id.loading_indicator)

        adapter = AppGridAdapter(
            { item -> onPick(item) },
            { _, _ -> },
            ::onGridKey
        )

        // No seletor os nomes ficam sempre visíveis (é preciso identificar o app).
        val initialSpan = GridSizing.compute(
            this, GridSizing.estimateAvailableWidthPx(this), showLabels = true
        ).spanCount

        recycler = findViewById(R.id.picker_recycler)
        navigator = GridNavigator(
            recycler = recycler,
            spanCount = { (recycler.layoutManager as? FocusGridLayoutManager)?.spanCount ?: initialSpan },
            itemCount = { adapter.itemCount },
            blockHorizontalExit = true
        )

        val manager = FocusGridLayoutManager(this, initialSpan, blockHorizontalExit = true)
        manager.onChildFocused = { child -> navigator.ensureChildVisible(child) }
        recycler.layoutManager = manager

        recycler.metricsProvider = { widthPx -> GridSizing.compute(this, widthPx, showLabels = true) }
        recycler.onMetricsChanged = { metrics -> adapter.setMetrics(metrics) }
        recycler.onDatasetChanging = { navigator.rememberFocus() }
        recycler.onAfterLayout = { navigator.onLayoutCompleted() }
        recycler.adapter = adapter
        navigator.attach()

        loading.visibility = View.VISIBLE
        lifecycleScope.launch {
            val items = withContext(Dispatchers.IO) { loadItems() }
            loading.visibility = View.GONE
            adapter.submit(items)
            emptyText.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
            if (items.isNotEmpty()) {
                recycler.doOnLayout { navigator.focusPosition(0) }
            }
        }
    }

    override fun onDestroy() {
        if (::navigator.isInitialized) navigator.detach()
        if (::recycler.isInitialized) recycler.clearHooks()
        super.onDestroy()
    }

    private fun onGridKey(item: GridItem, view: View, keyCode: Int, event: KeyEvent): Boolean {
        val direction = GridNavigator.directionOf(keyCode)
        if (direction != 0) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                val position = recycler.findContainingViewHolder(view)?.bindingAdapterPosition
                    ?: RecyclerView.NO_POSITION
                if (position != RecyclerView.NO_POSITION) {
                    return navigator.moveFocus(position, direction)
                }
                return false
            }
            return true
        }

        if (GridNavigator.isConfirmKey(keyCode)) {
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) view.performClick()
            return true
        }
        return false
    }
}