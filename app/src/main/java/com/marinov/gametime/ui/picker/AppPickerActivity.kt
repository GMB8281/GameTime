package com.marinov.gametime.ui.picker

import com.marinov.gametime.R
import com.marinov.gametime.logic.apps.AppScanner
import com.marinov.gametime.logic.apps.GameRepository
import com.marinov.gametime.ui.common.GridItem
import com.marinov.gametime.ui.common.UiUtils

/** Lista todos os apps do usuário (e sistemas atualizados) para adicionar à tela Início. */
class AppPickerActivity : BasePickerActivity() {

    override fun pickerTitle(): Int = R.string.add_game_title

    override fun emptyMessage(): Int = R.string.no_apps

    override fun loadItems(): List<GridItem> =
        AppScanner.listUserApps(this).map { GridItem(it.packageName, it.label, it.icon, payload = it) }

    override fun onPick(item: GridItem) {
        GameRepository.addManualGame(item.key)
        UiUtils.toast(this, getString(R.string.added_format, item.title))
        finish()
    }
}