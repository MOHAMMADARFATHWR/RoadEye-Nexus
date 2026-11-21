package com.example

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.ReportProblem
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.theme.AlertCrimson
import com.example.ui.theme.AmberTelemetry
import com.example.ui.theme.CockpitOutline
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import java.util.Locale

private val IslandBlack = Color(0xFF040608)
private val IslandSurfaceElevated = Color(0xFF0D1117)
private val IslandHairline = Color(0xFF202A36)

/**
 * Minimal automotive Live Island component inspired by OriginOS Island and Android Live Updates.
 * Renders as a compact OLED-black pill that expands smoothly into live speed, RPM, GPS, OBD-II,
 * road condition, and safety-alert telemetry with functional controls.
 */
@Composable
fun RoadEyeLiveIsland(
    state: LiveIslandState,
    capabilities: LiveIslandCapabilities,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onAcknowledgeAlert: () -> Unit,
    onToggleRecording: () -> Unit,
    onStopStream: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onOpenPromotedSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Auto-expand cleanly on critical collision or pothole alerts while active
    LaunchedEffect(state.safetyEvent) {
        if (!expanded &&
            (state.safetyEvent is SafetyEvent.CollisionRisk || state.safetyEvent is SafetyEvent.PotholeImpact)
        ) {
            onToggleExpanded()
        }
    }

    val statusColor by animateColorAsState(
        targetValue = resolveStatusColor(state),
        animationSpec = tween(durationMillis = 220),
        label = "live_island_status_color",
    )

    val borderColor by animateColorAsState(
        targetValue = when (state.severity) {
            LiveIslandSeverity.CRITICAL -> AlertCrimson.copy(alpha = 0.85f)
            LiveIslandSeverity.WARNING -> AmberTelemetry.copy(alpha = 0.75f)
            LiveIslandSeverity.CAUTION -> AmberTelemetry.copy(alpha = 0.45f)
            LiveIslandSeverity.NOMINAL -> if (state.isActive) IslandHairline else IslandHairline.copy(alpha = 0.7f)
        },
        animationSpec = tween(durationMillis = 220),
        label = "live_island_border_color",
    )

    val cornerRadius = if (expanded) 20.dp else 24.dp

    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
                .widthIn(max = if (expanded) 560.dp else 360.dp)
                .fillMaxWidth()
                .animateContentSize(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                )
                .testTag("roadeye_live_island"),
            shape = RoundedCornerShape(cornerRadius),
            color = IslandBlack,
            border = BorderStroke(1.dp, borderColor),
            tonalElevation = 0.dp,
            shadowElevation = 6.dp,
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                CompactIslandPillRow(
                    state = state,
                    statusColor = statusColor,
                    expanded = expanded,
                    onClick = onToggleExpanded,
                )

                AnimatedVisibility(
                    visible = expanded,
                    enter = expandVertically(
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMediumLow,
                        ),
                    ) + fadeIn(tween(180)),
                    exit = shrinkVertically(
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMediumLow,
                        ),
                    ) + fadeOut(tween(140)),
                ) {
                    ExpandedIslandBody(
                        state = state,
                        capabilities = capabilities,
                        statusColor = statusColor,
                        onAcknowledgeAlert = onAcknowledgeAlert,
                        onToggleRecording = onToggleRecording,
                        onStopStream = onStopStream,
                        onRequestNotificationPermission = onRequestNotificationPermission,
                        onOpenPromotedSettings = onOpenPromotedSettings,
                        onOpenBatterySettings = onOpenBatterySettings,
                    )
                }
            }
        }
    }
}

