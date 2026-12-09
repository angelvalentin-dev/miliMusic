package com.metrolist.music.playback.audio

import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

// Perfil de cabeza para audio 3D/8D (escala de separación entre oídos y sombra de agudos).
enum class HeadProfile(
    val id: String,
    val label: String,
    val description: String,
    val sizeScale: Float,
    val shadow: Float,
) {
    STANDARD("estandar", "Estándar", "Cabeza media, sin sombra extra.", 1.0f, 0.0f),
    SMALL("pequena", "Cabeza pequeña", "Oídos más juntos y sombra suave.", 0.82f, 0.2f),
    LARGE("grande", "Cabeza grande", "Oídos más separados y sombra media.", 1.2f, 0.3f),
    MARKED("marcado", "Contorno marcado", "Sombra fuerte: los lados se distinguen mejor por el brillo.", 1.0f, 0.6f),
    ;

    companion object {
        fun fromId(id: String?): HeadProfile = entries.firstOrNull { it.id == id } ?: STANDARD
    }
}

// Generador y reproductor de sonido guía estéreo para probar perfiles de cabeza en escritorio.
object HeadProfileTest {
    private const val SAMPLE_RATE = 44100
    private const val BURST_SECONDS = 0.28
    private const val GAP_SECONDS = 0.18
    private const val HEAD_RADIUS_M = 0.0875
    private const val SPEED_OF_SOUND = 343.0

    val ANGLES = doubleArrayOf(-70.0, 0.0, 70.0, -35.0, 35.0)

    fun render(profile: HeadProfile): ShortArray {
        val burst = (BURST_SECONDS * SAMPLE_RATE).toInt()
        val gap = (GAP_SECONDS * SAMPLE_RATE).toInt()
        val total = ANGLES.size * (burst + gap)
        val out = ShortArray(total * 2)
        var noiseState = 987654321L
        var start = 0
        for (angle in ANGLES) {
            val theta = Math.toRadians(angle)
            val side = sin(theta)
            val itdSec = (HEAD_RADIUS_M * profile.sizeScale / SPEED_OF_SOUND) * (theta + side)
            val delaySamples = (abs(itdSec) * SAMPLE_RATE).toInt().coerceAtMost(64)
            val leftGain = (0.72 - 0.26 * side).coerceIn(0.25, 1.0)
            val rightGain = (0.72 + 0.26 * side).coerceIn(0.25, 1.0)
            val shadowAlpha = (1.0 - profile.shadow * abs(side) * 0.72).coerceIn(0.18, 1.0)
            var lpFar = 0.0
            val ring = DoubleArray(delaySamples + 1)
            var ringPos = 0

            for (i in 0 until burst) {
                noiseState = noiseState * 6364136223846793005L + 1442695040888963407L
                val white = ((noiseState ushr 33).toDouble() / Int.MAX_VALUE.toDouble()) * 2.0 - 1.0
                val env = sin(PI * i / burst) * exp(-2.0 * i / burst)
                val sig = white * env * 0.65
                ring[ringPos] = sig
                val delayed = ring[(ringPos + 1) % ring.size]
                ringPos = (ringPos + 1) % ring.size
                lpFar += shadowAlpha * (delayed - lpFar)
                val l = if (side >= 0) lpFar * leftGain else sig * leftGain
                val r = if (side >= 0) sig * rightGain else lpFar * rightGain
                val idx = (start + i) * 2
                out[idx] = (l.coerceIn(-1.0, 1.0) * Short.MAX_VALUE).toInt().toShort()
                out[idx + 1] = (r.coerceIn(-1.0, 1.0) * Short.MAX_VALUE).toInt().toShort()
            }
            start += burst + gap
        }
        return out
    }

    fun playAsync(profile: HeadProfile) {
        Thread({
            runCatching {
                val pcm = render(profile)
                val bytes = ByteArray(pcm.size * 2)
                for (i in pcm.indices) {
                    val s = pcm[i].toInt()
                    bytes[i * 2] = (s and 0xFF).toByte()
                    bytes[i * 2 + 1] = ((s ushr 8) and 0xFF).toByte()
                }
                val fmt = AudioFormat(SAMPLE_RATE.toFloat(), 16, 2, true, false)
                val info = DataLine.Info(SourceDataLine::class.java, fmt)
                val line = AudioSystem.getLine(info) as SourceDataLine
                line.open(fmt)
                line.start()
                line.write(bytes, 0, bytes.size)
                line.drain()
                line.stop()
                line.close()
            }
        }, "miliMusic-head-profile-test").apply { isDaemon = true }.start()
    }
}
