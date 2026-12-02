package com.titanrover.ai.features.dashboard

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.camera.core.ImageAnalysis
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.roundToInt
import com.titanrover.ai.ai_engine.VisionOverlayState
import com.titanrover.ai.blockly.BlocklyProgram
import org.json.JSONObject
import java.util.concurrent.ExecutorService

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BlocklyStudioScreen(
    program: BlocklyProgram,
    isRunning: Boolean,
    executionLog: String,
    isVoiceListening: Boolean,
    lastVoiceCommand: String,
    showCameraPopup: Boolean,
    showVoicePopup: Boolean,
    voiceModelName: String,
    voiceLiveLevel: Float,
    overlayState: VisionOverlayState,
    imageAnalyzer: ImageAnalysis.Analyzer,
    analysisExecutor: ExecutorService,
    liveStateJsonProvider: () -> String,
    customModelsJsonProvider: () -> String = { "{}" },
    onSetMotors: (dir: String, speed: Int) -> Unit,
    onSetMotorChannels: (m1: Int, m2: Int, m3: Int, m4: Int) -> Unit,
    onSetServo: (axis: String, angle: Float) -> Unit,
    onPlayBuzzer: (freq: Int, ms: Int) -> Unit,
    onSetLed: (color: String) -> Unit,
    onSetLedRgb: (r: Int, g: Int, b: Int, on: Boolean) -> Unit,
    onEvalTitanRepl: (code: String) -> String,
    onPrepareCameraAi: (capsCsv: String) -> Unit,
    onCloseCameraAi: () -> Unit,
    onPrepareVoiceAi: (modelSpec: String) -> Unit,
    onCloseVoiceAi: () -> Unit,
    onStatusUpdate: (String) -> Unit,
    onRunStateChange: (Boolean) -> Unit,
    onSaveWorkspaceJson: (String) -> Unit,
    onAutoSaveWorkspaceJson: (String) -> Unit = {},
    onTriggerCloudApi: () -> Unit,
    onEngageEStop: () -> Unit,
    onExitFullScreen: () -> Unit
) {
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var pageLoaded by remember { mutableStateOf(false) }
    var lastLoadedProgramId by remember { mutableStateOf<String?>(null) }

    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var popupOffsetX by remember { mutableFloatStateOf(0f) }
    var popupOffsetY by remember { mutableFloatStateOf(0f) }
    var voicePopupOffsetX by remember { mutableFloatStateOf(0f) }
    var voicePopupOffsetY by remember { mutableFloatStateOf(0f) }
    var popupScale by remember { mutableFloatStateOf(1f) }

    val jsBridge = remember {
        object {
            @JavascriptInterface
            fun getLiveStateJson(): String = liveStateJsonProvider()

            @JavascriptInterface
            fun setMotors(dir: String, speed: Int) {
                android.util.Log.i("BlocklyCmd", "setMotors($dir, $speed)")
                onSetMotors(dir, speed)
            }

            @JavascriptInterface
            fun setMotorChannels(m1: Int, m2: Int, m3: Int, m4: Int) {
                android.util.Log.i("BlocklyCmd", "setMotorChannels($m1, $m2, $m3, $m4)")
                onSetMotorChannels(m1, m2, m3, m4)
            }

            @JavascriptInterface
            fun setServo(axis: String, angle: Float) {
                android.util.Log.i("BlocklyCmd", "setServo($axis, $angle)")
                onSetServo(axis, angle)
            }

            @JavascriptInterface
            fun playBuzzer(freq: Int, ms: Int) {
                android.util.Log.i("BlocklyCmd", "playBuzzer($freq, $ms)")
                onPlayBuzzer(freq, ms)
            }

            @JavascriptInterface
            fun setLed(color: String) {
                android.util.Log.i("BlocklyCmd", "setLed($color)")
                onSetLed(color)
            }

            @JavascriptInterface
            fun setLedRgb(r: Int, g: Int, b: Int, on: Boolean) {
                android.util.Log.i("BlocklyCmd", "setLedRgb($r, $g, $b, $on)")
                onSetLedRgb(r, g, b, on)
            }

            @JavascriptInterface
            fun evalTitan(code: String): String = onEvalTitanRepl(code)

            @JavascriptInterface
            fun prepareCameraAi(capsCsv: String) {
                android.util.Log.i("BlocklyCmd", "prepareCameraAi($capsCsv)")
                mainHandler.post { onPrepareCameraAi(capsCsv) }
            }

            @JavascriptInterface
            fun closeCameraAi() {
                mainHandler.post { onCloseCameraAi() }
            }

            @JavascriptInterface
            fun prepareVoiceAi(modelSpec: String) {
                android.util.Log.i("BlocklyCmd", "prepareVoiceAi($modelSpec)")
                mainHandler.post { onPrepareVoiceAi(modelSpec) }
            }

            @JavascriptInterface
            fun closeVoiceAi() {
                mainHandler.post { onCloseVoiceAi() }
            }

            @JavascriptInterface
            fun askCloudAi() = mainHandler.post { onTriggerCloudApi() }

            @JavascriptInterface
            fun onStatus(msg: String) = mainHandler.post { onStatusUpdate(msg) }

            @JavascriptInterface
            fun autoSaveWorkspace(json: String) = mainHandler.post { onAutoSaveWorkspaceJson(json) }

            @JavascriptInterface
            fun getCustomModelsJson(): String = customModelsJsonProvider()
        }
    }

    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            onCloseCameraAi()
            onCloseVoiceAi()
        }
    }

    LaunchedEffect(program.id, pageLoaded) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (!pageLoaded) return@LaunchedEffect
        // Do not reload the live WebView workspace when auto-save promotes premade_X -> autosave_premade_X
        if (lastLoadedProgramId != null && program.id == "autosave_$lastLoadedProgramId") {
            lastLoadedProgramId = program.id
            return@LaunchedEffect
        }
        lastLoadedProgramId = program.id
        wv.evaluateJavascript("window.refreshCustomModels && window.refreshCustomModels();", null)
        val wsJson = program.workspaceJson
        if (!wsJson.isNullOrBlank()) {
            wv.evaluateJavascript("window.loadWorkspaceJson(${JSONObject.quote(wsJson)});", null)
        } else {
            wv.evaluateJavascript("window.loadPresetById(${JSONObject.quote(program.id)});", null)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TitanColors.HeaderBg)
    ) {
        // Compact Full-Screen Mobile Toolbar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                onClick = {
                    val wv = webViewRef
                    if (wv != null) {
                        wv.evaluateJavascript("window.exportWorkspaceJson();") { res ->
                            val unquoted = try {
                                JSONObject("{\"v\":$res}").getString("v")
                            } catch (_: Exception) {
                                res
                            }
                            if (!unquoted.isNullOrBlank()) {
                                onAutoSaveWorkspaceJson(unquoted)
                            }
                            onExitFullScreen()
                        }
                    } else {
                        onExitFullScreen()
                    }
                }
            ) {
                Text("Back", style = MaterialTheme.typography.labelSmall)
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = program.name,
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = executionLog + if (lastVoiceCommand.isNotEmpty()) " | '$lastVoiceCommand'" else "",
                    color = TitanColors.CyberCyan,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (isRunning) {
                Button(
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = TitanColors.SafetyRed),
                    onClick = {
                        webViewRef?.evaluateJavascript("window.stopWorkspaceProgram();", null)
                        onRunStateChange(false)
                    }
                ) { Text("Stop", style = MaterialTheme.typography.labelSmall) }
            } else {
                Button(
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = TitanColors.NeonEmerald, contentColor = Color.Black),
                    onClick = {
                        onRunStateChange(true)
                        webViewRef?.evaluateJavascript("window.runWorkspaceProgram();", null)
                    }
                ) { Text("Run", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold) }
            }

            OutlinedButton(
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                onClick = {
                    webViewRef?.evaluateJavascript("window.exportWorkspaceJson();") { res ->
                        val unquoted = try {
                            JSONObject("{\"v\":$res}").getString("v")
                        } catch (_: Exception) {
                            res
                        }
                        if (!unquoted.isNullOrBlank()) {
                            onSaveWorkspaceJson(unquoted)
                        }
                    }
                }
            ) { Text("Save", style = MaterialTheme.typography.labelSmall) }

            Button(
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD50000)),
                onClick = {
                    webViewRef?.evaluateJavascript("window.stopWorkspaceProgram();", null)
                    onRunStateChange(false)
                    onEngageEStop()
                }
            ) { Text("STOP", style = MaterialTheme.typography.labelSmall, color = Color.White, fontWeight = FontWeight.Bold) }
        }

        // 100% Full-Screen Google Blockly Workspace + Optional Live Camera AI Popup
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        addJavascriptInterface(jsBridge, "TitanAndroid")
                        webViewClient = object : WebViewClient() {
                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): WebResourceResponse? {
                                val url = request?.url ?: return null
                                if (url.host == "titan.local" && url.path?.startsWith("/assets/") == true) {
                                    val assetPath = url.path!!.removePrefix("/assets/")
                                    return try {
                                        val mime = when {
                                            assetPath.endsWith(".html") -> "text/html"
                                            assetPath.endsWith(".js") -> "application/javascript"
                                            assetPath.endsWith(".css") -> "text/css"
                                            assetPath.endsWith(".svg") -> "image/svg+xml"
                                            assetPath.endsWith(".png") -> "image/png"
                                            assetPath.endsWith(".mp3") -> "audio/mpeg"
                                            assetPath.endsWith(".wav") -> "audio/wav"
                                            else -> "application/octet-stream"
                                        }
                                        WebResourceResponse(mime, "UTF-8", ctx.assets.open(assetPath))
                                    } catch (_: Exception) {
                                        null
                                    }
                                }
                                return null
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                pageLoaded = true
                            }
                        }
                        loadUrl("https://titan.local/assets/blockly/index.html")
                        webViewRef = this
                    }
                }
            )

            if (showCameraPopup) {
                val cardWidthDp = (235f * popupScale).dp
                val previewHeightDp = (165f * popupScale).dp
                Card(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset { IntOffset(popupOffsetX.roundToInt(), popupOffsetY.roundToInt()) }
                        .padding(10.dp)
                        .width(cardWidthDp)
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                popupOffsetX += pan.x
                                popupOffsetY += pan.y
                                popupScale = (popupScale * zoom).coerceIn(0.65f, 2.2f)
                            }
                        },
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.5.dp, TitanColors.CyberCyan),
                    colors = CardDefaults.cardColors(containerColor = Color(0xEE0B1220))
                ) {
                    Column(
                        modifier = Modifier.padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "⠿ ${overlayState.projectName.ifBlank { "LIVE CAMERA AI" }}",
                                color = TitanColors.CyberCyan,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = TitanColors.SafetyRed),
                                onClick = {
                                    webViewRef?.evaluateJavascript("window.stopWorkspaceProgram();", null)
                                    onCloseCameraAi()
                                    onRunStateChange(false)
                                }
                            ) {
                                Text("Stop", style = MaterialTheme.typography.labelSmall, color = Color.White, fontWeight = FontWeight.Bold)
                            }
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(previewHeightDp)
                        ) {
                            CameraOverlayView(
                                overlayState = overlayState,
                                imageAnalyzer = imageAnalyzer,
                                analysisExecutor = analysisExecutor
                            )
                        }
                        val liveTags = buildList {
                            overlayState.gestureLabel?.let { add("Hand: $it") }
                            if (overlayState.detectedObjects.isNotEmpty()) {
                                add("Obj: ${overlayState.detectedObjects.take(2).joinToString(",")}")
                            }
                            overlayState.faceFeatureLabel?.let { add("Face: $it") }
                            overlayState.recognizedPerson?.let { add("ID: $it") }
                            overlayState.detectedText.takeIf { it.isNotBlank() }?.let { add("Text: ${it.take(32)}") }
                            overlayState.detectedColor?.let { c -> add("Color: $c (${overlayState.colorPosition ?: ""})") }
                            overlayState.linePosition?.let { add("Line: $it (${overlayState.lineErrorPct}%)") }
                            overlayState.detectedQrText.takeIf { it.isNotBlank() }?.let { add("QR: ${it.take(24)}") }
                        }.joinToString(" | ").ifEmpty { "Scanning..." }
                        Text(
                            text = liveTags,
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (showVoicePopup) {
                Card(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .offset { IntOffset(voicePopupOffsetX.roundToInt(), voicePopupOffsetY.roundToInt()) }
                        .padding(14.dp)
                        .width(290.dp)
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, _, _ ->
                                voicePopupOffsetX += pan.x
                                voicePopupOffsetY += pan.y
                            }
                        },
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.5.dp, TitanColors.NeonEmerald),
                    colors = CardDefaults.cardColors(containerColor = Color(0xF00B1220))
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "⠿ 🎤 $voiceModelName",
                                color = TitanColors.NeonEmerald,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = TitanColors.SafetyRed),
                                onClick = {
                                    webViewRef?.evaluateJavascript("window.stopWorkspaceProgram();", null)
                                    onCloseVoiceAi()
                                    onRunStateChange(false)
                                }
                            ) {
                                Text("Stop", style = MaterialTheme.typography.labelSmall, color = Color.White, fontWeight = FontWeight.Bold)
                            }
                        }
                        LinearProgressIndicator(
                            progress = { voiceLiveLevel.coerceIn(0.04f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp),
                            color = if (voiceLiveLevel > 0.12f) TitanColors.NeonEmerald else TitanColors.CyberCyan,
                            trackColor = Color(0xFF1E293B)
                        )
                        Text(
                            text = if (lastVoiceCommand.isNotBlank()) "“$lastVoiceCommand”" else if (isVoiceListening) "Listening... speak command" else "Starting mic...",
                            color = Color.White,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
