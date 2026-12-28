package com.example

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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

private val SHORT_CLASS_LABELS = listOf("SM", "MD", "RG", "HZ")

/**
 * Expandable on-device ML evaluation panel displaying real live latency percentiles (P50/P95/AVG),
 * uncertainty count, per-class Precision/Recall/F1, and a 4x4 confusion matrix produced by running
 * the active classifier over a deterministic synthetic probe set.
 */
@Composable
fun MlEvaluationDashboardPanel(
    mlState: OnDeviceMlState,
    onRunEvaluation: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.background,
        border = BorderStroke(1.dp, CockpitOutline),
        modifier = modifier
            .fillMaxWidth()
            .testTag("ml_eval_dashboard_panel"),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Live inference latency & uncertainty strip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                EvalKpiCell(
                    label = "P50",
                    value = String.format(Locale.US, "%.2fms", mlState.p50LatencyMs),
                    accent = SignalEmerald,
                    modifier = Modifier.weight(1f),
                )
                EvalKpiCell(
                    label = "P95",
                    value = String.format(Locale.US, "%.2fms", mlState.p95LatencyMs),
                    accent = ElectricCyan,
                    modifier = Modifier.weight(1f),
                )
                EvalKpiCell(
                    label = "AVG",
                    value = String.format(Locale.US, "%.2fms", mlState.avgLatencyMs),
                    accent = TextPrimary,
                    modifier = Modifier.weight(1f),
                )
                EvalKpiCell(
                    label = "UNCERT",
                    value = mlState.uncertainCount.toString(),
                    accent = if (mlState.uncertainCount > 0L) AmberTelemetry else TextSecondary,
                    modifier = Modifier.weight(0.9f),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${mlState.totalLatencySamples} latency samples · ${mlState.totalInferences} runs",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = onRunEvaluation,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.65f)),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("ml_run_eval_button"),
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = "Run ML self-evaluation benchmark",
                        tint = ElectricCyan,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (mlState.evaluationReport == null) "Run Benchmark" else "Re-run",
                        style = MaterialTheme.typography.labelSmall,
                        color = ElectricCyan,
                        maxLines = 1,
                    )
                }
            }

            val report = mlState.evaluationReport
            if (report == null) {
                Text(
                    text = "Tap Run Benchmark to execute the 16-probe synthetic self-check on the active runtime (${mlState.runtime.badgeLabel}) and inspect Precision, Recall, F1, and the 4×4 confusion matrix.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
            } else {
                HorizontalDivider(color = CockpitOutline.copy(alpha = 0.55f))

                // Summary pills
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusPill(
                        label = String.format(Locale.US, "ACC %.0f%%", report.overallAccuracy * 100f),
                        color = if (report.overallAccuracy >= 0.85f) SignalEmerald else AmberTelemetry,
                    )
                    StatusPill(
                        label = String.format(Locale.US, "F1 %.2f", report.macroF1),
                        color = if (report.macroF1 >= 0.85f) ElectricCyan else AmberTelemetry,
                    )
                    StatusPill(
                        label = "N=${report.totalSamples}",
                        color = TextSecondary,
                    )
                }

                // Per-class Precision / Recall / F1 table
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        TableHeaderText("CLASS", Modifier.weight(1.4f), TextAlign.Start)
                        TableHeaderText("PREC", Modifier.weight(1f), TextAlign.End)
                        TableHeaderText("REC", Modifier.weight(1f), TextAlign.End)
                        TableHeaderText("F1", Modifier.weight(1f), TextAlign.End)
                    }
                    report.perClass.forEach { metric ->
                        val clsColor = when (metric.label) {
                            SurfaceMlLabel.SMOOTH -> SignalEmerald
                            SurfaceMlLabel.MODERATE -> ElectricCyan
                            SurfaceMlLabel.ROUGH -> AmberTelemetry
                            SurfaceMlLabel.HAZARD_SPIKE -> AlertCrimson
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("ml_eval_row_${metric.label.name.lowercase(Locale.US)}"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = metric.label.displayName,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontWeight = FontWeight.Bold,
                                ),
                                color = clsColor,
                                maxLines = 1,
                                modifier = Modifier.weight(1.4f),
                            )
                            NumericCell(String.format(Locale.US, "%.2f", metric.precision), Modifier.weight(1f))
                            NumericCell(String.format(Locale.US, "%.2f", metric.recall), Modifier.weight(1f))
                            NumericCell(
                                String.format(Locale.US, "%.2f", metric.f1),
                                Modifier.weight(1f),
                                color = if (metric.f1 >= 0.85f) SignalEmerald else AmberTelemetry,
                                bold = true,
                            )
                        }
                    }
                }

                HorizontalDivider(color = CockpitOutline.copy(alpha = 0.55f))

                // 4x4 Confusion Matrix (Rows = Actual, Cols = Predicted)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ml_confusion_matrix"),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = "CONFUSION MATRIX (ROW=ACTUAL · COL=PRED)",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Box(modifier = Modifier.width(30.dp))
                        SHORT_CLASS_LABELS.forEach { colLabel ->
                            Text(
                                text = colLabel,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                ),
                                color = TextMuted,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    report.confusionMatrix.forEachIndexed { r, rowValues ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = SHORT_CLASS_LABELS.getOrElse(r) { "C$r" },
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontWeight = FontWeight.Bold,
                                ),
                                color = TextSecondary,
                                modifier = Modifier.width(30.dp),
                            )
                            rowValues.forEachIndexed { c, count ->
                                val isDiagonal = r == c
                                val cellBg = when {
                                    isDiagonal && count > 0 -> SignalEmerald.copy(alpha = 0.22f)
                                    !isDiagonal && count > 0 -> AlertCrimson.copy(alpha = 0.24f)
                                    else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                                }
                                val cellText = when {
                                    isDiagonal && count > 0 -> SignalEmerald
                                    !isDiagonal && count > 0 -> AlertCrimson
                                    else -> TextMuted
                                }
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .weight(1f)
                                        .background(cellBg, RoundedCornerShape(4.dp))
                                        .padding(vertical = 4.dp),
                                ) {
                                    Text(
                                        text = count.toString(),
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontFeatureSettings = "tnum",
                                            fontWeight = if (count > 0) FontWeight.Bold else FontWeight.Normal,
                                        ),
                                        color = cellText,
                                    )
                                }
                            }
                        }
                    }
                }

                Text(
                    text = "${report.datasetLabel} · avg ${String.format(Locale.US, "%.2f", report.avgProbeLatencyMs)} ms/probe — not a labeled real-road dataset.",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun EvalKpiCell(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = TextMuted,
                maxLines = 1,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    fontFeatureSettings = "tnum",
                    fontWeight = FontWeight.Bold,
                ),
                color = accent,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun TableHeaderText(
    text: String,
    modifier: Modifier,
    align: TextAlign,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
        color = TextMuted,
        textAlign = align,
        maxLines = 1,
        modifier = modifier,
    )
}

@Composable
private fun NumericCell(
    text: String,
    modifier: Modifier,
    color: Color = TextPrimary,
    bold: Boolean = false,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall.copy(
            fontFamily = JetBrainsMonoFontFamily,
            fontFeatureSettings = "tnum",
            fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
        ),
        color = color,
        textAlign = TextAlign.End,
        maxLines = 1,
        modifier = modifier,
    )
}
