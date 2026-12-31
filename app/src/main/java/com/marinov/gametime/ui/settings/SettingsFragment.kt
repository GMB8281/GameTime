package com.marinov.gametime.ui.settings

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.marinov.gametime.R
import com.marinov.gametime.logic.bluetooth.BluetoothUtils
import com.marinov.gametime.logic.bluetooth.ControllerService
import com.marinov.gametime.logic.display.BrightnessController
import com.marinov.gametime.logic.display.ScreenBrightness
import com.marinov.gametime.logic.display.SystemRotation
import com.marinov.gametime.logic.display.SystemRotationCoordinator
import com.marinov.gametime.logic.gaming.GamingMode
import com.marinov.gametime.logic.input.WiredGamepads
import com.marinov.gametime.logic.notifications.DoNotDisturbController
import com.marinov.gametime.logic.notifications.DoNotDisturbCoordinator
import com.marinov.gametime.logic.overlay.HomeKeyCapture
import com.marinov.gametime.logic.overlay.HomeKeys
import com.marinov.gametime.logic.overlay.OverlayLauncherCoordinator
import com.marinov.gametime.logic.power.PowerMode
import com.marinov.gametime.logic.power.SmartPack
import com.marinov.gametime.logic.root.RootAvailability
import com.marinov.gametime.logic.settings.ConnectAction
import com.marinov.gametime.logic.settings.ControllerSettings
import com.marinov.gametime.logic.settings.DisconnectAction
import com.marinov.gametime.logic.settings.SettingsRepository
import com.marinov.gametime.ui.common.ScrollResettable
import com.marinov.gametime.ui.common.UiUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

class SettingsFragment : Fragment(), ScrollResettable {

    private enum class PowerSlot { CONNECT, DISCONNECT }
    private enum class BrightnessSlot { CONNECT, DISCONNECT }

    companion object {
        private const val STATE_POWER_SLOT = "pending_power_slot"
        private const val STATE_BRIGHTNESS_SLOT = "pending_brightness_slot"
        private const val STATE_ROTATION_PENDING = "pending_rotation_enable"
    }

    private var scrollView: NestedScrollView? = null
    private var controllerSummary: TextView? = null
    private var connectSummary: TextView? = null
    private var disconnectSummary: TextView? = null
    private var keepGamingSwitch: MaterialSwitch? = null
    private var labelsSwitch: MaterialSwitch? = null
    private var dndSwitch: MaterialSwitch? = null
    private var rotationAppSwitch: MaterialSwitch? = null
    private var rotationSystemSwitch: MaterialSwitch? = null
    private var brightnessConnectSummary: TextView? = null
    private var brightnessDisconnectSummary: TextView? = null
    private var powerSection: View? = null
    private var powerConnectSummary: TextView? = null
    private var powerDisconnectSummary: TextView? = null
    private var overlaySection: View? = null
    private var overlaySwitch: MaterialSwitch? = null
    private var homeButtonContainer: View? = null
    private var homeButtonSummary: TextView? = null

    private var pendingPowerSlot: PowerSlot? = null
    private var pendingBrightnessSlot: BrightnessSlot? = null
    private var pendingRotationEnable = false

