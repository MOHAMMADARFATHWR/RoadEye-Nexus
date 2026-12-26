package com.example

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Purely on-device Text-to-Speech navigation guidance engine for live safety events and
 * Google Maps–style crowd-sourced proximity hazard alerts. Uses `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE`
 * and transient ducking so background music lowers cleanly while alerts speak.
 */
class SafetyVoiceAlerter(context: Context) {

    private val appContext = context.applicationContext
    private val audioManager: AudioManager? =
        runCatching { appContext.getSystemService(AudioManager::class.java) }.getOrNull()
    private val lock = Any()
    private var tts: TextToSpeech? = null
    private var isReady: Boolean = false
    private var isEnabled: Boolean = false
    private var activeFocusRequest: AudioFocusRequest? = null
    private var pendingPreviewPrompt: String? = null
    private var speechRate: Float = 1.0f
    private var potholesEnabled: Boolean = true
    private var brakingEnabled: Boolean = true
    private var hardwareEnabled: Boolean = false
    private var communityEnabled: Boolean = true
    private val lastSpokenAtMs = mutableMapOf<String, Long>()

    private val navAudioAttributes: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }

    fun configureVoice(
        potholesEnabled: Boolean,
        brakingEnabled: Boolean,
        hardwareEnabled: Boolean,
        communityEnabled: Boolean,
        speechRate: Float,
    ) {
        val clampedRate = speechRate.coerceIn(0.75f, 1.5f)
        synchronized(lock) {
            this.potholesEnabled = potholesEnabled
            this.brakingEnabled = brakingEnabled
            this.hardwareEnabled = hardwareEnabled
            this.communityEnabled = communityEnabled
            this.speechRate = clampedRate
            if (isReady) {
                runCatching { tts?.setSpeechRate(clampedRate) }
            }
        }
    }

    fun setEnabled(enabled: Boolean) {
        synchronized(lock) {
            if (isEnabled == enabled) return
            isEnabled = enabled
            if (enabled) {
                ensureInitializedLocked()
            } else {
                pendingPreviewPrompt = null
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
            if (!isCategoryAllowedLocked(event)) return false
            val engine = tts ?: return false
            val prev = lastSpokenAtMs[key]
            if (prev != null && (nowMs - prev) < VOICE_COOLDOWN_MS) return false
            lastSpokenAtMs[key] = nowMs
            requestTransientDuckFocusLocked()
            val result = runCatching {
                engine.speak(prompt, TextToSpeech.QUEUE_FLUSH, null, "roadeye_$key")
            }.getOrDefault(TextToSpeech.ERROR)
            if (result != TextToSpeech.SUCCESS) {
                abandonFocusLocked()
            }
            return result == TextToSpeech.SUCCESS
        }
    }

    /**
     * Speaks a Google Maps–style community hazard callout using QUEUE_ADD so urgent real-time
     * braking/impact callouts are never interrupted.
     */
    fun announceCommunityHazard(
        prompt: String,
        utteranceKey: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (prompt.isBlank()) return false
        synchronized(lock) {
            if (!isEnabled || !isReady || !communityEnabled) return false
            val engine = tts ?: return false
            val prev = lastSpokenAtMs["hz_$utteranceKey"]
            if (prev != null && (nowMs - prev) < COMMUNITY_MIN_GAP_MS) return false
            lastSpokenAtMs["hz_$utteranceKey"] = nowMs
            requestTransientDuckFocusLocked()
            val result = runCatching {
                engine.speak(prompt, TextToSpeech.QUEUE_ADD, null, "roadeye_hz_$utteranceKey")
            }.getOrDefault(TextToSpeech.ERROR)
            if (result != TextToSpeech.SUCCESS) {
                abandonFocusLocked()
            }
            return result == TextToSpeech.SUCCESS
        }
    }

    /**
     * Plays a one-shot preview callout so drivers can confirm voice volume and output routing.
     */
    fun speakPreview(prompt: String = SAMPLE_COMMUNITY_PROMPT): Boolean {
        synchronized(lock) {
            if (!isEnabled) {
                isEnabled = true
            }
            ensureInitializedLocked()
            val engine = tts
            if (engine == null || !isReady) {
                pendingPreviewPrompt = prompt
                return false
            }
            pendingPreviewPrompt = null
            runCatching { engine.setSpeechRate(speechRate) }
            requestTransientDuckFocusLocked()
            val result = runCatching {
                engine.speak(prompt, TextToSpeech.QUEUE_FLUSH, null, "roadeye_preview")
            }.getOrDefault(TextToSpeech.ERROR)
            if (result != TextToSpeech.SUCCESS) {
                abandonFocusLocked()
            }
            return result == TextToSpeech.SUCCESS
        }
    }

    fun isCategoryAllowed(event: SafetyEvent): Boolean = synchronized(lock) {
        isCategoryAllowedLocked(event)
    }

    private fun isCategoryAllowedLocked(event: SafetyEvent): Boolean = when (event) {
        SafetyEvent.None -> false
        is SafetyEvent.PotholeImpact -> potholesEnabled
        is SafetyEvent.CollisionRisk -> brakingEnabled
        is SafetyEvent.HardwareDisconnected -> hardwareEnabled
    }

    fun resetCooldowns() {
        synchronized(lock) {
            lastSpokenAtMs.clear()
        }
    }

    fun shutdown() {
        synchronized(lock) {
            isEnabled = false
            pendingPreviewPrompt = null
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
                        runCatching {
                            tts?.setAudioAttributes(navAudioAttributes)
                            tts?.setSpeechRate(speechRate)
                            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                                override fun onStart(utteranceId: String?) = Unit
                                override fun onDone(utteranceId: String?) {
                                    synchronized(lock) { abandonFocusLocked() }
                                }
                                @Deprecated("Deprecated in Java")
                                override fun onError(utteranceId: String?) {
                                    synchronized(lock) { abandonFocusLocked() }
                                }
                            })
                        }
                        val langResult = runCatching { tts?.setLanguage(Locale.getDefault()) }.getOrNull()
                        isReady = langResult != TextToSpeech.LANG_MISSING_DATA &&
                            langResult != TextToSpeech.LANG_NOT_SUPPORTED
                        val pending = pendingPreviewPrompt
                        pendingPreviewPrompt = null
                        if (isReady && isEnabled && !pending.isNullOrBlank()) {
                            requestTransientDuckFocusLocked()
                            val res = runCatching {
                                tts?.speak(pending, TextToSpeech.QUEUE_FLUSH, null, "roadeye_preview")
                            }.getOrDefault(TextToSpeech.ERROR)
                            if (res != TextToSpeech.SUCCESS) {
                                abandonFocusLocked()
                            }
                        }
                    } else {
                        pendingPreviewPrompt = null
                        isReady = false
                    }
                }
            }
        }.onFailure {
            pendingPreviewPrompt = null
            tts = null
            isReady = false
        }
    }

    private fun requestTransientDuckFocusLocked() {
        val manager = audioManager ?: return
        runCatching {
            val req = activeFocusRequest ?: AudioFocusRequest.Builder(
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
            )
                .setAudioAttributes(navAudioAttributes)
                .build()
                .also { activeFocusRequest = it }
            manager.requestAudioFocus(req)
        }
    }

    private fun abandonFocusLocked() {
        val manager = audioManager ?: return
        val req = activeFocusRequest ?: return
        runCatching { manager.abandonAudioFocusRequest(req) }
    }

    private fun shutdownLocked() {
        abandonFocusLocked()
        activeFocusRequest = null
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
        const val COMMUNITY_MIN_GAP_MS = 8_000L
        const val SAMPLE_COMMUNITY_PROMPT =
            "Caution, pothole 300 metres ahead, reported by 4 drivers."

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

