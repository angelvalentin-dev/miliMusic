package com.metrolist.desktop.audio

import com.metrolist.music.eq.audio.BiquadFilter
import com.metrolist.music.playback.audio.AmbientKind
import com.metrolist.music.playback.audio.AmbientNoise
import com.metrolist.music.playback.audio.AmbientScene
import com.metrolist.music.playback.audio.AudioEffectsSettings
import com.metrolist.music.playback.audio.DjMixCurves
import com.metrolist.music.playback.audio.EffectsEngine
import com.metrolist.music.playback.audio.KaraokeDsp
import com.metrolist.music.playback.audio.NightCompressor
import com.metrolist.music.playback.audio.NightModeLogic
import com.metrolist.music.playback.audio.Spatial8DEngine
import com.metrolist.music.playback.audio.Spatial8DSettings
import com.metrolist.music.playback.audio.SpeakerEmulatorEngine
import com.metrolist.music.playback.audio.SpeakerEmulatorSettings
import com.metrolist.music.playback.audio.StereoPeakLimiter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

// Alternativa de escritorio al movimiento por inclinación: posicionamiento 3D manual (azimut, elevación, distancia).
@Serializable
data class DesktopManual3DPosition(
    val enabled: Boolean = false,
    val azimuthDeg: Float = 0f,
    val elevationDeg: Float = 0f,
    val distance: Float = 1.0f,
)

enum class DesktopBinauralPreset(val label: String, val beatHz: Double, val carrierHz: Double) {
    DELTA("Delta (sueño profundo, 2 Hz)", 2.0, 180.0),
    THETA("Theta (relajación, 6 Hz)", 6.0, 200.0),
    ALPHA("Alpha (calma / enfoque, 10 Hz)", 10.0, 220.0),
    BETA("Beta (concentración, 18 Hz)", 18.0, 240.0),
    GAMMA("Gamma (alerta mental, 40 Hz)", 40.0, 260.0),
}

@Serializable
data class DesktopBinauralConfig(
    val enabled: Boolean = false,
    val preset: DesktopBinauralPreset = DesktopBinauralPreset.ALPHA,
    val volume: Float = 0.15f,
)

data class DesktopAudioDspConfig(
    val compareBypass: Boolean = false,
    val spatial8DEnabled: Boolean = false,
    val spatial8D: Spatial8DSettings = Spatial8DSettings(),
    val manual3D: DesktopManual3DPosition = DesktopManual3DPosition(),
    val speakerEmulatorEnabled: Boolean = false,
    val speakerEmulator: SpeakerEmulatorSettings = SpeakerEmulatorSettings(),
    val audioEffects: AudioEffectsSettings = AudioEffectsSettings(),
    val nightModeEnabled: Boolean = false,
    val nightModeLevel: Int = 2,
    val karaokeEnabled: Boolean = false,
    val karaokeStrength: Float = 0.85f,
    val ambientNoiseKind: AmbientKind? = null,
    val ambientNoiseVolume: Float = 0.2f,
    val ambientScene: AmbientScene? = null,
    val ambientSceneVolume: Float = 0.25f,
    val binaural: DesktopBinauralConfig = DesktopBinauralConfig(),
    val parametricEqEnabled: Boolean = false,
    val eqPreampDb: Float = 0f,
    val eqBandsDb: List<Float> = List(10) { 0f },
    val skipSilenceEnabled: Boolean = false,
    val masterGain: Float = 1.0f,
) {
    fun hasAnyActiveEffect(): Boolean =
        !compareBypass && (
            spatial8DEnabled ||
                manual3D.enabled ||
                speakerEmulatorEnabled ||
                audioEffects.anyEnabled ||
                nightModeEnabled ||
                karaokeEnabled ||
                ambientNoiseKind != null ||
                ambientScene != null ||
                binaural.enabled ||
                parametricEqEnabled
            )
}

data class DjCrossfadeGains(
    val outgoingGain: Float,
    val incomingGain: Float,
)

object DesktopDjMixEngine {
    fun computeCrossfadeGains(progress: Float, curveMode: Int = DjMixCurves.EQUAL_POWER): DjCrossfadeGains {
        val p = progress.coerceIn(0f, 1f)
        return DjCrossfadeGains(
            outgoingGain = DjMixCurves.fadeOut(p, curveMode),
            incomingGain = DjMixCurves.fadeIn(p, curveMode),
        )
    }
}

