package com.metrolist.desktop.audio

import com.sun.jna.Callback
import com.sun.jna.Pointer
import uk.co.caprica.vlcj.binding.lib.LibVlc
import uk.co.caprica.vlcj.player.base.MediaPlayer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine

// Intercepta el flujo PCM16 de LibVLC mediante libvlc_audio_set_callbacks y lo pasa por DesktopAudioDspChain -> Java Sound.
class VlcPcmAudioPipeline(
    private val dspChain: DesktopAudioDspChain,
    private val sampleRate: Int = 48000,
    private val channels: Int = 2,
    private val volumeScaleProvider: () -> Float = { 1f },
    private val mutedProvider: () -> Boolean = { false },
) {
    interface AudioPlayCallback : Callback {
        fun invoke(data: Pointer?, samples: Pointer?, count: Int, pts: Long)
    }

    interface AudioPauseCallback : Callback {
        fun invoke(data: Pointer?, pts: Long)
    }

    interface AudioResumeCallback : Callback {
        fun invoke(data: Pointer?, pts: Long)
    }

    interface AudioFlushCallback : Callback {
        fun invoke(data: Pointer?, pts: Long)
    }

    interface AudioDrainCallback : Callback {
        fun invoke(data: Pointer?)
    }

    private val lineLock = Any()
    private var outputLine: SourceDataLine? = null
    private var pcmScratch = ShortArray(8192)
    private var byteScratch = ByteArray(16384)

    @Volatile
    var attached: Boolean = false
        private set

    // Referencias fuertes para evitar recolección por GC mientras LibVLC retiene los punteros nativos.
    private val playCb = object : AudioPlayCallback {
        override fun invoke(data: Pointer?, samples: Pointer?, count: Int, pts: Long) {
            if (samples == null || count <= 0) return
            val totalSamples = count * channels
            val totalBytes = totalSamples * 2
            if (pcmScratch.size < totalSamples) pcmScratch = ShortArray(totalSamples)
            if (byteScratch.size < totalBytes) byteScratch = ByteArray(totalBytes)

            samples.read(0L, pcmScratch, 0, totalSamples)
            dspChain.processStereoInterleaved(pcmScratch, count)
            applyGainToPcm(pcmScratch, totalSamples, volumeScaleProvider(), mutedProvider())

            val bb = ByteBuffer.wrap(byteScratch, 0, totalBytes).order(ByteOrder.LITTLE_ENDIAN)
            bb.asShortBuffer().put(pcmScratch, 0, totalSamples)

            synchronized(lineLock) {
                val line = ensureOpenLine() ?: return
                line.write(byteScratch, 0, totalBytes)
            }
        }
    }

    private val pauseCb = object : AudioPauseCallback {
        override fun invoke(data: Pointer?, pts: Long) {
            synchronized(lineLock) { outputLine?.stop() }
        }
    }

    private val resumeCb = object : AudioResumeCallback {
        override fun invoke(data: Pointer?, pts: Long) {
            synchronized(lineLock) { outputLine?.start() }
        }
    }

    private val flushCb = object : AudioFlushCallback {
        override fun invoke(data: Pointer?, pts: Long) {
            synchronized(lineLock) { outputLine?.flush() }
            dspChain.reset()
        }
    }

    private val drainCb = object : AudioDrainCallback {
        override fun invoke(data: Pointer?) {
            synchronized(lineLock) { outputLine?.drain() }
        }
    }

    // Conecta callbacks nativos de audio en LibVLC solo si existe salida Java Sound compatible.
    fun attachTo(mediaPlayer: MediaPlayer): Boolean {
        val format = AudioFormat(sampleRate.toFloat(), 16, channels, true, false)
        if (!runCatching { AudioSystem.isLineSupported(DataLine.Info(SourceDataLine::class.java, format)) }.getOrDefault(false)) {
            return false
        }
        return runCatching {
            val mpPtrField = MediaPlayer::class.java.getDeclaredField("mediaPlayerInstance")
            mpPtrField.isAccessible = true
            val mpInstance = mpPtrField.get(mediaPlayer)
            val libVlcCls = LibVlc::class.java
            val setFormat = libVlcCls.getMethod(
                "libvlc_audio_set_format",
                mpInstance.javaClass,
                String::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )
            val setCallbacks = libVlcCls.methods.firstOrNull { it.name == "libvlc_audio_set_callbacks" }
            if (setCallbacks != null) {
                setFormat.invoke(null, mpInstance, "S16N", sampleRate, channels)
                setCallbacks.invoke(null, mpInstance, playCb, pauseCb, resumeCb, flushCb, drainCb, null)
                attached = true
                true
            } else {
                false
            }
        }.getOrDefault(false)
    }

    private fun ensureOpenLine(): SourceDataLine? {
        outputLine?.let {
            if (!it.isRunning) it.start()
            return it
        }
        return runCatching {
            val format = AudioFormat(sampleRate.toFloat(), 16, channels, true, false)
            val info = DataLine.Info(SourceDataLine::class.java, format)
            val line = AudioSystem.getLine(info) as SourceDataLine
            line.open(format, sampleRate * channels * 2 / 10)
            line.start()
            outputLine = line
            line
        }.getOrNull()
    }

    fun close() {
        synchronized(lineLock) {
            runCatching {
                outputLine?.stop()
                outputLine?.flush()
                outputLine?.close()
            }
            outputLine = null
        }
        attached = false
    }

    companion object {
        // Aplica volumen y silencio sobre muestras PCM16 porque libvlc_audio_set_callbacks omite el control de volumen interno de VLC.
        fun applyGainToPcm(samples: ShortArray, count: Int, volumeScale: Float, muted: Boolean) {
            val n = count.coerceAtMost(samples.size)
            if (muted || volumeScale <= 0.0001f) {
                for (i in 0 until n) samples[i] = 0
                return
            }
            if (kotlin.math.abs(volumeScale - 1f) < 0.001f) return
            val gain = volumeScale.coerceIn(0f, 1.5f)
            for (i in 0 until n) {
                val scaled = (samples[i] * gain).toInt().coerceIn(-32768, 32767)
                samples[i] = scaled.toShort()
            }
        }
    }
}
