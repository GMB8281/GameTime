package com.marinov.gametime.ui.shortcuts

import android.content.Intent
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.snackbar.Snackbar
import com.marinov.gametime.R
import com.marinov.gametime.logic.shortcuts.ShortcutEntry
import com.marinov.gametime.logic.shortcuts.ShortcutLaunchResult
import com.marinov.gametime.logic.shortcuts.ShortcutRepository
import com.marinov.gametime.ui.common.BaseGridFragment
import com.marinov.gametime.ui.common.GridItem
import com.marinov.gametime.ui.picker.ShortcutPickerActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ShortcutsFragment : BaseGridFragment() {

    override fun sectionTitle(): Int = R.string.shortcuts_title

    override fun observeData() {
        ShortcutRepository.init(requireContext())
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                ShortcutRepository.saved.collect { shortcuts ->
                    submitData(shortcuts.map { GridItem(it.key, it.label, it.icon, payload = it) })
                }
            }
        }
    }

    override fun openItem(item: GridItem) {
        val entry = item.payload as? ShortcutEntry ?: return
        val appContext = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            // Pode usar root (atividade não exportada) → roda em IO.
            val result = withContext(Dispatchers.IO) { ShortcutRepository.launch(appContext, entry) }
            if (!isAdded) return@launch
            when (result) {
                ShortcutLaunchResult.SHORTCUT -> Unit
                ShortcutLaunchResult.APP_FALLBACK ->
                    Snackbar.make(requireView(), R.string.shortcut_fallback, Snackbar.LENGTH_LONG).show()
                ShortcutLaunchResult.FAILED ->
                    Snackbar.make(requireView(), R.string.shortcut_error, Snackbar.LENGTH_LONG).show()
            }
        }
    }

    override fun removeItem(item: GridItem) {
        val entry = item.payload as? ShortcutEntry ?: return
        val appContext = requireContext().applicationContext
        ShortcutRepository.remove(appContext, entry)
        Snackbar.make(requireView(), getString(R.string.removed_format, entry.label), Snackbar.LENGTH_LONG)
            .setAction(R.string.undo) { ShortcutRepository.add(appContext, entry) }
            .show()
    }

    override fun startAddFlow() {
        startActivity(Intent(requireContext(), ShortcutPickerActivity::class.java))
    }

    override fun persistOrder(keys: List<String>) {
        ShortcutRepository.saveOrder(keys)
    }
}