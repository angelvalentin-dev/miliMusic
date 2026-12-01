package com.metrolist.desktop.windows

import com.metrolist.desktop.AppPaths
import com.sun.jna.Native
import com.sun.jna.WString
import com.sun.jna.win32.StdCallLibrary
import java.util.concurrent.Executors

interface SmtcNativeLibrary : StdCallLibrary {
    interface ActionCallback : StdCallLibrary.StdCallCallback {
        fun invoke(actionCode: Int)
    }

    fun smtc_init(appName: WString, callback: ActionCallback): Int
    fun smtc_update_metadata(title: WString, artist: WString, album: WString, thumbnailUrl: WString)
    fun smtc_update_status(statusCode: Int)
    fun smtc_update_timeline(positionMs: Long, durationMs: Long)
    fun smtc_shutdown()
}

class WindowsSmtcManager(
    private val onPlay: () -> Unit,
    private val onPause: () -> Unit,
    private val onNext: () -> Unit,
    private val onPrevious: () -> Unit,
    private val onStop: () -> Unit,
) {
    @Volatile
    private var lib: SmtcNativeLibrary? = null

    @Volatile
    private var enabled: Boolean = true

    @Volatile
    private var lastTimelineUpdateMs: Long = 0L

    // Dedicated single-threaded MTA executor so WinRT COM apartment never collides with JVM/AWT STA threads
    private val smtcExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "miliMusic-smtc-worker").apply { isDaemon = true }
    }

    // Separate executor for button actions so WinRT threadpool callbacks return immediately without blocking
    private val actionExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "miliMusic-smtc-actions").apply { isDaemon = true }
    }

    // Keep strong reference so GC never collects JNA callback while native DLL holds pointer
    private val callback = object : SmtcNativeLibrary.ActionCallback {
        override fun invoke(actionCode: Int) {
            if (!enabled) return
            runCatching {
                actionExecutor.execute {
                    if (!enabled) return@execute
                    when (actionCode) {
                        ACTION_PLAY -> onPlay()
                        ACTION_PAUSE -> onPause()
                        ACTION_NEXT -> onNext()
                        ACTION_PREVIOUS -> onPrevious()
                        ACTION_STOP -> onStop()
                    }
                }
            }
        }
    }

    init {
        if (AppPaths.isWindows) {
            runCatching { smtcExecutor.execute { initNativeOnWorker() } }
        }
    }

    private fun initNativeOnWorker() {
        if (!AppPaths.isWindows || !enabled || lib != null) return
        val dll = AppPaths.bundledFile("milimusic_smtc.dll")
        if (dll != null && dll.exists()) {
            runCatching {
                val loaded = Native.load(dll.absolutePath, SmtcNativeLibrary::class.java)
                if (loaded.smtc_init(WString("miliMusic"), callback) == 0) {
                    lib = loaded
                }
            }
        }
    }

    fun setEnabled(enable: Boolean) {
        if (enabled == enable) return
        enabled = enable
        if (!AppPaths.isWindows) return
        runCatching {
            smtcExecutor.execute {
                if (!enable) {
                    runCatching { lib?.smtc_shutdown() }
                    lib = null
                } else {
                    initNativeOnWorker()
                }
            }
        }
    }

    fun updateMetadata(title: String, artist: String, album: String?, thumbnailUrl: String?) {
        if (!enabled || !AppPaths.isWindows) return
        runCatching {
            smtcExecutor.execute {
                if (!enabled) return@execute
                runCatching {
                    lib?.smtc_update_metadata(
                        WString(title),
                        WString(artist),
                        WString(album.orEmpty()),
                        WString(thumbnailUrl.orEmpty()),
                    )
                }
            }
        }
    }

    fun clearMetadata() {
        if (!enabled || !AppPaths.isWindows) return
        runCatching {
            smtcExecutor.execute {
                runCatching {
                    lib?.smtc_update_metadata(WString(""), WString(""), WString(""), WString(""))
                    lib?.smtc_update_status(STATUS_CLOSED)
                }
            }
        }
    }

    fun updatePlaybackStatus(isPlaying: Boolean, hasTrack: Boolean) {
        if (!enabled || !AppPaths.isWindows) return
        val code = when {
            !hasTrack -> STATUS_CLOSED
            isPlaying -> STATUS_PLAYING
            else -> STATUS_PAUSED
        }
        runCatching {
            smtcExecutor.execute {
                if (!enabled) return@execute
                runCatching { lib?.smtc_update_status(code) }
            }
        }
    }

    fun updateTimeline(positionMs: Long, durationMs: Long, force: Boolean = false) {
        if (!enabled || !AppPaths.isWindows) return
        val now = System.currentTimeMillis()
        if (!force && now - lastTimelineUpdateMs < 1_000L) return
        lastTimelineUpdateMs = now
        runCatching {
            smtcExecutor.execute {
                if (!enabled) return@execute
                runCatching { lib?.smtc_update_timeline(positionMs, durationMs) }
            }
        }
    }

    fun shutdown() {
        enabled = false
        if (AppPaths.isWindows) {
            val future = runCatching {
                smtcExecutor.submit {
                    runCatching { lib?.smtc_shutdown() }
                    lib = null
                }
            }.getOrNull()
            runCatching { future?.get(1_000L, java.util.concurrent.TimeUnit.MILLISECONDS) }
        }
        runCatching { smtcExecutor.shutdownNow() }
        runCatching { actionExecutor.shutdownNow() }
    }

    companion object {
        private const val ACTION_PLAY = 0
        private const val ACTION_PAUSE = 1
        private const val ACTION_NEXT = 2
        private const val ACTION_PREVIOUS = 3
        private const val ACTION_STOP = 4

        private const val STATUS_STOPPED = 0
        private const val STATUS_PLAYING = 1
        private const val STATUS_PAUSED = 2
        private const val STATUS_CLOSED = 3
    }
}
