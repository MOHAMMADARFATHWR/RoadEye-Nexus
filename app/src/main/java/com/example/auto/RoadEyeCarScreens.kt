package com.example.auto

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.example.CommunityHazardRecord
import com.example.R
import com.example.TelemetrySessionController
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private const val CAR_REFRESH_MIN_INTERVAL_MS = 1_000L
private const val MAX_CAR_LIST_ROWS = 6

private fun tintedCarIcon(carContext: CarContext, resId: Int, color: CarColor): CarIcon =
    CarIcon.Builder(IconCompat.createWithResource(carContext, resId))
        .setTint(color)
        .build()

/**
 * Primary glanceable Android Auto dashboard built with [GridTemplate] (6 items max).
 * Shows real-time speed, surface intelligence, UDP stream toggle, trip recorder toggle,
 * OBD-II powertrain shortcut, and community hazard radar shortcut.
 */
class RoadEyeDashboardCarScreen(
    carContext: CarContext,
) : Screen(carContext) {

    private val controller = TelemetrySessionController.getInstance(carContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collectJob: Job? = null
    private var lastInvalidatedAtMs: Long = 0L

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                startObserving()
            }

            override fun onStop(owner: LifecycleOwner) {
                collectJob?.cancel()
                collectJob = null
            }

            override fun onDestroy(owner: LifecycleOwner) {
                scope.cancel()
            }
        })
    }

    private fun startObserving() {
        if (collectJob?.isActive == true) return
        collectJob = scope.launch {
            combine(
                controller.stateHolder.stateFlow,
                controller.udpStreamer.status,
                controller.sessionRecorder.status,
                controller.communityHazardRepository.state,
            ) { _, _, _, _ -> System.currentTimeMillis() }
                .collect { nowMs ->
                    if (nowMs - lastInvalidatedAtMs >= CAR_REFRESH_MIN_INTERVAL_MS) {
                        lastInvalidatedAtMs = nowMs
                        invalidate()
                    }
                }
        }
    }

    override fun onGetTemplate(): Template {
        val snapshot = controller.stateHolder.stateFlow.value
        val streamer = controller.udpStreamer.status.value
        val recorder = controller.sessionRecorder.status.value
        val hazards = controller.communityHazardRepository.state.value

        val speedKmh = if (snapshot.obd2.connected) {
            snapshot.obd2.speedKmh
        } else {
            (snapshot.sensors.gps.speedMps * 3.6f).roundToInt().coerceAtLeast(0)
        }
        val speedSource = if (snapshot.obd2.connected) "OBD-II" else if (snapshot.sensors.gps.hasFix) "GNSS" else "No Fix"

        val road = snapshot.roadIntelligence
        val surfaceColor = when {
            road.impactDetected || road.surfaceClass.contains("HAZARD", ignoreCase = true) -> CarColor.RED
            road.conditionScore < 60 -> CarColor.YELLOW
            else -> CarColor.GREEN
        }

        val gridBuilder = ItemList.Builder()

        // 1. Live Speed
        gridBuilder.addItem(
            GridItem.Builder()
                .setTitle("$speedKmh km/h")
                .setText(speedSource)
                .setImage(
                    tintedCarIcon(carContext, R.drawable.ic_auto_speed, CarColor.PRIMARY),
                    GridItem.IMAGE_TYPE_ICON,
                )
                .build(),
        )

        // 2. Road Surface Condition
        gridBuilder.addItem(
            GridItem.Builder()
                .setTitle(road.surfaceClass.replace('_', ' '))
                .setText("Score ${road.conditionScore}/100")
                .setImage(
                    tintedCarIcon(carContext, R.drawable.ic_auto_surface, surfaceColor),
                    GridItem.IMAGE_TYPE_ICON,
                )
                .build(),
        )

        // 3. UDP Stream Toggle
        gridBuilder.addItem(
            GridItem.Builder()
                .setTitle(if (streamer.isStreaming) "Stream Live" else "Start Stream")
                .setText(
                    if (streamer.isStreaming) {
                        "${streamer.effectiveHz} Hz · ${streamer.packetsSent}"
                    } else {
                        "Tap to stream"
                    },
                )
                .setImage(
                    tintedCarIcon(
                        carContext,
                        R.drawable.ic_auto_stream,
                        if (streamer.isStreaming) CarColor.GREEN else CarColor.DEFAULT,
                    ),
                    GridItem.IMAGE_TYPE_ICON,
                )
                .setOnClickListener {
                    toggleStream()
                }
                .build(),
        )

        // 4. Local Trip Recording Toggle
        gridBuilder.addItem(
            GridItem.Builder()
                .setTitle(if (recorder.isRecording) "Recording" else "Log Trip")
                .setText(
                    if (recorder.isRecording) {
                        "${recorder.framesRecorded} frames"
                    } else {
                        "Tap to record"
                    },
                )
                .setImage(
                    tintedCarIcon(
                        carContext,
                        R.drawable.ic_auto_record,
                        if (recorder.isRecording) CarColor.RED else CarColor.DEFAULT,
                    ),
                    GridItem.IMAGE_TYPE_ICON,
                )
                .setOnClickListener {
                    controller.toggleRecording()
                    val msg = if (controller.sessionRecorder.status.value.isRecording) {
                        "Trip logging started"
                    } else {
                        "Trip logging stopped"
                    }
                    CarToast.makeText(carContext, msg, CarToast.LENGTH_SHORT).show()
                    invalidate()
                }
                .build(),
        )

        // 5. OBD-II / Vehicle Health Detail
        val obd = snapshot.obd2
        gridBuilder.addItem(
            GridItem.Builder()
                .setTitle(if (obd.connected) "${obd.rpm} RPM" else "OBD-II")
                .setText(
                    if (obd.connected) {
                        "${obd.coolantTempC}°C · ${obd.dtcs.size} DTC"
                    } else {
                        obd.status.name.replace('_', ' ')
                    },
                )
                .setImage(
                    tintedCarIcon(
                        carContext,
                        R.drawable.ic_auto_obd,
                        if (obd.dtcs.isNotEmpty()) CarColor.YELLOW else if (obd.connected) CarColor.GREEN else CarColor.DEFAULT,
                    ),
                    GridItem.IMAGE_TYPE_ICON,
                )
                .setOnClickListener {
                    screenManager.push(RoadEyeDiagnosticsCarScreen(carContext))
                }
                .build(),
        )

        // 6. Nearby Hazard Radar & One-Tap Report
        val hazardCount = hazards.nearbyHazards.size
        gridBuilder.addItem(
            GridItem.Builder()
                .setTitle("Hazard Radar")
                .setText(if (hazardCount > 0) "$hazardCount ahead" else hazards.status.label)
                .setImage(
                    tintedCarIcon(
                        carContext,
                        R.drawable.ic_auto_hazard,
                        if (hazardCount > 0) CarColor.YELLOW else CarColor.PRIMARY,
                    ),
                    GridItem.IMAGE_TYPE_ICON,
                )
                .setOnClickListener {
                    screenManager.push(RoadEyeHazardsCarScreen(carContext))
                }
                .build(),
        )

        val actionStrip = ActionStrip.Builder()
            .addAction(
                Action.Builder()
                    .setTitle("Health")
                    .setOnClickListener {
                        screenManager.push(RoadEyeDiagnosticsCarScreen(carContext))
                    }
                    .build(),
            )
            .build()

        return GridTemplate.Builder()
            .setTitle(carContext.getString(R.string.auto_screen_dashboard_title))
            .setHeaderAction(Action.APP_ICON)
            .setActionStrip(actionStrip)
            .setSingleList(gridBuilder.build())
            .build()
    }

    private fun toggleStream() {
        if (controller.udpStreamer.status.value.isStreaming) {
            controller.stopStreaming()
            CarToast.makeText(carContext, "Telemetry stream stopped", CarToast.LENGTH_SHORT).show()
            invalidate()
        } else {
            scope.launch {
                val settings = controller.preferencesRepository.settingsFlow.first()
                controller.startStreaming(
                    targetIp = settings.targetIp,
                    targetPort = settings.targetPort,
                    deviceId = settings.deviceId,
                    rateHz = settings.streamRateHz,
                )
                CarToast.makeText(
                    carContext,
                    "Streaming ${settings.streamRateHz} Hz",
                    CarToast.LENGTH_SHORT,
                ).show()
                invalidate()
            }
        }
    }
}

