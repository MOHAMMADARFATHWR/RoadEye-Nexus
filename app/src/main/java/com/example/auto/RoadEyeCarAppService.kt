package com.example.auto

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.SessionInfo
import androidx.car.app.connection.CarConnection
import androidx.car.app.validation.HostValidator
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.example.R
import com.example.TelemetrySessionController

/**
 * Pure presentation model for phone-side Android Auto projection state.
 */
data class AndroidAutoConnectionUi(
    val type: Int,
    val badgeLabel: String,
    val descriptionResId: Int,
    val isConnected: Boolean,
)

object AndroidAutoConnectionMapper {
    fun map(connectionType: Int): AndroidAutoConnectionUi = when (connectionType) {
        CarConnection.CONNECTION_TYPE_PROJECTION -> AndroidAutoConnectionUi(
            type = connectionType,
            badgeLabel = "CONNECTED",
            descriptionResId = R.string.auto_status_projection,
            isConnected = true,
        )

        CarConnection.CONNECTION_TYPE_NATIVE -> AndroidAutoConnectionUi(
            type = connectionType,
            badgeLabel = "AUTOMOTIVE OS",
            descriptionResId = R.string.auto_status_native,
            isConnected = true,
        )

        CarConnection.CONNECTION_TYPE_NOT_CONNECTED -> AndroidAutoConnectionUi(
            type = connectionType,
            badgeLabel = "STANDBY",
            descriptionResId = R.string.auto_status_not_connected,
            isConnected = false,
        )

        else -> AndroidAutoConnectionUi(
            type = connectionType,
            badgeLabel = "UNKNOWN",
            descriptionResId = R.string.auto_status_unknown,
            isConnected = false,
        )
    }
}

/**
 * Android for Cars entry point for RoadEye Nexus.
 * Declared under `androidx.car.app.category.IOT` (subject to Google Play review for distribution).
 */
class RoadEyeCarAppService : CarAppService() {

    override fun createHostValidator(): HostValidator {
        val isDebuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        return if (isDebuggable) {
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
                .build()
        }
    }

    override fun onCreateSession(sessionInfo: SessionInfo): Session = RoadEyeCarSession()
}

/**
 * Car App [Session] that boots RoadEye live sensors while connected to a head unit
 * and defers all `carContext` access until lifecycle creation.
 */
class RoadEyeCarSession : Session() {

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                TelemetrySessionController.getInstance(carContext).startSensors()
            }

            override fun onDestroy(owner: LifecycleOwner) {
                TelemetrySessionController.getInstance(carContext).stopSensors()
            }
        })
    }

    override fun onCreateScreen(intent: Intent): Screen {
        return RoadEyeDashboardCarScreen(carContext)
    }

    override fun onCarConfigurationChanged(newConfiguration: Configuration) {
        super.onCarConfigurationChanged(newConfiguration)
    }
}
