package com.metrolist.desktop.features

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@Serializable
data class DesktopProfile(
    val id: String,
    val name: String,
    val createdAtMs: Long = System.currentTimeMillis(),
)

@Serializable
private data class ProfilesRegistry(
    val activeId: String = DEFAULT_ID,
    val profiles: List<DesktopProfile> = listOf(DesktopProfile(DEFAULT_ID, "Perfil 1")),
) {
    companion object {
        const val DEFAULT_ID = "p1"
    }
}

// Gestiona perfiles independientes en escritorio (intercambio de BD, preferencias, cola, alias y transferencia ZIP).
class DesktopProfileManager(
    private val rootDir: File,
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val registryFile = File(rootDir, "profiles_registry.json")
    private val profilesDir = File(rootDir, "profiles").apply { mkdirs() }

    private val profileFiles = listOf(
        "song.db",
        "song.db-wal",
        "song.db-shm",
        "settings.preferences_pb",
        "artist_aliases.json",
        "queue_snapshot.json",
    )

    private val _profiles = MutableStateFlow<List<DesktopProfile>>(emptyList())
    val profiles: StateFlow<List<DesktopProfile>> = _profiles.asStateFlow()

    private val _activeProfile = MutableStateFlow(DesktopProfile("p1", "Perfil 1"))
    val activeProfile: StateFlow<DesktopProfile> = _activeProfile.asStateFlow()

    init {
        loadRegistry()
    }

    fun createProfile(name: String): DesktopProfile {
        val clean = name.trim().ifBlank { "Perfil ${_profiles.value.size + 1}" }
        val profile = DesktopProfile(
            id = "p_${UUID.randomUUID().toString().take(8)}",
            name = clean,
        )
        File(profilesDir, profile.id).mkdirs()
        _profiles.value = _profiles.value + profile
        saveRegistry()
        return profile
    }

    fun renameProfile(id: String, newName: String): Boolean {
        val clean = newName.trim()
        if (clean.isBlank()) return false
        val updated = _profiles.value.map { if (it.id == id) it.copy(name = clean) else it }
        if (updated == _profiles.value) return false
        _profiles.value = updated
        if (_activeProfile.value.id == id) {
            _activeProfile.value = _activeProfile.value.copy(name = clean)
        }
        saveRegistry()
        return true
    }

    // Guarda los archivos del perfil activo en su carpeta y restaura los del perfil destino.
    fun switchProfile(targetId: String): Boolean {
        val target = _profiles.value.firstOrNull { it.id == targetId } ?: return false
        val current = _activeProfile.value
        if (current.id == target.id) return true

        val currentStore = File(profilesDir, current.id).apply { mkdirs() }
        val targetStore = File(profilesDir, target.id).apply { mkdirs() }

        for (rel in profileFiles) {
            val live = File(rootDir, rel)
            val archived = File(currentStore, rel)
            if (live.exists()) {
                live.copyTo(archived, overwrite = true)
                live.delete()
            } else if (archived.exists()) {
                archived.delete()
            }
        }

        for (rel in profileFiles) {
            val archived = File(targetStore, rel)
            val live = File(rootDir, rel)
            if (archived.exists()) {
                archived.copyTo(live, overwrite = true)
            }
        }

        _activeProfile.value = target
        saveRegistry()
        return true
    }

    fun deleteProfile(id: String): Boolean {
        if (_profiles.value.size <= 1) return false
        if (_activeProfile.value.id == id) {
            val fallback = _profiles.value.firstOrNull { it.id != id } ?: return false
            if (!switchProfile(fallback.id)) return false
        }
        _profiles.value = _profiles.value.filterNot { it.id == id }
        File(profilesDir, id).deleteRecursively()
        saveRegistry()
        return true
    }

    // Exporta un perfil completo a un archivo .miliprofile (ZIP) para transferirlo a otro equipo.
    fun exportProfile(profileId: String, outputFile: File): Boolean {
        if (_profiles.value.none { it.id == profileId }) return false
        val sourceDir = if (_activeProfile.value.id == profileId) rootDir else File(profilesDir, profileId)
        return runCatching {
            outputFile.parentFile?.mkdirs()
            ZipOutputStream(FileOutputStream(outputFile)).use { zos ->
                for (rel in profileFiles) {
                    val f = File(sourceDir, rel)
                    if (!f.exists() || !f.isFile) continue
                    zos.putNextEntry(ZipEntry(rel))
                    FileInputStream(f).use { it.copyTo(zos) }
                    zos.closeEntry()
                }
                zos.putNextEntry(ZipEntry("profile_meta.json"))
                val meta = _profiles.value.first { it.id == profileId }
                zos.write(json.encodeToString(meta).toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            true
        }.getOrDefault(false)
    }

    // Importa un archivo .miliprofile como un nuevo perfil independiente.
    fun importProfile(bundleFile: File, customName: String? = null): DesktopProfile? {
        if (!bundleFile.exists()) return null
        return runCatching {
            val profile = createProfile(customName?.takeIf { it.isNotBlank() } ?: bundleFile.nameWithoutExtension)
            val targetDir = File(profilesDir, profile.id).apply { mkdirs() }
            ZipInputStream(FileInputStream(bundleFile)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val name = File(entry.name).name
                    if (!entry.isDirectory && name in profileFiles) {
                        FileOutputStream(File(targetDir, name)).use { out -> zis.copyTo(out) }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
            profile
        }.getOrNull()
    }

    private fun loadRegistry() {
        val reg = if (registryFile.exists()) {
            runCatching { json.decodeFromString<ProfilesRegistry>(registryFile.readText()) }.getOrNull()
        } else {
            null
        } ?: ProfilesRegistry()
        val list = reg.profiles.ifEmpty { listOf(DesktopProfile("p1", "Perfil 1")) }
        _profiles.value = list
        _activeProfile.value = list.firstOrNull { it.id == reg.activeId } ?: list.first()
        if (!registryFile.exists()) saveRegistry()
    }

    private fun saveRegistry() {
        runCatching {
            rootDir.mkdirs()
            val reg = ProfilesRegistry(
                activeId = _activeProfile.value.id,
                profiles = _profiles.value,
            )
            registryFile.writeText(json.encodeToString(reg))
        }
    }
}
