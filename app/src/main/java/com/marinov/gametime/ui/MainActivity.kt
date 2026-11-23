package com.marinov.gametime.ui

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentTransaction
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.snackbar.Snackbar
import com.marinov.gametime.R
import com.marinov.gametime.logic.actions.GameTimeActions
import com.marinov.gametime.logic.bluetooth.BluetoothUtils
import com.marinov.gametime.logic.bluetooth.ControllerService
import com.marinov.gametime.logic.root.RootShell
import com.marinov.gametime.logic.settings.SettingsRepository
import com.marinov.gametime.ui.common.ScrollResettable
import com.marinov.gametime.ui.common.UiUtils
import com.marinov.gametime.ui.common.applyControllerOrientationEarly
import com.marinov.gametime.ui.common.bindControllerOrientation
import com.marinov.gametime.ui.home.HomeFragment
import com.marinov.gametime.ui.settings.SettingsFragment
import com.marinov.gametime.ui.shortcuts.ShortcutsFragment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    companion object {
        private const val KEY_SELECTED_SECTION = "selected_section"
        private const val TAG_HOME = "section_home"
        private const val TAG_SHORTCUTS = "section_shortcuts"
        private const val TAG_SETTINGS = "section_settings"
    }

    private lateinit var navigationBar: NavigationBarView

    /** Seção visível; usada para saber se a troca de aba é real (e só então voltar ao topo). */
    private var currentSectionTag: String? = null

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            ensureBluetoothPermission()
        }

    private val bluetoothPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) ControllerService.start(this)
            ensureBatteryOptimization()
        }

    private val batteryOptimizationLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            maybeAskRoot()
        }

    private val closeAppReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == GameTimeActions.ACTION_CLOSE_APP) finishAndRemoveTask()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Antes do super: a orientação entra em vigor antes de a janela existir (sem "pulo").
        applyControllerOrientationEarly()
        super.onCreate(savedInstanceState)
        bindControllerOrientation()
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)
        UiUtils.applySystemBarInsets(findViewById(R.id.main_root))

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
            this, closeAppReceiver,
            IntentFilter(GameTimeActions.ACTION_CLOSE_APP),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        ControllerService.start(this)
        if (savedInstanceState == null) startOnboarding()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_SELECTED_SECTION, navigationBar.selectedItemId)
    }

    override fun onDestroy() {
        try { unregisterReceiver(closeAppReceiver) } catch (_: Exception) {}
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

    // ---- Onboarding: notificações → bluetooth → bateria → root ----

    private fun startOnboarding() {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            ensureBluetoothPermission()
        }
    }

    private fun ensureBluetoothPermission() {
        if (Build.VERSION.SDK_INT >= 31 && !BluetoothUtils.hasConnectPermission(this)) {
            bluetoothPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            ControllerService.start(this)
            ensureBatteryOptimization()
        }
    }

    private fun ensureBatteryOptimization() {
        val powerManager = getSystemService(android.os.PowerManager::class.java)
        if (powerManager == null || powerManager.isIgnoringBatteryOptimizations(packageName)) {
            maybeAskRoot()
            return
        }
        try {
            batteryOptimizationLauncher.launch(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (_: Exception) {
            maybeAskRoot()
        }
    }

    private fun maybeAskRoot() {
        if (SettingsRepository.rootAsked) return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.root_dialog_title)
            .setMessage(R.string.root_dialog_message)
            .setPositiveButton(R.string.root_dialog_request) { _, _ ->
                SettingsRepository.rootAsked = true
                requestRootAccess()
            }
            .setNegativeButton(R.string.later, null)
            .show()
    }

    private fun requestRootAccess() {
        lifecycleScope.launch {
            val granted = withContext(Dispatchers.IO) { RootShell.isRootAvailable(forceCheck = true) }
            Snackbar.make(
                findViewById(android.R.id.content),
                if (granted) R.string.root_granted else R.string.root_denied,
                Snackbar.LENGTH_LONG
            ).show()
        }
    }
}