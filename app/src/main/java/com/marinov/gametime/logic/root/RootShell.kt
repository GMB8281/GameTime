package com.marinov.gametime.logic.root

import android.os.Build
import android.util.Log
import java.io.ByteArrayOutputStream
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Acesso root via `su` (Magisk/KernelSU).
 *
 * Todas as chamadas devem rodar fora da main thread.
 */
object RootShell {

    private const val TAG = "GameTimeRoot"

    private const val OK_MARKER = "GT_OK:"
    private const val FAIL_MARKER = "GT_FAIL:"

    private const val DEFAULT_TIMEOUT_SECONDS = 30L
    private const val FORCE_STOP_TIMEOUT_SECONDS = 60L

    // A verificação pode abrir o diálogo do Magisk/KernelSU. Damos tempo para o usuário responder,
    // mas agora o timeout realmente limita o processo (inclusive enquanto ele aguarda o diálogo).
    private const val ROOT_CHECK_TIMEOUT_SECONDS = 45L

    data class Result(val exitCode: Int, val output: String) {
        val success: Boolean
            get() = exitCode == 0
    }

    /** Resultado detalhado do encerramento em lote (por pacote). */
    data class ForceStopResult(
        val requested: List<String>,
        val stopped: List<String>,
        val failed: List<String>
    ) {
        val success: Boolean
            get() = failed.isEmpty()
    }

    /**
     * Executa `id -u` como root. Isso pode disparar o prompt do gerenciador de root.
     * Deve ser usado apenas pelo fluxo explícito de verificação.
     */
    fun requestRootAccessNow(): Boolean {
        val result = exec(listOf("id -u"), ROOT_CHECK_TIMEOUT_SECONDS)
        return result.success && result.output.lineSequence().any { it.trim() == "0" }
    }

    /**
     * Sem forceCheck, apenas devolve o estado já conhecido/persistido.
     * Assim, nenhum prompt é disparado acidentalmente em segundo plano.
     */
    fun isRootAvailable(forceCheck: Boolean = false): Boolean {
        return if (forceCheck) {
            requestRootAccessNow()
        } else {
            RootAvailability.isAvailable
        }
    }

