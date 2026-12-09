package com.marinov.gametime

import android.app.Application
import com.google.android.material.color.DynamicColors
import com.marinov.gametime.logic.apps.GameRepository
import com.marinov.gametime.logic.display.SystemRotationCoordinator
import com.marinov.gametime.logic.notifications.NotificationChannels
import com.marinov.gametime.logic.root.RootAvailability
import com.marinov.gametime.logic.settings.SettingsRepository
import com.marinov.gametime.logic.shortcuts.ShortcutRepository

class GameTimeApp : Application() {

    override fun onCreate() {
        super.onCreate()

        // Material 3 Expressive + cores dinâmicas (Android 12+)
        DynamicColors.applyToActivitiesIfAvailable(this)

        NotificationChannels.create(this)

        RootAvailability.init(this)
        SettingsRepository.init(this)
        SystemRotationCoordinator.start(this)
        GameRepository.init(this)
        ShortcutRepository.init(this)
    }
}