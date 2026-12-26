package com.example

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.telemetryDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "roadeye_nexus_settings",
)

data class TelemetrySettings(
    val deviceId: String = TelemetrySnapshot.DEFAULT_DEVICE_ID,
    val targetIp: String = UdpTelemetryStreamer.DEFAULT_IP,
    val targetPort: Int = UdpTelemetryStreamer.DEFAULT_PORT,
    val streamRateHz: Int = 20,
    val obdPollDelayMs: Long = 20L,
    val autoReconnectObd: Boolean = true,
    val lastObdDeviceName: String = "",
    val lastObdDeviceAddress: String = "",
    val pureOledBlack: Boolean = false,
    val acousticSensingEnabled: Boolean = true,
    val liveIslandEnabled: Boolean = true,
    val voiceAlertsEnabled: Boolean = false,
    val voicePotholesEnabled: Boolean = true,
    val voiceBrakingEnabled: Boolean = true,
    val voiceHardwareEnabled: Boolean = false,
    val voiceCommunityEnabled: Boolean = true,
    val voiceSpeechRate: Float = 1.0f,
    val communityAlertsEnabled: Boolean = true,
    val communityAlertRadiusM: Int = CommunityHazardSpatial.DEFAULT_ALERT_RADIUS_M,
    val autoReportMlHazards: Boolean = true,
    val onDeviceMlEnabled: Boolean = true,
    val accelBiasX: Float = 0f,
    val accelBiasY: Float = 0f,
    val gyroBiasX: Float = 0f,
    val gyroBiasY: Float = 0f,
    val gyroBiasZ: Float = 0f,
)

class TelemetryPreferencesRepository(context: Context) {
    private val dataStore = context.applicationContext.telemetryDataStore

    val settingsFlow: Flow<TelemetrySettings> = dataStore.data.map { prefs ->
        TelemetrySettings(
            deviceId = prefs[KEY_DEVICE_ID]?.takeIf { it.isNotBlank() }
                ?: TelemetrySnapshot.DEFAULT_DEVICE_ID,
            targetIp = prefs[KEY_TARGET_IP] ?: UdpTelemetryStreamer.DEFAULT_IP,
            targetPort = prefs[KEY_TARGET_PORT] ?: UdpTelemetryStreamer.DEFAULT_PORT,
            streamRateHz = prefs[KEY_STREAM_RATE_HZ] ?: 20,
            obdPollDelayMs = prefs[KEY_OBD_POLL_DELAY_MS] ?: 20L,
            autoReconnectObd = prefs[KEY_AUTO_RECONNECT_OBD] ?: true,
            lastObdDeviceName = prefs[KEY_LAST_OBD_NAME] ?: "",
            lastObdDeviceAddress = prefs[KEY_LAST_OBD_ADDRESS] ?: "",
            pureOledBlack = prefs[KEY_PURE_OLED_BLACK] ?: false,
            acousticSensingEnabled = prefs[KEY_ACOUSTIC_SENSING_ENABLED] ?: true,
            liveIslandEnabled = prefs[KEY_LIVE_ISLAND_ENABLED] ?: true,
            voiceAlertsEnabled = prefs[KEY_VOICE_ALERTS_ENABLED] ?: false,
            voicePotholesEnabled = prefs[KEY_VOICE_POTHOLES_ENABLED] ?: true,
            voiceBrakingEnabled = prefs[KEY_VOICE_BRAKING_ENABLED] ?: true,
            voiceHardwareEnabled = prefs[KEY_VOICE_HARDWARE_ENABLED] ?: false,
            voiceCommunityEnabled = prefs[KEY_VOICE_COMMUNITY_ENABLED] ?: true,
            voiceSpeechRate = (prefs[KEY_VOICE_SPEECH_RATE] ?: 1.0f).coerceIn(0.75f, 1.5f),
            communityAlertsEnabled = prefs[KEY_COMMUNITY_ALERTS_ENABLED] ?: true,
            communityAlertRadiusM = prefs[KEY_COMMUNITY_ALERT_RADIUS_M]
                ?: CommunityHazardSpatial.DEFAULT_ALERT_RADIUS_M,
            autoReportMlHazards = prefs[KEY_AUTO_REPORT_ML_HAZARDS] ?: true,
            onDeviceMlEnabled = prefs[KEY_ON_DEVICE_ML_ENABLED] ?: true,
            accelBiasX = prefs[KEY_ACCEL_BIAS_X] ?: 0f,
            accelBiasY = prefs[KEY_ACCEL_BIAS_Y] ?: 0f,
            gyroBiasX = prefs[KEY_GYRO_BIAS_X] ?: 0f,
            gyroBiasY = prefs[KEY_GYRO_BIAS_Y] ?: 0f,
            gyroBiasZ = prefs[KEY_GYRO_BIAS_Z] ?: 0f,
        )
    }

    suspend fun setTargetIp(ip: String) {
        dataStore.edit { it[KEY_TARGET_IP] = ip }
    }

    suspend fun setTargetPort(port: Int) {
        dataStore.edit { it[KEY_TARGET_PORT] = port }
    }

    suspend fun setDeviceId(deviceId: String) {
        dataStore.edit {
            it[KEY_DEVICE_ID] = deviceId.trim().ifEmpty { TelemetrySnapshot.DEFAULT_DEVICE_ID }
        }
    }

    suspend fun setStreamRateHz(rateHz: Int) {
        dataStore.edit { it[KEY_STREAM_RATE_HZ] = rateHz.coerceIn(10, 50) }
    }

    suspend fun setObdPollDelayMs(delayMs: Long) {
        dataStore.edit { it[KEY_OBD_POLL_DELAY_MS] = delayMs.coerceIn(0L, 250L) }
    }

