package com.metrolist.desktop

import com.metrolist.desktop.audio.DesktopAudioDspChain
import com.metrolist.desktop.audio.VlcPcmAudioPipeline
import com.metrolist.desktop.features.DesktopHazardDetector
import com.metrolist.desktop.features.DesktopRemoteControlServer
import com.metrolist.desktop.features.DesktopRoutine
import com.metrolist.desktop.features.DesktopRoutineAction
import com.metrolist.desktop.features.DesktopRoutineCondition
import com.metrolist.desktop.features.DesktopRoutineContext
import com.metrolist.desktop.features.DesktopRoutineEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.time.LocalTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class DesktopLogicalAuditRegressionTests {

    @Test
    fun singleInstanceGuardQueuesPendingActivationBeforeCallbackRegistered() {
        val dir = Files.createTempDirectory("milimusic-single-inst").toFile()
        val guard1 = SingleInstanceGuard.tryAcquire(dir = dir, useOsMutex = false)
        assertNotNull("La primera instancia debe adquirir el bloqueo", guard1)

        // Segunda instancia intenta abrir antes de que Compose registre setOnActivate
        val guard2 = SingleInstanceGuard.tryAcquire(dir = dir, useOsMutex = false)
        assertNull("La segunda instancia debe ser rechazada", guard2)

        // Dar breve margen para que el hilo listener reciba CMD_SHOW
        Thread.sleep(150)

        val activated = CountDownLatch(1)
        guard1!!.setOnActivate { activated.countDown() }
        assertTrue(
            "La activación pendiente recibida durante el arranque debe dispararse al registrar setOnActivate",
            activated.await(1500, TimeUnit.MILLISECONDS),
        )

        guard1.close()
        val guard3 = SingleInstanceGuard.tryAcquire(dir = dir, useOsMutex = false)
        assertNotNull("Tras cerrar la primera instancia, una nueva instancia debe poder abrir", guard3)
        guard3?.close()
    }

    @Test
    fun routineEngineEdgeTriggeredDoesNotSpamRepeatedTriggers() {
        val dir = Files.createTempDirectory("milimusic-routine-edge").toFile()
        val engine = DesktopRoutineEngine(dir.resolve("routines.json"))
        engine.saveRoutine(
            DesktopRoutine(
                id = "r_night",
                name = "Noche",
                conditions = listOf(DesktopRoutineCondition.TimeRange(22 * 60, 6 * 60)),
                actions = listOf(DesktopRoutineAction.SetNightMode(true)),
            ),
        )

        val ctxMatch = DesktopRoutineContext(now = LocalTime.of(23, 0))
        val first = engine.evaluateEdgeTriggered(ctxMatch)
        assertEquals("Debe dispararse la primera vez que se cumple", 1, first.size)

        val second = engine.evaluateEdgeTriggered(ctxMatch)
        assertEquals("No debe repetirse mientras la condición siga activa", 0, second.size)

        val ctxNoMatch = DesktopRoutineContext(now = LocalTime.of(12, 0))
        assertEquals(0, engine.evaluateEdgeTriggered(ctxNoMatch).size)

        val third = engine.evaluateEdgeTriggered(ctxMatch)
        assertEquals("Debe volver a dispararse tras salir y entrar de nuevo en la condición", 1, third.size)
    }

    @Test
    fun vlcPcmPipelineAppliesVolumeAndMuteSafely() {
        val dsp = DesktopAudioDspChain()
        val samples = shortArrayOf(10000, -10000, 20000, -20000)
        VlcPcmAudioPipeline.applyGainToPcm(samples, samples.size, volumeScale = 0.5f, muted = false)
        assertEquals(5000, samples[0].toInt())
        assertEquals(-5000, samples[1].toInt())

        VlcPcmAudioPipeline.applyGainToPcm(samples, samples.size, volumeScale = 1.0f, muted = true)
        assertTrue(samples.all { it.toInt() == 0 })
        assertNotNull(dsp)
    }

    @Test
    fun remoteControlServerEscapesJsonAndReleasesExecutorOnStop() {
        val received = AtomicInteger(0)
        val server = DesktopRemoteControlServer(pin = "1234", onCommand = { received.incrementAndGet() })
        val port = server.start(port = 0, advertiseMdns = false)
        assertTrue(port > 0)

        val conn = URL("http://127.0.0.1:$port/cmd?pin=1234&action=play%22test").openConnection() as HttpURLConnection
        assertEquals(200, conn.responseCode)
        val body = conn.inputStream.bufferedReader().readText()
        assertFalse("La respuesta JSON no debe contener comillas sin escapar", body.contains("\"play\"test\""))
        assertTrue(body.contains("\\\""))
        assertEquals(1, received.get())

        server.stop()
        assertEquals(0, server.boundPort)
    }

    @Test
    fun hazardDetectorCooldownPreventsAlertFlood() {
        val detector = DesktopHazardDetector(sampleRate = 16000, sensitivity = 0.9f)
        val loud = ShortArray(800) { i ->
            if ((i / 8) % 2 == 0) 24000 else -24000
        }
        assertFalse(detector.shouldEmitAlert(nowMs = 1000L, triggered = false, cooldownMs = 10_000L))
        assertTrue(detector.shouldEmitAlert(nowMs = 1000L, triggered = true, cooldownMs = 10_000L))
        assertFalse("Debe respetar cooldown de 10s", detector.shouldEmitAlert(nowMs = 5000L, triggered = true, cooldownMs = 10_000L))
        assertTrue("Tras el cooldown debe permitir nueva alerta", detector.shouldEmitAlert(nowMs = 12_000L, triggered = true, cooldownMs = 10_000L))
        assertNotNull(detector.analyzeFrame(loud))
    }
}
