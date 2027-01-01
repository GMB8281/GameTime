package com.marinov.gametime.ui

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentTransaction
import com.google.android.material.navigation.NavigationBarView
import com.marinov.gametime.R
import com.marinov.gametime.logic.actions.GameTimeActions
import com.marinov.gametime.logic.bluetooth.BluetoothUtils
import com.marinov.gametime.logic.bluetooth.ControllerService
import com.marinov.gametime.logic.display.BrightnessController
import com.marinov.gametime.logic.display.SystemRotationCoordinator
import com.marinov.gametime.logic.notifications.DoNotDisturbCoordinator
import com.marinov.gametime.logic.overlay.ForegroundAppTracker
import com.marinov.gametime.logic.overlay.OverlayLauncherCoordinator
import com.marinov.gametime.logic.root.RootAvailability
import com.marinov.gametime.ui.common.ScrollResettable
import com.marinov.gametime.ui.common.UiUtils
import com.marinov.gametime.ui.common.applyControllerOrientationEarly
import com.marinov.gametime.ui.common.bindControllerOrientation
import com.marinov.gametime.ui.home.HomeFragment
import com.marinov.gametime.ui.overlay.GameOverlayController
import com.marinov.gametime.ui.settings.SettingsFragment
import com.marinov.gametime.ui.shortcuts.ShortcutsFragment

class MainActivity : AppCompatActivity() {

    companion object {
        private const val KEY_SELECTED_SECTION = "selected_section"
        private const val TAG_HOME = "section_home"
        private const val TAG_SHORTCUTS = "section_shortcuts"
        private const val TAG_SETTINGS = "section_settings"
        private const val ROOT_REQUEST_MIN_INTERVAL_MS = 3000L
    }

    private lateinit var navigationBar: NavigationBarView

    /** Seção visível; usada para saber se a troca de aba é real (e só então voltar ao topo). */
    private var currentSectionTag: String? = null
    private var lastRootRequestAt = 0L
    private var writeSettingsRequestStarted = false

