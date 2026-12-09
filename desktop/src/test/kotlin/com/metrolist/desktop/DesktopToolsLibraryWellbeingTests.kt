package com.metrolist.desktop

import com.metrolist.desktop.db.ArtistRef
import com.metrolist.desktop.db.DesktopSong
import com.metrolist.desktop.features.DesktopAbRepeat
import com.metrolist.desktop.features.DesktopAudioClipExporter
import com.metrolist.desktop.features.DesktopDuplicateFinder
import com.metrolist.desktop.features.DesktopHearingCareTracker
import com.metrolist.desktop.features.DesktopLocalMusicScanner
import com.metrolist.desktop.features.DesktopProductivityStore
import com.metrolist.desktop.features.DesktopRecycleBin
import com.metrolist.desktop.features.DesktopSettingsHistory
import com.metrolist.desktop.features.DesktopSkipLearning
import com.metrolist.desktop.features.DesktopSmartListsEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DesktopToolsLibraryWellbeingTests {

    @Test
    fun localMusicScannerFindsAudioFilesAndPersistsCustomTags() {
        val dir = File(System.getProperty("java.io.tmpdir"), "milimusic_local_${System.nanoTime()}").apply { mkdirs() }
        try {
            val mp3 = File(dir, "01 - Track Demo.mp3").apply { writeBytes(ByteArray(32)) }
            File(dir, "notes.txt").writeText("ignore me")
            val scanner = DesktopLocalMusicScanner(File(dir, "tags.json"))
            val found = scanner.scanFolder(dir)
            assertEquals(1, found.size)
            assertEquals("01 - Track Demo", found.first().title)

            scanner.saveCustomTag(mp3.absolutePath, title = "Mi Canción", artist = "Artista Local", album = "Álbum 1")
            val rescanned = scanner.scanFolder(dir)
            assertEquals("Mi Canción", rescanned.first().title)
            assertEquals("Artista Local", rescanned.first().artistName)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun audioClipExporterCutsExactTimeWindowFromWav() {
        val dir = File(System.getProperty("java.io.tmpdir"), "milimusic_clip_${System.nanoTime()}").apply { mkdirs() }
        try {
            val src = File(dir, "source.wav")
            val dst = File(dir, "clip.wav")
            // 2 seconds stereo 44100 Hz PCM16
            DesktopAudioClipExporter.writeTestToneWav(src, durationMs = 2000L, sampleRate = 44100, freqHz = 440.0)
            val ok = DesktopAudioClipExporter.exportWavClip(src, dst, startMs = 500L, endMs = 1500L)
            assertTrue("Clip export must succeed", ok)
            assertTrue("Clip file must exist", dst.exists())
            // 1 second of 44100 Hz stereo 16-bit = 176400 bytes + 44 header = 176444 bytes
            assertEquals(176444L, dst.length())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun duplicateFinderRecycleBinAndSettingsHistoryWorkEndToEnd() {
        val dir = File(System.getProperty("java.io.tmpdir"), "milimusic_maint_${System.nanoTime()}").apply { mkdirs() }
        try {
            val songs = listOf(
                DesktopSong(id = "1", title = "Starlight", artists = listOf(ArtistRef("m", "Muse")), duration = 240),
                DesktopSong(id = "2", title = "starlight ", artists = listOf(ArtistRef("m", "MUSE")), duration = 241),
                DesktopSong(id = "3", title = "Uprising", artists = listOf(ArtistRef("m", "Muse")), duration = 300),
            )
            val dupGroups = DesktopDuplicateFinder.findDuplicates(songs)
            assertEquals(1, dupGroups.size)
            assertEquals(2, dupGroups.first().songs.size)

            val bin = DesktopRecycleBin(File(dir, "bin.json"))
            bin.moveToTrash(itemType = "song", itemId = "2", label = "Starlight - Muse", payloadJson = "{}")
            assertEquals(1, bin.items.value.size)
            val restored = bin.restore("2")
            assertNotNull(restored)
            assertEquals(0, bin.items.value.size)

            val history = DesktopSettingsHistory(File(dir, "history.json"))
            history.recordChange("spatial8D", "false", "true")
            assertEquals(1, history.entries.value.size)
            assertEquals("false", history.entries.value.first().oldValue)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun abRepeatSkipLearningSmartListsHearingCareAndProductivityStoreWork() {
        val dir = File(System.getProperty("java.io.tmpdir"), "milimusic_prod_${System.nanoTime()}").apply { mkdirs() }
        try {
            val ab = DesktopAbRepeat()
            ab.setPointA(10_000L)
            ab.setPointB(20_000L)
            assertTrue(ab.isActive())
            assertTrue(ab.shouldLoopBack(20_100L))
            assertFalse(ab.shouldLoopBack(15_000L))

            val skip = DesktopSkipLearning(File(dir, "skips.json"))
            repeat(3) { skip.recordEarlySkip("song_bad") }
            assertTrue("Song skipped 3 times early must be deprioritized", skip.shouldDeprioritize("song_bad"))

            val songs = listOf(
                DesktopSong(id = "a", title = "Fav", artists = listOf(ArtistRef("a", "A")), liked = true, totalPlayTime = 900_000L),
                DesktopSong(id = "b", title = "Forgotten", artists = listOf(ArtistRef("b", "B")), liked = false, totalPlayTime = 10_000L),
            )
            val smart = DesktopSmartListsEngine.buildSmartLists(songs)
            assertTrue(smart.any { it.id == "most_played" && it.songs.first().id == "a" })

            val hearing = DesktopHearingCareTracker(File(dir, "hearing.json"))
            hearing.addListeningSeconds(seconds = 3600, volumeFraction = 0.85f)
            assertTrue(hearing.dailyMinutes() >= 60)
            assertTrue("High volume for 60 min should warn", hearing.isWarningActive())

            val prod = DesktopProductivityStore(File(dir, "productivity.json"))
            prod.addBookmark(songId = "a", title = "Solo", positionMs = 45_000L)
            prod.addDiaryEntry(songId = "a", note = "Buen día de estudio")
            prod.addTimeCapsule(title = "Fin de semestre", songIds = listOf("a"), unlockAtEpochMs = System.currentTimeMillis() + 86_400_000L)
            prod.addDedication(recipient = "Amigo", songTitle = "Fav", message = "Para ti")
            prod.addPlaylistFolder(name = "Estudio", playlistIds = listOf("pl1"))
            assertEquals(1, prod.state.value.bookmarks.size)
            assertEquals(1, prod.state.value.diaryEntries.size)
            assertEquals(1, prod.state.value.timeCapsules.size)
            assertEquals(1, prod.state.value.dedications.size)
            assertEquals(1, prod.state.value.playlistFolders.size)
        } finally {
            dir.deleteRecursively()
        }
    }
}
