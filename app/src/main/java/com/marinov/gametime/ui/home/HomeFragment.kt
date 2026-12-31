package com.marinov.gametime.ui.home

import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.marinov.gametime.R
import com.marinov.gametime.logic.apps.AppScanner
import com.marinov.gametime.logic.apps.GameRepository
import com.marinov.gametime.logic.gaming.GamingMode
import com.marinov.gametime.ui.common.BaseGridFragment
import com.marinov.gametime.ui.common.GridItem
import com.marinov.gametime.ui.common.UiUtils
import com.marinov.gametime.ui.picker.AppPickerActivity
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class HomeFragment : BaseGridFragment() {

    override fun sectionTitle(): Int = R.string.home_title

    override fun observeData() {
        GameRepository.init(requireContext())
        GamingMode.start(requireContext())
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(
                    GameRepository.games,
                    GamingMode.active
                ) { games, gamingActive -> games to gamingActive }
                    .collect { (games, gamingActive) ->
                        // Tile fixo "Modo gaming": sempre o 1º item, sem remover/mover.
                        // O texto acompanha o estado (controle conectado OU ativação manual).
                        val gamingTile = GridItem(
                            key = GamingMode.TILE_KEY,
                            title = getString(
                                if (gamingActive) R.string.gaming_mode_active_title
                                else R.string.gaming_mode_title
                            ),
                            icon = ContextCompat.getDrawable(
                                requireContext(), R.drawable.ic_big_picture
                            ),
                            isFixed = true
                        )
                        submitData(
                            listOf(gamingTile) +
                                    games.map { GridItem(it.packageName, it.label, it.icon, payload = it) }
                        )
                    }
            }
        }
    }

    /** Jogos autodetectados (appCategory=game) e o tile do modo gaming são protegidos. */
    override fun canRemoveItem(item: GridItem): Boolean =
        item.key != GamingMode.TILE_KEY && GameRepository.isRemovable(item.key)

    override fun openItem(item: GridItem) {
        if (item.key == GamingMode.TILE_KEY) {
            // Mesmo pipeline do controle e do overlay: ao desativar, fecha os jogos e,
            // por último, fecha o próprio GameTime. O toast aparece antes do fechamento.
            val active = GamingMode.toggleFromUi(requireContext().applicationContext)
            UiUtils.toast(
                requireContext(),
                getString(
                    if (active) R.string.gaming_mode_enabled else R.string.gaming_mode_disabled
                )
            )
            return
        }
        if (!AppScanner.launchApp(requireContext(), item.key)) {
            UiUtils.toast(requireContext(), getString(R.string.launch_error_format, item.title))
        }
    }

    override fun removeItem(item: GridItem) {
        if (item.key == GamingMode.TILE_KEY) return
        // O repositório também recusa jogos protegidos (dupla proteção).
        if (!GameRepository.removeGame(item.key)) return
        UiUtils.toast(requireContext(), getString(R.string.removed_format, item.title))
    }

    override fun startAddFlow() {
        startActivity(Intent(requireContext(), AppPickerActivity::class.java))
    }

    override fun persistOrder(keys: List<String>) {
        // dataKeys() já exclui o tile fixo e o botão "Adicionar".
        GameRepository.saveOrder(keys)
    }
}