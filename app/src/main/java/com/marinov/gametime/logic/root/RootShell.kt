package com.marinov.gametime.logic.root

import android.os.Build
import android.util.Log
import java.util.concurrent.TimeUnit

/** Acesso root via `su` (Magisk/KernelSU). Todas as chamadas devem rodar fora da main thread. */
object RootShell {

    private const val TAG = "GameTimeRoot"

    data class Result(val exitCode: Int, val output: String) {
        val success: Boolean get() = exitCode == 0
    }

    @Volatile private var cachedAvailable = false

    /** Executa `id` para verificar root (na 1ª vez dispara o prompt do gerenciador). */
    fun isRootAvailable(forceCheck: Boolean = false): Boolean {
        if (cachedAvailable && !forceCheck) return true
        val result = exec(listOf("id"))
        val available = result.success && result.output.contains("uid=0")
        if (available) cachedAvailable = true
        return available
    }

    fun exec(commands: List<String>): Result {
        return try {
            val process = ProcessBuilder("su").redirectErrorStream(true).start()
            process.outputStream.bufferedWriter().use { writer ->
                commands.forEach { writer.write(it); writer.newLine() }
                writer.write("exit"); writer.newLine()
                writer.flush()
            }
            val output = process.inputStream.bufferedReader().readText()
            val exited = if (Build.VERSION.SDK_INT >= 26) {
                process.waitFor(30, TimeUnit.SECONDS)
            } else {
                process.waitFor(); true
            }
            if (!exited) {
                process.destroyForcibly()
                Result(-1, output)
            } else {
                Result(process.exitValue(), output)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Falha ao executar su", e)
            Result(-1, e.message ?: "")
        }
    }

    /** Encerra apps com root (am force-stop). Pacotes vêm do PackageManager, sem risco de injeção. */
    fun forceStopPackages(packages: Collection<String>): Boolean {
        if (packages.isEmpty()) return true
        return exec(packages.map { "am force-stop $it" }).success
    }

    /** Inicia uma activity via root — contorna a restrição de abrir activity em background. */
    fun launchActivity(flattenedComponent: String): Boolean =
        exec(listOf("am start -n $flattenedComponent")).success

    /**
     * Inicia uma Intent qualquer via root. [uri] vem de Intent.toUri(URI_INTENT_SCHEME);
     * vai entre aspas simples (com escape) para não permitir injeção de comandos.
     */
    fun startIntentUri(uri: String): Boolean {
        val quoted = "'" + uri.replace("'", "'\\''") + "'"
        return exec(listOf("am start $quoted")).success
    }
}