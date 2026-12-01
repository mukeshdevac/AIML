package com.titanrover.ai.features.dashboard

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.titanrover.ai.cloud_sync.LoggerState
import com.titanrover.ai.cloud_sync.NetworkStatus
import com.titanrover.ai.core.models.PhoneSensorFrame
import com.titanrover.ai.core.models.TitanTelemetry
import com.titanrover.ai.core.usb_bridge.WatchdogStatus

@Composable
fun TelemetryMonitorPanel(
    telemetry: TitanTelemetry,
    phoneSensors: PhoneSensorFrame,
    watchdog: WatchdogStatus,
    network: NetworkStatus,
    loggerState: LoggerState,
    onToggleRecording: () -> Unit,
    onExportZip: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("LoF Titan Hardware Telemetry", style = MaterialTheme.typography.titleSmall)
                Text("Motors: m1=${telemetry.motors.m1} m2=${telemetry.motors.m2} m3=${telemetry.motors.m3} m4=${telemetry.motors.m4}")
                Text("Servos: pan=${telemetry.servos.pan.toInt()}° tilt=${telemetry.servos.tilt.toInt()}° aux=${telemetry.servos.aux.toInt()}°")
                Text("Sensors: s1(GPIO2)=${telemetry.sensors.s1} | s2(GPIO1)=${telemetry.sensors.s2} | s3(6/19)=${"%.1f".format(telemetry.sensors.s3Cm)} cm")
                Text("I2C (7/8): ${telemetry.i2cDevs.joinToString { "0x%02X".format(it) }.ifEmpty { "none" }}")
                Text("UART RX (17/18): ${telemetry.uartRx.ifEmpty { "-" }}")
                Text("Rover Batt: ${"%.2f".format(telemetry.batteryVolts)} V | Watchdog: ${if (watchdog.healthy) "OK" else watchdog.tripReason ?: "TRIPPED"}")
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Mobile Sensor Suite", style = MaterialTheme.typography.titleSmall)
                Text("Compass Azimuth: ${phoneSensors.imu.azimuthDeg.toInt()}° | Pitch: ${phoneSensors.imu.pitchDeg.toInt()}° | Roll: ${phoneSensors.imu.rollDeg.toInt()}°")
                Text("Accel: (${"%.2f".format(phoneSensors.imu.accelX)}, ${"%.2f".format(phoneSensors.imu.accelY)}, ${"%.2f".format(phoneSensors.imu.accelZ)}) m/s²")
                Text("GPS: ${if (phoneSensors.gps.hasFix) "${"%.5f".format(phoneSensors.gps.latitude)}, ${"%.5f".format(phoneSensors.gps.longitude)}" else "Acquiring fix..."}")
                Text("Mic: ${"%.1f".format(phoneSensors.micDb)} dBFS | Phone Batt: ${phoneSensors.battery.levelPct}% (${phoneSensors.battery.tempC}°C)")
                Text("Network: ${network.quality} (${network.transport}, RTT=${network.rttMs}ms)")
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Synchronized Session Logger", style = MaterialTheme.typography.titleSmall)
                Text("Records: ${loggerState.recordCount} | Session: ${loggerState.sessionDirName ?: "None"}")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onToggleRecording) {
                        Text(if (loggerState.isRecording) "Stop Recording" else "Start Recording")
                    }
                    OutlinedButton(
                        enabled = loggerState.sessionDirName != null && !loggerState.isRecording,
                        onClick = onExportZip
                    ) {
                        Text("Export ZIP")
                    }
                }
            }
        }
    }
}

