package com.titanrover.ai.features.dashboard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.titanrover.ai.ai_engine.teachable.SavedFaceModel
import com.titanrover.ai.ai_engine.teachable.TeachableModelSnapshot
import com.titanrover.ai.blockly.BlocklyProgram
import com.titanrover.ai.blockly.PremadeBlocklyProjects

@Composable
fun HomeStoreScreen(
    savedPrograms: List<BlocklyProgram>,
    teachableSnapshot: TeachableModelSnapshot,
    savedFaceModels: List<SavedFaceModel>,
    isBlocklyRunning: Boolean,
    runningProgramName: String?,
    onRunProgram: (BlocklyProgram) -> Unit,
    onOpenInBlockly: (BlocklyProgram) -> Unit,
    onStopBlockly: () -> Unit,
    onOpenTeachableTrainer: () -> Unit,
    onRunTeachableModel: () -> Unit,
    onSelectSavedFaceModel: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // Futuristic Lab of Future Hero Banner
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xFF0E1B38), Color(0xFF231347), Color(0xFF082D3B))
                    ),
                    RoundedCornerShape(16.dp)
                )
                .padding(16.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "LAB OF FUTURE • TITAN AI STORE",
                    style = MaterialTheme.typography.labelMedium,
                    color = TitanColors.CyberCyan,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Build & Launch Smart AI Robots",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                Text(
                    text = "Explore premade Mobile Sensor + Vision + Voice projects, train custom Face AI, or code with Blockly.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TitanColors.MutedText
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        colors = ButtonDefaults.buttonColors(containerColor = TitanColors.CyberCyan, contentColor = Color.Black),
                        onClick = { onOpenInBlockly(PremadeBlocklyProjects.all.first()) }
                    ) {
                        Text("Open Blockly IDE", fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(onClick = onOpenTeachableTrainer) {
                        Text("Train Face AI", color = TitanColors.CyberCyan)
                    }
                }
            }
        }

        if (isBlocklyRunning) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF0C2B22)),
                border = BorderStroke(1.dp, TitanColors.NeonEmerald),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "LIVE: ${runningProgramName ?: "Blockly Program"}",
                        color = TitanColors.NeonEmerald,
                        fontWeight = FontWeight.Bold
                    )
                    Button(
                        colors = ButtonDefaults.buttonColors(containerColor = TitanColors.SafetyRed),
                        onClick = onStopBlockly
                    ) { Text("Stop") }
                }
            }
        }

        // Play Store-style Premade Projects Carousel
        Text(
            text = "Featured Premade AI Projects",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = Color.White
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            PremadeBlocklyProjects.all.forEach { proj ->
                StoreProjectCard(
                    program = proj,
                    onRun = { onRunProgram(proj) },
                    onEdit = { onOpenInBlockly(proj) }
                )
            }
        }

        // My AI & Blockly Library
        Text(
            text = "My AI & Blockly Library",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = Color.White
        )

        // Trained Teachable Face Model Card in Library
        Card(
            colors = CardDefaults.cardColors(containerColor = TitanColors.CardSurface),
            border = BorderStroke(1.dp, TitanColors.CardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Custom Teachable Face Model", fontWeight = FontWeight.Bold, color = Color.White)
                    Text(
                        text = if (teachableSnapshot.isTrained) {
                            "${teachableSnapshot.classes.size} trained classes ready"
                        } else {
                            "No trained faces yet — tap Train to add people"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (teachableSnapshot.isTrained) TitanColors.NeonEmerald else TitanColors.MutedText
                    )
                }
                if (teachableSnapshot.isTrained) {
                    Button(onClick = onRunTeachableModel) { Text("Run") }
                } else {
                    OutlinedButton(onClick = onOpenTeachableTrainer) { Text("Train") }
                }
            }
        }

        savedFaceModels.forEach { saved ->
            Card(
                colors = CardDefaults.cardColors(containerColor = TitanColors.CardSurface),
                border = BorderStroke(1.dp, TitanColors.CardBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Face Model: ${saved.name}", fontWeight = FontWeight.Bold, color = Color.White)
                        Text(
                            text = "${saved.snapshot.classes.size} classes • Acc ${saved.snapshot.finalAccuracyPct.toInt()}%",
                            style = MaterialTheme.typography.bodySmall,
                            color = TitanColors.CyberCyan
                        )
                    }
                    Button(onClick = { onSelectSavedFaceModel(saved.id) }) { Text("Select & Run") }
                }
            }
        }

        if (savedPrograms.isEmpty()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = TitanColors.CardSurface),
                border = BorderStroke(1.dp, TitanColors.CardBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "No custom Blockly programs saved yet. Open Blockly IDE and tap 'Save to Library'!",
                    style = MaterialTheme.typography.bodySmall,
                    color = TitanColors.MutedText,
                    modifier = Modifier.padding(12.dp)
                )
            }
        } else {
            savedPrograms.forEach { prog ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = TitanColors.CardSurface),
                    border = BorderStroke(1.dp, TitanColors.CardBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(prog.name, fontWeight = FontWeight.Bold, color = Color.White)
                            Text(
                                text = "${prog.category} • ${prog.blocks.size} root blocks",
                                style = MaterialTheme.typography.bodySmall,
                                color = TitanColors.MutedText
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(onClick = { onOpenInBlockly(prog) }) { Text("Edit") }
                            Button(onClick = { onRunProgram(prog) }) { Text("Run") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StoreProjectCard(
    program: BlocklyProgram,
    onRun: () -> Unit,
    onEdit: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = TitanColors.CardSurface),
        border = BorderStroke(1.dp, TitanColors.CardBorder),
        modifier = Modifier.width(250.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = program.category,
                    style = MaterialTheme.typography.labelSmall,
                    color = TitanColors.CyberCyan
                )
                Text(
                    text = "★ ${program.rating} • ${program.age}",
                    style = MaterialTheme.typography.labelSmall,
                    color = TitanColors.SolarAmber
                )
            }
            Text(program.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = Color.White)
            Text(
                text = program.tagline,
                style = MaterialTheme.typography.bodySmall,
                color = TitanColors.MutedText,
                minLines = 2,
                maxLines = 3
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(
                    modifier = Modifier.weight(1f),
                    onClick = onRun
                ) { Text("Launch") }
                OutlinedButton(
                    modifier = Modifier.weight(1f),
                    onClick = onEdit
                ) { Text("Blockly") }
            }
        }
    }
}
