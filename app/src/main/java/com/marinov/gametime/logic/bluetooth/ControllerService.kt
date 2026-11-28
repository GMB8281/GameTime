package com.marinov.gametime.logic.bluetooth

import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.marinov.gametime.R
import com.marinov.gametime.logic.actions.GameTimeActions
import com.marinov.gametime.logic.notifications.NotificationChannels
import com.marinov.gametime.logic.settings.SettingsRepository

/**
 * Serviço que monitora o controle Bluetooth escolhido.
 *
 * Estratégia de foreground service:
 * - Não dependemos de FOREGROUND_SERVICE genérico.
 * - Tentamos usar connectedDevice FGS quando o sistema permite.
 * - Se não for possível, o serviço pode continuar como serviço normal, sem crash.
 */
class ControllerService : Service() {

    companion object {
        private const val TAG = "GameTimeService"

        const val ACTION_CONTROLLER_CONNECTED = "com.marinov.gametime.action.CONTROLLER_CONNECTED"
        const val ACTION_CONTROLLER_DISCONNECTED = "com.marinov.gametime.action.CONTROLLER_DISCONNECTED"

        const val EXTRA_CONTROLLER_MAC = "extra_controller_mac"
        const val EXTRA_CONTROLLER_NAME = "extra_controller_name"

        private const val EXTRA_STARTED_AS_FOREGROUND = "extra_started_as_foreground"

        private const val NOTIFICATION_ID = 1001
        private const val DISCONNECT_CONFIRM_DELAY_MS = 2000L

        // BluetoothProfile.INPUT_DEVICE (HID Host) — constante oculta na API pública.
        private const val PROFILE_INPUT_DEVICE = 4

        private const val PERMISSION_CONNECTED_DEVICE =
            "android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE"

        fun start(context: Context) = send(context)
        fun refresh(context: Context) = send(context)

        private fun send(context: Context) {
            if (!BluetoothUtils.hasConnectPermission(context)) return

            val appContext = context.applicationContext
            val intent = Intent(appContext, ControllerService::class.java)

            // Primeiro tenta serviço normal. Se conseguir, o próprio serviço tenta
            // se promover para foreground quando permitido.
            try {
                appContext.startService(intent)
                return
            } catch (e: Exception) {
                Log.w(TAG, "startService normal falhou; tentando como foreground connectedDevice", e)
            }

            // Em segundo plano, só tenta startForegroundService quando connectedDevice é utilizável.
            if (canUseConnectedDeviceForegroundService(appContext)) {
                try {
                    ContextCompat.startForegroundService(
                        appContext,
                        intent.putExtra(EXTRA_STARTED_AS_FOREGROUND, true)
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "Não foi possível iniciar o serviço", e)
                }
            } else {
                Log.w(TAG, "Serviço não iniciado em segundo plano: FGS connectedDevice indisponível")
            }
        }

        private fun canUseConnectedDeviceForegroundService(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < 34) return false

            return try {
                ContextCompat.checkSelfPermission(
                    context,
                    PERMISSION_CONNECTED_DEVICE
                ) == PackageManager.PERMISSION_GRANTED
            } catch (_: Throwable) {
                false
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())

    private var inputProxy: BluetoothProfile? = null
    private var proxyRequested = false
    private var receiverRegistered = false

    // Toda mudança é publicada em ControllerState (a UI usa para forçar a orientação).
    private var lastConnected = false
        set(value) {
            field = value
            ControllerState.setConnected(value)
        }

    private var pendingDisconnect: Runnable? = null

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val selectedMac = SettingsRepository.settings.value.controllerMac ?: return

            when (intent.action) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    val device = IntentCompat.getParcelableExtra(
                        intent,
                        BluetoothDevice.EXTRA_DEVICE,
                        BluetoothDevice::class.java
                    ) ?: return

                    if (device.address.equals(selectedMac, ignoreCase = true)) {
                        onConnected()
                    }
                }

                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    val device = IntentCompat.getParcelableExtra(
                        intent,
                        BluetoothDevice.EXTRA_DEVICE,
                        BluetoothDevice::class.java
                    ) ?: return

