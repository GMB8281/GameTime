package com.marinov.gametime.ui.picker

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.textfield.TextInputEditText
import com.marinov.gametime.R
import com.marinov.gametime.ui.common.AppGridAdapter
import com.marinov.gametime.ui.common.GridItem
import com.marinov.gametime.ui.common.UiUtils
import com.marinov.gametime.ui.common.bindControllerOrientation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.Normalizer
import java.util.Locale

/** Base dos pickers em grade, com busca (ignora acentos e maiúsculas). */
abstract class BasePickerActivity : AppCompatActivity() {

    private lateinit var adapter: AppGridAdapter
    private lateinit var emptyText: TextView
    private lateinit var loading: View
    private lateinit var searchInput: TextInputEditText
    private var allItems: List<GridItem> = emptyList()

    @StringRes
    abstract fun pickerTitle(): Int

    @StringRes
    abstract fun emptyMessage(): Int

    /** Roda em IO. */
    abstract fun loadItems(): List<GridItem>

    abstract fun onPick(item: GridItem)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bindControllerOrientation()
        enableEdgeToEdge()
        setContentView(R.layout.activity_picker)
        UiUtils.applySystemBarInsets(findViewById(R.id.picker_root))

        findViewById<MaterialToolbar>(R.id.picker_toolbar).apply {
            setTitle(pickerTitle())
            setNavigationOnClickListener { finish() }
        }
        emptyText = findViewById(R.id.empty_text)
        emptyText.setText(emptyMessage())
        loading = findViewById(R.id.loading_indicator)
        searchInput = findViewById(R.id.search_input)

        adapter = AppGridAdapter(
            { item -> onPick(item) },
            { _, _ -> },
            { _, _, _, _ -> false }
        )
        findViewById<RecyclerView>(R.id.picker_recycler).apply {
            layoutManager = GridLayoutManager(
                this@BasePickerActivity, UiUtils.gridSpanCount(this@BasePickerActivity)
            )
            adapter = this@BasePickerActivity.adapter
        }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                applyFilter(s?.toString().orEmpty())
            }
        })

        loading.visibility = View.VISIBLE
        lifecycleScope.launch {
            allItems = withContext(Dispatchers.IO) { loadItems() }
            loading.visibility = View.GONE
            applyFilter(searchInput.text?.toString().orEmpty())
        }
    }

    private fun applyFilter(query: String) {
        val q = normalize(query)
        val filtered = if (q.isEmpty()) allItems
        else allItems.filter { normalize(it.title).contains(q) }
        adapter.submit(filtered)
        emptyText.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun normalize(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .lowercase(Locale.getDefault())
}