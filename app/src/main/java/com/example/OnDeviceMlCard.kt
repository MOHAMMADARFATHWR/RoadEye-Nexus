package com.example

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import java.util.Locale

/**
 * Cockpit card displaying live **on-device** machine learning outputs:
 * - LiteRT 2.3.0 `CompiledModel` surface classification probabilities (`SMOOTH`, `MODERATE`, `ROUGH`, `HAZARD`)
 * - Active accelerator runtime badge (`LITERT GPU`, `LITERT CPU`, or `LOCAL FP32`) & inference latency
 * - Online unsupervised Welford baseline progress, Mahalanobis-like anomaly score, and driving style
 */
@Composable
fun OnDeviceMlCard(
    mlState: OnDeviceMlState,
    onResetBaseline: () -> Unit,
    modifier: Modifier = Modifier,
    onRunEvaluation: () -> Unit = {},
) {
    var showEvaluation by remember { mutableStateOf(false) }
    val runtimeColor = when (mlState.runtime) {
        MlRuntimeKind.LITERT_GPU -> SignalEmerald
        MlRuntimeKind.LITERT_CPU -> ElectricCyan
        MlRuntimeKind.KOTLIN_FALLBACK -> AmberTelemetry
        MlRuntimeKind.INITIALIZING -> TextSecondary
        MlRuntimeKind.DISABLED -> TextMuted
    }
    val surfaceColor = when (mlState.predictedSurface) {
        SurfaceMlLabel.SMOOTH -> SignalEmerald
        SurfaceMlLabel.MODERATE -> AmberTelemetry
        SurfaceMlLabel.ROUGH -> AmberTelemetry
        SurfaceMlLabel.HAZARD_SPIKE -> AlertCrimson
    }
    val styleColor = when (mlState.drivingStyle) {
        DrivingStyleClass.ECO_SMOOTH -> SignalEmerald
        DrivingStyleClass.BALANCED -> ElectricCyan
        DrivingStyleClass.SPIRITED -> AmberTelemetry
        DrivingStyleClass.AGGRESSIVE -> AlertCrimson
        DrivingStyleClass.CALIBRATING -> TextSecondary
    }
    val anomalyColor = when {
        mlState.isAnomalyDetected || mlState.anomalyScore >= 60 -> AlertCrimson
        mlState.anomalyScore >= 35 -> AmberTelemetry
        else -> SignalEmerald
    }

    HudCard(
        title = stringResource(R.string.ml_card_title),
        icon = Icons.Default.Memory,
        iconContentDescription = stringResource(R.string.ml_card_icon_cd),
        accentColor = ElectricCyan,
        modifier = modifier.testTag("on_device_ml_card"),
        trailingBadge = {
            StatusPill(
                label = mlState.runtime.badgeLabel,
                color = runtimeColor,
            )
        },
    ) {
        if (!mlState.enabled) {
            Text(
                text = "Local ML inference is paused. Re-enable On-Device ML in Setup to resume real-time LiteRT surface classification and anomaly detection.",
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
            )
            return@HudCard
        }

        // Top KPI summary grid (2x2 compact tiles, zero crowding on narrow phones)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MlStatTile(
                label = "PREDICTED",
                value = if (mlState.isUncertain) "UNCERTAIN" else mlState.predictedSurface.displayName,
                subtext = String.format(
                    Locale.US,
                    "%.0f%% conf · Δ%.0f%%",
                    mlState.confidence * 100f,
                    mlState.confidenceMargin * 100f,
                ),
                accent = if (mlState.isUncertain) TextSecondary else surfaceColor,
                modifier = Modifier.weight(1f),
            )
            MlStatTile(
                label = "DRIVING STYLE",
                value = mlState.drivingStyle.displayName,
                subtext = if (mlState.inferenceLatencyMs > 0f) {
                    String.format(
                        Locale.US,
                        "P50 %.1f · P95 %.1f ms",
                        mlState.p50LatencyMs,
                        mlState.p95LatencyMs,
                    )
                } else {
                    "Warming up..."
                },
                accent = styleColor,
                modifier = Modifier.weight(1f),
            )
        }

        // 4-Class Softmax Probability Distribution
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "NEURAL SURFACE PROBABILITIES (8→16→4)",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            mlState.probabilities.forEach { entry ->
                val barColor = when (entry.label) {
                    SurfaceMlLabel.SMOOTH -> SignalEmerald
                    SurfaceMlLabel.MODERATE -> ElectricCyan
                    SurfaceMlLabel.ROUGH -> AmberTelemetry
                    SurfaceMlLabel.HAZARD_SPIKE -> AlertCrimson
                }
                MlProbabilityBar(
                    label = entry.label.displayName,
                    probability = entry.probability,
                    accent = barColor,
                    isTop = entry.label == mlState.predictedSurface,
                )
            }
        }

        HorizontalDivider(color = CockpitOutline.copy(alpha = 0.55f))

        // Online Unsupervised Anomaly Score + Baseline Progress + Reset
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (mlState.baselineProgress >= 1f) {
                            "BASELINE CALIBRATED"
                        } else {
                            String.format(
                                Locale.US,
                                "LEARNING BASELINE %.0f%%",
                                mlState.baselineProgress * 100f,
                            )
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (mlState.baselineProgress >= 1f) SignalEmerald else AmberTelemetry,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = String.format(
                            Locale.US,
                            "ANOM %d · %.1fσ",
                            mlState.anomalyScore,
                            mlState.anomalyZScore,
                        ),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = anomalyColor,
                        maxLines = 1,
                    )
                }
                val animatedProgress by animateFloatAsState(
                    targetValue = mlState.baselineProgress.coerceIn(0f, 1f),
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                    label = "ml_baseline_progress",
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(animatedProgress.coerceAtLeast(0.02f))
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (mlState.baselineProgress >= 1f) SignalEmerald else AmberTelemetry),
                    )
                }
            }

            OutlinedButton(
                onClick = onResetBaseline,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                border = BorderStroke(1.dp, CockpitOutline),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("ml_reset_baseline_button"),
            ) {
                Icon(
                    imageVector = Icons.Default.RestartAlt,
                    contentDescription = stringResource(R.string.ml_reset_baseline),
                    tint = TextSecondary,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.ml_reset_baseline),
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                    maxLines = 1,
                )
            }
        }

        if (mlState.isAnomalyDetected) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = AlertCrimson.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, AlertCrimson.copy(alpha = 0.55f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("ml_anomaly_banner"),
            ) {
                Text(
                    text = String.format(
                        Locale.US,
                        "Unusual motion/acoustic signature detected (%.1fσ above learned baseline)",
                        mlState.anomalyZScore,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = AlertCrimson,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }

        TextButton(
            onClick = { showEvaluation = !showEvaluation },
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
            modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .testTag("ml_eval_toggle_button"),
        ) {
            Icon(
                imageVector = if (showEvaluation) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = "Toggle ML evaluation dashboard",
                tint = ElectricCyan,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = if (showEvaluation) "Hide Evaluation & Latency" else "Evaluation & Latency Dashboard",
                style = MaterialTheme.typography.labelMedium,
                color = ElectricCyan,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        AnimatedVisibility(visible = showEvaluation) {
            MlEvaluationDashboardPanel(
                mlState = mlState,
                onRunEvaluation = onRunEvaluation,
            )
        }

        Text(
            text = "100% on-device · LiteRT 2.3.0 CompiledModel + online Welford anomaly detector",
            style = MaterialTheme.typography.labelSmall,
            color = TextMuted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun MlStatTile(
    label: String,
    value: String,
    subtext: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = TextMuted,
                maxLines = 1,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                ),
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtext,
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MlProbabilityBar(
    label: String,
    probability: Float,
    accent: Color,
    isTop: Boolean,
) {
    val animatedFrac by animateFloatAsState(
        targetValue = probability.coerceIn(0f, 1f),
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "ml_prob_$label",
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = if (isTop) FontWeight.Bold else FontWeight.Normal,
            ),
            color = if (isTop) TextPrimary else TextSecondary,
            maxLines = 1,
            modifier = Modifier.width(68.dp),
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(animatedFrac.coerceAtLeast(0.015f))
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (isTop) accent else accent.copy(alpha = 0.45f)),
            )
        }
        Text(
            text = String.format(Locale.US, "%3.0f%%", probability * 100f),
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = if (isTop) FontWeight.Bold else FontWeight.Normal,
            ),
            color = if (isTop) accent else TextMuted,
            modifier = Modifier.width(34.dp),
        )
    }
}
