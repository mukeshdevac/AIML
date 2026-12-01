package com.titanrover.ai.features.dashboard

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.titanrover.ai.core.models.ServoAxesConfig
import com.titanrover.ai.core.models.ServoCommand

/**
 * Independent per-axis servo controls (no manual drive pad since mobile is mounted on robot).
 * Supports 1-DOF (Pan only or Tilt only), 2-DOF (Pan + Tilt), and 3-axis (with Aux) mounts.
 */
@Composable
fun ManualControlPanel(
    axesConfig: ServoAxesConfig,
    servoClampedWarning: Boolean,
    onAxesConfigChange: (ServoAxesConfig) -> Unit,
    onServo: (pan: Float, tilt: Float, aux: Float) -> Unit
) {
    var pan by remember { mutableFloatStateOf(0f) }
    var tilt by remember { mutableFloatStateOf(0f) }
    var aux by remember { mutableFloatStateOf(0f) }
    val limits = ServoCommand.DEFAULT_LIMITS

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Mount DOF Quick Presets
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Mount Servo Configuration", style = MaterialTheme.typography.titleSmall)
                    OutlinedButton(onClick = {
                        pan = 0f; tilt = 0f; aux = 0f
                        onServo(0f, 0f, 0f)
                    }) { Text("Center All") }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = axesConfig.panEnabled && !axesConfig.tiltEnabled && !axesConfig.auxEnabled,
                        onClick = { onAxesConfigChange(ServoAxesConfig(panEnabled = true, tiltEnabled = false, auxEnabled = false)) },
                        label = { Text("1-DOF Pan") }
                    )
                    FilterChip(
                        selected = !axesConfig.panEnabled && axesConfig.tiltEnabled && !axesConfig.auxEnabled,
                        onClick = { onAxesConfigChange(ServoAxesConfig(panEnabled = false, tiltEnabled = true, auxEnabled = false)) },
                        label = { Text("1-DOF Tilt") }
                    )
                    FilterChip(
                        selected = axesConfig.panEnabled && axesConfig.tiltEnabled && !axesConfig.auxEnabled,
                        onClick = { onAxesConfigChange(ServoAxesConfig(panEnabled = true, tiltEnabled = true, auxEnabled = false)) },
                        label = { Text("2-DOF Pan+Tilt") }
                    )
                    FilterChip(
                        selected = axesConfig.panEnabled && axesConfig.tiltEnabled && axesConfig.auxEnabled,
                        onClick = { onAxesConfigChange(ServoAxesConfig(panEnabled = true, tiltEnabled = true, auxEnabled = true)) },
                        label = { Text("3-Axis") }
                    )
                }

                if (servoClampedWarning) {
                    Text(
                        text = "Servo angle clamped to protect USB-C OTG cable",
                        color = Color(0xFFFFB300),
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
        }

        // Separate Axis 1: Pan (S3 / GPIO 3)
        ServoAxisCard(
            title = "Pan Axis (S3 / GPIO 3)",
            enabled = axesConfig.panEnabled,
            value = pan,
            min = limits.panMin,
            max = limits.panMax,
            onToggle = { enabled ->
                if (!enabled) pan = 0f
                onAxesConfigChange(axesConfig.copy(panEnabled = enabled))
            },
            onValueChange = {
                pan = it
                onServo(pan, tilt, aux)
            },
            onCenter = {
                pan = 0f
                onServo(pan, tilt, aux)
            }
        )

        // Separate Axis 2: Tilt (S5 / GPIO 5)
        ServoAxisCard(
            title = "Tilt Axis (S5 / GPIO 5)",
            enabled = axesConfig.tiltEnabled,
            value = tilt,
            min = limits.tiltMin,
            max = limits.tiltMax,
            onToggle = { enabled ->
                if (!enabled) tilt = 0f
                onAxesConfigChange(axesConfig.copy(tiltEnabled = enabled))
            },
            onValueChange = {
                tilt = it
                onServo(pan, tilt, aux)
            },
            onCenter = {
                tilt = 0f
                onServo(pan, tilt, aux)
            }
        )

        // Separate Axis 3: Aux (S4 / GPIO 4)
        ServoAxisCard(
            title = "Aux Axis (S4 / GPIO 4)",
            enabled = axesConfig.auxEnabled,
            value = aux,
            min = limits.auxMin,
            max = limits.auxMax,
            onToggle = { enabled ->
                if (!enabled) aux = 0f
                onAxesConfigChange(axesConfig.copy(auxEnabled = enabled))
            },
            onValueChange = {
                aux = it
                onServo(pan, tilt, aux)
            },
            onCenter = {
                aux = 0f
                onServo(pan, tilt, aux)
            }
        )
    }
}

@Composable
private fun ServoAxisCard(
    title: String,
    enabled: Boolean,
    value: Float,
    min: Float,
    max: Float,
    onToggle: (Boolean) -> Unit,
    onValueChange: (Float) -> Unit,
    onCenter: () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = if (enabled) "${value.toInt()}° [${min.toInt()}°..${max.toInt()}°]" else "Disabled (Not mounted)",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (enabled) Color(0xFF80CBC4) else Color.Gray
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (enabled) {
                        OutlinedButton(onClick = onCenter) { Text("0°") }
                    }
                    Switch(checked = enabled, onCheckedChange = onToggle)
                }
            }
            if (enabled) {
                Slider(
                    value = value,
                    onValueChange = onValueChange,
                    valueRange = min..max
                )
            }
        }
    }
}
