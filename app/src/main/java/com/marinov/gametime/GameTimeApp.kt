package com.marinov.gametime

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import com.google.android.material.color.DynamicColors
import com.marinov.gametime.logic.actions.AppCloseController
import com.marinov.gametime.logic.apps.GameRepository
import com.marinov.gametime.logic.display.SystemRotationCoordinator
import com.marinov.gametime.logic.gaming.GamingMode
import com.marinov.gametime.logic.notifications.DoNotDisturbCoordinator
import com.marinov.gametime.logic.notifications.NotificationChannels
import com.marinov.gametime.logic.overlay.OverlayLauncherCoordinator
import com.marinov.gametime.logic.root.RootAvailability
import com.marinov.gametime.logic.settings.SettingsRepository
import com.marinov.gametime.logic.shortcuts.ShortcutRepository

class GameTimeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Respeita Configuration.UI_MODE_NIGHT_MASK em qualquer versão compatível.
        // Em Android 7/8 isso também permite detectar o modo noturno informado por
        // ferramentas de terceiros/OEM, mesmo sem um seletor nativo no sistema.
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        // Material 3 Expressive + cores dinâmicas (Android 12+)
        DynamicColors.applyToActivitiesIfAvailable(this)
        // Rastreia as Activities do processo para poder fechar a UI de forma confiável
        // (mesmo com a Activity destruída ou em recriação por mudança de rotação).
        AppCloseController.init(this)
        NotificationChannels.create(this)
        RootAvailability.init(this)
        SettingsRepository.init(this)
        // Núcleo do modo gaming: precisa subir ANTES dos coordenadores, que agora
        // seguem GamingMode.active (controle conectado OU ativação manual + latch).
        GamingMode.start(this)
        SystemRotationCoordinator.start(this)
        DoNotDisturbCoordinator.start(this)
        OverlayLauncherCoordinator.start(this)
        GameRepository.init(this)
        ShortcutRepository.init(this)
    }
}