package com.metrolist.desktop.auth

import com.metrolist.desktop.AppPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class WebView2AuthResult(
    val cookie: String,
    val visitorData: String,
    val dataSyncId: String = "",
    val authUser: String = "0",
)

object WindowsWebView2Auth {
    private val json = Json { ignoreUnknownKeys = true }

    fun findHelperExecutable() =
        AppPaths.bundledFile("milimusic-login.exe")

    fun isAvailable(): Boolean =
        AppPaths.isWindows && findHelperExecutable() != null

    suspend fun launchInteractiveLogin(switchChannel: Boolean = false): Result<WebView2AuthResult> =
        withContext(Dispatchers.IO) {
            var process: Process? = null
            try {
                val exe = findHelperExecutable()
                    ?: error("No se encontró milimusic-login.exe (WebView2)")
                val args = buildList {
                    add(exe.absolutePath)
                    if (switchChannel) add("--switch")
                }
                val proc = ProcessBuilder(args)
                    .redirectErrorStream(false)
                    .start()
                process = proc

                var stderr = ""
                val stderrThread = Thread({
                    stderr = runCatching { proc.errorStream.bufferedReader(Charsets.UTF_8).readText().trim() }.getOrDefault("")
                }, "miliMusic-wv2-stderr").apply {
                    isDaemon = true
                    start()
                }

                val stdout = proc.inputStream.bufferedReader(Charsets.UTF_8).readText().trim()
                val exitCode = proc.waitFor()
                runCatching { stderrThread.join(1_000L) }
                check(exitCode == 0) {
                    stderr.ifBlank { "Inicio de sesión cancelado (código $exitCode)" }
                }
                val jsonLine = stdout.lines().lastOrNull { it.trim().startsWith("{") }
                    ?: error("WebView2 no devolvió datos de sesión")
                Result.success(json.decodeFromString<WebView2AuthResult>(jsonLine))
            } catch (ce: kotlinx.coroutines.CancellationException) {
                runCatching { process?.destroyForcibly() }
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }
}
