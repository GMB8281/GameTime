package com.marinov.gametime.ui.settings

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.marinov.gametime.R
import com.marinov.gametime.logic.bluetooth.BluetoothUtils
import com.marinov.gametime.logic.bluetooth.ControllerService
import com.marinov.gametime.logic.settings.ConnectAction
import com.marinov.gametime.logic.settings.ControllerSettings
import com.marinov.gametime.logic.settings.DisconnectAction
import com.marinov.gametime.logic.settings.SettingsRepository
import com.marinov.gametime.ui.common.UiUtils
import kotlinx.coroutines.launch

class SettingsFragment : Fragment() {

    private var controllerSummary: TextView? = null
    private var connectSummary: TextView? = null
    private var disconnectSummary: TextView? = null

    private val bluetoothPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) chooseController()
            else UiUtils.toast(requireContext(), getString(R.string.permission_bt_denied))
        }

    private val enableBluetoothLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (BluetoothUtils.isEnabled(requireContext())) showControllerDialog()
            else UiUtils.toast(requireContext(), getString(R.string.bluetooth_still_disabled))
        }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_settings, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        controllerSummary = view.findViewById(R.id.setting_controller_summary)
        connectSummary = view.findViewById(R.id.setting_on_connect_summary)
        disconnectSummary = view.findViewById(R.id.setting_on_disconnect_summary)

        view.findViewById<View>(R.id.setting_controller).setOnClickListener { onControllerClicked() }
        view.findViewById<View>(R.id.setting_on_connect).setOnClickListener { onConnectClicked() }
        view.findViewById<View>(R.id.setting_on_disconnect).setOnClickListener { onDisconnectClicked() }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                SettingsRepository.settings.collect { render(it) }
            }
        }
    }

    override fun onDestroyView() {
        controllerSummary = null
        connectSummary = null
        disconnectSummary = null
        super.onDestroyView()
    }

    private fun render(settings: ControllerSettings) {
        controllerSummary?.text = settings.controllerName
            ?: getString(R.string.setting_controller_none)
        connectSummary?.setText(
            when (settings.onConnect) {
                ConnectAction.OPEN_APP -> R.string.action_open_app
                ConnectAction.NONE -> R.string.action_none
            }
        )
        disconnectSummary?.setText(
            when (settings.onDisconnect) {
                DisconnectAction.CLOSE_GAMES -> R.string.action_close_games
                DisconnectAction.NONE -> R.string.action_none
            }
        )
    }

    // ---- Controle ----

    private fun onControllerClicked() {
        if (Build.VERSION.SDK_INT >= 31 && !BluetoothUtils.hasConnectPermission(requireContext())) {
            bluetoothPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
            return
        }
        chooseController()
    }

    private fun chooseController() {
        val context = requireContext()
        if (BluetoothUtils.adapter(context) == null) {
            UiUtils.toast(context, getString(R.string.bluetooth_missing))
            return
        }
        if (!BluetoothUtils.isEnabled(context)) {
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.bluetooth_disabled_title)
                .setMessage(R.string.bluetooth_disabled_message)
                .setPositiveButton(R.string.enable) { _, _ ->
                    try {
                        enableBluetoothLauncher.launch(Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE))
                    } catch (_: Exception) {}
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
            return
        }
        showControllerDialog()
    }

    private fun showControllerDialog() {
        val context = requireContext()
        val devices = BluetoothUtils.pairedDevices(context)
        if (devices.isEmpty()) {
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.no_paired_title)
                .setMessage(R.string.no_paired_message)
                .setPositiveButton(R.string.open_bluetooth_settings) { _, _ ->
                    try {
                        startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                    } catch (_: Exception) {}
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
            return
        }
        val items = arrayOf(getString(R.string.controller_none_option)) +
                devices.map { "${it.name}\n${it.mac}" }.toTypedArray()
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.setting_controller_title)
            .setItems(items) { _, which ->
                if (which == 0) {
                    SettingsRepository.setController(null, null)
                } else {
                    val device = devices[which - 1]
                    SettingsRepository.setController(device.name, device.mac)
                }
                ControllerService.refresh(context.applicationContext)
            }
            .show()
    }

    // ---- Ações ----

    private fun onConnectClicked() {
        val context = requireContext()
        val options = resources.getStringArray(R.array.connect_actions)
        val checked = if (SettingsRepository.settings.value.onConnect == ConnectAction.OPEN_APP) 0 else 1
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.setting_on_connect_title)
            .setSingleChoiceItems(options, checked) { dialog, which ->
                SettingsRepository.setOnConnect(
                    if (which == 0) ConnectAction.OPEN_APP else ConnectAction.NONE
                )
                ControllerService.refresh(context.applicationContext)
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun onDisconnectClicked() {
        val context = requireContext()
        val options = resources.getStringArray(R.array.disconnect_actions)
        val checked = if (SettingsRepository.settings.value.onDisconnect == DisconnectAction.CLOSE_GAMES) 0 else 1
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.setting_on_disconnect_title)
            .setSingleChoiceItems(options, checked) { dialog, which ->
                SettingsRepository.setOnDisconnect(
                    if (which == 0) DisconnectAction.CLOSE_GAMES else DisconnectAction.NONE
                )
                ControllerService.refresh(context.applicationContext)
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}