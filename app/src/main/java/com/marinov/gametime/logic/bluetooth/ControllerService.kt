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
 * Serviço em PRIMEIRO PLANO (foreground service) que monitora o controle Bluetooth escolhido.
 *
 * Para se manter vivo em segundo plano ele PRECISA:
 *  - da permissão normal FOREGROUND_SERVICE + a permissão do tipo FOREGROUND_SERVICE_CONNECTED_DEVICE;
 *  - chamar startForeground() com uma notificação persistente (setOngoing);
 *  - rodar como START_STICKY para ser recriado se o sistema o matar.
 *
 * Além dos broadcasts em tempo real, o último estado é persistido: se um evento de
 * conexão/desconexão acontecer enquanto o serviço estava morto, ao reiniciar ele reconcilia
 * o estado e dispara a ação pendente (em vez de ficar "silencioso" até o app ser reaberto).
 */
class ControllerService : Service() {

    companion object {
        private const val TAG = "GameTimeService"

        const val ACTION_CONTROLLER_CONNECTED = "com.marinov.gametime.action.CONTROLLER_CONNECTED"
        const val ACTION_CONTROLLER_DISCONNECTED = "com.marinov.gametime.action.CONTROLLER_DISCONNECTED"

        const val EXTRA_CONTROLLER_MAC = "extra_controller_mac"
        const val EXTRA_CONTROLLER_NAME = "extra_controller_name"

        private const val NOTIFICATION_ID = 1001
        private const val DISCONNECT_CONFIRM_DELAY_MS = 2000L

        // BluetoothProfile.INPUT_DEVICE (HID Host) — constante oculta na API pública.
        private const val PROFILE_INPUT_DEVICE = 4

        private const val STATE_PREFS = "gametime_controller_state"
        private const val KEY_LAST_CONNECTED = "last_connected"

        fun start(context: Context) = send(context)
        fun refresh(context: Context) = send(context)

        private fun send(context: Context) {
            if (!BluetoothUtils.hasConnectPermission(context)) return

            val appContext = context.applicationContext
            val intent = Intent(appContext, ControllerService::class.java)

            try {
                ContextCompat.startForegroundService(appContext, intent)
            } catch (e: Exception) {
                Log.w(TAG, "startForegroundService falhou; tentando startService", e)
                try {
                    appContext.startService(intent)
                } catch (e2: Exception) {
                    Log.w(TAG, "Não foi possível iniciar o serviço", e2)
                }
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())

    private var inputProxy: BluetoothProfile? = null
    private var proxyRequested = false
    private var receiverRegistered = false

    // Toda mudança é publicada em ControllerState (a UI usa para forçar a orientação)
    // e persistida, para reconciliar eventos perdidos após uma reinicialização do serviço.
    private var lastConnected = false
        set(value) {
            field = value
            ControllerState.setConnected(value)
            persistConnected(value)
        }

    private var pendingDisconnect: Runnable? = null

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val selectedMac = SettingsRepository.settings.value.controllerMac ?: return

            when (intent.action) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    val device = IntentCompat.getParcelableExtra(
                        intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java
                    ) ?: return

                    if (device.address.equals(selectedMac, ignoreCase = true)) onConnected()
                }

                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    val device = IntentCompat.getParcelableExtra(
                        intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java
                    ) ?: return

                    if (device.address.equals(selectedMac, ignoreCase = true)) onDisconnected()
                }

                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)

                    if (state == BluetoothAdapter.STATE_OFF || state == BluetoothAdapter.STATE_TURNING_OFF) {
                        if (lastConnected) {
                            cancelPendingDisconnect()
                            lastConnected = false
                            ControllerState.setSynchronized(true)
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
                syncState()
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == PROFILE_INPUT_DEVICE) {
                inputProxy = null
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        // Reutiliza o último estado como provisório: se estava conectado, a trava precisa ser
        // reaplicada mesmo que o proxy HID demore ou falhe ao responder. O syncState corrigirá
        // esse valor assim que o perfil Bluetooth confirmar o estado atual.
        ControllerState.setSynchronized(false)
        val previouslyConnected = statePrefs().getBoolean(KEY_LAST_CONNECTED, false)
        lastConnected = previouslyConnected
        ControllerState.setSynchronized(previouslyConnected)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Precisa virar foreground imediatamente (com notificação persistente),
        // senão o sistema congela/mata o processo em segundo plano.
        if (!startAsForeground()) {
            stopSelf()
            return START_NOT_STICKY
        }

        ensureReceiver()
        ensureProxy()
        syncState()

        return START_STICKY
    }

    private fun startAsForeground(): Boolean {
        // Garante o canal mesmo se o processo tiver sido recriado.
        NotificationChannels.create(this)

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

        val notification = NotificationCompat.Builder(this, NotificationChannels.CHANNEL_SERVICE)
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

        return try {
            val type = if (Build.VERSION.SDK_INT >= 29) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            } else {
                0
            }

            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
            true
        } catch (e: Exception) {
            Log.e(TAG, "startForeground falhou (verifique FOREGROUND_SERVICE + tipo connectedDevice)", e)
            false
        }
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

    /**
     * Reconcilia o estado real do controle com o último estado persistido.
     * Se houver diferença (evento perdido enquanto o serviço estava morto), dispara a ação.
     * Se for igual, apenas atualiza a UI silenciosamente (sem re-aplicar ações já feitas).
     */
    private fun syncState() {
        val mac = SettingsRepository.settings.value.controllerMac

        if (mac == null) {
            cancelPendingDisconnect()
            if (lastConnected) lastConnected = false
            ControllerState.setSynchronized(true)
            return
        }

        val proxy = inputProxy ?: return

        val connected = try {
            val device = BluetoothUtils.adapter(this)?.getRemoteDevice(mac)
            device != null && proxy.getConnectionState(device) == BluetoothProfile.STATE_CONNECTED
        } catch (e: Exception) {
            return
        }

        if (connected) onConnected() else onDisconnected()
        ControllerState.setSynchronized(true)
    }

    private fun onConnected() {
        cancelPendingDisconnect()
        // Um evento ACL real também confirma o estado, mesmo se o proxy HID ainda não respondeu.
        ControllerState.setSynchronized(true)

        if (!lastConnected) {
            lastConnected = true
            emit(ACTION_CONTROLLER_CONNECTED)
        }
    }

    private fun onDisconnected() {
        if (!lastConnected) {
            ControllerState.setSynchronized(true)
            return
        }

        cancelPendingDisconnect()

        val runnable = Runnable {
            pendingDisconnect = null

            if (isControllerStillConnected()) return@Runnable

            lastConnected = false
            ControllerState.setSynchronized(true)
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

    private fun statePrefs() = getSharedPreferences(STATE_PREFS, MODE_PRIVATE)

    private fun persistConnected(value: Boolean) {
        statePrefs().edit().putBoolean(KEY_LAST_CONNECTED, value).apply()
    }

    override fun onDestroy() {
        cancelPendingDisconnect()
        // Não publicar a desconexão como definitiva: o serviço pode estar apenas sendo recriado.
        ControllerState.setSynchronized(false)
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