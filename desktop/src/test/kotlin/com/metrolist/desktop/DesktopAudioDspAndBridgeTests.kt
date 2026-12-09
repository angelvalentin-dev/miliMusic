package com.metrolist.desktop

import com.metrolist.desktop.audio.DesktopAudioDspChain
import com.metrolist.desktop.audio.DesktopAudioDspConfig
import com.metrolist.desktop.audio.DesktopBinauralConfig
import com.metrolist.desktop.audio.DesktopBinauralPreset
import com.metrolist.desktop.audio.DesktopDeviceAudioBinding
import com.metrolist.desktop.audio.DesktopDjMixEngine
import com.metrolist.desktop.audio.DesktopManual3DPosition
import com.metrolist.desktop.audio.DesktopOutputDevice
import com.metrolist.desktop.audio.DesktopOutputDeviceType
import com.metrolist.desktop.audio.WindowsDeviceProfileManager
import com.metrolist.desktop.windows.WindowsNativeBridge
import com.metrolist.music.playback.audio.AudioEffectsSettings
import com.metrolist.music.playback.audio.Spatial8DSettings
import com.metrolist.music.playback.audio.SpeakerEmulatorSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class DesktopAudioDspAndBridgeTests {

    private fun generateStereoSinePcm16(
        sampleRate: Int = 48000,
        frames: Int = 4096,
        freqHz: Double = 440.0,
        amplitude: Double = 0.5,
    ): ShortArray {
        val out = ShortArray(frames * 2)
        for (i in 0 until frames) {
            val v = (sin(2.0 * PI * freqHz * i / sampleRate) * amplitude * Short.MAX_VALUE).toInt().toShort()
            out[i * 2] = v
            out[i * 2 + 1] = v
        }
        return out
    }

    @Test
    fun dspChainBypassPreservesOriginalSignal() {
        val chain = DesktopAudioDspChain(sampleRate = 48000)
        chain.updateConfig(
            DesktopAudioDspConfig(
                spatial8DEnabled = true,
                spatial8D = Spatial8DSettings(),
                compareBypass = true,
            ),
        )
        val input = generateStereoSinePcm16(frames = 2048)
        val buffer = input.copyOf()
        chain.processStereoInterleaved(buffer, 2048)
        assertTrue("Bypass must preserve PCM samples verbatim", input.contentEquals(buffer))
    }

    @Test
    fun dspChainSpatial8DResonanceCreates3DStereoSeparation() {
        val chain = DesktopAudioDspChain(sampleRate = 48000)
        chain.updateConfig(
            DesktopAudioDspConfig(
                spatial8DEnabled = true,
                spatial8D = Spatial8DSettings(secondsPerTurn = 4f),
                compareBypass = false,
            ),
        )
        var maxLrDiff = 0
        // Process several blocks so Resonance Ambisonics + HRIR latency buffer fills and rotates
        repeat(16) {
            val buffer = generateStereoSinePcm16(frames = 2048)
            chain.processStereoInterleaved(buffer, 2048)
            for (i in 0 until 2048) {
                val diff = abs(buffer[i * 2].toInt() - buffer[i * 2 + 1].toInt())
                if (diff > maxLrDiff) maxLrDiff = diff
            }
        }
        assertTrue("Resonance 3D/8D must produce measurable L/R binaural separation (got $maxLrDiff)", maxLrDiff > 200)
    }

    @Test
    fun dspChainManual3DPositionPansToSelectedHemisphere() {
        val chain = DesktopAudioDspChain(sampleRate = 48000)
        chain.updateConfig(
            DesktopAudioDspConfig(
                manual3D = DesktopManual3DPosition(enabled = true, azimuthDeg = 90f, elevationDeg = 0f, distance = 1.5f),
            ),
        )
        val buffer = generateStereoSinePcm16(frames = 2048)
        chain.processStereoInterleaved(buffer, 2048)
        var leftEnergy = 0.0
        var rightEnergy = 0.0
        for (i in 0 until 2048) {
            leftEnergy += abs(buffer[i * 2].toInt())
            rightEnergy += abs(buffer[i * 2 + 1].toInt())
        }
        assertTrue("Azimuth +90 deg should emphasize right channel (R=$rightEnergy, L=$leftEnergy)", rightEnergy > leftEnergy * 1.2)
    }

    @Test
    fun dspChainBinauralAndNightModeAndSpeakerEmulatorProduceBoundedOutput() {
        val chain = DesktopAudioDspChain(sampleRate = 48000)
        chain.updateConfig(
            DesktopAudioDspConfig(
                speakerEmulatorEnabled = true,
                speakerEmulator = SpeakerEmulatorSettings(),
                audioEffects = AudioEffectsSettings(bassEnabled = true, bassAmount = 0.5f),
                nightModeEnabled = true,
                binaural = DesktopBinauralConfig(enabled = true, preset = DesktopBinauralPreset.ALPHA, volume = 0.25f),
            ),
        )
        val input = generateStereoSinePcm16(frames = 2048, amplitude = 0.9)
        val buffer = input.copyOf()
        chain.processStereoInterleaved(buffer, 2048)
        val rms = chain.latestVisualizerLevels.value
        assertTrue("Visualizer levels should be populated", rms.isNotEmpty())
        assertTrue("Visualizer levels must stay in 0..1", rms.all { it in 0f..1f })
        assertFalse("Active signal must not be flagged as silence", chain.isSilenceDetected.value)
    }

    @Test
    fun dspChainDetectsSilenceOnZeroBuffer() {
        val chain = DesktopAudioDspChain(sampleRate = 48000)
        chain.updateConfig(DesktopAudioDspConfig(skipSilenceEnabled = true))
        val zeros = ShortArray(4096 * 2)
        repeat(6) {
            chain.processStereoInterleaved(zeros, 4096)
        }
        assertTrue("Silence detector must trigger on sustained silent frames", chain.isSilenceDetected.value)
    }

    @Test
    fun djMixEngineComputesSmoothCrossfadeCurve() {
        val gains = DesktopDjMixEngine.computeCrossfadeGains(progress = 0.5f)
        assertTrue("Outgoing gain should be positive at midpoint", gains.outgoingGain in 0.4f..0.85f)
        assertTrue("Incoming gain should be positive at midpoint", gains.incomingGain in 0.4f..0.85f)
        val start = DesktopDjMixEngine.computeCrossfadeGains(progress = 0f)
        assertEquals(1f, start.outgoingGain, 0.01f)
        assertEquals(0f, start.incomingGain, 0.01f)
    }

    @Test
    fun deviceProfileManagerPrioritizesWiredThenSpecificBluetoothAndRestoresManual() {
        val tmpDir = File(System.getProperty("java.io.tmpdir"), "milimusic_devprof_${System.nanoTime()}").apply { mkdirs() }
        try {
            val manager = WindowsDeviceProfileManager(storageFile = File(tmpDir, "device_profiles.json"))
            manager.setManualEqProfile("Flat")
            manager.bindDevice(
                DesktopDeviceAudioBinding(
                    deviceKey = "bt:Sony WH-1000XM5",
                    deviceName = "Sony WH-1000XM5",
                    eqProfileName = "Bass Boost",
                    userProfileId = "p1",
                    locutorEnabled = true,
                    locutorVoice = "Microsoft Helena",
                ),
            )
            manager.bindDevice(
                DesktopDeviceAudioBinding(
                    deviceKey = "wired:USB DAC",
                    deviceName = "USB DAC",
                    eqProfileName = "Acoustic",
                    userProfileId = "p1",
                    locutorEnabled = false,
                ),
            )

            val btOnly = listOf(
                DesktopOutputDevice("bt:Sony WH-1000XM5", "Sony WH-1000XM5", DesktopOutputDeviceType.BLUETOOTH, isDefault = true),
            )
            assertEquals("Bass Boost", manager.resolveActiveEqProfile(btOnly))

            val wiredAndBt = listOf(
                DesktopOutputDevice("bt:Sony WH-1000XM5", "Sony WH-1000XM5", DesktopOutputDeviceType.BLUETOOTH, isDefault = false),
                DesktopOutputDevice("wired:USB DAC", "USB DAC", DesktopOutputDeviceType.WIRED_OR_USB, isDefault = true),
            )
            assertEquals("Acoustic", manager.resolveActiveEqProfile(wiredAndBt))

            // Disconnect both -> restores manual profile
            val speakersOnly = listOf(
                DesktopOutputDevice("speaker:Realtek", "Realtek Speakers", DesktopOutputDeviceType.SPEAKER, isDefault = true),
            )
            assertEquals("Flat", manager.resolveActiveEqProfile(speakersOnly))

            // Verify persistence across reload
            val reloaded = WindowsDeviceProfileManager(storageFile = File(tmpDir, "device_profiles.json"))
            assertEquals(2, reloaded.bindings.value.size)
            assertNotEquals(null, reloaded.bindingFor("bt:Sony WH-1000XM5"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun windowsNativeBridgeDegradesGracefullyOnNonWindows() {
        val bridge = WindowsNativeBridge()
        val devices = bridge.listAudioOutputDevices()
        assertTrue("Device list must never throw and return a valid list", devices.size >= 0)
        if (!AppPaths.isWindows) {
            assertFalse("Windows Hello must report unavailable on non-Windows", bridge.isWindowsHelloAvailable())
        }
    }
}
