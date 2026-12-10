package com.metrolist.desktop.features

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import javax.sound.sampled.TargetDataLine
import kotlin.math.abs
import kotlin.math.sqrt

data class HazardFrameResult(
    val triggered: Boolean,
    val rms: Float,
    val zeroCrossingHz: Float,
)

// Detector de sonidos fuertes/sirenas/alarmas sobre muestras PCM16 del micrófono.
class DesktopHazardDetector(
    private val sampleRate: Int = 16000,
    var sensitivity: Float = 0.7f,
) {
    private var consecutiveHotFrames = 0
    private var lastAlertMs = 0L

    fun analyzeFrame(samples: ShortArray): HazardFrameResult {
        if (samples.isEmpty()) return HazardFrameResult(false, 0f, 0f)
        var sumSq = 0.0
        var crossings = 0
        var prev = samples[0].toInt()
        for (i in samples.indices) {
            val s = samples[i].toInt()
            val norm = s / 32768.0
            sumSq += norm * norm
            if ((prev < 0 && s >= 0) || (prev >= 0 && s < 0)) crossings++
            prev = s
        }
        val rms = sqrt(sumSq / samples.size).toFloat()
        val zcHz = (crossings * sampleRate.toFloat()) / (2f * samples.size)
        val threshold = (0.45f - sensitivity.coerceIn(0.1f, 1.0f) * 0.30f).coerceIn(0.10f, 0.45f)
        val isHazardBand = rms >= threshold && zcHz in 350f..4500f
        if (isHazardBand) {
            consecutiveHotFrames++
        } else {
            consecutiveHotFrames = (consecutiveHotFrames - 1).coerceAtLeast(0)
        }
        return HazardFrameResult(
            triggered = consecutiveHotFrames >= 2,
            rms = rms,
            zeroCrossingHz = zcHz,
        )
    }

    fun shouldEmitAlert(nowMs: Long = System.currentTimeMillis(), triggered: Boolean, cooldownMs: Long = 10_000L): Boolean {
        if (!triggered) return false
        if (lastAlertMs != 0L && nowMs - lastAlertMs < cooldownMs) return false
        lastAlertMs = nowMs
        return true
    }

    fun reset() {
        consecutiveHotFrames = 0
        lastAlertMs = 0L
    }
}

// Servicio de conciencia ambiental en escritorio: Modo Transparencia y Alerta de sonidos peligrosos usando TargetDataLine.
class DesktopMicAwarenessService(
    private val onHazardAlert: (HazardFrameResult) -> Unit = {},
) {
    @Volatile private var running = false
    @Volatile var transparencyEnabled: Boolean = false
    @Volatile var transparencyGain: Float = 0.85f
    @Volatile var hazardAlertEnabled: Boolean = false

    private val detector = DesktopHazardDetector()
    private var workerThread: Thread? = null

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    fun setSensitivity(sensitivity: Float) {
        detector.sensitivity = sensitivity.coerceIn(0.1f, 1.0f)
    }

    fun startIfNeeded() {
        if (running || (!transparencyEnabled && !hazardAlertEnabled)) return
        running = true
        _isRunning.value = true
        workerThread = Thread({
            runCatching {
                val fmt = AudioFormat(16000f, 16, 1, true, false)
                val inInfo = DataLine.Info(TargetDataLine::class.java, fmt)
                val mic = AudioSystem.getLine(inInfo) as TargetDataLine
                mic.open(fmt, 3200)
                mic.start()

                val outLine: SourceDataLine? = runCatching {
                    val outInfo = DataLine.Info(SourceDataLine::class.java, fmt)
                    (AudioSystem.getLine(outInfo) as SourceDataLine).apply {
                        open(fmt, 3200)
                        start()
                    }
                }.getOrNull()

                val bytes = ByteArray(1600)
                val shorts = ShortArray(800)
                try {
                    while (running && (transparencyEnabled || hazardAlertEnabled)) {
                        val read = mic.read(bytes, 0, bytes.size)
                        if (read <= 1) continue
                        val count = read / 2
                        ByteBuffer.wrap(bytes, 0, count * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts, 0, count)
                        if (hazardAlertEnabled) {
                            val frame = if (count == shorts.size) shorts else shorts.copyOf(count)
                            val res = detector.analyzeFrame(frame)
                            if (detector.shouldEmitAlert(triggered = res.triggered)) onHazardAlert(res)
                        }
                        if (transparencyEnabled && outLine != null) {
                            val g = transparencyGain.coerceIn(0.1f, 2.0f)
                            for (i in 0 until count) {
                                val scaled = (shorts[i] * g).toInt().coerceIn(-32768, 32767).toShort()
                                bytes[i * 2] = (scaled.toInt() and 0xFF).toByte()
                                bytes[i * 2 + 1] = ((scaled.toInt() ushr 8) and 0xFF).toByte()
                            }
                            outLine.write(bytes, 0, count * 2)
                        }
                    }
                } finally {
                    runCatching { mic.stop(); mic.close() }
                    runCatching { outLine?.stop(); outLine?.close() }
                }
            }
            running = false
            _isRunning.value = false
        }, "miliMusic-mic-awareness").apply { isDaemon = true }.also { it.start() }
    }

    fun stop() {
        running = false
        _isRunning.value = false
        detector.reset()
        workerThread?.interrupt()
        workerThread = null
    }
}