    private val writeSettingsPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            writeSettingsRequestStarted = false
            val granted = BrightnessController.canWriteSettings(this)
            if (!granted) {
                UiUtils.toast(this, getString(R.string.write_settings_denied))
            }
            SystemRotationCoordinator.refresh()
            DoNotDisturbCoordinator.refresh()
            OverlayLauncherCoordinator.refresh()
            requestRootSilently()
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            ensureBluetoothPermission()
        }

    private val bluetoothPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            // Mesmo com a permissão negada, o serviço pode monitorar um controle com fio.
            ControllerService.start(this)
            ensureWriteSettingsPermission()
        }

    private val closeAppReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == GameTimeActions.ACTION_CLOSE_APP) {
                GameTimeActions.markClosed()
                finishAndRemoveTask()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Antes do super: a orientação entra em vigor antes de a janela existir (sem "pulo").
        applyControllerOrientationEarly()
        super.onCreate(savedInstanceState)

        // O modo gaming foi desativado e o sistema nos relançou (ex.: ainda como Home)
        // ou a Activity foi recriada no meio do fechamento: fecha na hora.
        if (GameTimeActions.shouldCloseOnStart()) {
            GameTimeActions.markClosed()
            finishAndRemoveTask()
            return
        }

        bindControllerOrientation()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            enableEdgeToEdge()
        }
        setContentView(R.layout.activity_main)
        UiUtils.applySystemBarInsets(
            findViewById(R.id.main_root),
            applyInsetsAsPadding = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        )

        val restoredId = savedInstanceState?.getInt(KEY_SELECTED_SECTION) ?: R.id.nav_home
        // Recriação (rotação/retorno de outra Activity) NÃO zera o scroll: só a troca de aba.
        currentSectionTag = if (savedInstanceState != null) tagFor(restoredId) else null

        // BottomNavigationView (retrato) ou NavigationRailView (paisagem/tablet)
        navigationBar = findViewById(R.id.navigation_bar)
        navigationBar.setOnItemSelectedListener { item ->
            showSection(item.itemId)
            true
        }
        navigationBar.selectedItemId = restoredId

        ContextCompat.registerReceiver(
            this,
            closeAppReceiver,
            IntentFilter(GameTimeActions.ACTION_CLOSE_APP),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        ControllerService.start(this)
        if (savedInstanceState == null) startOnboarding()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Reabertura do app via launcher: revalida a permissão especial e o acesso root.
        writeSettingsRequestStarted = false
        ensureWriteSettingsPermission()
    }

    override fun onResume() {
        super.onResume()
        if (GameTimeActions.shouldCloseOnStart()) {
            GameTimeActions.markClosed()
            finishAndRemoveTask()
            return
        }
        // Estamos em primeiro plano: o overlay não deve ficar por cima do nosso app,
        // e o rastreador precisa saber que o "app atual" somos nós (Home não faz nada aqui).
        GameOverlayController.dismiss()
        ForegroundAppTracker.update(packageName)
        SystemRotationCoordinator.refresh()
        DoNotDisturbCoordinator.refresh()
        OverlayLauncherCoordinator.refresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::navigationBar.isInitialized) {
            outState.putInt(KEY_SELECTED_SECTION, navigationBar.selectedItemId)
        }
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(closeAppReceiver)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    // ---- Navegação por fragments (add/hide/show preserva estado e foco) ----

    private fun tagFor(itemId: Int): String = when (itemId) {
        R.id.nav_shortcuts -> TAG_SHORTCUTS
        R.id.nav_settings -> TAG_SETTINGS
        else -> TAG_HOME
    }

    private fun showSection(itemId: Int) {
        val tag = tagFor(itemId)
        val sectionChanged = tag != currentSectionTag
        currentSectionTag = tag

        val fm = supportFragmentManager
        val tx = fm.beginTransaction()
        tx.setTransition(FragmentTransaction.TRANSIT_FRAGMENT_FADE)
        for (t in listOf(TAG_HOME, TAG_SHORTCUTS, TAG_SETTINGS)) {
            val fragment = fm.findFragmentByTag(t) ?: continue
            if (t == tag) tx.show(fragment) else tx.hide(fragment)
        }
        if (fm.findFragmentByTag(tag) == null) {
            tx.add(R.id.nav_host_container, createFragment(tag), tag)
        }
        tx.commit()

        // Trocar de seção sempre começa no topo. Voltar do picker (mesma seção) mantém a posição.
        if (sectionChanged) {
            (fm.findFragmentByTag(tag) as? ScrollResettable)?.resetScrollToTop()
        }
    }

    private fun createFragment(tag: String): Fragment = when (tag) {
        TAG_SHORTCUTS -> ShortcutsFragment()
        TAG_SETTINGS -> SettingsFragment()
        else -> HomeFragment()
    }

    // ---- Onboarding: notificações → bluetooth → WRITE_SETTINGS → root ----
    // (Sem pedir isenção de bateria: restrito pela política da Play.
    //  Quem mantém o app vivo em segundo plano é o foreground service com notificação.)

    private fun startOnboarding() {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            ensureBluetoothPermission()
        }
    }

    private fun ensureBluetoothPermission() {
        if (Build.VERSION.SDK_INT >= 31 && !BluetoothUtils.hasConnectPermission(this)) {
            // USB não depende de Bluetooth: já inicia o monitoramento se houver controle com fio.
            ControllerService.start(this)
            bluetoothPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            ControllerService.start(this)
            ensureWriteSettingsPermission()
        }
    }

    /** Solicita a permissão especial no início do app, se ainda não estiver concedida. */
    private fun ensureWriteSettingsPermission() {
        if (BrightnessController.canWriteSettings(this)) {
            SystemRotationCoordinator.refresh()
            DoNotDisturbCoordinator.refresh()
            OverlayLauncherCoordinator.refresh()
            requestRootSilently()
            return
        }
        if (writeSettingsRequestStarted) return
        writeSettingsRequestStarted = true
        try {
            writeSettingsPermissionLauncher.launch(BrightnessController.writeSettingsIntent(this))
        } catch (_: Exception) {
            writeSettingsRequestStarted = false
            UiUtils.toast(this, getString(R.string.write_settings_denied))
            requestRootSilently()
        }
    }

    /**
     * Solicita root de maneira discreta, em segundo plano, sem popup do app.
     * O gerenciador de root (Magisk/KernelSU) pode mostrar o prompt dele — é o esperado.
     * O resultado atualiza RootAvailability, usado para indicar ações que ainda exigem root.
     */
    private fun requestRootSilently() {
        val now = System.currentTimeMillis()
        // Evita pedido duplicado quando o onboarding e o resultado de permissão
        // chegam quase ao mesmo tempo.
        if (now - lastRootRequestAt < ROOT_REQUEST_MIN_INTERVAL_MS) return
        lastRootRequestAt = now
        RootAvailability.refresh(force = true)
    }
}