                    if (device.address.equals(selectedMac, ignoreCase = true)) {
                        onDisconnected()
                    }
                }

                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)

                    if (state == BluetoothAdapter.STATE_OFF || state == BluetoothAdapter.STATE_TURNING_OFF) {
                        if (lastConnected) {
                            cancelPendingDisconnect()
                            lastConnected = false
                            emit(ACTION_CONTROLLER_DISCONNECTED)
                        }
                    }
                }
            }
        }
    }

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (profile == PROFILE_INPUT_DEVICE) {
                inputProxy = proxy
                syncStateQuietly()
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == PROFILE_INPUT_DEVICE) {
                inputProxy = null
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val startedAsForeground =
            intent?.getBooleanExtra(EXTRA_STARTED_AS_FOREGROUND, false) == true

        val foreground = tryStartForeground()

        // Se foi iniciado como foreground e não conseguiu virar foreground,
        // encerra imediatamente para evitar ANR de startForegroundService.
        if (startedAsForeground && !foreground) {
            stopSelf()
            return START_NOT_STICKY
        }

        ensureReceiver()
        ensureProxy()
        syncStateQuietly()

        return START_STICKY
    }

    @android.annotation.SuppressLint("InlinedApi")
    private fun tryStartForeground(): Boolean {
        if (!canUseConnectedDeviceForegroundService(this)) return false

        return try {
            val notification = buildNotification()

            val type = if (Build.VERSION.SDK_INT >= 34) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            } else {
                0
            }

            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
            true
        } catch (e: Throwable) {
            Log.w(TAG, "startForeground connectedDevice falhou", e)
            false
        }
    }

    private fun buildNotification(): android.app.Notification {
        val settings = SettingsRepository.settings.value

        val text = if (settings.controllerName != null) {
            getString(R.string.notification_service_text_format, settings.controllerName)
        } else {
            getString(R.string.notification_service_text_no_controller)
        }

        val contentIntent = android.app.PendingIntent.getActivity(
            this,
            0,
            Intent().setComponent(ComponentName(packageName, GameTimeActions.MAIN_ACTIVITY)),
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, NotificationChannels.CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_gamepad)
            .setContentTitle(getString(R.string.notification_service_title))
            .setContentText(text)
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(contentIntent)
            .build()
    }

    private fun ensureReceiver() {
        if (receiverRegistered) return

        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }

        // Broadcasts protegidos do sistema/stack bluetooth → EXPORTED é seguro.
        ContextCompat.registerReceiver(
            this,
            bluetoothReceiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED
        )

        receiverRegistered = true
    }

    private fun ensureProxy() {
        if (proxyRequested) return

        proxyRequested = BluetoothUtils.adapter(this)
            ?.getProfileProxy(this, profileListener, PROFILE_INPUT_DEVICE) == true
    }

    /** Atualiza o estado sem emitir eventos (start/refresh/boot). */
    private fun syncStateQuietly() {
        val mac = SettingsRepository.settings.value.controllerMac

        if (mac == null) {
            lastConnected = false
            return
        }

        val proxy = inputProxy ?: return

        lastConnected = try {
            val device = BluetoothUtils.adapter(this)?.getRemoteDevice(mac)
            device != null && proxy.getConnectionState(device) == BluetoothProfile.STATE_CONNECTED
        } catch (e: Exception) {
            lastConnected
        }
    }

    private fun onConnected() {
        cancelPendingDisconnect()

        if (!lastConnected) {
            lastConnected = true
            emit(ACTION_CONTROLLER_CONNECTED)
        }
    }

    private fun onDisconnected() {
        if (!lastConnected) return

        cancelPendingDisconnect()

        val runnable = Runnable {
            pendingDisconnect = null

            if (isControllerStillConnected()) return@Runnable

            lastConnected = false
            emit(ACTION_CONTROLLER_DISCONNECTED)
        }

        pendingDisconnect = runnable
        handler.postDelayed(runnable, DISCONNECT_CONFIRM_DELAY_MS)
    }

    private fun isControllerStillConnected(): Boolean {
        val mac = SettingsRepository.settings.value.controllerMac ?: return false

        return try {
            val device = BluetoothUtils.adapter(this)?.getRemoteDevice(mac) ?: return false
            inputProxy?.getConnectionState(device) == BluetoothProfile.STATE_CONNECTED
        } catch (e: Exception) {
            false
        }
    }

    private fun cancelPendingDisconnect() {
        pendingDisconnect?.let { handler.removeCallbacks(it) }
        pendingDisconnect = null
    }

    private fun emit(action: String) {
        val settings = SettingsRepository.settings.value

        sendBroadcast(
            Intent(action)
                .setPackage(packageName)
                .putExtra(EXTRA_CONTROLLER_MAC, settings.controllerMac)
                .putExtra(EXTRA_CONTROLLER_NAME, settings.controllerName)
        )
    }

    override fun onDestroy() {
        cancelPendingDisconnect()
        ControllerState.setConnected(false)

        if (receiverRegistered) {
            try {
                unregisterReceiver(bluetoothReceiver)
            } catch (_: Exception) {
            }
        }

        if (proxyRequested) {
            try {
                BluetoothUtils.adapter(this)?.closeProfileProxy(PROFILE_INPUT_DEVICE, inputProxy)
            } catch (_: Exception) {
            }
        }

        super.onDestroy()
    }
}