// Cadena DSP estéreo en tiempo real que ejecuta Resonance 3D/8D, Emulador de bocinas, Efectos, Modo Noche, Binaural y EQ.
class DesktopAudioDspChain(
    private val sampleRate: Int = 48000,
) {
    private val lock = Any()
    private var config = DesktopAudioDspConfig()

    private val spatialEngine = Spatial8DEngine(sampleRate)
    private val speakerEngine = SpeakerEmulatorEngine(sampleRate)
    private val effectsEngine = EffectsEngine(sampleRate)
    private val nightCompressor = NightCompressor(sampleRate)
    private val karaokeDsp = KaraokeDsp(sampleRate)
    private val ambientNoise = AmbientNoise(sampleRate)
    private val peakLimiter = StereoPeakLimiter(sampleRate)

    private val eqFreqs = doubleArrayOf(60.0, 170.0, 310.0, 600.0, 1000.0, 3000.0, 6000.0, 12000.0, 14000.0, 16000.0)
    private var eqFilters: List<BiquadFilter> = emptyList()

    private var binauralPhaseL = 0.0
    private var binauralPhaseR = 0.0
    private var silentFrameStreak = 0

    private val _visualizerLevels = MutableStateFlow(List(16) { 0f })
    val latestVisualizerLevels: StateFlow<List<Float>> = _visualizerLevels.asStateFlow()

    private val _isSilenceDetected = MutableStateFlow(false)
    val isSilenceDetected: StateFlow<Boolean> = _isSilenceDetected.asStateFlow()

    fun updateConfig(newConfig: DesktopAudioDspConfig) {
        synchronized(lock) {
            config = newConfig
            val effectiveSpatial = newConfig.ambientScene?.let { scene ->
                (scene.preset?.applyTo(newConfig.spatial8D) ?: newConfig.spatial8D)
            } ?: newConfig.spatial8D
            spatialEngine.setSettings(effectiveSpatial)
            speakerEngine.setSettings(newConfig.speakerEmulator)
            if (newConfig.parametricEqEnabled) {
                rebuildEqFilters(newConfig.eqBandsDb)
            }
        }
    }

    fun currentConfig(): DesktopAudioDspConfig = synchronized(lock) { config }

    fun reset() {
        synchronized(lock) {
            spatialEngine.reset()
            speakerEngine.reset()
            effectsEngine.reset()
            nightCompressor.reset()
            karaokeDsp.reset()
            peakLimiter.reset()
            binauralPhaseL = 0.0
            binauralPhaseR = 0.0
            silentFrameStreak = 0
            _isSilenceDetected.value = false
        }
    }

    private fun rebuildEqFilters(bandsDb: List<Float>) {
        val list = mutableListOf<BiquadFilter>()
        for (i in eqFreqs.indices) {
            val gain = bandsDb.getOrElse(i) { 0f }.toDouble()
            if (abs(gain) > 0.05) {
                list += BiquadFilter(sampleRate, eqFreqs[i], gain, 1.41)
            }
        }
        eqFilters = list
    }

    // Procesa muestras PCM16 estéreo entrelazadas (in-place) con toda la cadena activa.
    fun processStereoInterleaved(pcm: ShortArray, frameCount: Int) {
        synchronized(lock) {
            val cfg = config
            val safeFrames = frameCount.coerceAtMost(pcm.size / 2)
            if (safeFrames <= 0) return

            if (cfg.compareBypass) {
                updateMetrics(pcm, safeFrames, cfg.skipSilenceEnabled)
                return
            }

            val effectsActive = cfg.audioEffects.anyEnabled && effectsEngine.prepare(cfg.audioEffects, safeFrames)
            val karaokeBuf = FloatArray(2)
            val nightBuf = FloatArray(2)
            val preampLinear = if (cfg.parametricEqEnabled) Math.pow(10.0, cfg.eqPreampDb / 20.0) else 1.0
            val nightStrength = (cfg.nightModeLevel.coerceIn(1, 3) / 3f)
            val nightBassCut = NightModeLogic.bassCut(cfg.nightModeLevel)

            val manualRad = Math.toRadians(cfg.manual3D.azimuthDeg.toDouble())
            val manualDistAtten = (1.0 / cfg.manual3D.distance.coerceIn(0.4f, 4.0f).toDouble()).coerceIn(0.25, 1.0)
            val manualGainL = (0.707 - 0.55 * sin(manualRad)).coerceIn(0.1, 1.0) * manualDistAtten
            val manualGainR = (0.707 + 0.55 * sin(manualRad)).coerceIn(0.1, 1.0) * manualDistAtten

            val binCarrier = cfg.binaural.preset.carrierHz
            val binBeat = cfg.binaural.preset.beatHz
            val binVol = cfg.binaural.volume.coerceIn(0f, 0.5f).toDouble()
            val dPhaseL = 2.0 * PI * (binCarrier - binBeat * 0.5) / sampleRate
            val dPhaseR = 2.0 * PI * (binCarrier + binBeat * 0.5) / sampleRate

            val activeAmbientKind = cfg.ambientNoiseKind ?: cfg.ambientScene?.kind
            val activeAmbientVol = if (cfg.ambientNoiseKind != null) {
                cfg.ambientNoiseVolume.coerceIn(0f, 1f)
            } else {
                cfg.ambientSceneVolume.coerceIn(0f, 1f)
            }
            val spatialOn = cfg.spatial8DEnabled || cfg.ambientScene != null

            for (i in 0 until safeFrames) {
                var l = pcm[i * 2].toDouble() / 32768.0
                var r = pcm[i * 2 + 1].toDouble() / 32768.0

                if (cfg.parametricEqEnabled) {
                    l *= preampLinear
                    r *= preampLinear
                    for (idx in eqFilters.indices) {
                        val pair = eqFilters[idx].processStereo(l, r)
                        l = pair.first
                        r = pair.second
                    }
                }

                if (cfg.karaokeEnabled) {
                    karaokeDsp.process(l.toFloat(), r.toFloat(), cfg.karaokeStrength, karaokeBuf)
                    l = karaokeBuf[0].toDouble()
                    r = karaokeBuf[1].toDouble()
                }

                if (effectsActive) {
                    effectsEngine.process(l, r)
                    l = effectsEngine.outL
                    r = effectsEngine.outR
                }

                if (cfg.speakerEmulatorEnabled) {
                    speakerEngine.process(l, r)
                    l = speakerEngine.outL
                    r = speakerEngine.outR
                }

                if (spatialOn) {
                    spatialEngine.process(l, r)
                    l = spatialEngine.outL
                    r = spatialEngine.outR
                }

                if (cfg.manual3D.enabled) {
                    val mono = 0.5 * (l + r)
                    l = mono * manualGainL + l * 0.15
                    r = mono * manualGainR + r * 0.15
                }

                if (cfg.nightModeEnabled) {
                    nightCompressor.process(l.toFloat(), r.toFloat(), nightStrength, nightBassCut, nightBuf)
                    l = nightBuf[0].toDouble()
                    r = nightBuf[1].toDouble()
                }

                if (activeAmbientKind != null) {
                    val n = ambientNoise.next(activeAmbientKind).toDouble() * activeAmbientVol
                    l += n
                    r += n
                }

                if (cfg.binaural.enabled) {
                    l += sin(binauralPhaseL) * binVol
                    r += sin(binauralPhaseR) * binVol
                    binauralPhaseL = (binauralPhaseL + dPhaseL) % (2.0 * PI)
                    binauralPhaseR = (binauralPhaseR + dPhaseR) % (2.0 * PI)
                }

                l *= cfg.masterGain
                r *= cfg.masterGain

                peakLimiter.process(l, r)
                val limL = peakLimiter.outL.coerceIn(-1.0, 1.0)
                val limR = peakLimiter.outR.coerceIn(-1.0, 1.0)

                pcm[i * 2] = (if (limL.isFinite()) (limL * 32767.0).toInt() else 0).coerceIn(-32768, 32767).toShort()
                pcm[i * 2 + 1] = (if (limR.isFinite()) (limR * 32767.0).toInt() else 0).coerceIn(-32768, 32767).toShort()
            }

            if (effectsActive) {
                effectsEngine.finishBlock()
            }

            updateMetrics(pcm, safeFrames, cfg.skipSilenceEnabled)
        }
    }

    private fun updateMetrics(pcm: ShortArray, frames: Int, trackSilence: Boolean) {
        val bands = FloatArray(16)
        val chunk = (frames / 16).coerceAtLeast(1)
        var energySum = 0.0
        for (b in 0 until 16) {
            val start = b * chunk
            val end = ((b + 1) * chunk).coerceAtMost(frames)
            if (start >= end) continue
            var sumSq = 0.0
            for (i in start until end) {
                val mono = (pcm[i * 2].toDouble() + pcm[i * 2 + 1].toDouble()) / 65536.0
                sumSq += mono * mono
            }
            val rms = sqrt(sumSq / (end - start)).toFloat().coerceIn(0f, 1f)
            bands[b] = rms
            energySum += rms
        }
        _visualizerLevels.value = bands.toList()

        if (trackSilence) {
            val avgRms = energySum / 16.0
            if (avgRms < 0.002) {
                silentFrameStreak += frames
                if (silentFrameStreak >= sampleRate / 4) {
                    _isSilenceDetected.value = true
                }
            } else {
                silentFrameStreak = 0
                _isSilenceDetected.value = false
            }
        } else {
            silentFrameStreak = 0
            _isSilenceDetected.value = false
        }
    }
}
