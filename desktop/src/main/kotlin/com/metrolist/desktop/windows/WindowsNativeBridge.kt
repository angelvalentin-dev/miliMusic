package com.metrolist.desktop.windows

import com.metrolist.desktop.AppPaths
import com.metrolist.desktop.audio.DesktopOutputDevice
import com.metrolist.desktop.audio.DesktopOutputDeviceType
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.win32.StdCallLibrary
import java.util.concurrent.Executors
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine

// Interfaz JNA del puente nativo Windows (WASAPI, Windows Hello, SAPI5, ventana activa y Wi-Fi).
interface WindowsNativeLibrary : StdCallLibrary {
    interface DeviceChangeCallback : StdCallLibrary.StdCallCallback {
        fun invoke()
    }

    fun winbridge_init_audio_watcher(cb: DeviceChangeCallback): Int
    fun winbridge_list_audio_devices(buffer: CharArray, bufferChars: Int): Int
    fun winbridge_hello_available(): Int
    fun winbridge_hello_verify(hwnd: Pointer?, message: WString): Int
    fun winbridge_tts_speak(text: WString, rate: Int, volume: Int): Int
    fun winbridge_tts_stop()
    fun winbridge_foreground_process(buffer: CharArray, bufferChars: Int): Int
    fun winbridge_current_wifi_ssid(buffer: CharArray, bufferChars: Int): Int
    fun winbridge_shutdown()
}

// Puente seguro hacia APIs nativas de Windows con respaldo automático en JVM multiplataforma.
class WindowsNativeBridge {
    @Volatile
    private var lib: WindowsNativeLibrary? = null

