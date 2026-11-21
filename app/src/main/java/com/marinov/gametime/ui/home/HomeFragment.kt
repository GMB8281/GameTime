package com.marinov.gametime.ui.home

import android.content.Intent
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.snackbar.Snackbar
import com.marinov.gametime.R
import com.marinov.gametime.logic.apps.AppScanner
import com.marinov.gametime.logic.apps.GameRepository
import com.marinov.gametime.ui.common.BaseGridFragment
import com.marinov.gametime.ui.common.GridItem
import com.marinov.gametime.ui.common.UiUtils
import com.marinov.gametime.ui.picker.AppPickerActivity
import kotlinx.coroutines.launch

class HomeFragment : BaseGridFragment() {

    override fun sectionTitle(): Int = R.string.home_title

    override fun observeData() {
        GameRepository.init(requireContext())
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                GameRepository.games.collect { games ->
                    submitData(games.map { GridItem(it.packageName, it.label, it.icon, payload = it) })
                }
            }
        }
    }

    override fun openItem(item: GridItem) {
        if (!AppScanner.launchApp(requireContext(), item.key)) {
            UiUtils.toast(requireContext(), getString(R.string.launch_error_format, item.title))
        }
    }

    override fun removeItem(item: GridItem) {
        // O repositório também recusa jogos protegidos (dupla proteção).
        if (!GameRepository.removeGame(item.key)) return
        Snackbar.make(requireView(), getString(R.string.removed_format, item.title), Snackbar.LENGTH_LONG)
            .setAction(R.string.undo) { GameRepository.addManualGame(item.key) }
            .show()
    }

    override fun startAddFlow() {
        startActivity(Intent(requireContext(), AppPickerActivity::class.java))
    }

    override fun persistOrder(keys: List<String>) {
        GameRepository.saveOrder(keys)
    }
}