@Composable
private fun CompactIslandPillRow(
    state: LiveIslandState,
    statusColor: Color,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        color = Color.Transparent,
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .testTag("live_island_pill_toggle"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // RoadEye identity emblem + live status dot
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_stat_roadeye),
                    contentDescription = stringResource(R.string.live_island_icon_cd),
                    tint = TextPrimary,
                    modifier = Modifier.size(16.dp),
                )
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(statusColor),
                )
            }

            // Live speed readout
            AnimatedContent(
                targetState = "${state.speedKmh} km/h",
                transitionSpec = { fadeIn(tween(140)) togetherWith fadeOut(tween(110)) },
                label = "island_speed_text",
            ) { speedLabel ->
                Text(
                    text = speedLabel,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = TextPrimary,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.testTag("live_island_speed_text"),
                )
            }

            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(14.dp)
                    .background(IslandHairline),
            )

            // Connection / active safety-alert status badge
            Text(
                text = state.connectionBadge,
                style = MaterialTheme.typography.labelSmall,
                color = statusColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .testTag("live_island_status_badge"),
            )

            Icon(
                imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = stringResource(
                    if (expanded) R.string.live_island_collapse_cd else R.string.live_island_expand_cd,
                ),
                tint = TextSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun ExpandedIslandBody(
    state: LiveIslandState,
    capabilities: LiveIslandCapabilities,
    statusColor: Color,
    onAcknowledgeAlert: () -> Unit,
    onToggleRecording: () -> Unit,
    onStopStream: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onOpenPromotedSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 14.dp, bottom = 12.dp)
            .testTag("live_island_expanded_body"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        HorizontalDivider(color = IslandHairline, thickness = 1.dp)

        // Distinct safety alert banner when hazard or hardware drop is active
        if (state.safetyEvent !is SafetyEvent.None) {
            SafetyAlertStrip(
                event = state.safetyEvent,
                onAcknowledge = onAcknowledgeAlert,
            )
        }

        // Core automotive metrics: Speed, RPM, GPS, OBD-II
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IslandMetricCell(
                label = "SPEED",
                value = "${state.speedKmh} km/h",
                detail = state.speedSource,
                accent = TextPrimary,
                modifier = Modifier
                    .weight(1f)
                    .testTag("live_island_metric_speed"),
            )
            IslandMetricCell(
                label = "RPM",
                value = state.rpm?.let { String.format(Locale.US, "%,d", it) } ?: "--",
                detail = if (state.isObd2Connected) "ECU" else "NO ECU",
                accent = if (state.isObd2Connected) AmberTelemetry else TextMuted,
                modifier = Modifier
                    .weight(1f)
                    .testTag("live_island_metric_rpm"),
            )
            IslandMetricCell(
                label = "GPS",
                value = state.gpsStatus,
                detail = if (state.hasGpsFix) "LOCKED" else "WAIT",
                accent = if (state.hasGpsFix && !state.isTelemetryStale) SignalEmerald else AmberTelemetry,
                modifier = Modifier
                    .weight(1f)
                    .testTag("live_island_metric_gps"),
            )
            IslandMetricCell(
                label = "OBD-II",
                value = state.obd2Status,
                detail = if (state.isObd2Connected) "LINK" else "IDLE",
                accent = if (state.isObd2Connected) SignalEmerald else TextMuted,
                modifier = Modifier
                    .weight(1f)
                    .testTag("live_island_metric_obd"),
            )
        }

        // Road condition bar
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("live_island_road_condition"),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "ROAD CONDITION",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = state.roadConditionLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = roadConditionColor(state),
                    maxLines = 1,
                    softWrap = false,
                )
            }
            LinearProgressIndicator(
                progress = { (state.roadScore / 100f).coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp)),
                color = roadConditionColor(state),
                trackColor = IslandSurfaceElevated,
                strokeCap = StrokeCap.Round,
            )
        }

        // Foreground service error banner if OS blocked background start
        if (!capabilities.serviceError.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = AlertCrimson.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, AlertCrimson.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = capabilities.serviceError,
                    style = MaterialTheme.typography.labelSmall,
                    color = AlertCrimson,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }

        // Live Update / system notification delivery row + quick operational actions
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = capabilities.deliveryMode.label.uppercase(Locale.US),
                    style = MaterialTheme.typography.labelSmall,
                    color = statusColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = state.endpointSummary,
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (state.isActive) {
                OutlinedButton(
                    onClick = onToggleRecording,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("live_island_record_button"),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    border = BorderStroke(
                        1.dp,
                        if (state.isRecording) AlertCrimson.copy(alpha = 0.65f) else IslandHairline,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Default.FiberManualRecord,
                        contentDescription = stringResource(
                            if (state.isRecording) R.string.live_island_action_stop_record else R.string.live_island_action_record,
                        ),
                        tint = if (state.isRecording) AlertCrimson else TextSecondary,
                        modifier = Modifier.size(12.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = stringResource(
                            if (state.isRecording) R.string.live_island_action_stop_record else R.string.live_island_action_record,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (state.isRecording) AlertCrimson else TextPrimary,
                        maxLines = 1,
                        softWrap = false,
                    )
                }

                OutlinedButton(
                    onClick = onStopStream,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("live_island_stop_button"),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    border = BorderStroke(1.dp, AlertCrimson.copy(alpha = 0.65f)),
                ) {
                    Icon(
                        imageVector = Icons.Default.Stop,
                        contentDescription = stringResource(R.string.live_island_action_stop),
                        tint = AlertCrimson,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.live_island_action_stop),
                        style = MaterialTheme.typography.labelSmall,
                        color = AlertCrimson,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }

        // Contextual system action row (only shown when permissions, Live Updates, or battery need user action)
        val needsNotificationPerm = !capabilities.hasNotificationPermission || !capabilities.areNotificationsEnabled
        val needsPromotedOptIn = !needsNotificationPerm &&
            capabilities.supportsAndroidLiveUpdates &&
            !capabilities.canPostPromotedNotifications
        val needsBatteryAction = !capabilities.isBatteryOptimizationIgnored

        if (needsNotificationPerm || needsPromotedOptIn || needsBatteryAction) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (needsNotificationPerm) {
                    OutlinedButton(
                        onClick = onRequestNotificationPermission,
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("live_island_enable_notifications_button"),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        border = BorderStroke(1.dp, AmberTelemetry.copy(alpha = 0.65f)),
                    ) {
                        Icon(
                            imageVector = Icons.Default.NotificationsOff,
                            contentDescription = stringResource(R.string.live_island_enable_notifications),
                            tint = AmberTelemetry,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.live_island_enable_notifications),
                            style = MaterialTheme.typography.labelSmall,
                            color = AmberTelemetry,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else if (needsPromotedOptIn) {
                    OutlinedButton(
                        onClick = onOpenPromotedSettings,
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("live_island_enable_promoted_button"),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.65f)),
                    ) {
                        Icon(
                            imageVector = Icons.Default.NotificationsActive,
                            contentDescription = stringResource(R.string.live_island_enable_promoted),
                            tint = ElectricCyan,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.live_island_enable_promoted),
                            style = MaterialTheme.typography.labelSmall,
                            color = ElectricCyan,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                if (needsBatteryAction) {
                    OutlinedButton(
                        onClick = onOpenBatterySettings,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("live_island_battery_button"),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        border = BorderStroke(1.dp, IslandHairline),
                    ) {
                        Icon(
                            imageVector = Icons.Default.BatteryAlert,
                            contentDescription = stringResource(R.string.live_island_battery_settings),
                            tint = TextSecondary,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Battery",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SafetyAlertStrip(
    event: SafetyEvent,
    onAcknowledge: () -> Unit,
) {
    val (accent, title, subtitle) = when (event) {
        is SafetyEvent.CollisionRisk -> Triple(
            AlertCrimson,
            "COLLISION RISK",
            String.format(Locale.US, "%.2fG deceleration at %d km/h", event.decelerationG, event.speedKmh),
        )
        is SafetyEvent.PotholeImpact -> Triple(
            AmberTelemetry,
            "POTHOLE IMPACT",
            String.format(
                Locale.US,
                "%.1f m/s² vertical · %.1f RMS",
                event.verticalAccelMps2,
                event.vibrationRms,
            ),
        )
        is SafetyEvent.HardwareDisconnected -> Triple(
            if (event.component == DisconnectedHardware.UDP_BRIDGE ||
                event.component == DisconnectedHardware.STALE_TELEMETRY
            ) {
                AlertCrimson
            } else {
                AmberTelemetry
            },
            "${event.component.displayName.uppercase(Locale.US)} OFFLINE",
            event.detail,
        )
        SafetyEvent.None -> return
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("live_island_safety_alert_banner"),
        shape = RoundedCornerShape(10.dp),
        color = accent.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.6f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = if (event is SafetyEvent.CollisionRisk) {
                    Icons.Default.ReportProblem
                } else {
                    Icons.Default.Warning
                },
                contentDescription = title,
                tint = accent,
                modifier = Modifier.size(18.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(
                onClick = onAcknowledge,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("live_island_acknowledge_button"),
                colors = ButtonDefaults.textButtonColors(contentColor = accent),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(
                    text = stringResource(R.string.live_island_action_acknowledge),
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun IslandMetricCell(
    label: String,
    value: String,
    detail: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = IslandSurfaceElevated,
        border = BorderStroke(1.dp, IslandHairline),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelMedium,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Setup-tab configuration card for RoadEye Live Island preferences, Android Live Updates status,
 * battery optimization guidance, and Vivo OriginOS fallback transparency.
 */
@Composable
fun LiveIslandSettingsCard(
    liveIslandEnabled: Boolean,
    capabilities: LiveIslandCapabilities,
    onLiveIslandEnabledChanged: (Boolean) -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onOpenPromotedSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    HudCard(
        title = "LIVE ISLAND & NOTIFICATIONS",
        icon = Icons.Default.NotificationsActive,
        iconContentDescription = "RoadEye Live Island settings",
        accentColor = ElectricCyan,
        modifier = modifier.testTag("live_island_settings_card"),
        trailingBadge = {
            StatusPill(
                label = capabilities.deliveryMode.label.uppercase(Locale.US),
                color = when (capabilities.deliveryMode) {
                    LiveIslandDeliveryMode.ANDROID_LIVE_UPDATE -> SignalEmerald
                    LiveIslandDeliveryMode.ANDROID_ONGOING_FALLBACK -> ElectricCyan
                    LiveIslandDeliveryMode.PERMISSION_REQUIRED -> AlertCrimson
                    LiveIslandDeliveryMode.SUPPRESSED_BY_USER -> AmberTelemetry
                },
            )
        },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "RoadEye Live Island Pill",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "Compact in-app safety capsule paired with Android Live Updates",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary,
                )
            }
            Switch(
                checked = liveIslandEnabled,
                onCheckedChange = onLiveIslandEnabledChanged,
                modifier = Modifier.testTag("live_island_enabled_switch"),
            )
        }

        HorizontalDivider(color = CockpitOutline.copy(alpha = 0.5f))

        Text(
            text = capabilities.oemCompatibilityNote,
            style = MaterialTheme.typography.bodyMedium,
            color = TextSecondary,
            modifier = Modifier.testTag("live_island_oem_note"),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!capabilities.hasNotificationPermission || !capabilities.areNotificationsEnabled) {
                OutlinedButton(
                    onClick = onRequestNotificationPermission,
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize(),
                    border = BorderStroke(1.dp, AmberTelemetry.copy(alpha = 0.7f)),
                ) {
                    Text(
                        text = stringResource(R.string.live_island_enable_notifications),
                        style = MaterialTheme.typography.labelSmall,
                        color = AmberTelemetry,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else if (capabilities.supportsAndroidLiveUpdates) {
                OutlinedButton(
                    onClick = onOpenPromotedSettings,
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize(),
                    border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.7f)),
                ) {
                    Text(
                        text = stringResource(R.string.live_island_enable_promoted),
                        style = MaterialTheme.typography.labelSmall,
                        color = ElectricCyan,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            OutlinedButton(
                onClick = onOpenBatterySettings,
                modifier = Modifier
                    .weight(1f)
                    .minimumInteractiveComponentSize(),
                border = BorderStroke(1.dp, CockpitOutline),
            ) {
                Icon(
                    imageVector = Icons.Default.Tune,
                    contentDescription = stringResource(R.string.live_island_battery_settings),
                    tint = TextSecondary,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (capabilities.isBatteryOptimizationIgnored) {
                        "Battery Unrestricted"
                    } else {
                        stringResource(R.string.live_island_battery_settings)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (capabilities.isBatteryOptimizationIgnored) SignalEmerald else TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun resolveStatusColor(state: LiveIslandState): Color = when (state.severity) {
    LiveIslandSeverity.CRITICAL -> AlertCrimson
    LiveIslandSeverity.WARNING -> AmberTelemetry
    LiveIslandSeverity.CAUTION -> AmberTelemetry
    LiveIslandSeverity.NOMINAL -> when (state.connectionState) {
        LiveIslandConnectionState.LIVE -> SignalEmerald
        LiveIslandConnectionState.DEGRADED -> AmberTelemetry
        LiveIslandConnectionState.DISCONNECTED -> AlertCrimson
        LiveIslandConnectionState.STANDBY -> TextMuted
    }
}

private fun roadConditionColor(state: LiveIslandState): Color = when {
    state.safetyEvent is SafetyEvent.PotholeImpact || state.roadScore < 45 -> AlertCrimson
    state.roadScore < 75 -> AmberTelemetry
    else -> SignalEmerald
}
