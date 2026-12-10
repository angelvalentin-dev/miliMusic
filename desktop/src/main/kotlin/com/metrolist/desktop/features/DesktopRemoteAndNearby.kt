package com.metrolist.desktop.features

import com.google.zxing.BarcodeFormat
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import javax.jmdns.JmDNS
import javax.jmdns.ServiceEvent
import javax.jmdns.ServiceInfo
import javax.jmdns.ServiceListener

@Serializable
data class DesktopLinkedDevice(
    val id: String,
    val name: String,
    val host: String = "",
    val port: Int = 0,
    val pin: String = "",
    val service: String = "",
    val peerId: String = "",
    val secret: String = "",
    val lastOkMs: Long = 0L,
) {
    val hasLan: Boolean get() = host.isNotBlank() && port in 1..65535 && pin.isNotBlank()
    val hasRelay: Boolean get() = peerId.isNotBlank() && secret.isNotBlank()

    fun toPairingUri(): String =
        "milimusic://link?name=$name&host=$host&port=$port&pin=$pin&peer=$peerId"
}

// Generador real de matrices QR usando ZXing Core para vincular dispositivos y transferir perfiles.
object DesktopQrGenerator {
    fun generateMatrix(content: String, size: Int = 256): BitMatrix =
        QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size)
}

// Servidor HTTP local de control remoto protegido por PIN (compatible con la app Android).
class DesktopRemoteControlServer(
    val pin: String,
    private val onCommand: (String) -> Unit,
) {
    private var server: HttpServer? = null
    private var executor: ExecutorService? = null
    private var jmdns: JmDNS? = null

    val boundPort: Int
        get() = server?.address?.port ?: 0

    fun start(port: Int = 0, advertiseMdns: Boolean = false, serviceName: String = "miliMusic-Windows"): Int {
        stop()
        val http = HttpServer.create(InetSocketAddress("0.0.0.0", port), 0)
        http.createContext("/cmd") { exchange ->
            val query = exchange.requestURI.rawQuery.orEmpty()
            val params = parseQuery(query)
            val reqPin = params["pin"].orEmpty()
            val action = params["action"].orEmpty()
            if (reqPin != pin || action.isBlank()) {
                val msg = "Unauthorized".toByteArray()
                exchange.sendResponseHeaders(401, msg.size.toLong())
                exchange.responseBody.use { it.write(msg) }
                return@createContext
            }
            onCommand(action)
            val escapedAction = action.replace("\\", "\\\\").replace("\"", "\\\"")
            val ok = """{"ok":true,"action":"$escapedAction"}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, ok.size.toLong())
            exchange.responseBody.use { it.write(ok) }
        }
        http.createContext("/ping") { exchange ->
            val ok = """{"app":"miliMusic-Windows","status":"ok"}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, ok.size.toLong())
            exchange.responseBody.use { it.write(ok) }
        }
        val exec = Executors.newCachedThreadPool { r -> Thread(r, "miliMusic-remote-http").apply { isDaemon = true } }
        executor = exec
        http.executor = exec
        http.start()
        server = http

        if (advertiseMdns) {
            runCatching {
                val dns = JmDNS.create(InetAddress.getLocalHost())
                val info = ServiceInfo.create("_milimusic._tcp.local.", serviceName, http.address.port, "platform=windows")
                dns.registerService(info)
                jmdns = dns
            }
        }
        return http.address.port
    }

    fun stop() {
        runCatching {
            jmdns?.unregisterAllServices()
            jmdns?.close()
        }
        jmdns = null
        runCatching { server?.stop(0) }
        server = null
        runCatching { executor?.shutdownNow() }
        executor = null
    }

    private fun parseQuery(raw: String): Map<String, String> =
        raw.split('&')
            .filter { it.contains('=') }
            .associate {
                val idx = it.indexOf('=')
                val k = URLDecoder.decode(it.substring(0, idx), Charsets.UTF_8)
                val v = URLDecoder.decode(it.substring(idx + 1), Charsets.UTF_8)
                k to v
            }
}

// Descubrimiento mDNS en LAN para Sesión compartida cercana y dispositivos vinculados sin servidor externo.
class DesktopNearbyLanDiscovery {
    private var jmdns: JmDNS? = null
    private val _discovered = MutableStateFlow<List<DesktopLinkedDevice>>(emptyList())
    val discovered: StateFlow<List<DesktopLinkedDevice>> = _discovered.asStateFlow()

    fun startDiscovery() {
        stopDiscovery()
        runCatching {
            val dns = JmDNS.create(InetAddress.getLocalHost())
            dns.addServiceListener("_milimusic._tcp.local.", object : ServiceListener {
                override fun serviceAdded(event: ServiceEvent) {
                    dns.requestServiceInfo(event.type, event.name, 2000)
                }

                override fun serviceRemoved(event: ServiceEvent) {
                    _discovered.value = _discovered.value.filterNot { it.service == event.name }
                }

                override fun serviceResolved(event: ServiceEvent) {
                    val info = event.info ?: return
                    val host = info.hostAddresses.firstOrNull().orEmpty()
                    if (host.isBlank()) return
                    val dev = DesktopLinkedDevice(
                        id = "lan_${event.name}",
                        name = event.name,
                        host = host,
                        port = info.port,
                        service = event.name,
                        lastOkMs = System.currentTimeMillis(),
                    )
                    _discovered.value = _discovered.value.filterNot { it.service == event.name } + dev
                }
            })
            jmdns = dns
        }
    }

    fun stopDiscovery() {
        runCatching { jmdns?.close() }
        jmdns = null
    }
}

class DesktopLinkedDevicesStore(private val storageFile: File) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val _devices = MutableStateFlow<List<DesktopLinkedDevice>>(emptyList())
    val devices: StateFlow<List<DesktopLinkedDevice>> = _devices.asStateFlow()

    init {
        if (storageFile.exists()) {
            runCatching { _devices.value = json.decodeFromString<List<DesktopLinkedDevice>>(storageFile.readText()) }
        }
    }

    fun upsert(device: DesktopLinkedDevice) {
        _devices.value = _devices.value.filterNot { it.id == device.id } + device
        save()
    }

    fun remove(id: String) {
        _devices.value = _devices.value.filterNot { it.id == id }
        save()
    }

    private fun save() {
        runCatching {
            storageFile.parentFile?.mkdirs()
            storageFile.writeText(json.encodeToString(_devices.value))
        }
    }
}

// Mezcla juntos: intercala canciones de dos bibliotecas/listas eliminando duplicados.
object DesktopTogetherMix {
    fun <T> merge(listA: List<T>, listB: List<T>): List<T> {
        val seen = LinkedHashSet<T>()
        val out = mutableListOf<T>()
        val maxLen = maxOf(listA.size, listB.size)
        for (i in 0 until maxLen) {
            if (i < listA.size && seen.add(listA[i])) out += listA[i]
            if (i < listB.size && seen.add(listB[i])) out += listB[i]
        }
        return out
    }
}
