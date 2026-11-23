package com.marinov.gametime.ui.picker

import com.marinov.gametime.R
import com.marinov.gametime.logic.apps.AppScanner
import com.marinov.gametime.logic.apps.GameRepository
import com.marinov.gametime.ui.common.GridItem
import com.marinov.gametime.ui.common.UiUtils

/**
 * Lista os apps do usuário (e sistemas atualizados) que AINDA não estão na tela Início:
 * ficam de fora os jogos detectados automaticamente e os já adicionados manualmente.
 */
class AppPickerActivity : BasePickerActivity() {

    override fun pickerTitle(): Int = R.string.add_game_title

    override fun emptyMessage(): Int = R.string.no_apps

    override suspend fun loadItems(): List<GridItem> {
        GameRepository.init(this)
        val excluded = GameRepository.allGamePackagesNow().toHashSet()
        return AppScanner.listUserApps(this)
            .filter { it.packageName !in excluded }
            .map { GridItem(it.packageName, it.label, it.icon, payload = it) }
    }

    override fun onPick(item: GridItem) {
        GameRepository.addManualGame(item.key)
        UiUtils.toast(this, getString(R.string.added_format, item.title))
        finish()
    }
}