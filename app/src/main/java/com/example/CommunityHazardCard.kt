package com.example

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.LocationSearching
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.theme.AlertCrimson
import com.example.ui.theme.AmberTelemetry
import com.example.ui.theme.CockpitOutline
import com.example.ui.theme.CockpitSurfaceElevated
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.TextSecondary

@Composable
fun CommunityHazardCard(
    hazardState: CommunityHazardUiState,
    hasValidGpsFix: Boolean,
    isSignedIn: Boolean,
    voiceAlertsEnabled: Boolean,
    onReportPothole: () -> Unit,
    onReportBraking: () -> Unit,
    onPreviewVoice: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val badgeColor = when (hazardState.status) {
        HazardRadarStatus.ACTIVE -> if (hazardState.activeAlert != null) AmberTelemetry else SignalEmerald
        HazardRadarStatus.WAITING_FOR_GPS -> AmberTelemetry
        HazardRadarStatus.ERROR -> AlertCrimson
        HazardRadarStatus.SIGN_IN_REQUIRED, HazardRadarStatus.OFF -> TextSecondary
    }

    HudCard(
        title = stringResource(R.string.community_radar_title),
        icon = Icons.Default.LocationSearching,
        iconContentDescription = stringResource(R.string.community_radar_icon_cd),
        accentColor = badgeColor,
        modifier = modifier.testTag("community_hazard_card"),
        trailingBadge = {
            StatusPill(
                label = hazardState.status.label,
                color = badgeColor,
            )
        },
    ) {
        val active = hazardState.activeAlert
        if (active != null) {
            val alertColor = if (active.hazard.hazardType == CommunityHazardRecord.HAZARD_COLLISION) {
                AlertCrimson
            } else {
                AmberTelemetry
            }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = alertColor.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, alertColor.copy(alpha = 0.55f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("community_active_alert_banner"),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = null,
                                tint = alertColor,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = CommunityHazardSpatial.displayHazardLabel(active.hazard.hazardType),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = alertColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        StatusPill(
                            label = "${CommunityHazardSpatial.formatCompactDistance(active.distanceMeters)} · ${active.hazard.reportCount}×",
                            color = alertColor,
                        )
                    }
                    Text(
                        text = active.spokenPrompt,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        } else {
            val summaryText = when (hazardState.status) {
                HazardRadarStatus.OFF -> "Community proximity voice radar is paused in Setup."
                HazardRadarStatus.SIGN_IN_REQUIRED -> "Sign in with Google to hear nearby multi-driver hazard alerts."
                HazardRadarStatus.WAITING_FOR_GPS -> "Waiting for a GPS fix to scan road hazards within ${hazardState.alertRadiusM} m."
                HazardRadarStatus.ERROR -> hazardState.lastReportMessage ?: "Unable to sync nearby hazards right now."
                HazardRadarStatus.ACTIVE -> if (voiceAlertsEnabled) {
                    "All clear within ${hazardState.alertRadiusM} m. Voice callouts armed."
                } else {
                    "All clear within ${hazardState.alertRadiusM} m. Enable Voice TTS to hear alerts."
                }
            }
            Text(
                text = summaryText,
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary,
                modifier = Modifier.testTag("community_radar_status_text"),
            )
        }

        if (hazardState.nearbyHazards.size > 1) {
            HorizontalDivider(color = CockpitOutline.copy(alpha = 0.45f))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                hazardState.nearbyHazards.take(3).forEach { item ->
                    val dotColor = if (item.hazard.hazardType == CommunityHazardRecord.HAZARD_COLLISION) {
                        AlertCrimson
                    } else {
                        AmberTelemetry
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = CockpitSurfaceElevated,
                        border = BorderStroke(1.dp, CockpitOutline.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = CommunityHazardSpatial.displayHazardLabel(item.hazard.hazardType) +
                                    if (item.isAhead) " (ahead)" else "",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "${CommunityHazardSpatial.formatCompactDistance(item.distanceMeters)} · ${item.hazard.reportCount} drivers",
                                style = MaterialTheme.typography.labelSmall,
                                color = dotColor,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
            }
        }

        hazardState.lastReportMessage?.let { statusMsg ->
            if (hazardState.status == HazardRadarStatus.ACTIVE) {
                Text(
                    text = statusMsg,
                    style = MaterialTheme.typography.labelSmall,
                    color = ElectricCyan,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        val canReport = isSignedIn && hasValidGpsFix
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onReportPothole,
                enabled = canReport,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(
                    1.dp,
                    if (canReport) AmberTelemetry.copy(alpha = 0.7f) else CockpitOutline.copy(alpha = 0.4f),
                ),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = AmberTelemetry,
                    disabledContentColor = TextSecondary.copy(alpha = 0.5f),
                ),
                modifier = Modifier
                    .weight(1f)
                    .minimumInteractiveComponentSize()
                    .testTag("community_report_pothole_button"),
            ) {
                Text(
                    text = stringResource(R.string.community_report_pothole),
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            OutlinedButton(
                onClick = onReportBraking,
                enabled = canReport,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(
                    1.dp,
                    if (canReport) AlertCrimson.copy(alpha = 0.7f) else CockpitOutline.copy(alpha = 0.4f),
                ),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = AlertCrimson,
                    disabledContentColor = TextSecondary.copy(alpha = 0.5f),
                ),
                modifier = Modifier
                    .weight(1f)
                    .minimumInteractiveComponentSize()
                    .testTag("community_report_braking_button"),
            ) {
                Text(
                    text = stringResource(R.string.community_report_braking),
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        OutlinedButton(
            onClick = onPreviewVoice,
            shape = RoundedCornerShape(8.dp),
            border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.6f)),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = ElectricCyan),
            modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .testTag("community_test_voice_button"),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = stringResource(R.string.community_test_voice),
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
    }
}
