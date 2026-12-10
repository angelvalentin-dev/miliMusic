package com.metrolist.desktop

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.win32.StdCallLibrary
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.StandardOpenOption
import java.util.concurrent.atomic.AtomicBoolean

private interface Kernel32Mutex : StdCallLibrary {
    fun CreateMutexW(lpMutexAttributes: Pointer?, bInitialOwner: Boolean, lpName: WString): Pointer?
    fun GetLastError(): Int
    fun CloseHandle(hObject: Pointer?): Boolean

    companion object {
        const val ERROR_ALREADY_EXISTS = 183
        val INSTANCE: Kernel32Mutex? by lazy {
            if (!AppPaths.isWindows) null
            else runCatching { Native.load("kernel32", Kernel32Mutex::class.java) }.getOrNull()
        }
    }
}

/**
 * Garantiza una sola instancia activa (portable o instalada) usando Mutex de Windows + FileLock
 * y notifica a la instancia principal por loopback para traer su ventana al frente.
 */
class SingleInstanceGuard private constructor(
    private val channel: FileChannel,
    private val lock: FileLock,
    private val serverSocket: ServerSocket?,
    private val portFile: File,
    private val winMutexHandle: Pointer?,
    onActivate: () -> Unit,
    callbackRegisteredInitially: Boolean,
) : AutoCloseable {
    private val closed = AtomicBoolean(false)
    private val hasCallback = AtomicBoolean(callbackRegisteredInitially)
    private val pendingActivation = AtomicBoolean(false)

    @Volatile
    private var onActivateCallback: () -> Unit = onActivate

    init {
        if (serverSocket != null) {
            Thread({
                while (!closed.get() && !serverSocket.isClosed) {
                    try {
                        serverSocket.accept().use { client ->
                            client.soTimeout = 1000
                            val msg = client.getInputStream().bufferedReader().readLine()
                            if (msg == CMD_SHOW) {
                                if (hasCallback.get()) {
                                    runCatching { onActivateCallback() }
                                } else {
                                    pendingActivation.set(true)
                                }
                            }
                        }
                    } catch (_: Throwable) {
                        if (closed.get() || serverSocket.isClosed) break
                    }
                }
            }, "miliMusic-instance-listener").apply {
                isDaemon = true
                start()
            }
        }
    }

    fun setOnActivate(callback: () -> Unit) {
        onActivateCallback = callback
        hasCallback.set(true)
        if (pendingActivation.getAndSet(false)) {
            runCatching { callback() }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { serverSocket?.close() }
        runCatching { portFile.delete() }
        runCatching { lock.release() }
        runCatching { channel.close() }
        if (winMutexHandle != null) {
            runCatching { Kernel32Mutex.INSTANCE?.CloseHandle(winMutexHandle) }
        }
    }

    companion object {
        private const val CMD_SHOW = "SHOW"
        private const val WIN_MUTEX_NAME = "Local\\miliMusic_SingleInstance_v1"

        fun tryAcquire(
            dir: File = AppPaths.dataDir,
            useOsMutex: Boolean = true,
            onActivate: (() -> Unit)? = null,
        ): SingleInstanceGuard? {
            dir.mkdirs()
            val lockFile = File(dir, "instance.lock")
            val portFile = File(dir, "instance.port")

            // En Windows, un Mutex con nombre a nivel de kernel evita carreras entre ejecuciones simultáneas (portable o instalada).
            var mutexHandle: Pointer? = null
            if (useOsMutex && AppPaths.isWindows) {
                val k32 = Kernel32Mutex.INSTANCE
                if (k32 != null) {
                    val h = runCatching { k32.CreateMutexW(null, false, WString(WIN_MUTEX_NAME)) }.getOrNull()
                    if (h != null) {
                        if (k32.GetLastError() == Kernel32Mutex.ERROR_ALREADY_EXISTS) {
                            runCatching { k32.CloseHandle(h) }
                            notifyExistingInstance(portFile)
                            return null
                        }
                        mutexHandle = h
                    }
                }
            }

            val channel = try {
                FileChannel.open(
                    lockFile.toPath(),
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                )
            } catch (_: Throwable) {
                if (mutexHandle != null) runCatching { Kernel32Mutex.INSTANCE?.CloseHandle(mutexHandle) }
                notifyExistingInstance(portFile)
                return null
            }

            val lock = try {
                channel.tryLock()
            } catch (_: Throwable) {
                null
            }

            if (lock == null) {
                runCatching { channel.close() }
                if (mutexHandle != null) runCatching { Kernel32Mutex.INSTANCE?.CloseHandle(mutexHandle) }
                notifyExistingInstance(portFile)
                return null
            }

            // Si ServerSocket falla por firewall/antivirus, no abortamos la instancia principal ya bloqueada.
            val server = runCatching {
                ServerSocket(0, 8, InetAddress.getLoopbackAddress()).also { srv ->
                    portFile.writeText(srv.localPort.toString())
                }
            }.getOrNull()

            return SingleInstanceGuard(
                channel = channel,
                lock = lock,
                serverSocket = server,
                portFile = portFile,
                winMutexHandle = mutexHandle,
                onActivate = onActivate ?: {},
                callbackRegisteredInitially = onActivate != null,
            )
        }

        private fun notifyExistingInstance(portFile: File) {
            // Reintenta brevemente por si el usuario dio doble clic rápido mientras la instancia principal aún inicializa el socket.
            for (attempt in 0 until 10) {
                val port = runCatching { portFile.readText().trim().toInt() }.getOrNull()
                if (port != null && port in 1..65535) {
                    val sent = runCatching {
                        Socket().use { sock ->
                            sock.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 400)
                            sock.getOutputStream().write("$CMD_SHOW\n".toByteArray(Charsets.UTF_8))
                            sock.getOutputStream().flush()
                        }
                        true
                    }.getOrDefault(false)
                    if (sent) return
                }
                if (attempt < 9) runCatching { Thread.sleep(100L) }
            }
        }
    }
}
