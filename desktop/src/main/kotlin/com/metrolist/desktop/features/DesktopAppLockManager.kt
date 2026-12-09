package com.metrolist.desktop.features

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

@Serializable
data class DesktopSecurityState(
    val pinEnabled: Boolean = false,
    val pinSalt: String = "",
    val pinHash: String = "",
    val windowsHelloEnabled: Boolean = false,
    val failedAttempts: Int = 0,
    val lockedUntilMs: Long = 0L,
    val guestModeEnabled: Boolean = false,
    val privateSessionEnabled: Boolean = false,
)

// Gestiona el bloqueo por PIN (4-8 dígitos con sal SHA-256 y espera progresiva), Windows Hello, modo invitado y sesión privada.
class DesktopAppLockManager(
    private val storageFile: File,
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val rng = SecureRandom()

    private val _state = MutableStateFlow(DesktopSecurityState())
    val state: StateFlow<DesktopSecurityState> = _state.asStateFlow()

    init {
        load()
    }

    fun isValidPin(pin: String): Boolean =
        pin.length in MIN_PIN..MAX_PIN && pin.all { it in '0'..'9' }

    fun isLockEnabled(): Boolean = _state.value.pinEnabled || _state.value.windowsHelloEnabled
    fun isGuestMode(): Boolean = _state.value.guestModeEnabled
    fun isPrivateSession(): Boolean = _state.value.privateSessionEnabled

    fun setPin(pin: String): Boolean {
        if (!isValidPin(pin)) return false
        val saltBytes = ByteArray(16).also { rng.nextBytes(it) }
        val salt = Base64.getEncoder().encodeToString(saltBytes)
        val hash = hashPin(pin, salt)
        _state.value = _state.value.copy(
            pinEnabled = true,
            pinSalt = salt,
            pinHash = hash,
            failedAttempts = 0,
            lockedUntilMs = 0L,
        )
        save()
        return true
    }

    fun clearPin() {
        _state.value = _state.value.copy(
            pinEnabled = false,
            pinSalt = "",
            pinHash = "",
            failedAttempts = 0,
            lockedUntilMs = 0L,
        )
        save()
    }

    fun setWindowsHelloEnabled(enabled: Boolean) {
        _state.value = _state.value.copy(windowsHelloEnabled = enabled)
        save()
    }

    fun setGuestMode(enabled: Boolean) {
        _state.value = _state.value.copy(guestModeEnabled = enabled)
        save()
    }

    fun setPrivateSession(enabled: Boolean) {
        _state.value = _state.value.copy(privateSessionEnabled = enabled)
        save()
    }

    fun remainingLockoutMs(nowMs: Long = System.currentTimeMillis()): Long =
        (_state.value.lockedUntilMs - nowMs).coerceAtLeast(0L)

    fun verifyPin(pin: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val cur = _state.value
        if (!cur.pinEnabled) return true
        if (remainingLockoutMs(nowMs) > 0L) return false
        val ok = hashPin(pin, cur.pinSalt) == cur.pinHash
        if (ok) {
            _state.value = cur.copy(failedAttempts = 0, lockedUntilMs = 0L)
            save()
            return true
        }
        val fails = cur.failedAttempts + 1
        val lockUntil = if (fails >= FAILS_BEFORE_WAIT) {
            val step = (fails - FAILS_BEFORE_WAIT).coerceAtMost(4)
            val wait = (BASE_WAIT_MS * (1L shl step)).coerceAtMost(MAX_WAIT_MS)
            nowMs + wait
        } else {
            0L
        }
        _state.value = cur.copy(failedAttempts = fails, lockedUntilMs = lockUntil)
        save()
        return false
    }

    private fun hashPin(pin: String, salt: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        val bytes = md.digest("$salt:$pin".toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(bytes)
    }

    private fun load() {
        if (!storageFile.exists()) return
        runCatching {
            _state.value = json.decodeFromString<DesktopSecurityState>(storageFile.readText())
        }
    }

    private fun save() {
        runCatching {
            storageFile.parentFile?.mkdirs()
            storageFile.writeText(json.encodeToString(_state.value))
        }
    }

    companion object {
        const val MIN_PIN = 4
        const val MAX_PIN = 8
        const val FAILS_BEFORE_WAIT = 5
        const val BASE_WAIT_MS = 30_000L
        const val MAX_WAIT_MS = 300_000L
    }
}