    private val bluetoothPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            // Negada não é um beco sem saída se houver controle com fio conectado.
            if (granted || WiredGamepads.connected(requireContext()).isNotEmpty()) {
                chooseController()
            } else {
                UiUtils.toast(requireContext(), getString(R.string.permission_bt_denied))
            }
        }

    private val enableBluetoothLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (BluetoothUtils.isEnabled(requireContext())) showControllerDialog()
            else UiUtils.toast(requireContext(), getString(R.string.bluetooth_still_disabled))
        }

    /** Retoma a configuração de brilho/rotação após voltar da tela de permissão. */
    private val writeSettingsLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            val slot = pendingBrightnessSlot
            val rotation = pendingRotationEnable
            clearPendingWrite()
            if (!isAdded) return@registerForActivityResult
            val granted = BrightnessController.canWriteSettings(requireContext())
            when {
                slot != null -> {
                    if (granted) showBrightnessDialog(slot)
                    else UiUtils.toast(requireContext(), getString(R.string.write_settings_denied))
                }
                rotation -> {
                    if (granted) enableSystemRotation()
                    else {
                        rotationSystemSwitch?.isChecked = false
                        UiUtils.toast(requireContext(), getString(R.string.write_settings_denied))
                    }
                }
            }
            if (granted) {
                SystemRotationCoordinator.refresh()
                DoNotDisturbCoordinator.refresh()
                OverlayLauncherCoordinator.refresh()
            }
        }

    private val dndPolicyLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (!isAdded) return@registerForActivityResult
            if (DoNotDisturbController.hasPolicyAccess(requireContext())) {
                SettingsRepository.setAutoDoNotDisturb(true)
                DoNotDisturbCoordinator.refresh()
            } else {
                SettingsRepository.setAutoDoNotDisturb(false)
                UiUtils.toast(requireContext(), getString(R.string.dnd_permission_denied))
            }
        }

    /** Seletor de perfis do SmartPack. */
    private val powerModePickerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val slot = pendingPowerSlot
            pendingPowerSlot = null
            if (result.resultCode != Activity.RESULT_OK || slot == null) {
                return@registerForActivityResult
            }
            val data = result.data
            val mode = data?.let { SmartPack.parseResult(it) }
            if (mode == null) {
                UiUtils.toast(requireContext(), getString(R.string.power_mode_invalid))
                return@registerForActivityResult
            }
            setPowerMode(slot, mode)
            UiUtils.toast(requireContext(), getString(R.string.power_mode_saved_format, mode.displayName))
        }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_settings, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        pendingPowerSlot = savedInstanceState?.getString(STATE_POWER_SLOT)?.let {
            runCatching { PowerSlot.valueOf(it) }.getOrNull()
        }
        pendingBrightnessSlot = savedInstanceState?.getString(STATE_BRIGHTNESS_SLOT)?.let {
            runCatching { BrightnessSlot.valueOf(it) }.getOrNull()
        }
        pendingRotationEnable = savedInstanceState?.getBoolean(STATE_ROTATION_PENDING) ?: false

        scrollView = view as? NestedScrollView
        controllerSummary = view.findViewById(R.id.setting_controller_summary)
        connectSummary = view.findViewById(R.id.setting_on_connect_summary)
        disconnectSummary = view.findViewById(R.id.setting_on_disconnect_summary)
        keepGamingSwitch = view.findViewById(R.id.setting_keep_gaming_switch)
        labelsSwitch = view.findViewById(R.id.setting_labels_landscape_switch)
        dndSwitch = view.findViewById(R.id.setting_dnd_connect_switch)
        rotationAppSwitch = view.findViewById(R.id.setting_rotation_app_switch)
        rotationSystemSwitch = view.findViewById(R.id.setting_rotation_system_switch)
        brightnessConnectSummary = view.findViewById(R.id.setting_brightness_connect_summary)
        brightnessDisconnectSummary = view.findViewById(R.id.setting_brightness_disconnect_summary)
        powerSection = view.findViewById(R.id.power_modes_section)
        powerConnectSummary = view.findViewById(R.id.setting_power_connect_summary)
        powerDisconnectSummary = view.findViewById(R.id.setting_power_disconnect_summary)
        overlaySection = view.findViewById(R.id.overlay_section)
        overlaySwitch = view.findViewById(R.id.setting_overlay_switch)
        homeButtonContainer = view.findViewById(R.id.setting_home_button_container)
        homeButtonSummary = view.findViewById(R.id.setting_home_button_summary)

        view.findViewById<View>(R.id.setting_controller).setOnClickListener { onControllerClicked() }
        view.findViewById<View>(R.id.setting_on_connect).setOnClickListener { onConnectClicked() }
        view.findViewById<View>(R.id.setting_on_disconnect).setOnClickListener { onDisconnectClicked() }
        view.findViewById<View>(R.id.setting_keep_gaming).setOnClickListener { onKeepGamingClicked() }
        view.findViewById<View>(R.id.setting_dnd_connect).setOnClickListener { onDndClicked() }
        view.findViewById<View>(R.id.setting_labels_landscape).setOnClickListener { onLabelsClicked() }
        view.findViewById<View>(R.id.setting_rotation_app).setOnClickListener { onAppRotationClicked() }
        view.findViewById<View>(R.id.setting_rotation_system).setOnClickListener { onSystemRotationClicked() }
        view.findViewById<View>(R.id.setting_brightness_connect).setOnClickListener {
            onBrightnessClicked(BrightnessSlot.CONNECT)
        }
        view.findViewById<View>(R.id.setting_brightness_disconnect).setOnClickListener {
            onBrightnessClicked(BrightnessSlot.DISCONNECT)
        }
        view.findViewById<View>(R.id.setting_power_connect).setOnClickListener {
            onPowerModeClicked(PowerSlot.CONNECT)
        }
        view.findViewById<View>(R.id.setting_power_disconnect).setOnClickListener {
            onPowerModeClicked(PowerSlot.DISCONNECT)
        }
        view.findViewById<View>(R.id.setting_overlay_enabled).setOnClickListener { onOverlayClicked() }
        view.findViewById<View>(R.id.setting_home_button).setOnClickListener { onHomeButtonClicked() }

        refreshPowerSection()

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(
                    SettingsRepository.settings,
                    RootAvailability.available
                ) { settings, rootAvailable ->
                    Pair(settings, rootAvailable)
                }.collect { (settings, rootAvailable) ->
                    render(settings, rootAvailable)
                }
            }
        }
    }

    override fun resetScrollToTop() {
        val scroll = scrollView ?: return
        scroll.post { scroll.scrollTo(0, 0) }
    }

    override fun onResume() {
        super.onResume()
        refreshPowerSection()
        DoNotDisturbCoordinator.refresh()
        SystemRotationCoordinator.refresh()
        OverlayLauncherCoordinator.refresh()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden) refreshPowerSection()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingPowerSlot?.let { outState.putString(STATE_POWER_SLOT, it.name) }
        pendingBrightnessSlot?.let { outState.putString(STATE_BRIGHTNESS_SLOT, it.name) }
        outState.putBoolean(STATE_ROTATION_PENDING, pendingRotationEnable)
    }

    override fun onDestroyView() {
        scrollView = null
        controllerSummary = null
        connectSummary = null
        disconnectSummary = null
        keepGamingSwitch = null
        labelsSwitch = null
        dndSwitch = null
        rotationAppSwitch = null
        rotationSystemSwitch = null
        brightnessConnectSummary = null
        brightnessDisconnectSummary = null
        powerSection = null
        powerConnectSummary = null
        powerDisconnectSummary = null
        overlaySection = null
        overlaySwitch = null
        homeButtonContainer = null
        homeButtonSummary = null
        HomeKeyCapture.listener = null
        super.onDestroyView()
    }

    private fun render(settings: ControllerSettings, rootAvailable: Boolean) {
        controllerSummary?.text = settings.controllerName
            ?: getString(R.string.setting_controller_none)
        connectSummary?.setText(
            when (settings.onConnect) {
                ConnectAction.OPEN_APP -> R.string.action_open_app
                ConnectAction.NONE -> R.string.action_none
            }
        )
        disconnectSummary?.text = when (settings.onDisconnect) {
            DisconnectAction.CLOSE_GAMES -> getString(
                if (rootAvailable) {
                    R.string.action_close_games
                } else {
                    R.string.action_close_games_no_root
                }
            )
            DisconnectAction.NONE -> getString(R.string.action_none)
        }
        keepGamingSwitch?.isChecked = settings.keepGamingModeOnDisconnect
        labelsSwitch?.isChecked = settings.showLabelsInLandscape
        dndSwitch?.isChecked = settings.autoDoNotDisturb
        rotationAppSwitch?.isChecked = settings.forceLandscapeApp
        rotationSystemSwitch?.isChecked = settings.forceLandscapeSystem
        brightnessConnectSummary?.text = brightnessSummary(settings.brightnessOnConnect)
        brightnessDisconnectSummary?.text = brightnessSummary(settings.brightnessOnDisconnect)
        powerConnectSummary?.text = settings.powerModeOnConnect?.displayName
            ?: getString(R.string.power_mode_none_summary)
        powerDisconnectSummary?.text = settings.powerModeOnDisconnect?.displayName
            ?: getString(R.string.power_mode_none_summary)
        // Overlay: a seção inteira só existe com root; o mapeamento só com a opção ligada.
        overlaySection?.visibility = if (rootAvailable) View.VISIBLE else View.GONE
        overlaySwitch?.isChecked = settings.overlayEnabled
        homeButtonContainer?.visibility =
            if (rootAvailable && settings.overlayEnabled) View.VISIBLE else View.GONE
        homeButtonSummary?.text = getString(
            R.string.home_button_summary_format,
            HomeKeys.displayName(settings.homeButtonKeyCode)
        )
    }

    // ---- Controle (Bluetooth ou com fio/USB, no mesmo diálogo) ----

    private fun onControllerClicked() {
        val context = requireContext()
        if (Build.VERSION.SDK_INT >= 31 && !BluetoothUtils.hasConnectPermission(context)) {
            // Com um controle USB conectado, o seletor funciona sem permissão de Bluetooth.
            if (WiredGamepads.connected(context).isNotEmpty()) {
                showControllerDialog()
                return
            }
            bluetoothPermissionLauncher.launch(android.Manifest.permission.BLUETOOTH_CONNECT)
            return
        }
        chooseController()
    }

    private fun chooseController() {
        val context = requireContext()
        // Havendo controle(s) com fio, não exige Bluetooth ligado para abrir o seletor.
        if (WiredGamepads.connected(context).isEmpty()) {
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
                            enableBluetoothLauncher.launch(
                                Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE)
                            )
                        } catch (_: Exception) {
                        }
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
                return
            }
        }
        showControllerDialog()
    }

    private fun showControllerDialog() {
        val context = requireContext()
        val wired = WiredGamepads.connected(context)
        val canListPaired = BluetoothUtils.adapter(context) != null &&
                BluetoothUtils.isEnabled(context) &&
                BluetoothUtils.hasConnectPermission(context)
        val paired = if (canListPaired) BluetoothUtils.pairedDevices(context) else emptyList()
        if (wired.isEmpty() && paired.isEmpty()) {
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.no_controllers_title)
                .setMessage(R.string.no_controllers_message)
                .setPositiveButton(R.string.open_bluetooth_settings) { _, _ ->
                    try {
                        startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                    } catch (_: Exception) {
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
            return
        }
        val items = buildList {
            add(getString(R.string.controller_none_option))
            wired.forEach { add("${it.name}\n${getString(R.string.controller_wired_subtitle)}") }
            paired.forEach { add("${it.name}\n${it.mac}") }
        }.toTypedArray()
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.setting_controller_title)
            .setItems(items) { _, which ->
                when {
                    which == 0 -> SettingsRepository.setController(null, null)
                    which <= wired.size -> {
                        val device = wired[which - 1]
                        SettingsRepository.setController(device.name, device.id)
                    }
                    else -> {
                        val device = paired[which - wired.size - 1]
                        SettingsRepository.setController(device.name, device.mac)
                    }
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
        val rootAvailable = RootAvailability.isAvailable
        val closeLabel = getString(
            if (rootAvailable) {
                R.string.action_close_games
            } else {
                R.string.action_close_games_no_root
            }
        )
        val options = arrayOf(closeLabel, getString(R.string.action_none))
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

    /** Inibe todo o efeito da desconexão: o modo gaming só sai pelo toggle manual. */
    private fun onKeepGamingClicked() {
        val enabled = !SettingsRepository.settings.value.keepGamingModeOnDisconnect
        SettingsRepository.setKeepGamingModeOnDisconnect(enabled)
        keepGamingSwitch?.isChecked = enabled
    }

    // ---- Não Perturbe ----

    private fun onDndClicked() {
        val enabled = !SettingsRepository.settings.value.autoDoNotDisturb
        val context = requireContext()
        if (!enabled) {
            SettingsRepository.setAutoDoNotDisturb(false)
            DoNotDisturbCoordinator.refresh()
            return
        }
        if (DoNotDisturbController.hasPolicyAccess(context)) {
            SettingsRepository.setAutoDoNotDisturb(true)
            DoNotDisturbCoordinator.refresh()
            return
        }
        try {
            dndPolicyLauncher.launch(DoNotDisturbController.policyAccessIntent())
        } catch (_: Exception) {
            UiUtils.toast(context, getString(R.string.dnd_permission_denied))
        }
    }

    // ---- Interface ----

    private fun onLabelsClicked() {
        val current = SettingsRepository.settings.value.showLabelsInLandscape
        SettingsRepository.setShowLabelsInLandscape(!current)
        labelsSwitch?.isChecked = !current
    }

    // ---- Overlay sobre jogos ----

    private fun onOverlayClicked() {
        val enabled = !SettingsRepository.settings.value.overlayEnabled
        SettingsRepository.setOverlayEnabled(enabled)
        overlaySwitch?.isChecked = enabled
        // Liga/desliga launcher + acessibilidade + overlay conforme o estado atual.
        OverlayLauncherCoordinator.refresh()
    }

    /** Diálogo de captura: a próxima tecla do controle vira o Home (salva por controle). */
    private fun onHomeButtonClicked() {
        val context = requireContext()
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.home_button_dialog_title)
            .setMessage(R.string.home_button_dialog_message)
            .setNeutralButton(R.string.home_button_reset) { _, _ ->
                SettingsRepository.setHomeButtonKeyCode(HomeKeys.DEFAULT)
                UiUtils.toast(
                    context,
                    getString(R.string.home_button_saved_format, HomeKeys.displayName(HomeKeys.DEFAULT))
                )
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        val captured = AtomicBoolean(false)
        fun capture(keyCode: Int) {
            if (!HomeKeys.isCapturable(keyCode)) return
            if (!captured.compareAndSet(false, true)) return
            SettingsRepository.setHomeButtonKeyCode(keyCode)
            UiUtils.toast(
                context,
                getString(R.string.home_button_saved_format, HomeKeys.displayName(keyCode))
            )
            dialog.dismiss()
        }
        // Caminho 1: serviço de acessibilidade (captura até teclas que o sistema esconderia).
        HomeKeyCapture.listener = { keyCode -> capture(keyCode) }
        // Caminho 2: teclas entregues ao próprio diálogo (serviço ainda não ligado).
        dialog.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN &&
                event.repeatCount == 0 &&
                HomeKeys.isCapturable(keyCode)
            ) {
                capture(keyCode)
                true
            } else {
                false
            }
        }
        dialog.setOnDismissListener { HomeKeyCapture.listener = null }
        dialog.show()
    }

    // ---- Rotação ----

    /** Só o GameTime: nenhuma permissão é necessária. */
    private fun onAppRotationClicked() {
        val enabled = !SettingsRepository.settings.value.forceLandscapeApp
        SettingsRepository.setForceLandscapeApp(enabled)
        rotationAppSwitch?.isChecked = enabled
    }

    /** Sistema inteiro: requer WRITE_SETTINGS, não root. */
    private fun onSystemRotationClicked() {
        if (SettingsRepository.settings.value.forceLandscapeSystem) {
            SettingsRepository.setForceLandscapeSystem(false)
            rotationSystemSwitch?.isChecked = false
            // Se estava travado agora, devolve a rotação imediatamente.
            restoreSystemRotationNow()
            return
        }
        if (!BrightnessController.canWriteSettings(requireContext())) {
            pendingRotationEnable = true
            launchWriteSettingsSettings()
            return
        }
        enableSystemRotation()
    }

    private fun enableSystemRotation() {
        SettingsRepository.setForceLandscapeSystem(true)
        rotationSystemSwitch?.isChecked = true
        if (!GamingMode.isActive) return
        val appContext = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                SystemRotation.forceLandscape(appContext)
            }
            if (isAdded && !ok) {
                UiUtils.toast(requireContext(), getString(R.string.rotation_apply_failed))
            }
        }
    }

    private fun restoreSystemRotationNow() {
        val appContext = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                SystemRotation.restoreIfNeeded(appContext)
            }
            if (isAdded && !ok) {
                UiUtils.toast(requireContext(), getString(R.string.rotation_restore_failed))
            }
        }
    }

    // ---- Brilho da tela ----

    private fun brightnessSummary(value: ScreenBrightness?): String = when {
        value == null -> getString(R.string.brightness_summary_none)
        value.auto -> getString(R.string.brightness_summary_auto)
        else -> getString(R.string.brightness_summary_manual_format, value.levelPercent)
    }

    private fun brightnessTitle(slot: BrightnessSlot): Int = when (slot) {
        BrightnessSlot.CONNECT -> R.string.setting_brightness_connect_title
        BrightnessSlot.DISCONNECT -> R.string.setting_brightness_disconnect_title
    }

    private fun currentBrightness(slot: BrightnessSlot): ScreenBrightness? {
        val settings = SettingsRepository.settings.value
        return when (slot) {
            BrightnessSlot.CONNECT -> settings.brightnessOnConnect
            BrightnessSlot.DISCONNECT -> settings.brightnessOnDisconnect
        }
    }

    private fun setBrightness(slot: BrightnessSlot, value: ScreenBrightness?) {
        when (slot) {
            BrightnessSlot.CONNECT -> SettingsRepository.setBrightnessOnConnect(value)
            BrightnessSlot.DISCONNECT -> SettingsRepository.setBrightnessOnDisconnect(value)
        }
    }

    /** Brilho do sistema: requer WRITE_SETTINGS, não root. */
    private fun onBrightnessClicked(slot: BrightnessSlot) {
        if (!BrightnessController.canWriteSettings(requireContext())) {
            pendingBrightnessSlot = slot
            launchWriteSettingsSettings()
            return
        }
        showBrightnessDialog(slot)
    }

    private fun launchWriteSettingsSettings() {
        try {
            writeSettingsLauncher.launch(BrightnessController.writeSettingsIntent(requireContext()))
        } catch (_: Exception) {
            clearPendingWrite()
            UiUtils.toast(requireContext(), getString(R.string.write_settings_denied))
        }
    }

    /** Pop-up com slider + caixa de seleção de brilho automático. */
    private fun showBrightnessDialog(slot: BrightnessSlot) {
        val context = requireContext()
        val content = layoutInflater.inflate(R.layout.dialog_brightness, null)
        val autoCheck = content.findViewById<MaterialCheckBox>(R.id.brightness_auto)
        val slider = content.findViewById<Slider>(R.id.brightness_slider)
        val valueText = content.findViewById<TextView>(R.id.brightness_value)
        val manualLabel = content.findViewById<TextView>(R.id.brightness_manual_label)
        val current = currentBrightness(slot) ?: BrightnessController.readSystem(context)
        autoCheck.isChecked = current.auto
        slider.value = current.levelPercent.toFloat()
            .coerceIn(slider.valueFrom, slider.valueTo)
        fun sync() {
            val auto = autoCheck.isChecked
            slider.isEnabled = !auto
            slider.alpha = if (auto) 0.38f else 1f
            manualLabel.alpha = if (auto) 0.38f else 1f
            valueText.alpha = if (auto) 0.6f else 1f
            valueText.text = if (auto) {
                getString(R.string.brightness_value_auto)
            } else {
                getString(R.string.brightness_value_format, slider.value.toInt())
            }
        }
        autoCheck.setOnCheckedChangeListener { _, _ -> sync() }
        slider.addOnChangeListener { _, _, _ -> sync() }
        sync()
        MaterialAlertDialogBuilder(context)
            .setTitle(brightnessTitle(slot))
            .setView(content)
            .setPositiveButton(R.string.save) { _, _ ->
                setBrightness(
                    slot,
                    ScreenBrightness(
                        auto = autoCheck.isChecked,
                        levelPercent = slider.value.toInt()
                    )
                )
            }
            .setNeutralButton(R.string.brightness_dont_change) { _, _ ->
                setBrightness(slot, null)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ---- Permissão WRITE_SETTINGS ----

    private fun clearPendingWrite() {
        pendingBrightnessSlot = null
        pendingRotationEnable = false
    }

    // ---- Modos de energia (SmartPack) ----

    /** A seção inteira some se o SmartPack não estiver instalado/habilitado. */
    private fun refreshPowerSection() {
        val section = powerSection ?: return
        val available = SmartPack.isAvailable(requireContext())
        section.visibility = if (available) View.VISIBLE else View.GONE
    }

    private fun currentMode(slot: PowerSlot): PowerMode? {
        val settings = SettingsRepository.settings.value
        return when (slot) {
            PowerSlot.CONNECT -> settings.powerModeOnConnect
            PowerSlot.DISCONNECT -> settings.powerModeOnDisconnect
        }
    }

    private fun setPowerMode(slot: PowerSlot, mode: PowerMode?) {
        when (slot) {
            PowerSlot.CONNECT -> SettingsRepository.setPowerModeOnConnect(mode)
            PowerSlot.DISCONNECT -> SettingsRepository.setPowerModeOnDisconnect(mode)
        }
    }

    private fun powerSlotTitle(slot: PowerSlot): Int = when (slot) {
        PowerSlot.CONNECT -> R.string.setting_power_connect_title
        PowerSlot.DISCONNECT -> R.string.setting_power_disconnect_title
    }

    private fun onPowerModeClicked(slot: PowerSlot) {
        val context = requireContext()
        if (!SmartPack.isAvailable(context)) {
            refreshPowerSection()
            UiUtils.toast(context, getString(R.string.power_mode_unavailable))
            return
        }
        val current = currentMode(slot)
        if (current == null) {
            launchPowerPicker(slot)
            return
        }
        val options = arrayOf(
            getString(R.string.power_mode_choose),
            getString(R.string.power_mode_apply_now),
            getString(R.string.power_mode_none)
        )
        MaterialAlertDialogBuilder(context)
            .setTitle(powerSlotTitle(slot))
            .setItems(options) { _, which ->
                when (which) {
                    0 -> launchPowerPicker(slot)
                    1 -> applyPowerModeNow(current)
                    2 -> {
                        setPowerMode(slot, null)
                        UiUtils.toast(context, getString(R.string.power_mode_removed))
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun launchPowerPicker(slot: PowerSlot) {
        val context = requireContext()
        val intent = SmartPack.buildEditIntent(context, currentMode(slot))
        if (intent == null) {
            refreshPowerSection()
            UiUtils.toast(context, getString(R.string.power_mode_picker_failed))
            return
        }
        pendingPowerSlot = slot
        try {
            powerModePickerLauncher.launch(intent)
        } catch (_: Exception) {
            pendingPowerSlot = null
            UiUtils.toast(context, getString(R.string.power_mode_picker_failed))
        }
    }

    private fun applyPowerModeNow(mode: PowerMode) {
        val appContext = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                SmartPack.applyMode(appContext, mode)
            }
            if (!isAdded) return@launch
            UiUtils.toast(
                requireContext(),
                if (ok) getString(R.string.power_mode_applied_format, mode.displayName)
                else getString(R.string.power_mode_apply_failed)
            )
        }
    }
}