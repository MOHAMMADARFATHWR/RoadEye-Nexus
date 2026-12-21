package com.example

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * Optional, purely on-device Text-to-Speech callout engine for critical driving safety events.
 * Initializes lazily only when enabled by the user and enforces per-alert cooldowns.
 */
class SafetyVoiceAlerter(context: Context) {

    private val appContext = context.applicationContext
    private val lock = Any()
    private var tts: TextToSpeech? = null
    private var isReady: Boolean = false
    private var isEnabled: Boolean = false
    private val lastSpokenAtMs = mutableMapOf<String, Long>()

    fun setEnabled(enabled: Boolean) {
        synchronized(lock) {
            if (isEnabled == enabled) return
            isEnabled = enabled
            if (enabled) {
                ensureInitializedLocked()
            } else {
                lastSpokenAtMs.clear()
                shutdownLocked()
            }
        }
    }

    fun announceIfDue(event: SafetyEvent, nowMs: Long = System.currentTimeMillis()): Boolean {
        val prompt = buildSpokenPrompt(event) ?: return false
        val key = alertKey(event) ?: return false
        synchronized(lock) {
            if (!isEnabled || !isReady) return false
            val engine = tts ?: return false
            val prev = lastSpokenAtMs[key]
            if (prev != null && (nowMs - prev) < VOICE_COOLDOWN_MS) return false
            lastSpokenAtMs[key] = nowMs
            val result = runCatching {
                engine.speak(prompt, TextToSpeech.QUEUE_FLUSH, null, "roadeye_$key")
            }.getOrDefault(TextToSpeech.ERROR)
            return result == TextToSpeech.SUCCESS
        }
    }

    fun resetCooldowns() {
        synchronized(lock) {
            lastSpokenAtMs.clear()
        }
    }

    fun shutdown() {
        synchronized(lock) {
            isEnabled = false
            lastSpokenAtMs.clear()
            shutdownLocked()
        }
    }

    private fun ensureInitializedLocked() {
        if (tts != null) return
        runCatching {
            tts = TextToSpeech(appContext) { status ->
                synchronized(lock) {
                    if (status == TextToSpeech.SUCCESS) {
                        val langResult = runCatching { tts?.setLanguage(Locale.getDefault()) }.getOrNull()
                        isReady = langResult != TextToSpeech.LANG_MISSING_DATA &&
                            langResult != TextToSpeech.LANG_NOT_SUPPORTED
                    } else {
                        isReady = false
                    }
                }
            }
        }.onFailure {
            tts = null
            isReady = false
        }
    }

    private fun shutdownLocked() {
        val existing = tts
        tts = null
        isReady = false
        if (existing != null) {
            runCatching {
                existing.stop()
                existing.shutdown()
            }
        }
    }

    companion object {
        const val VOICE_COOLDOWN_MS = 10_000L

        fun alertKey(event: SafetyEvent): String? = when (event) {
            SafetyEvent.None -> null
            is SafetyEvent.CollisionRisk -> "COLLISION_RISK"
            is SafetyEvent.PotholeImpact -> "POTHOLE_IMPACT"
            is SafetyEvent.HardwareDisconnected -> "HW_${event.component.name}"
        }

        fun buildSpokenPrompt(event: SafetyEvent): String? = when (event) {
            SafetyEvent.None -> null
            is SafetyEvent.CollisionRisk -> "Warning, hard braking detected"
            is SafetyEvent.PotholeImpact -> "Road impact detected"
            is SafetyEvent.HardwareDisconnected -> when (event.component) {
                DisconnectedHardware.OBD2 -> "OBD link lost"
                DisconnectedHardware.GNSS -> "GPS signal lost"
                DisconnectedHardware.UDP_BRIDGE -> "Telemetry bridge disconnected"
                DisconnectedHardware.STALE_TELEMETRY -> "Telemetry data stale"
            }
        }
    }
}