/**
 * Driver-safe hazard radar and quick-reporting screen built with [ListTemplate].
 */
class RoadEyeHazardsCarScreen(
    carContext: CarContext,
) : Screen(carContext) {

    private val controller = TelemetrySessionController.getInstance(carContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collectJob: Job? = null
    private var lastInvalidatedAtMs: Long = 0L

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                if (collectJob?.isActive == true) return
                collectJob = scope.launch {
                    controller.communityHazardRepository.state.collect {
                        val now = System.currentTimeMillis()
                        if (now - lastInvalidatedAtMs >= CAR_REFRESH_MIN_INTERVAL_MS) {
                            lastInvalidatedAtMs = now
                            invalidate()
                        }
                    }
                }
            }

            override fun onStop(owner: LifecycleOwner) {
                collectJob?.cancel()
                collectJob = null
            }

            override fun onDestroy(owner: LifecycleOwner) {
                scope.cancel()
            }
        })
    }

    override fun onGetTemplate(): Template {
        val state = controller.communityHazardRepository.state.value
        val listBuilder = ItemList.Builder()

        listBuilder.addItem(
            Row.Builder()
                .setTitle("Report Pothole Ahead")
                .addText("Share current GPS hazard cluster with nearby drivers")
                .setImage(
                    tintedCarIcon(carContext, R.drawable.ic_auto_hazard, CarColor.YELLOW),
                    Row.IMAGE_TYPE_ICON,
                )
                .setOnClickListener {
                    controller.reportCommunityHazardNow(CommunityHazardRecord.HAZARD_POTHOLE)
                    CarToast.makeText(carContext, "Pothole report queued", CarToast.LENGTH_SHORT).show()
                    invalidate()
                }
                .build(),
        )

        listBuilder.addItem(
            Row.Builder()
                .setTitle("Report Hard Braking Zone")
                .addText("Warn approaching drivers of sudden braking")
                .setImage(
                    tintedCarIcon(carContext, R.drawable.ic_auto_hazard, CarColor.RED),
                    Row.IMAGE_TYPE_ICON,
                )
                .setOnClickListener {
                    controller.reportCommunityHazardNow(CommunityHazardRecord.HAZARD_COLLISION)
                    CarToast.makeText(carContext, "Braking alert queued", CarToast.LENGTH_SHORT).show()
                    invalidate()
                }
                .build(),
        )

        val visibleHazards = state.nearbyHazards.take(MAX_CAR_LIST_ROWS - 2)
        if (visibleHazards.isEmpty()) {
            listBuilder.addItem(
                Row.Builder()
                    .setTitle("No hazards nearby")
                    .addText("Radar status: ${state.status.label} · ${state.alertRadiusM}m range")
                    .build(),
            )
        } else {
            visibleHazards.forEach { alert ->
                val typeLabel = if (alert.hazard.hazardType == CommunityHazardRecord.HAZARD_COLLISION) {
                    "Hard Braking Zone"
                } else {
                    "Pothole Hazard"
                }
                val direction = if (alert.isAhead) "ahead" else "nearby"
                listBuilder.addItem(
                    Row.Builder()
                        .setTitle("$typeLabel · ${alert.distanceMeters}m $direction")
                        .addText("${alert.verificationTier.label} · ${alert.hazard.reportCount} report(s)")
                        .setImage(
                            tintedCarIcon(
                                carContext,
                                R.drawable.ic_auto_hazard,
                                if (alert.hazard.hazardType == CommunityHazardRecord.HAZARD_COLLISION) {
                                    CarColor.RED
                                } else {
                                    CarColor.YELLOW
                                },
                            ),
                            Row.IMAGE_TYPE_ICON,
                        )
                        .build(),
                )
            }
        }

        return ListTemplate.Builder()
            .setTitle(carContext.getString(R.string.auto_screen_hazards_title))
            .setHeaderAction(Action.BACK)
            .setSingleList(listBuilder.build())
            .build()
    }
}

