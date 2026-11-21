package com.marinov.gametime.logic.apps

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.marinov.gametime.logic.shortcuts.ShortcutRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Atualiza as memórias de jogos e atalhos quando apps são instalados/removidos/alterados. */
class PackageEventReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_PACKAGE_ADDED,
            Intent.ACTION_PACKAGE_REMOVED,
            Intent.ACTION_PACKAGE_REPLACED,
            Intent.ACTION_PACKAGE_CHANGED -> {
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        GameRepository.init(context)
                        GameRepository.refreshNow()
                        ShortcutRepository.init(context)
                        ShortcutRepository.pruneUninstalledNow()
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }
}