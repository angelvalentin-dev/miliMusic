package com.metrolist.desktop.features

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.sound.sampled.AudioFileFormat
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import kotlin.math.PI
import kotlin.math.sin

@Serializable
data class LocalCustomTag(
    val filePath: String,
    val title: String,
    val artistName: String,
    val albumName: String = "",
)

data class DesktopLocalTrack(
    val filePath: String,
    val title: String,
    val artistName: String,
    val albumName: String,
    val sizeBytes: Long,
)

// Escáner de música local y almacén de etiquetas personalizadas para escritorio.
class DesktopLocalMusicScanner(
    private val tagStoreFile: File,
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val supportedExt = setOf("mp3", "flac", "wav", "ogg", "m4a", "opus", "aac", "wma")
    private val tags = mutableMapOf<String, LocalCustomTag>()

    init {
        if (tagStoreFile.exists()) {
            runCatching {
                json.decodeFromString<List<LocalCustomTag>>(tagStoreFile.readText()).forEach {
                    tags[it.filePath] = it
                }
            }
        }
    }

    fun scanFolder(folder: File): List<DesktopLocalTrack> {
        if (!folder.exists() || !folder.isDirectory) return emptyList()
        return folder.walkTopDown()
            .filter { it.isFile && it.extension.lowercase() in supportedExt }
            .map { file ->
                val custom = tags[file.absolutePath]
                DesktopLocalTrack(
                    filePath = file.absolutePath,
                    title = custom?.title?.ifBlank { file.nameWithoutExtension } ?: file.nameWithoutExtension,
                    artistName = custom?.artistName?.ifBlank { "Artista local" } ?: "Artista local",
                    albumName = custom?.albumName?.ifBlank { file.parentFile?.name.orEmpty() } ?: file.parentFile?.name.orEmpty(),
                    sizeBytes = file.length(),
                )
            }
            .sortedBy { it.title.lowercase() }
            .toList()
    }

    fun saveCustomTag(filePath: String, title: String, artist: String, album: String) {
        tags[filePath] = LocalCustomTag(filePath, title.trim(), artist.trim(), album.trim())
        runCatching {
            tagStoreFile.parentFile?.mkdirs()
            tagStoreFile.writeText(json.encodeToString(tags.values.toList()))
        }
    }
}

// Exportador de clips de audio WAV con recorte exacto por rango de milisegundos.
object DesktopAudioClipExporter {
    fun writeTestToneWav(file: File, durationMs: Long, sampleRate: Int = 44100, freqHz: Double = 440.0) {
        val frames = ((sampleRate.toLong() * durationMs) / 1000L).toInt().coerceAtLeast(1)
        val pcm = ByteArray(frames * 4)
        val bb = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val s = (sin(2.0 * PI * freqHz * i / sampleRate) * 16000.0).toInt().toShort()
            bb.putShort(s)
            bb.putShort(s)
        }
        val format = AudioFormat(sampleRate.toFloat(), 16, 2, true, false)
        file.parentFile?.mkdirs()
        AudioInputStream(pcm.inputStream(), format, frames.toLong()).use { ais ->
            AudioSystem.write(ais, AudioFileFormat.Type.WAVE, file)
        }
    }

    fun exportWavClip(sourceWav: File, outputWav: File, startMs: Long, endMs: Long): Boolean {
        if (!sourceWav.exists() || endMs <= startMs) return false
        return runCatching {
            AudioSystem.getAudioInputStream(sourceWav).use { input ->
                val format = input.format
                val bytesPerFrame = format.frameSize
                val startFrame = ((format.frameRate * startMs) / 1000.0).toLong().coerceAtLeast(0L)
                val endFrame = ((format.frameRate * endMs) / 1000.0).toLong().coerceAtLeast(startFrame + 1L)
                val framesToCopy = (endFrame - startFrame).coerceAtMost(input.frameLength - startFrame)
                if (framesToCopy <= 0L) return false

                var toSkip = startFrame * bytesPerFrame
                while (toSkip > 0L) {
                    val skipped = input.skip(toSkip)
                    if (skipped <= 0L) break
                    toSkip -= skipped
                }

                val targetBytes = (framesToCopy * bytesPerFrame).toInt()
                val buf = ByteArray(targetBytes)
                var offset = 0
                while (offset < targetBytes) {
                    val r = input.read(buf, offset, targetBytes - offset)
                    if (r < 0) break
                    offset += r
                }
                outputWav.parentFile?.mkdirs()
                AudioInputStream(buf.inputStream(0, offset), format, (offset / bytesPerFrame).toLong()).use { clipped ->
                    FileOutputStream(outputWav).use { fos ->
                        AudioSystem.write(clipped, AudioFileFormat.Type.WAVE, fos)
                    }
                }
                true
            }
        }.getOrDefault(false)
    }
}
