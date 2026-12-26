package com.example

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.theme.AlertCrimson
import com.example.ui.theme.AmberTelemetry
import com.example.ui.theme.CockpitOutline
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Setup-tab panel displaying direct Firebase Firestore status, Google account sign-out control,
 * relational schema (PK/FK edges), sync controls, and an interactive table viewer across
 * `trips`, `devices`, `vehicles`, `safety_events`, and `telemetry_frames`.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FirestoreRelationTablePanel(
    cloudState: CloudRelationState,
    onSyncNow: () -> Unit,
    onRefresh: () -> Unit,
    onDeleteTrip: (String) -> Unit,
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier,
    onResetEvents: () -> Unit = {},
    onSetEventsAutoResetInterval: (EventAutoResetInterval) -> Unit = {},
) {
    var activeTab by remember { mutableStateOf(RelationTableTab.TRIPS) }
    var expandedTripId by remember { mutableStateOf<String?>(null) }
    var showResetEventsDialog by remember { mutableStateOf(false) }
    var severityFilter by remember { mutableStateOf(EventSeverityFilter.ALL) }

    val statusAccent = when (cloudState.connectionState) {
        CloudConnectionState.CONNECTED -> SignalEmerald
        CloudConnectionState.SYNCING -> ElectricCyan
        CloudConnectionState.OFFLINE_QUEUED -> AmberTelemetry
        CloudConnectionState.ERROR -> AlertCrimson
        CloudConnectionState.SIGNED_OUT -> TextMuted
    }

    HudCard(
        title = stringResource(R.string.cloud_panel_title),
        icon = Icons.Default.Storage,
        iconContentDescription = stringResource(R.string.cloud_panel_icon_cd),
        accentColor = ElectricCyan,
        modifier = modifier.testTag("firestore_relation_panel"),
        trailingBadge = {
            StatusPill(
                label = if (cloudState.isSyncing) "SYNCING" else cloudState.connectionState.label,
                color = if (cloudState.isSyncing) ElectricCyan else statusAccent,
            )
        },
    ) {
        // Account & database summary
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = when (cloudState.connectionState) {
                    CloudConnectionState.CONNECTED -> Icons.Default.CloudDone
                    CloudConnectionState.SYNCING -> Icons.Default.CloudSync
                    CloudConnectionState.OFFLINE_QUEUED -> Icons.Default.CloudQueue
                    else -> Icons.Default.CloudOff
                },
                contentDescription = cloudState.connectionState.label,
                tint = statusAccent,
                modifier = Modifier.size(18.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = cloudState.userEmail?.takeIf { it.isNotBlank() }
                        ?: cloudState.userId?.let { "UID: ${it.take(12)}..." }
                        ?: "Not signed in",
                    style = MaterialTheme.typography.titleSmall,
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val statusDetail = buildString {
                    append(if (cloudState.pendingQueueCount > 0) "${cloudState.pendingQueueCount} queued" else "0 pending")
                    if (cloudState.databaseId.isNotBlank()) {
                        append(" · ${cloudState.databaseId.take(22)}")
                    }
                    if (cloudState.lastSyncedAtMs > 0L) {
                        append(" · ${formatShortTime(cloudState.lastSyncedAtMs)}")
                    }
                }
                Text(
                    text = statusDetail,
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!cloudState.userId.isNullOrBlank()) {
                IconButton(
                    onClick = onSignOut,
                    modifier = Modifier.testTag("cloud_sign_out_button"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Logout,
                        contentDescription = stringResource(R.string.auth_sign_out),
                        tint = TextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        if (!cloudState.lastError.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = AlertCrimson.copy(alpha = 0.1f),
                border = BorderStroke(1.dp, AlertCrimson.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = cloudState.lastError,
                    style = MaterialTheme.typography.labelSmall,
                    color = AlertCrimson,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }

        // Action buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onSyncNow,
                enabled = !cloudState.isSyncing && !cloudState.userId.isNullOrBlank(),
                modifier = Modifier
                    .weight(1f)
                    .minimumInteractiveComponentSize()
                    .testTag("firestore_sync_button"),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ElectricCyan,
                    contentColor = Color(0xFF001F26),
                ),
            ) {
                Icon(
                    imageVector = Icons.Default.Sync,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (cloudState.pendingQueueCount > 0) {
                        "${stringResource(R.string.cloud_btn_sync)} (${cloudState.pendingQueueCount})"
                    } else {
                        stringResource(R.string.cloud_btn_sync)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
            OutlinedButton(
                onClick = onRefresh,
                enabled = !cloudState.isSyncing && !cloudState.userId.isNullOrBlank(),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("firestore_refresh_button"),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.55f)),
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = stringResource(R.string.cloud_btn_refresh),
                    tint = ElectricCyan,
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        HorizontalDivider(color = CockpitOutline.copy(alpha = 0.55f))

        // Per-user safety events manual & automatic reset controls
        EventsResetControlsCard(
            cloudState = cloudState,
            onRequestManualReset = { showResetEventsDialog = true },
            onSelectAutoResetInterval = onSetEventsAutoResetInterval,
        )

        HorizontalDivider(color = CockpitOutline.copy(alpha = 0.55f))

        // Compact relational schema chips (no truncated table names on narrow phones)
        Text(
            text = "RELATIONAL SCHEMA (/users/{uid}/...)",
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary,
        )
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("firestore_schema_map"),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            CompactSchemaChip("devices", "PK", cloudState.counts.devices, ElectricCyan)
            CompactSchemaChip("vehicles", "FK→dev", cloudState.counts.vehicles, AmberTelemetry)
            CompactSchemaChip("trips", "FK→dev,veh", cloudState.counts.trips, SignalEmerald)
            CompactSchemaChip("safety_events", "FK→trip", cloudState.counts.safetyEvents, AlertCrimson)
            CompactSchemaChip("telemetry_frames", "FK→trip", cloudState.counts.telemetryFrames, ElectricCyan)
        }

        // Table selector tabs
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            RelationTableTab.entries.forEach { tab ->
                val count = when (tab) {
                    RelationTableTab.TRIPS -> cloudState.trips.size
                    RelationTableTab.DEVICES -> cloudState.devices.size
                    RelationTableTab.VEHICLES -> cloudState.vehicles.size
                    RelationTableTab.EVENTS -> cloudState.safetyEvents.size
                    RelationTableTab.FRAMES -> cloudState.recentFrames.size
                }
                val selected = activeTab == tab
                Surface(
                    onClick = { activeTab = tab },
                    shape = RoundedCornerShape(10.dp),
                    color = if (selected) ElectricCyan.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(1.dp, if (selected) ElectricCyan else CockpitOutline),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("firestore_tab_${tab.name.lowercase(Locale.US)}"),
                ) {
                    Text(
                        text = "${tab.label} ($count)",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (selected) ElectricCyan else TextSecondary,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            }
        }

        // Active relational table body
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("firestore_table_content"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (activeTab) {
                RelationTableTab.TRIPS -> {
                    if (cloudState.trips.isEmpty()) {
                        EmptyTableNotice("Complete a telemetry stream or recording to sync linked trip, event, and frame documents directly to Firestore.")
                    } else {
                        cloudState.trips.take(10).forEach { joined ->
                            TripRelationRowCard(
                                joined = joined,
                                expanded = expandedTripId == joined.trip.tripId,
                                onToggleExpand = {
                                    expandedTripId = if (expandedTripId == joined.trip.tripId) null else joined.trip.tripId
                                },
                                onDelete = { onDeleteTrip(joined.trip.tripId) },
                            )
                        }
                    }
                }

                RelationTableTab.DEVICES -> {
                    if (cloudState.devices.isEmpty()) {
                        EmptyTableNotice("No registered device nodes yet.")
                    } else {
                        cloudState.devices.forEach { d ->
                            SimpleRelationRow(
                                pk = d.deviceId,
                                title = d.nodeLabel,
                                subtitle = "${d.platform} v${d.appVersion} · seen ${formatShortTime(d.lastSeenAtMs)}",
                                badge = "PK",
                                badgeColor = ElectricCyan,
                            )
                        }
                    }
                }

                RelationTableTab.VEHICLES -> {
                    if (cloudState.vehicles.isEmpty()) {
                        EmptyTableNotice("Connect an ELM327 OBD-II adapter during a session to link a vehicle row.")
                    } else {
                        cloudState.vehicles.forEach { v ->
                            SimpleRelationRow(
                                pk = v.vehicleId,
                                title = v.obdDeviceName,
                                subtitle = "FK deviceId=${v.deviceId} · ${v.protocol}",
                                badge = "FK",
                                badgeColor = AmberTelemetry,
                            )
                        }
                    }
                }

                RelationTableTab.EVENTS -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        EventSeverityFilter.entries.forEach { filter ->
                            val filterCount = if (filter.rawSeverity == null) {
                                cloudState.safetyEvents.size
                            } else {
                                cloudState.safetyEvents.count { it.severity == filter.rawSeverity }
                            }
                            val selected = severityFilter == filter
                            val pillColor = when (filter) {
                                EventSeverityFilter.CRITICAL -> AlertCrimson
                                EventSeverityFilter.WARNING -> AmberTelemetry
                                EventSeverityFilter.CAUTION -> ElectricCyan
                                EventSeverityFilter.ALL -> SignalEmerald
                            }
                            Surface(
                                onClick = { severityFilter = filter },
                                shape = RoundedCornerShape(16.dp),
                                color = if (selected) pillColor.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceVariant,
                                border = BorderStroke(1.dp, if (selected) pillColor else CockpitOutline),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("events_filter_${filter.name.lowercase(Locale.US)}"),
                            ) {
                                Text(
                                    text = "${filter.label} ($filterCount)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (selected) pillColor else TextSecondary,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }

                    val filteredEvents = remember(cloudState.safetyEvents, severityFilter) {
                        if (severityFilter.rawSeverity == null) {
                            cloudState.safetyEvents
                        } else {
                            cloudState.safetyEvents.filter { it.severity == severityFilter.rawSeverity }
                        }
                    }
                    if (filteredEvents.isEmpty()) {
                        EmptyTableNotice(
                            if (cloudState.safetyEvents.isEmpty()) {
                                "No safety events captured (potholes, collision risks, or hardware drops)."
                            } else {
                                "No ${severityFilter.label.lowercase(Locale.US)} safety events match this filter."
                            },
                        )
                    } else {
                        filteredEvents.take(15).forEach { ev ->
                            val evColor = when (ev.severity) {
                                "CRITICAL" -> AlertCrimson
                                "WARNING" -> AmberTelemetry
                                else -> ElectricCyan
                            }
                            SimpleRelationRow(
                                pk = ev.eventType,
                                title = ev.detail,
                                subtitle = "FK tripId=${ev.tripId.takeLast(14)} · ${formatShortTime(ev.detectedAtMs)}",
                                badge = ev.severity,
                                badgeColor = evColor,
                            )
                        }
                    }
                }

                RelationTableTab.FRAMES -> {
                    if (cloudState.recentFrames.isEmpty()) {
                        EmptyTableNotice("1 Hz decimated frames populate here at the end of a session.")
                    } else {
                        cloudState.recentFrames.take(15).forEach { fr ->
                            SimpleRelationRow(
                                pk = "seq #${fr.seq}",
                                title = "${fr.speedKmh} km/h · ${fr.rpm} RPM · Road ${fr.roadScore} (${fr.surfaceClass})",
                                subtitle = String.format(
                                    Locale.US,
                                    "FK trip=%s · %.1f hPa · %.1f dBFS",
                                    fr.tripId.takeLast(12),
                                    fr.pressureHpa,
                                    fr.audioRmsDbfs,
                                ),
                                badge = "FRAME",
                                badgeColor = SignalEmerald,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showResetEventsDialog) {
        AlertDialog(
            onDismissRequest = { showResetEventsDialog = false },
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = TextPrimary,
            textContentColor = TextSecondary,
            title = {
                Text(
                    text = stringResource(R.string.cloud_events_reset_dialog_title),
                    style = MaterialTheme.typography.titleMedium,
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.cloud_events_reset_dialog_body),
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showResetEventsDialog = false
                        onResetEvents()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AlertCrimson,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("confirm_reset_events_button"),
                ) {
                    Text(stringResource(R.string.cloud_events_reset_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showResetEventsDialog = false },
                    modifier = Modifier.minimumInteractiveComponentSize(),
                ) {
                    Text(
                        text = stringResource(R.string.cloud_events_reset_cancel),
                        color = TextSecondary,
                    )
                }
            },
        )
    }
}

@Composable
private fun EventsResetControlsCard(
    cloudState: CloudRelationState,
    onRequestManualReset: () -> Unit,
    onSelectAutoResetInterval: (EventAutoResetInterval) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, CockpitOutline.copy(alpha = 0.7f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("events_reset_controls_card"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Schedule,
                    contentDescription = stringResource(R.string.cloud_events_reset_title),
                    tint = AmberTelemetry,
                    modifier = Modifier.size(16.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.cloud_events_reset_title),
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = formatAutoResetStatus(cloudState),
                        style = MaterialTheme.typography.labelSmall,
                        color = TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("events_auto_reset_status"),
                    )
                }
                OutlinedButton(
                    onClick = onRequestManualReset,
                    enabled = !cloudState.isResettingEvents,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    border = BorderStroke(1.dp, AlertCrimson.copy(alpha = 0.65f)),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("reset_events_button"),
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteSweep,
                        contentDescription = null,
                        tint = AlertCrimson,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (cloudState.isResettingEvents) {
                            "Resetting..."
                        } else {
                            stringResource(R.string.cloud_events_reset_button)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = AlertCrimson,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                EventAutoResetInterval.entries.forEach { interval ->
                    val selected = cloudState.eventsAutoResetInterval == interval
                    Surface(
                        onClick = { onSelectAutoResetInterval(interval) },
                        shape = RoundedCornerShape(8.dp),
                        color = if (selected) AmberTelemetry.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, if (selected) AmberTelemetry else CockpitOutline),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("events_auto_reset_chip_${interval.label.lowercase(Locale.US)}"),
                    ) {
                        Text(
                            text = interval.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (selected) AmberTelemetry else TextSecondary,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactSchemaChip(
    table: String,
    keyHint: String,
    count: Long,
    accent: Color,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.4f)),
        modifier = Modifier.testTag("schema_chip_$table"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = table,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                ),
                color = accent,
                maxLines = 1,
            )
            Text(
                text = keyHint,
                style = MaterialTheme.typography.labelSmall,
                color = TextMuted,
                maxLines = 1,
            )
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = accent.copy(alpha = 0.16f),
            ) {
                Text(
                    text = "$count",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = TextPrimary,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }
        }
    }
}

@Composable
private fun TripRelationRowCard(
    joined: TripWithRelations,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onDelete: () -> Unit,
) {
    val trip = joined.trip
    val syncColor = if (joined.syncStatus == CloudSyncStatus.SYNCED) SignalEmerald else AmberTelemetry

    Surface(
        onClick = onToggleExpand,
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, if (expanded) ElectricCyan.copy(alpha = 0.55f) else CockpitOutline),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("firestore_trip_row_${trip.tripId}"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = String.format(
                            Locale.US,
                            "%.1f km/h avg · %.1fm Δalt · %d ev",
                            trip.averageSpeedKmh,
                            trip.maxAltitudeChangeM,
                            joined.safetyEvents.size,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "PK ${trip.tripId.takeLast(18)} · ${formatShortTime(trip.startedAtMs)}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                StatusPill(label = joined.syncStatus.name, color = syncColor)
                Icon(
                    imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = if (expanded) "Collapse trip relations" else "Expand trip relations",
                    tint = TextSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    HorizontalDivider(color = CockpitOutline.copy(alpha = 0.5f))
                    TripBreakdownPanel(joined = joined)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "FK deviceId → ${joined.device?.nodeLabel ?: trip.deviceId}",
                            style = MaterialTheme.typography.labelSmall,
                            color = ElectricCyan,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "FK vehicleId → ${joined.vehicle?.obdDeviceName ?: (trip.vehicleId ?: "None (GNSS/IMU only)")}",
                            style = MaterialTheme.typography.labelSmall,
                            color = AmberTelemetry,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "Children → ${joined.safetyEvents.size} safety_events · ${joined.telemetryFrameCount} telemetry_frames",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        IconButton(
                            onClick = onDelete,
                            modifier = Modifier.testTag("firestore_delete_trip_${trip.tripId}"),
                        ) {
                            Icon(
                                imageVector = Icons.Default.DeleteOutline,
                                contentDescription = stringResource(R.string.cloud_delete_trip_cd),
                                tint = AlertCrimson,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TripBreakdownPanel(joined: TripWithRelations) {
    val trip = joined.trip
    val roadScore = trip.averageRoadScore.coerceIn(0, 100)
    val roadColor = when {
        roadScore >= 80 -> SignalEmerald
        roadScore >= 55 -> AmberTelemetry
        else -> AlertCrimson
    }
    val surfaceColor = when (trip.worstSurfaceClass.uppercase(Locale.US)) {
        "IMPACT_ANOMALY", "ROUGH", "HAZARD" -> AlertCrimson
        "MODERATE" -> AmberTelemetry
        else -> SignalEmerald
    }
    val potholeCount = joined.safetyEvents.count { it.eventType == "POTHOLE_IMPACT" }
    val brakingCount = joined.safetyEvents.count { it.eventType == "COLLISION_RISK" }
    val linkDropCount = joined.safetyEvents.count { it.eventType == "HARDWARE_DISCONNECTED" }

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, CockpitOutline.copy(alpha = 0.7f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("firestore_trip_breakdown_${trip.tripId}"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "ROAD ROUGHNESS · $roadScore/100",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = roadColor,
                )
                StatusPill(
                    label = trip.worstSurfaceClass.ifBlank { "SMOOTH" }.replace('_', ' '),
                    color = surfaceColor,
                )
            }

            LinearProgressIndicator(
                progress = { roadScore / 100f },
                color = roadColor,
                trackColor = CockpitOutline.copy(alpha = 0.45f),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp)),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = String.format(Locale.US, "Peak %.2f m/s²", trip.peakVibrationRms),
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                )
                Text(
                    text = String.format(
                        Locale.US,
                        "Max %.0f km/h · %.2f km · %.1fm Δalt",
                        trip.maxSpeedKmh,
                        trip.estimatedDistanceKm,
                        trip.maxAltitudeChangeM,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            HorizontalDivider(color = CockpitOutline.copy(alpha = 0.4f))

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BreakdownCountChip(
                    label = "Potholes",
                    count = potholeCount,
                    color = AmberTelemetry,
                )
                BreakdownCountChip(
                    label = "Braking",
                    count = brakingCount,
                    color = AlertCrimson,
                )
                BreakdownCountChip(
                    label = "Links",
                    count = linkDropCount,
                    color = ElectricCyan,
                )
                BreakdownCountChip(
                    label = "Impacts",
                    count = trip.impactCount,
                    color = if (trip.impactCount > 0) AlertCrimson else SignalEmerald,
                )
            }
        }
    }
}

@Composable
private fun BreakdownCountChip(
    label: String,
    count: Int,
    color: Color,
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = color.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.45f)),
    ) {
        Text(
            text = "$label: $count",
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.SemiBold,
            ),
            color = color,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun SimpleRelationRow(
    pk: String,
    title: String,
    subtitle: String,
    badge: String,
    badgeColor: Color,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, CockpitOutline.copy(alpha = 0.7f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = pk,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = ElectricCyan,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            StatusPill(label = badge, color = badgeColor)
        }
    }
}

@Composable
private fun EmptyTableNotice(message: String) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        border = BorderStroke(1.dp, CockpitOutline.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = TextMuted,
            modifier = Modifier.padding(12.dp),
        )
    }
}

private fun formatShortTime(epochMs: Long): String {
    if (epochMs <= 0L) return "--"
    val fmt = SimpleDateFormat("MMM d HH:mm", Locale.US)
    return fmt.format(Date(epochMs))
}

private fun formatAutoResetStatus(cloudState: CloudRelationState): String {
    val interval = cloudState.eventsAutoResetInterval
    val lastReset = cloudState.eventsLastResetAtMs
    if (interval == EventAutoResetInterval.OFF) {
        return if (lastReset > 0L) {
            "Auto-reset: Off · last ${formatShortTime(lastReset)}"
        } else {
            "Auto-reset: Off (per account)"
        }
    }
    if (lastReset <= 0L) return "Auto-reset: ${interval.label}"
    val remainingMs = ((lastReset + interval.durationMs) - System.currentTimeMillis()).coerceAtLeast(0L)
    if (remainingMs == 0L) return "Auto-reset: ${interval.label} · due now"
    val totalMinutes = remainingMs / 60_000L
    val days = totalMinutes / (24L * 60L)
    val hours = (totalMinutes % (24L * 60L)) / 60L
    val minutes = totalMinutes % 60L
    val eta = when {
        days > 0L -> "${days}d ${hours}h"
        hours > 0L -> "${hours}h ${minutes}m"
        else -> "${minutes.coerceAtLeast(1L)}m"
    }
    return "Auto-reset: ${interval.label} · next in $eta"
}
