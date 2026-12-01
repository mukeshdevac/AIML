package com.titanrover.ai.features.dashboard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.titanrover.ai.ai_engine.VisionOverlayState
import com.titanrover.ai.ai_engine.depth.DepthLensMode
import com.titanrover.ai.ai_engine.depth.MultiLensCapabilities

@Composable
fun DepthEstimationScreen(
    capabilities: MultiLensCapabilities,
    lensMode: DepthLensMode,
    isDepthActive: Boolean,
    activeZoomRatio: Float,
    lockedTargetId: Int?,
    overlayState: VisionOverlayState,
    onSelectLensMode: (DepthLensMode) -> Unit,
    onSelectTargetAnchor: (Int?) -> Unit,
    onStartDepth: () -> Unit,
    onStopDepth: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Multi-Lens Hardware Card
        Card(
            colors = CardDefaults.cardColors(containerColor = TitanColors.CardSurface),
            border = BorderStroke(1.dp, TitanColors.CardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Multi-Lens Human Fixation Depth",
                        style = MaterialTheme.typography.titleSmall,
                        color = TitanColors.CyberCyan,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (capabilities.isMultiLensSupported) "MULTI-LENS" else "SINGLE-LENS",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.Black,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .background(
                                if (capabilities.isMultiLensSupported) TitanColors.NeonEmerald else Color(0xFFFFB300),
                                RoundedCornerShape(6.dp)
                            )
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
                Text(
                    text = "${capabilities.deviceName} • ${capabilities.lenses.size} rear lens(es) • Zoom ${"%.1f".format(activeZoomRatio)}x",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White
                )
                if (capabilities.lenses.isNotEmpty()) {
                    Text(
                        text = capabilities.lenses.joinToString(" | ") {
                            "${it.role}: ${"%.1f".format(it.focalLengthMm)}mm (${it.hfovDeg.toInt()}°)"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = TitanColors.MutedText
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onStartDepth,
                        enabled = !isDepthActive,
                        colors = ButtonDefaults.buttonColors(containerColor = TitanColors.CyberCyan, contentColor = Color.Black),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (isDepthActive) "Depth AI Active" else "Start Depth AI", fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = onStopDepth,
                        enabled = isDepthActive
                    ) {
                        Text("Stop")
                    }
                }
            }
        }

        // Lens Fixation Mode Selector
        Card(
            colors = CardDefaults.cardColors(containerColor = TitanColors.CardSurface),
            border = BorderStroke(1.dp, TitanColors.CardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Lens & Focal Accommodation Mode",
                    style = MaterialTheme.typography.labelMedium,
                    color = TitanColors.CyberCyan,
                    fontWeight = FontWeight.SemiBold
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    DepthLensMode.entries.forEach { mode ->
                        FilterChip(
                            selected = lensMode == mode,
                            onClick = { onSelectLensMode(mode) },
                            label = { Text(mode.label, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
                Text(
                    text = "Human mode: detects YOLO26 objects, fixates one by one, adjusts focal length/focus onto each object, and applies depth to the whole object.",
                    style = MaterialTheme.typography.labelSmall,
                    color = TitanColors.MutedText
                )
            }
        }

        // Live Fixation & Scene Object Depth List
        Card(
            colors = CardDefaults.cardColors(containerColor = TitanColors.CardSurface),
            border = BorderStroke(1.dp, TitanColors.CardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Live Object Depth Map (${overlayState.depthObjects.size} objects)",
                    style = MaterialTheme.typography.titleSmall,
                    color = TitanColors.CyberCyan,
                    fontWeight = FontWeight.Bold
                )
                if (overlayState.depthScanMode.isNotBlank()) {
                    Text(
                        text = "AI Scheduler: ${overlayState.depthScanMode}",
                        style = MaterialTheme.typography.labelSmall,
                        color = TitanColors.NeonEmerald
                    )
                }
                Text(
                    text = "Tap any object/person below (or on camera) to zoom & auto-focus on that individual target.",
                    style = MaterialTheme.typography.labelSmall,
                    color = TitanColors.MutedText
                )
                if (lockedTargetId != null) {
                    OutlinedButton(onClick = { onSelectTargetAnchor(null) }) {
                        Text("Unlock Target #$lockedTargetId (Resume All)", style = MaterialTheme.typography.labelSmall)
                    }
                }
                overlayState.fixatedObjectLabel?.let { fix ->
                    Text(
                        text = "◎ Currently Fixating: $fix",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFFFFD600),
                        fontWeight = FontWeight.Bold
                    )
                }

                if (overlayState.depthObjects.isEmpty()) {
                    Text(
                        text = "Point camera at indoor objects (chair, bottle, laptop, person, keyboard) and tap Start Depth AI.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TitanColors.MutedText
                    )
                } else {
                    overlayState.depthObjects.forEach { obj ->
                        val proxColor = when {
                            obj.distanceMeters < 0.75f -> TitanColors.SafetyRed
                            obj.distanceMeters < 1.8f -> Color(0xFFFFB300)
                            else -> TitanColors.NeonEmerald
                        }
                        val barProgress = (1f - (obj.distanceMeters / 5.0f)).coerceIn(0.08f, 1f)
                        val isTargetLocked = lockedTargetId == obj.anchorId
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    when {
                                        isTargetLocked -> Color(0xFF1F3B2C)
                                        obj.isFixated -> Color(0xFF172B3A)
                                        else -> Color(0xFF0E1621)
                                    },
                                    RoundedCornerShape(8.dp)
                                )
                                .clickable { onSelectTargetAnchor(if (isTargetLocked) null else obj.anchorId) }
                                .padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = (if (obj.isFixated) "◎ " else if (obj.priority == "DYNAMIC") "⚡ " else "📌 ") +
                                        "#${obj.anchorId} " + obj.label.replaceFirstChar { it.uppercase() } +
                                        (obj.appearanceTag?.let { " ($it)" } ?: "") +
                                        " [${obj.priority}]",
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    text = "${"%.2f".format(obj.distanceMeters)} m (${(obj.distanceMeters * 100).toInt()} cm)",
                                    color = proxColor,
                                    fontWeight = FontWeight.Bold,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                            LinearProgressIndicator(
                                progress = { barProgress },
                                color = proxColor,
                                trackColor = Color(0xFF263238),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text(
                                text = "${obj.lensRole} • ${obj.method} • ${obj.motionState} • Bearing ${obj.worldAzimuthDeg.toInt()}°",
                                style = MaterialTheme.typography.labelSmall,
                                color = TitanColors.MutedText
                            )
                        }
                    }
                }
            }
        }
    }
}
