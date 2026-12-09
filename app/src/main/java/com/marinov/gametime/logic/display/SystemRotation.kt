package com.marinov.gametime.logic.display

import android.content.Context
import android.content.res.Configuration
import android.provider.Settings
import android.util.Log
import android.view.Surface
import android.view.WindowManager
import com.marinov.gametime.logic.root.RootShell

/** Estado de rotação do sistema (rotação automática + rotação escolhida pelo usuário). */
data class RotationState(val autoRotate: Boolean, val userRotation: Int)

/**
 * Trava o DISPOSITIVO INTEIRO na horizontal (afeta todos os apps), como fazem os apps de
 * rotação: accelerometer_rotation = 0 + user_rotation = posição horizontal.
 * O estado anterior é guardado em disco e devolvido ao desconectar o controle — inclusive
 * se o processo tiver sido reiniciado nesse meio tempo.
 *
 * Escrita: WRITE_SETTINGS concedido → Settings.System; senão → root (`settings put system`).
 * Todas as chamadas de escrita devem rodar fora da main thread.
 */
object SystemRotation {

    private const val TAG = "GameTimeRotation"

    private const val PREFS = "gametime_rotation"
    private const val KEY_HAS_BACKUP = "has_backup"
    private const val KEY_BACKUP_AUTO = "backup_auto"
    private const val KEY_BACKUP_ROTATION = "backup_rotation"

    private const val CMD_ACCELEROMETER = "accelerometer_rotation"
    private const val CMD_USER_ROTATION = "user_rotation"
    private const val ROOT_WRITE_TIMEOUT_SECONDS = 10L

    fun canWrite(context: Context): Boolean = try {
        Settings.System.canWrite(context)
    } catch (_: Exception) {
        false
    }

    /** Há uma trava nossa ativa aguardando restauração? */
    fun hasBackup(context: Context): Boolean =
        prefs(context).getBoolean(KEY_HAS_BACKUP, false)

    fun read(context: Context): RotationState {
        val resolver = context.contentResolver
        val auto = try {
            Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION) == 1
        } catch (_: Exception) {
            true
        }
        val rotation = try {
            Settings.System.getInt(resolver, Settings.System.USER_ROTATION)
        } catch (_: Exception) {
            Surface.ROTATION_0
        }
        return RotationState(autoRotate = auto, userRotation = rotation.coerceIn(0, 3))
    }

    /**
     * Guarda o estado atual (só na 1ª vez) e trava na horizontal.
     * A gravação do backup é síncrona: não alteramos as configurações do Android antes de garantir
     * que o estado original foi persistido e poderá ser restaurado após uma morte do processo.
     */
    @Synchronized
    fun forceLandscape(context: Context): Boolean {
        val prefs = prefs(context)
        if (!prefs.getBoolean(KEY_HAS_BACKUP, false)) {
            val current = read(context)
            val backupSaved = prefs.edit()
                .putBoolean(KEY_HAS_BACKUP, true)
                .putBoolean(KEY_BACKUP_AUTO, current.autoRotate)
                .putInt(KEY_BACKUP_ROTATION, current.userRotation)
                .commit()

            if (!backupSaved) {
                Log.e(TAG, "Não foi possível persistir o backup da rotação; trava cancelada")
                return false
            }
        }

        val target = RotationState(autoRotate = false, userRotation = landscapeRotation(context))
        val ok = write(context, target)
        if (ok) Log.i(TAG, "Sistema travado na horizontal (user_rotation=${target.userRotation})")
        else Log.w(TAG, "Não foi possível travar a rotação do sistema; o backup foi preservado para nova tentativa")
        return ok
    }

    /** Devolve a rotação que estava antes da trava (se houver). */
    @Synchronized
    fun restoreIfNeeded(context: Context): Boolean {
        val prefs = prefs(context)
        if (!prefs.getBoolean(KEY_HAS_BACKUP, false)) return true

        val backup = RotationState(
            autoRotate = prefs.getBoolean(KEY_BACKUP_AUTO, true),
            userRotation = prefs.getInt(KEY_BACKUP_ROTATION, Surface.ROTATION_0)
        )
        val ok = write(context, backup)
        if (ok) {
            val backupCleared = prefs.edit()
                .remove(KEY_HAS_BACKUP)
                .remove(KEY_BACKUP_AUTO)
                .remove(KEY_BACKUP_ROTATION)
                .commit()

            if (backupCleared) {
                Log.i(TAG, "Rotação do sistema restaurada (auto=${backup.autoRotate})")
            } else {
                Log.w(TAG, "Rotação restaurada, mas não foi possível limpar o backup persistido")
                return false
            }
        } else {
            Log.w(TAG, "Não foi possível restaurar a rotação do sistema; o backup foi mantido")
        }
        return ok
    }

    /**
     * Valor de user_rotation que corresponde à horizontal neste aparelho.
     * Usa a orientação da configuração atual, que é relativa à orientação natural do dispositivo.
     * Se a configuração estiver indefinida, usa as dimensões atuais como fallback.
     */
    private fun landscapeRotation(context: Context): Int {
        val rotation = displayRotation(context)
        val isLandscape = when (context.resources.configuration.orientation) {
            Configuration.ORIENTATION_LANDSCAPE -> true
            Configuration.ORIENTATION_PORTRAIT -> false
            else -> {
                val metrics = context.resources.displayMetrics
                metrics.widthPixels > metrics.heightPixels
            }
        }

        return if (isLandscape) rotation else (rotation + 1) % 4
    }

    @Suppress("DEPRECATION")
    private fun displayRotation(context: Context): Int = try {
        context.getSystemService(WindowManager::class.java)
            ?.defaultDisplay?.rotation ?: Surface.ROTATION_0
    } catch (_: Exception) {
        Surface.ROTATION_0
    }

    private fun write(context: Context, state: RotationState): Boolean {
        val auto = if (state.autoRotate) 1 else 0
        val rotation = state.userRotation.coerceIn(0, 3)
        val resolver = context.contentResolver

        if (canWrite(context)) {
            try {
                // A ordem importa: sem desligar o sensor, user_rotation é ignorado.
                Settings.System.putInt(resolver, Settings.System.ACCELEROMETER_ROTATION, auto)
                Settings.System.putInt(resolver, Settings.System.USER_ROTATION, rotation)

                val applied =
                    Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION) == auto &&
                            Settings.System.getInt(resolver, Settings.System.USER_ROTATION) == rotation
                if (applied) return true
            } catch (e: Exception) {
                Log.w(TAG, "Escrita direta da rotação falhou", e)
            }
        }

        // Não depende apenas do exit code do último comando: os dois writes e as leituras de
        // confirmação precisam funcionar. Assim não reportamos sucesso parcial como trava aplicada.
        if (RootShell.isRootAvailable()) {
            val command = "settings put system $CMD_ACCELEROMETER $auto" +
                    " && settings put system $CMD_USER_ROTATION $rotation" +
                    " && [ \"\$(settings get system $CMD_ACCELEROMETER)\" = \"$auto\" ]" +
                    " && [ \"\$(settings get system $CMD_USER_ROTATION)\" = \"$rotation\" ]"

            val result = RootShell.exec(
                commands = listOf(command),
                timeoutSeconds = ROOT_WRITE_TIMEOUT_SECONDS
            )
            if (!result.success) {
                Log.w(TAG, "Escrita da rotação via root falhou: ${result.output.trim()}")
            }
            return result.success
        }

        return false
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