    @Volatile
    private var deviceListener: (() -> Unit)? = null

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "miliMusic-winbridge").apply { isDaemon = true }
    }

    private val nativeCallback = object : WindowsNativeLibrary.DeviceChangeCallback {
        override fun invoke() {
            runCatching { deviceListener?.invoke() }
        }
    }

    init {
        if (AppPaths.isWindows) {
            runCatching {
                val dll = AppPaths.bundledFile("milimusic_windows.dll")
                if (dll != null && dll.exists()) {
                    lib = Native.load(dll.absolutePath, WindowsNativeLibrary::class.java)
                }
            }
        }
    }

    fun startAudioDeviceWatcher(onChange: () -> Unit) {
        deviceListener = onChange
        val nativeLib = lib ?: return
        runCatching {
            worker.execute {
                runCatching { nativeLib.winbridge_init_audio_watcher(nativeCallback) }
            }
        }
    }

    // Enumera salidas de audio vía WASAPI (o Java Sound como respaldo si no está la DLL).
    fun listAudioOutputDevices(): List<DesktopOutputDevice> {
        val nativeLib = lib
        if (nativeLib != null) {
            val buf = CharArray(8192)
            val len = runCatching { nativeLib.winbridge_list_audio_devices(buf, buf.size) }.getOrDefault(0)
            if (len > 0) {
                val raw = String(buf, 0, len)
                return raw.lineSequence()
                    .filter { it.isNotBlank() }
                    .mapNotNull { line ->
                        val parts = line.split('\t')
                        if (parts.size < 4) return@mapNotNull null
                        val id = parts[0].trim()
                        val name = parts[1].trim()
                        val type = runCatching { DesktopOutputDeviceType.valueOf(parts[2].trim()) }
                            .getOrDefault(DesktopOutputDeviceType.OTHER)
                        val isDefault = parts[3].trim() == "1"
                        val key = buildDeviceKey(type, name, id)
                        DesktopOutputDevice(key = key, name = name, type = type, isDefault = isDefault, endpointId = id)
                    }.toList()
            }
        }
        return listJavaSoundFallbackDevices()
    }

    private fun listJavaSoundFallbackDevices(): List<DesktopOutputDevice> = runCatching {
        val mixers = AudioSystem.getMixerInfo()
        val outputs = mutableListOf<DesktopOutputDevice>()
        for ((idx, info) in mixers.withIndex()) {
            val mixer = AudioSystem.getMixer(info)
            val supportsOut = mixer.sourceLineInfo.any { it.lineClass == SourceDataLine::class.java }
            if (!supportsOut) continue
            val name = info.name.trim().ifBlank { "Salida ${idx + 1}" }
            val lower = name.lowercase()
            val type = when {
                lower.contains("bluetooth") || lower.contains("airpods") || lower.contains("buds") || lower.contains("wh-") ->
                    DesktopOutputDeviceType.BLUETOOTH
                lower.contains("usb") || lower.contains("dac") || lower.contains("headphone") || lower.contains("headset") ->
                    DesktopOutputDeviceType.WIRED_OR_USB
                else -> DesktopOutputDeviceType.SPEAKER
            }
            outputs += DesktopOutputDevice(
                key = buildDeviceKey(type, name, info.name),
                name = name,
                type = type,
                isDefault = outputs.isEmpty(),
                endpointId = info.name,
            )
        }
        outputs
    }.getOrDefault(emptyList())

    fun isWindowsHelloAvailable(): Boolean {
        if (!AppPaths.isWindows) return false
        return runCatching { lib?.winbridge_hello_available() == 1 }.getOrDefault(false)
    }

    fun verifyWindowsHello(message: String = "Confirmar identidad en miliMusic", hwnd: Pointer? = null): Boolean {
        if (!AppPaths.isWindows) return false
        return runCatching { lib?.winbridge_hello_verify(hwnd, WString(message)) == 1 }.getOrDefault(false)
    }

    // Habla texto usando SAPI5 nativo o PowerShell System.Speech como respaldo en Windows.
    fun speakTts(text: String, rate: Float = 1.0f, volumePercent: Int = 100): Boolean {
        if (text.isBlank()) return false
        val sapiRate = ((rate - 1.0f) * 10f).toInt().coerceIn(-10, 10)
        val nativeLib = lib
        if (nativeLib != null) {
            return runCatching { nativeLib.winbridge_tts_speak(WString(text), sapiRate, volumePercent.coerceIn(0, 100)) == 1 }
                .getOrDefault(false)
        }
        if (AppPaths.isWindows) {
            return runCatching {
                val safeText = text.replace("'", "''")
                val cmd = "Add-Type -AssemblyName System.Speech; \$s = New-Object System.Speech.Synthesis.SpeechSynthesizer; " +
                    "\$s.Rate = $sapiRate; \$s.Volume = ${volumePercent.coerceIn(0, 100)}; \$s.Speak('$safeText')"
                ProcessBuilder("powershell.exe", "-NoProfile", "-WindowStyle", "Hidden", "-Command", cmd).start()
                true
            }.getOrDefault(false)
        }
        return false
    }

    fun stopTts() {
        runCatching { lib?.winbridge_tts_stop() }
    }

    fun foregroundProcessName(): String {
        val nativeLib = lib ?: return ""
        val buf = CharArray(512)
        val len = runCatching { nativeLib.winbridge_foreground_process(buf, buf.size) }.getOrDefault(0)
        return if (len > 0) String(buf, 0, len) else ""
    }

    fun currentWifiSsid(): String {
        val nativeLib = lib ?: return ""
        val buf = CharArray(256)
        val len = runCatching { nativeLib.winbridge_current_wifi_ssid(buf, buf.size) }.getOrDefault(0)
        return if (len > 0) String(buf, 0, len) else ""
    }

    fun shutdown() {
        runCatching { lib?.winbridge_shutdown() }
        worker.shutdownNow()
    }

    companion object {
        fun buildDeviceKey(type: DesktopOutputDeviceType, name: String, fallbackId: String): String {
            val prefix = when (type) {
                DesktopOutputDeviceType.BLUETOOTH -> "bt"
                DesktopOutputDeviceType.WIRED_OR_USB -> "wired"
                DesktopOutputDeviceType.SPEAKER -> "speaker"
                DesktopOutputDeviceType.OTHER -> "other"
            }
            val clean = name.trim().ifBlank { fallbackId.trim() }
            return "$prefix:$clean"
        }
    }
}
