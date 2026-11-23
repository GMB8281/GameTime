package com.marinov.gametime.ui.picker

import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.IntentCompat
import com.marinov.gametime.R
import com.marinov.gametime.logic.shortcuts.ShortcutOption
import com.marinov.gametime.logic.shortcuts.ShortcutRepository
import com.marinov.gametime.ui.common.GridItem
import com.marinov.gametime.ui.common.UiUtils

/**
 * Seletor de atalhos, como o de um launcher, sem repetir o que já foi adicionado:
 *  - atalhos estáticos dos apps (os do long-press no ícone) → salvam direto;
 *  - atalhos configuráveis (ACTION_CREATE_SHORTCUT) → abrem a tela do próprio app e salvam o resultado.
 * Atalhos cujo destino não é exportado aparecem marcados com "(root)" e abrem via root.
 */
class ShortcutPickerActivity : BasePickerActivity() {

    companion object {
        private const val STATE_PKG = "pending_pkg"
        private const val STATE_ACTIVITY = "pending_activity"
        private const val STATE_APP_LABEL = "pending_app_label"
        private const val STATE_LABEL = "pending_label"
    }

    /** Origem do CREATE_SHORTCUT em andamento (sobrevive à recriação da Activity). */
    private var pendingSource: ShortcutOption.Configurable? = null

    private val createShortcutLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val source = pendingSource
            pendingSource = null
            val data = result.data
            if (result.resultCode != RESULT_OK || data == null || source == null) {
                return@registerForActivityResult
            }

            val shortcutIntent = IntentCompat.getParcelableExtra(
                data, Intent.EXTRA_SHORTCUT_INTENT, Intent::class.java
            )
            if (shortcutIntent == null) {
                UiUtils.toast(this, getString(R.string.shortcut_create_failed))
                return@registerForActivityResult
            }

            val name = data.getStringExtra(Intent.EXTRA_SHORTCUT_NAME)
            val bitmap = IntentCompat.getParcelableExtra(
                data, Intent.EXTRA_SHORTCUT_ICON, Bitmap::class.java
            )
            val iconResource = IntentCompat.getParcelableExtra(
                data, Intent.EXTRA_SHORTCUT_ICON_RESOURCE, Intent.ShortcutIconResource::class.java
            )

            val entry = ShortcutRepository.addCreated(
                applicationContext, source, shortcutIntent, name, bitmap, iconResource
            )
            UiUtils.toast(this, getString(R.string.added_format, entry.label))
            finish()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pkg = savedInstanceState?.getString(STATE_PKG)
        val activity = savedInstanceState?.getString(STATE_ACTIVITY)
        if (pkg != null && activity != null) {
            pendingSource = ShortcutOption.Configurable(
                key = "$pkg/create:$activity",
                packageName = pkg,
                label = savedInstanceState.getString(STATE_LABEL).orEmpty(),
                appLabel = savedInstanceState.getString(STATE_APP_LABEL).orEmpty(),
                icon = null,
                activityName = activity
            )
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingSource?.let {
            outState.putString(STATE_PKG, it.packageName)
            outState.putString(STATE_ACTIVITY, it.activityName)
            outState.putString(STATE_APP_LABEL, it.appLabel)
            outState.putString(STATE_LABEL, it.label)
        }
    }

    override fun pickerTitle(): Int = R.string.add_shortcut_title

    override fun emptyMessage(): Int = R.string.no_shortcuts

    override suspend fun loadItems(): List<GridItem> =
        ShortcutRepository.availableShortcutsForPicker(this).map { option ->
            val base = "${option.label}\n${option.appLabel}"
            val title = when (option) {
                is ShortcutOption.Configurable ->
                    getString(R.string.shortcut_configurable_format, base)
                is ShortcutOption.Ready ->
                    if (option.entry.exported) base
                    else getString(R.string.root_activity_format, base)
            }
            GridItem(option.key, title, option.icon, payload = option)
        }

    override fun onPick(item: GridItem) {
        when (val option = item.payload as? ShortcutOption ?: return) {
            is ShortcutOption.Ready -> {
                ShortcutRepository.add(applicationContext, option.entry)
                UiUtils.toast(this, getString(R.string.added_format, option.entry.label))
                finish()
            }
            is ShortcutOption.Configurable -> launchConfigurator(option)
        }
    }

    private fun launchConfigurator(option: ShortcutOption.Configurable) {
        pendingSource = option
        try {
            createShortcutLauncher.launch(
                Intent(Intent.ACTION_CREATE_SHORTCUT)
                    .setClassName(option.packageName, option.activityName)
            )
        } catch (_: Exception) {
            pendingSource = null
            UiUtils.toast(this, getString(R.string.shortcut_create_failed))
        }
    }
}