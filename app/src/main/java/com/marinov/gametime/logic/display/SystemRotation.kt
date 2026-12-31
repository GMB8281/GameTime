package com.marinov.gametime.logic.display

import android.content.Context
import android.content.res.Configuration
import android.provider.Settings
import android.util.Log
import android.view.Surface
import android.view.WindowManager
import androidx.core.content.edit

/** Estado de rotação do sistema (rotação automática + rotação escolhida pelo usuário). */
data class RotationState(val autoRotate: Boolean, val userRotation: Int)

/**
 * Trava o DISPOSITIVO INTEIRO na horizontal (afeta todos os apps), como fazem os apps de
 * rotação: accelerometer_rotation = 0 + user_rotation = posição horizontal.
 *
 * O estado anterior é guardado em disco ANTES de qualquer escrita e devolvido ao
 * desconectar o controle — inclusive se o processo tiver sido reiniciado nesse meio tempo:
 *  - backup_auto: se a rotação automática estava ligada;
 *  - backup_rotation: o user_rotation gravado no sistema;
 *  - backup_effective: a rotação EFETIVA do display no momento da trava (mesmo com o
 *    sensor ligado, é a orientação que o usuário realmente via).
 *
 * Restauração:
 *  - auto estava DESLIGADO → volta exatamente para o user_rotation anterior;
 *  - auto estava LIGADO → escreve primeiro a rotação efetiva anterior em user_rotation
 *    (ponto de partida correto, nunca "cai" no vertical) e só então religa o sensor.
 *
 * O ALVO da trava também é persistido, para que reaplicações (unlock / watchdog) usem o
 * mesmo valor estável. Escrita exclusivamente via Settings.System (WRITE_SETTINGS).
 * Todas as chamadas de escrita devem rodar fora da main thread.
 */
object SystemRotation {

    private const val TAG = "GameTimeRotation"
    private const val PREFS = "gametime_rotation"
    private const val KEY_HAS_BACKUP = "has_backup"
    private const val KEY_BACKUP_AUTO = "backup_auto"
    private const val KEY_BACKUP_ROTATION = "backup_rotation"
    private const val KEY_BACKUP_EFFECTIVE = "backup_effective"
    private const val KEY_LOCK_ROTATION = "lock_rotation"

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
     * A gravação do backup é síncrona: não alteramos as configurações do Android antes de
     * garantir que o estado original foi persistido e poderá ser restaurado após uma morte
     * do processo. Idempotente: se já estiver no alvo, não reescreve (evita loop com o
     * ContentObserver).
     */
    @Synchronized
    fun forceLandscape(context: Context): Boolean {
        if (!canWrite(context)) {
            Log.w(TAG, "Trava horizontal não aplicada: permissão WRITE_SETTINGS não concedida")
            return false
        }
        val prefs = prefs(context)
        if (!prefs.getBoolean(KEY_HAS_BACKUP, false)) {
            val current = read(context)
            val effective = displayRotation(context)
            val lock = landscapeRotation(context)
            val backupSaved = prefs.edit()
                .putBoolean(KEY_HAS_BACKUP, true)
                .putBoolean(KEY_BACKUP_AUTO, current.autoRotate)
                .putInt(KEY_BACKUP_ROTATION, current.userRotation)
                .putInt(KEY_BACKUP_EFFECTIVE, effective)
                .putInt(KEY_LOCK_ROTATION, lock)
                .commit()
            if (!backupSaved) {
                Log.e(TAG, "Não foi possível persistir o backup da rotação; trava cancelada")
                return false
            }
        }
        // Reaplicações usam o alvo persistido (estável). Versões antigas sem o alvo: calcula e guarda.
        val lock = if (prefs.contains(KEY_LOCK_ROTATION)) {
            prefs.getInt(KEY_LOCK_ROTATION, landscapeRotation(context))
        } else {
            landscapeRotation(context).also {
                prefs.edit { putInt(KEY_LOCK_ROTATION, it) }
            }
        }
        val current = read(context)
        if (!current.autoRotate && current.userRotation == lock) return true
        val ok = write(context, RotationState(autoRotate = false, userRotation = lock))
        if (ok) Log.i(TAG, "Sistema travado na horizontal (user_rotation=$lock)")
        else Log.w(TAG, "Não foi possível travar a rotação do sistema; o backup foi preservado para nova tentativa")
        return ok
    }

    /**
     * Devolve a orientação que estava antes da trava (se houver).
     * Nunca força o vertical: restaura o user_rotation anterior (auto desligado) ou a
     * rotação efetiva anterior como ponto de partida antes de religar o sensor.
     */
    @Synchronized
    fun restoreIfNeeded(context: Context): Boolean {
        val prefs = prefs(context)
        if (!prefs.getBoolean(KEY_HAS_BACKUP, false)) return true
        val backupAuto = prefs.getBoolean(KEY_BACKUP_AUTO, true)
        val backupRotation = prefs.getInt(KEY_BACKUP_ROTATION, Surface.ROTATION_0)
        val backupEffective = prefs.getInt(KEY_BACKUP_EFFECTIVE, backupRotation)
        val ok = if (backupAuto) {
            restoreAuto(context, backupEffective)
        } else {
            write(context, RotationState(autoRotate = false, userRotation = backupRotation))
        }
        if (ok) {
            val backupCleared = prefs.edit()
                .remove(KEY_HAS_BACKUP)
                .remove(KEY_BACKUP_AUTO)
                .remove(KEY_BACKUP_ROTATION)
                .remove(KEY_BACKUP_EFFECTIVE)
                .remove(KEY_LOCK_ROTATION)
                .commit()
            if (backupCleared) {
                Log.i(
                    TAG,
                    "Rotação do sistema restaurada (auto=$backupAuto, " +
                            "rotation=${if (backupAuto) backupEffective else backupRotation})"
                )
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
        if (!canWrite(context)) return false
        val auto = if (state.autoRotate) 1 else 0
        val rotation = state.userRotation.coerceIn(0, 3)
        val resolver = context.contentResolver
        return try {
            // A ordem importa: sem desligar o sensor, user_rotation é ignorado.
            Settings.System.putInt(resolver, Settings.System.ACCELEROMETER_ROTATION, auto)
            Settings.System.putInt(resolver, Settings.System.USER_ROTATION, rotation)
            Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION) == auto &&
                    Settings.System.getInt(resolver, Settings.System.USER_ROTATION) == rotation
        } catch (e: Exception) {
            Log.w(TAG, "Escrita da rotação via Settings.System falhou", e)
            false
        }
    }

    /**
     * Restaura o modo automático partindo da orientação efetiva anterior:
     * escreve user_rotation PRIMEIRO (com o sensor ainda desligado ela vale) e só
     * depois religa o accelerometer_rotation — a reavaliação do sensor acontece a
     * partir da orientação correta, sem flash no vertical.
     * Com o sensor ligado o sistema pode reajustar user_rotation em seguida, então
     * a confirmação verifica apenas o modo automático.
     */
    private fun restoreAuto(context: Context, effectiveRotation: Int): Boolean {
        if (!canWrite(context)) return false
        val resolver = context.contentResolver
        return try {
            Settings.System.putInt(
                resolver, Settings.System.USER_ROTATION, effectiveRotation.coerceIn(0, 3)
            )
            Settings.System.putInt(resolver, Settings.System.ACCELEROMETER_ROTATION, 1)
            Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION) == 1
        } catch (e: Exception) {
            Log.w(TAG, "Restauração da rotação automática falhou", e)
            false
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}