/**
 * Vehicle OBD-II, UDP reliability, and On-Device ML health summary built with [PaneTemplate].
 */
class RoadEyeDiagnosticsCarScreen(
    carContext: CarContext,
) : Screen(carContext) {

    private val controller = TelemetrySessionController.getInstance(carContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collectJob: Job? = null
    private var lastInvalidatedAtMs: Long = 0L

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                if (collectJob?.isActive == true) return
                collectJob = scope.launch {
                    combine(
                        controller.stateHolder.stateFlow,
                        controller.udpStreamer.status,
                        controller.onDeviceMlManager.state,
                    ) { _, _, _ -> System.currentTimeMillis() }
                        .collect { nowMs ->
                            if (nowMs - lastInvalidatedAtMs >= CAR_REFRESH_MIN_INTERVAL_MS) {
                                lastInvalidatedAtMs = nowMs
                                invalidate()
                            }
                        }
                }
            }

            override fun onStop(owner: LifecycleOwner) {
                collectJob?.cancel()
                collectJob = null
            }

            override fun onDestroy(owner: LifecycleOwner) {
                scope.cancel()
            }
        })
    }

    override fun onGetTemplate(): Template {
        val snapshot = controller.stateHolder.stateFlow.value
        val obd = snapshot.obd2
        val udp = controller.udpStreamer.status.value
        val ml = controller.onDeviceMlManager.state.value

        val dtcText = if (obd.dtcs.isEmpty()) {
            "0 active DTCs"
        } else {
            "${obd.dtcs.size} DTC(s): ${obd.dtcs.take(3).joinToString(", ")}"
        }

        val paneBuilder = Pane.Builder()
            .addRow(
                Row.Builder()
                    .setTitle("OBD-II: ${obd.status.name.replace('_', ' ')}")
                    .addText(if (obd.connected) "Protocol ${obd.protocol}" else "Pair ELM327 on phone to poll")
                    .build(),
            )
            .addRow(
                Row.Builder()
                    .setTitle("Engine & Faults")
                    .addText("${obd.rpm} RPM · ${obd.coolantTempC}°C · $dtcText")
                    .build(),
            )
            .addRow(
                Row.Builder()
                    .setTitle("UDP Link: ${if (udp.isStreaming) "LIVE" else "STANDBY"}")
                    .addText(
                        String.format(
                            Locale.US,
                            "Sent %d · Loss %.1f%% · Jitter %.1f ms",
                            udp.packetsSent,
                            udp.lossRatePct,
                            udp.avgInterPacketJitterMs,
                        ),
                    )
                    .build(),
            )
            .addRow(
                Row.Builder()
                    .setTitle("ML Engine: ${ml.predictedSurface.displayName}")
                    .addText(
                        String.format(
                            Locale.US,
                            "%s · P50 %.2f ms · Anomaly %d",
                            ml.runtime.badgeLabel,
                            ml.p50LatencyMs,
                            ml.anomalyScore,
                        ),
                    )
                    .build(),
            )

        paneBuilder.addAction(
            Action.Builder()
                .setTitle("Scan DTCs")
                .setBackgroundColor(CarColor.PRIMARY)
                .setOnClickListener {
                    controller.scanDtcs()
                    CarToast.makeText(carContext, "OBD-II DTC scan requested", CarToast.LENGTH_SHORT).show()
                }
                .build(),
        )

        paneBuilder.addAction(
            Action.Builder()
                .setTitle(if (obd.connected) "Disconnect" else "Quick-Connect")
                .setOnClickListener {
                    if (obd.connected) {
                        controller.disconnectObd2()
                        CarToast.makeText(carContext, "OBD-II disconnected", CarToast.LENGTH_SHORT).show()
                    } else {
                        controller.quickConnectLastObd2()
                        CarToast.makeText(carContext, "Reconnecting ELM327", CarToast.LENGTH_SHORT).show()
                    }
                    invalidate()
                }
                .build(),
        )

        return PaneTemplate.Builder(paneBuilder.build())
            .setTitle(carContext.getString(R.string.auto_screen_diagnostics_title))
            .setHeaderAction(Action.BACK)
            .build()
    }
}
