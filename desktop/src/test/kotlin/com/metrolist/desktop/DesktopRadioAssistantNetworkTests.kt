package com.metrolist.desktop

import com.metrolist.desktop.features.DesktopHazardDetector
import com.metrolist.desktop.features.DesktopLinkedDevice
import com.metrolist.desktop.features.DesktopLuaAssistant
import com.metrolist.desktop.features.DesktopPersonalRadioEngine
import com.metrolist.desktop.features.DesktopQrGenerator
import com.metrolist.desktop.features.DesktopRemoteControlServer
import com.metrolist.desktop.features.DesktopTogetherMix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URI
import kotlin.math.PI
import kotlin.math.sin

class DesktopRadioAssistantNetworkTests {

    @Test
    fun luaAssistantExecutesLuaCommandsAndInterpretsSpanishVoiceIntents() {
        val executed = mutableListOf<String>()
        val assistant = DesktopLuaAssistant(onAction = { action, arg -> executed += "$action:$arg" })

        val evalResult = assistant.runLuaScript("mili_accion('pausar', '') ; return 'ok'")
        assertEquals("ok", evalResult)
        assertTrue(executed.contains("pausar:"))

        val intent = assistant.interpretCommand("siguiente canción")
        assertEquals("next", intent.action)
        val volIntent = assistant.interpretCommand("subir volumen")
        assertEquals("volume_up", volIntent.action)
        val spatialIntent = assistant.interpretCommand("activar audio 8d")
        assertEquals("spatial_8d_on", spatialIntent.action)
    }

    @Test
    fun personalRadioGeneratesSpanishAnnouncementsAndRankingShowScripts() {
        val intro = DesktopPersonalRadioEngine.buildTransitionScript(
            previousTitle = "Bohemian Rhapsody",
            nextTitle = "Starlight",
            nextArtist = "Muse",
        )
        assertTrue(intro.contains("Starlight"))
        assertTrue(intro.contains("Muse"))

        val ranking = DesktopPersonalRadioEngine.buildRankingCountdownScript(
            listOf("Canción A" to "Artista 1", "Canción B" to "Artista 2"),
        )
        assertTrue(ranking.contains("Canción A"))
        assertTrue(ranking.contains("número 1"))
    }

    @Test
    fun hazardDetectorFlagsLoudAlarmBurstAndIgnoresQuietNoise() {
        val detector = DesktopHazardDetector(sampleRate = 16000, sensitivity = 0.7f)
        val quiet = ShortArray(1600) { 10 }
        assertFalse(detector.analyzeFrame(quiet).triggered)

        val loudSiren = ShortArray(3200) { i ->
            (sin(2.0 * PI * 1200.0 * i / 16000.0) * 28000.0).toInt().toShort()
        }
        var triggered = false
        repeat(4) {
            if (detector.analyzeFrame(loudSiren).triggered) triggered = true
        }
        assertTrue("Loud sustained alarm tone must trigger hazard alert", triggered)
    }

    @Test
    fun qrGeneratorAndRemoteControlServerAuthenticateWithPin() {
        val device = DesktopLinkedDevice(id = "d1", name = "PC Estudio", host = "127.0.0.1", port = 45678, pin = "4321")
        val qr = DesktopQrGenerator.generateMatrix(device.toPairingUri(), size = 64)
        assertEquals(64, qr.width)
        assertEquals(64, qr.height)

        var lastCommand: String? = null
        val server = DesktopRemoteControlServer(pin = "4321", onCommand = { cmd -> lastCommand = cmd })
        val port = server.start(port = 0)
        assertTrue(port > 0)
        try {
            // Wrong PIN -> 401
            val badConn = URI("http://127.0.0.1:$port/cmd?action=play&pin=0000").toURL().openConnection() as HttpURLConnection
            assertEquals(401, badConn.responseCode)

            // Valid PIN -> 200 and dispatches command
            val okConn = URI("http://127.0.0.1:$port/cmd?action=next&pin=4321").toURL().openConnection() as HttpURLConnection
            assertEquals(200, okConn.responseCode)
            assertEquals("next", lastCommand)
        } finally {
            server.stop()
        }
    }

    @Test
    fun togetherMixInterleavesTwoLibrariesWithoutDuplicates() {
        val mix = DesktopTogetherMix.merge(
            listA = listOf("s1", "s2", "s3"),
            listB = listOf("s2", "s4", "s5"),
        )
        assertEquals(listOf("s1", "s2", "s4", "s3", "s5"), mix)
        assertNotNull(mix)
    }
}
