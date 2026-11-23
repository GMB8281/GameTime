package com.marinov.gametime.logic.power

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log

/**
 * Um "modo de energia" = um perfil do SmartPack Kernel Manager escolhido no seletor de perfis.
 *
 * [message] é o payload bruto devolvido pelo SmartPack (nome + comandos separados por DIVIDER);
 * [versionCode] é a versão do app que gerou o payload. Os dois são obrigatórios: o receiver
 * Tasker do SmartPack só aceita bundles com exatamente essas 2 chaves.
 */
data class PowerMode(
    val blurb: String,
    val message: String,
    val versionCode: Int
) {
    /** Nome amigável para exibir na UI (o "blurb" do plugin; senão, o 1º campo da mensagem). */
    val displayName: String
        get() = blurb.ifBlank { message.substringBefore(SmartPack.DIVIDER).ifBlank { message } }

    fun toBundle(): Bundle = Bundle().apply {
        putString(SmartPack.EXTRA_STRING_MESSAGE, message)
        putInt(SmartPack.EXTRA_INT_VERSION_CODE, versionCode)
    }
}

/**
 * Integração com o SmartPack Kernel Manager exatamente como o Tasker faz (protocolo Locale):
 *
 *  1) EDIT_SETTING  → abre "Selecionar perfil" no SmartPack (startActivityForResult);
 *  2) o resultado traz EXTRA_BUNDLE (mensagem + versão) e EXTRA_BLURB (nome do perfil);
 *  3) FIRE_SETTING  → broadcast explícito para o receiver Tasker do SmartPack, que executa
 *     os comandos do perfil com root (o root é concedido ao SmartPack, não ao GameTime).
 *
 * Componentes confirmados no AndroidManifest do SmartPack (ambos exported=true):
 *  - com.smartpack.kernelmanager.activities.tools.profile.ProfileTaskerActivity
 *  - com.smartpack.kernelmanager.services.profile.Tasker
 */
object SmartPack {

    private const val TAG = "GameTimePower"

    const val PACKAGE = "com.smartpack.kernelmanager"

    private const val EDIT_ACTIVITY =
        "com.smartpack.kernelmanager.activities.tools.profile.ProfileTaskerActivity"
    private const val FIRE_RECEIVER =
        "com.smartpack.kernelmanager.services.profile.Tasker"

    const val ACTION_EDIT_SETTING = "com.twofortyfouram.locale.intent.action.EDIT_SETTING"
    const val ACTION_FIRE_SETTING = "com.twofortyfouram.locale.intent.action.FIRE_SETTING"

    const val EXTRA_BUNDLE = "com.twofortyfouram.locale.intent.extra.BUNDLE"
    const val EXTRA_BLURB = "com.twofortyfouram.locale.intent.extra.BLURB"

    const val EXTRA_STRING_MESSAGE = "com.grarak.kerneladiutor.tasker.extra.STRING_MESSAGE"
    const val EXTRA_INT_VERSION_CODE = "com.grarak.kerneladiutor.tasker.extra.INT_VERSION_CODE"

    const val DIVIDER = "wkefnewnfewp"

    // ---------------------------------------------------------------------------------------
    // Disponibilidade
    // ---------------------------------------------------------------------------------------

    fun isInstalled(context: Context): Boolean = try {
        context.packageManager.getApplicationInfo(PACKAGE, 0).enabled
    } catch (_: Exception) {
        false
    }

    /** true só se o SmartPack estiver instalado E expuser o seletor de perfis. */
    fun isAvailable(context: Context): Boolean =
        isInstalled(context) && editComponent(context) != null

    // ---------------------------------------------------------------------------------------
    // Escolher perfil (usado pela tela de Configurações)
    // ---------------------------------------------------------------------------------------

    /** Intent explícita para o seletor de perfis; [current] realimenta a edição, se houver. */
    fun buildEditIntent(context: Context, current: PowerMode?): Intent? {
        val component = editComponent(context) ?: return null
        val intent = Intent(ACTION_EDIT_SETTING).setComponent(component)
        if (current != null) {
            intent.putExtra(EXTRA_BUNDLE, current.toBundle())
            intent.putExtra(EXTRA_BLURB, current.blurb)
        }
        return intent
    }

    /** Converte o RESULT_OK do SmartPack em um [PowerMode]; null se o resultado for inválido. */
    fun parseResult(data: Intent): PowerMode? = try {
        val bundle = data.getBundleExtra(EXTRA_BUNDLE)
        val message = bundle?.getString(EXTRA_STRING_MESSAGE)
        if (bundle == null || message.isNullOrBlank()) {
            null
        } else {
            val version = if (bundle.containsKey(EXTRA_INT_VERSION_CODE)) {
                bundle.getInt(EXTRA_INT_VERSION_CODE, 1)
            } else 1
            val blurb = data.getStringExtra(EXTRA_BLURB)?.takeIf { it.isNotBlank() }
                ?: message.substringBefore(DIVIDER)
            PowerMode(blurb = blurb, message = message, versionCode = version)
        }
    } catch (e: Exception) {
        Log.w(TAG, "Resultado do SmartPack inválido", e)
        null
    }

    // ---------------------------------------------------------------------------------------
    // Aplicar perfil (usado pelos eventos do controle)
    // ---------------------------------------------------------------------------------------

    /** Envia o FIRE_SETTING. [mode] null = nada configurado → nada a fazer (retorna true). */
    fun applyMode(context: Context, mode: PowerMode?): Boolean {
        if (mode == null) return true
        if (!isInstalled(context)) {
            Log.w(TAG, "SmartPack não está instalado; modo ignorado")
            return false
        }
        val component = fireComponent(context) ?: return false
        val intent = Intent(ACTION_FIRE_SETTING)
            .setComponent(component)
            .setPackage(PACKAGE)
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            .putExtra(EXTRA_BUNDLE, mode.toBundle())
        return try {
            context.sendBroadcast(intent)
            Log.i(TAG, "Aplicando modo \"${mode.displayName}\"")
            true
        } catch (e: Exception) {
            Log.w(TAG, "Falha ao enviar FIRE_SETTING", e)
            false
        }
    }

    // ---------------------------------------------------------------------------------------
    // Internals
    // ---------------------------------------------------------------------------------------

    private fun editComponent(context: Context): ComponentName? {
        val pm = context.packageManager
        val resolved = try {
            pm.queryIntentActivities(Intent(ACTION_EDIT_SETTING).setPackage(PACKAGE), 0)
        } catch (_: Exception) {
            emptyList()
        }
        resolved.firstOrNull()?.activityInfo?.let { return ComponentName(it.packageName, it.name) }
        // Fallback: versões do SmartPack que declaram a activity sem o filtro padrão.
        return if (isInstalled(context)) ComponentName(PACKAGE, EDIT_ACTIVITY) else null
    }

    private fun fireComponent(context: Context): ComponentName? {
        val pm = context.packageManager
        val resolved = try {
            pm.queryBroadcastReceivers(Intent(ACTION_FIRE_SETTING).setPackage(PACKAGE), 0)
        } catch (_: Exception) {
            emptyList()
        }
        resolved.firstOrNull()?.activityInfo?.let { return ComponentName(it.packageName, it.name) }
        return ComponentName(PACKAGE, FIRE_RECEIVER)
    }
}