    suspend fun setAutoReconnectObd(enabled: Boolean) {
        dataStore.edit { it[KEY_AUTO_RECONNECT_OBD] = enabled }
    }

    suspend fun setLastObdDevice(name: String, address: String) {
        dataStore.edit {
            it[KEY_LAST_OBD_NAME] = name
            it[KEY_LAST_OBD_ADDRESS] = address
        }
    }

    suspend fun setPureOledBlack(enabled: Boolean) {
        dataStore.edit { it[KEY_PURE_OLED_BLACK] = enabled }
    }

    suspend fun setAcousticSensingEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_ACOUSTIC_SENSING_ENABLED] = enabled }
    }

    suspend fun setLiveIslandEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_LIVE_ISLAND_ENABLED] = enabled }
    }

    suspend fun setVoiceAlertsEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_VOICE_ALERTS_ENABLED] = enabled }
    }

    suspend fun setVoicePotholesEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_VOICE_POTHOLES_ENABLED] = enabled }
    }

    suspend fun setVoiceBrakingEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_VOICE_BRAKING_ENABLED] = enabled }
    }

    suspend fun setVoiceHardwareEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_VOICE_HARDWARE_ENABLED] = enabled }
    }

    suspend fun setVoiceCommunityEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_VOICE_COMMUNITY_ENABLED] = enabled }
    }

    suspend fun setVoiceSpeechRate(rate: Float) {
        dataStore.edit { it[KEY_VOICE_SPEECH_RATE] = rate.coerceIn(0.75f, 1.5f) }
    }

    suspend fun setCommunityAlertsEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_COMMUNITY_ALERTS_ENABLED] = enabled }
    }

    suspend fun setCommunityAlertRadiusM(radiusM: Int) {
        dataStore.edit { it[KEY_COMMUNITY_ALERT_RADIUS_M] = radiusM.coerceIn(150, 2000) }
    }

    suspend fun setAutoReportMlHazards(enabled: Boolean) {
        dataStore.edit { it[KEY_AUTO_REPORT_ML_HAZARDS] = enabled }
    }

    suspend fun setOnDeviceMlEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_ON_DEVICE_ML_ENABLED] = enabled }
    }

    suspend fun setCalibrationOffsets(
        accelBiasX: Float,
        accelBiasY: Float,
        gyroBiasX: Float,
        gyroBiasY: Float,
        gyroBiasZ: Float,
    ) {
        dataStore.edit {
            it[KEY_ACCEL_BIAS_X] = accelBiasX
            it[KEY_ACCEL_BIAS_Y] = accelBiasY
            it[KEY_GYRO_BIAS_X] = gyroBiasX
            it[KEY_GYRO_BIAS_Y] = gyroBiasY
            it[KEY_GYRO_BIAS_Z] = gyroBiasZ
        }
    }

    private companion object {
        val KEY_DEVICE_ID = stringPreferencesKey("device_id")
        val KEY_TARGET_IP = stringPreferencesKey("target_ip")
        val KEY_TARGET_PORT = intPreferencesKey("target_port")
        val KEY_STREAM_RATE_HZ = intPreferencesKey("stream_rate_hz")
        val KEY_OBD_POLL_DELAY_MS = longPreferencesKey("obd_poll_delay_ms")
        val KEY_AUTO_RECONNECT_OBD = booleanPreferencesKey("auto_reconnect_obd")
        val KEY_LAST_OBD_NAME = stringPreferencesKey("last_obd_name")
        val KEY_LAST_OBD_ADDRESS = stringPreferencesKey("last_obd_address")
        val KEY_PURE_OLED_BLACK = booleanPreferencesKey("pure_oled_black")
        val KEY_ACOUSTIC_SENSING_ENABLED = booleanPreferencesKey("acoustic_sensing_enabled")
        val KEY_LIVE_ISLAND_ENABLED = booleanPreferencesKey("live_island_enabled")
        val KEY_VOICE_ALERTS_ENABLED = booleanPreferencesKey("voice_alerts_enabled")
        val KEY_VOICE_POTHOLES_ENABLED = booleanPreferencesKey("voice_potholes_enabled")
        val KEY_VOICE_BRAKING_ENABLED = booleanPreferencesKey("voice_braking_enabled")
        val KEY_VOICE_HARDWARE_ENABLED = booleanPreferencesKey("voice_hardware_enabled")
        val KEY_VOICE_COMMUNITY_ENABLED = booleanPreferencesKey("voice_community_enabled")
        val KEY_VOICE_SPEECH_RATE = floatPreferencesKey("voice_speech_rate")
        val KEY_COMMUNITY_ALERTS_ENABLED = booleanPreferencesKey("community_alerts_enabled")
        val KEY_COMMUNITY_ALERT_RADIUS_M = intPreferencesKey("community_alert_radius_m")
        val KEY_AUTO_REPORT_ML_HAZARDS = booleanPreferencesKey("auto_report_ml_hazards")
        val KEY_ON_DEVICE_ML_ENABLED = booleanPreferencesKey("on_device_ml_enabled")
        val KEY_ACCEL_BIAS_X = floatPreferencesKey("accel_bias_x")
        val KEY_ACCEL_BIAS_Y = floatPreferencesKey("accel_bias_y")
        val KEY_GYRO_BIAS_X = floatPreferencesKey("gyro_bias_x")
        val KEY_GYRO_BIAS_Y = floatPreferencesKey("gyro_bias_y")
        val KEY_GYRO_BIAS_Z = floatPreferencesKey("gyro_bias_z")
    }
}