    /**
     * Executa uma sessão `su`, envia os comandos e coleta a saída em paralelo.
     *
     * A leitura da saída não pode acontecer antes do waitFor com timeout: readText() espera EOF e,
     * quando o `su` aguarda autorização, o EOF não chega. Isso anulava o timeout antigo e podia
     * deixar a disponibilidade de root presa indefinidamente.
     */
    fun exec(
        commands: List<String>,
        timeoutSeconds: Long = DEFAULT_TIMEOUT_SECONDS
    ): Result {
        var process: Process? = null
        val outputBuffer = ByteArrayOutputStream()

        return try {
            val runningProcess = ProcessBuilder("su")
                .redirectErrorStream(true)
                .start()
            process = runningProcess

            val outputReader = Thread({
                try {
                    runningProcess.inputStream.use { input ->
                        input.copyTo(outputBuffer)
                    }
                } catch (_: Exception) {
                    // O processo pode ser encerrado pelo timeout; nesse caso a saída parcial serve.
                }
            }, "GameTime-su-output").apply {
                isDaemon = true
                start()
            }

            runningProcess.outputStream.bufferedWriter(Charsets.UTF_8).use { writer ->
                commands.forEach { command ->
                    writer.write(command)
                    writer.newLine()
                }
                writer.write("exit")
                writer.newLine()
                writer.flush()
            }

            val exited = waitForProcess(runningProcess, timeoutSeconds.coerceAtLeast(1L))

            if (!exited) {
                Log.w(TAG, "Comando su excedeu o timeout de ${timeoutSeconds}s; encerrando processo")
                runningProcess.destroyForcibly()
                waitForProcess(runningProcess, 2L)
            }

            // Após o processo sair, o pipe fecha e a thread termina. O join é limitado para que
            // uma anomalia de I/O nunca transforme a coleta da saída em outro bloqueio infinito.
            outputReader.join(1500L)

            val output = outputBuffer.toString(Charsets.UTF_8.name())
            if (!exited) {
                Result(-1, output)
            } else {
                Result(runningProcess.exitValue(), output)
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            process?.destroyForcibly()
            Result(-1, outputBuffer.toString(Charsets.UTF_8.name()))
        } catch (e: Exception) {
            process?.destroyForcibly()
            Log.w(TAG, "Falha ao executar su", e)
            Result(-1, outputBuffer.toString(Charsets.UTF_8.name()).ifBlank { e.message ?: "" })
        }
    }

    /**
     * API 26+ oferece waitFor(timeout). Para Android 7.x (minSdk 24), usamos uma FutureTask
     * em thread daemon para manter exatamente o mesmo limite sem bloquear o chamador.
     */
    private fun waitForProcess(process: Process, timeoutSeconds: Long): Boolean {
        if (Build.VERSION.SDK_INT >= 26) {
            return process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
        }

        val waiter = FutureTask<Boolean> {
            process.waitFor()
            true
        }
        Thread(waiter, "GameTime-su-wait").apply {
            isDaemon = true
            start()
        }

        return try {
            waiter.get(timeoutSeconds, TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            false
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } catch (e: Exception) {
            false
        }
    }

    /** Wrapper simples (mantido por compatibilidade). */
    fun forceStopPackages(packages: Collection<String>): Boolean =
        forceStopAll(packages).success

    /**
     * Encerra TODOS os pacotes informados com `am force-stop`, um por um, na mesma sessão su.
     * Cada comando imprime um marcador próprio, então o resultado é verificado por pacote.
     */
    fun forceStopAll(packages: Collection<String>): ForceStopResult {
        val targets = packages.asSequence()
            .filter { isValidPackageName(it) }
            .distinct()
            .toList()

        if (targets.isEmpty()) {
            return ForceStopResult(emptyList(), emptyList(), emptyList())
        }

        if (!isRootAvailable()) {
            Log.w(TAG, "Root indisponível; não foi possível fechar ${targets.size} pacote(s)")
            return ForceStopResult(targets, emptyList(), targets)
        }

        val running = runningPackages()
        val ordered = if (running.isEmpty()) {
            targets
        } else {
            targets.sortedByDescending { it in running }
        }

        Log.i(TAG, "force-stop de ${ordered.size} pacote(s): ${ordered.joinToString()}")

        val commands = ordered.map { pkg ->
            "am force-stop $pkg && echo \"$OK_MARKER$pkg\" || echo \"$FAIL_MARKER$pkg\""
        }

        val result = exec(commands, timeoutSeconds = FORCE_STOP_TIMEOUT_SECONDS)

        val confirmed = result.output.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith(OK_MARKER) }
            .map { it.removePrefix(OK_MARKER) }
            .toHashSet()

        val stopped = ordered.filter { it in confirmed }
        val failed = ordered.filter { it !in confirmed }

        if (failed.isNotEmpty()) {
            Log.w(TAG, "Falha ao fechar: ${failed.joinToString()}")
        }

        return ForceStopResult(targets, stopped, failed)
    }

    /** Pacotes com processo vivo agora (best-effort). */
    private fun runningPackages(): Set<String> {
        if (!isRootAvailable()) return emptySet()

        val result = exec(listOf("ps -A -o NAME"))
        if (!result.success) return emptySet()

        return result.output.lineSequence()
            .map { it.trim().substringBefore(':') }
            .filter { it.isNotEmpty() && it.contains('.') && !it.contains(' ') && it != "NAME" }
            .toHashSet()
    }

    /** Pacotes vêm do PackageManager, mas nunca passam metacaracteres para o shell. */
    private fun isValidPackageName(name: String): Boolean =
        name.isNotEmpty() && name.all { it.isLetterOrDigit() || it == '.' || it == '_' }

    /** Inicia uma activity via root. */
    fun launchActivity(flattenedComponent: String): Boolean {
        if (!isRootAvailable()) return false
        return exec(listOf("am start -n $flattenedComponent")).success
    }

    /**
     * Inicia uma Intent qualquer via root.
     * [uri] vem de Intent.toUri(URI_INTENT_SCHEME); vai entre aspas simples (com escape).
     */
    fun startIntentUri(uri: String): Boolean {
        if (!isRootAvailable()) return false

        val quoted = "'" + uri.replace("'", "'\\''") + "'"
        return exec(listOf("am start $quoted")).success
    }
}
