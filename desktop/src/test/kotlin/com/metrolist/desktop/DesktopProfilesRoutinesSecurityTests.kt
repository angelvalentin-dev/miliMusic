package com.metrolist.desktop

import com.metrolist.desktop.features.DesktopAppLockManager
import com.metrolist.desktop.features.DesktopProfileManager
import com.metrolist.desktop.features.DesktopRoutine
import com.metrolist.desktop.features.DesktopRoutineAction
import com.metrolist.desktop.features.DesktopRoutineCondition
import com.metrolist.desktop.features.DesktopRoutineContext
import com.metrolist.desktop.features.DesktopRoutineEngine
import com.metrolist.desktop.features.DesktopSecureBackup
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalTime

class DesktopProfilesRoutinesSecurityTests {

    @Test
    fun profileManagerCreatesSwitchesTransfersAndProtectsLastProfile() {
        val root = File(System.getProperty("java.io.tmpdir"), "milimusic_prof_${System.nanoTime()}").apply { mkdirs() }
        try {
            val mgr = DesktopProfileManager(root)
            assertEquals(1, mgr.profiles.value.size)
            val p1 = mgr.activeProfile.value
            File(root, "song.db").writeText("DB_PROFILE_1")

            val p2 = mgr.createProfile("Trabajo")
            assertEquals(2, mgr.profiles.value.size)

            assertTrue(mgr.switchProfile(p2.id))
            assertEquals(p2.id, mgr.activeProfile.value.id)
            File(root, "song.db").writeText("DB_PROFILE_2")

            // Switch back to p1 and verify its DB was restored
            assertTrue(mgr.switchProfile(p1.id))
            assertEquals("DB_PROFILE_1", File(root, "song.db").readText())

            // Export & import profile transfer bundle
            val bundle = File(root, "trabajo.miliprofile")
            assertTrue(mgr.exportProfile(p2.id, bundle))
            assertTrue(bundle.exists() && bundle.length() > 0)
            val imported = mgr.importProfile(bundle, "Trabajo Copia")
            assertNotNull(imported)
            assertEquals(3, mgr.profiles.value.size)

            // Deleting profiles down to 1 must succeed, deleting the last must fail
            assertTrue(mgr.deleteProfile(imported!!.id))
            assertTrue(mgr.deleteProfile(p2.id))
            assertFalse(mgr.deleteProfile(p1.id))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun routineEngineMatchesTimeWifiAudioDeviceAndForegroundApp() {
        val root = File(System.getProperty("java.io.tmpdir"), "milimusic_rout_${System.nanoTime()}").apply { mkdirs() }
        try {
            val engine = DesktopRoutineEngine(File(root, "routines.json"))
            val r1 = DesktopRoutine(
                id = "r_work",
                name = "Trabajo en VS Code",
                enabled = true,
                conditions = listOf(
                    DesktopRoutineCondition.TimeRange(startMinute = 9 * 60, endMinute = 18 * 60),
                    DesktopRoutineCondition.WifiSsid("OficinaWiFi"),
                    DesktopRoutineCondition.ForegroundApp("Code.exe"),
                ),
                actions = listOf(
                    DesktopRoutineAction.SetEqPreset("Acoustic"),
                    DesktopRoutineAction.SetNightMode(false),
                ),
            )
            val r2 = DesktopRoutine(
                id = "r_bt",
                name = "Audífonos Bluetooth",
                enabled = true,
                conditions = listOf(DesktopRoutineCondition.AudioDeviceKey("bt:Sony WH-1000XM5")),
                actions = listOf(DesktopRoutineAction.EnableSpatial8D(true)),
            )
            engine.saveRoutine(r1)
            engine.saveRoutine(r2)

            val ctx = DesktopRoutineContext(
                now = LocalTime.of(11, 30),
                wifiSsid = "OficinaWiFi",
                foregroundProcess = "Code.exe",
                connectedDeviceKeys = setOf("bt:Sony WH-1000XM5"),
            )
            val matched = engine.evaluate(ctx)
            assertEquals(2, matched.size)

            val nightCtx = ctx.copy(now = LocalTime.of(22, 0), connectedDeviceKeys = emptySet())
            assertTrue(engine.evaluate(nightCtx).isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun appLockValidatesPinEnforcesLockoutAndSupportsGuestAndPrivateSession() {
        val root = File(System.getProperty("java.io.tmpdir"), "milimusic_lock_${System.nanoTime()}").apply { mkdirs() }
        try {
            val lock = DesktopAppLockManager(File(root, "lock.json"))
            assertFalse(lock.isValidPin("12"))
            assertTrue(lock.isValidPin("2580"))

            assertTrue(lock.setPin("2580"))
            assertTrue(lock.isLockEnabled())
            assertTrue(lock.verifyPin("2580"))

            // 5 consecutive failures trigger lockout
            repeat(5) { assertFalse(lock.verifyPin("0000")) }
            assertTrue("Lockout cooldown must be active after 5 failures", lock.remainingLockoutMs() > 0L)

            lock.setGuestMode(true)
            assertTrue(lock.isGuestMode())
            lock.setPrivateSession(true)
            assertTrue(lock.isPrivateSession())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun secureBackupEncryptsDecryptsAndRejectsWrongPassword() {
        val payload = "miliMusic full backup payload 2026".toByteArray(Charsets.UTF_8)
        val encrypted = DesktopSecureBackup.encrypt(payload, "ClaveSegura!2026")
        assertFalse(payload.contentEquals(encrypted))

        val decrypted = DesktopSecureBackup.decrypt(encrypted, "ClaveSegura!2026")
        assertNotNull(decrypted)
        assertArrayEquals(payload, decrypted)

        val wrong = DesktopSecureBackup.decrypt(encrypted, "ClaveIncorrecta")
        assertNull("Wrong password must fail authentication tag check", wrong)
    }
}
