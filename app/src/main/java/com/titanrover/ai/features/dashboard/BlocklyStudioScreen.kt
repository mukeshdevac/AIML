package com.titanrover.ai.features.dashboard

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.camera.core.ImageAnalysis
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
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
    overlayState: VisionOverlayState,
    imageAnalyzer: ImageAnalysis.Analyzer,
    analysisExecutor: ExecutorService,
    liveStateJsonProvider: () -> String,
    onSetMotors: (dir: String, speed: Int) -> Unit,
    onSetMotorChannels: (m1: Int, m2: Int, m3: Int, m4: Int) -> Unit,
    onSetServo: (axis: String, angle: Float) -> Unit,
    onPlayBuzzer: (freq: Int, ms: Int) -> Unit,
    onSetLed: (color: String) -> Unit,
    onSetLedRgb: (r: Int, g: Int, b: Int, on: Boolean) -> Unit,
    onEvalTitanRepl: (code: String) -> String,
    onPrepareCameraAi: (capsCsv: String) -> Unit,
    onCloseCameraAi: () -> Unit,
    onStatusUpdate: (String) -> Unit,
    onRunStateChange: (Boolean) -> Unit,
    onSaveWorkspaceJson: (String) -> Unit,
    onToggleVoice: () -> Unit,
    onTriggerCloudApi: () -> Unit,
    onEngageEStop: () -> Unit,
    onExitFullScreen: () -> Unit
) {
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var pageLoaded by remember { mutableStateOf(false) }

    val jsBridge = remember {
        object {
            @JavascriptInterface
            fun getLiveStateJson(): String = liveStateJsonProvider()

            @JavascriptInterface
            fun setMotors(dir: String, speed: Int) = onSetMotors(dir, speed)

            @JavascriptInterface
            fun setMotorChannels(m1: Int, m2: Int, m3: Int, m4: Int) = onSetMotorChannels(m1, m2, m3, m4)

            @JavascriptInterface
            fun setServo(axis: String, angle: Float) = onSetServo(axis, angle)

            @JavascriptInterface
            fun playBuzzer(freq: Int, ms: Int) = onPlayBuzzer(freq, ms)

            @JavascriptInterface
            fun setLed(color: String) = onSetLed(color)

            @JavascriptInterface
            fun setLedRgb(r: Int, g: Int, b: Int, on: Boolean) = onSetLedRgb(r, g, b, on)

            @JavascriptInterface
            fun evalTitan(code: String): String = onEvalTitanRepl(code)

            @JavascriptInterface
            fun prepareCameraAi(capsCsv: String) = onPrepareCameraAi(capsCsv)

            @JavascriptInterface
            fun closeCameraAi() = onCloseCameraAi()

            @JavascriptInterface
            fun askCloudAi() = onTriggerCloudApi()

            @JavascriptInterface
            fun onStatus(msg: String) = onStatusUpdate(msg)
        }
    }

    LaunchedEffect(program.id, pageLoaded) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (!pageLoaded) return@LaunchedEffect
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
                onClick = onExitFullScreen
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

            OutlinedButton(
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                onClick = onToggleVoice
            ) { Text(if (isVoiceListening) "Mic" else "Mic-", style = MaterialTheme.typography.labelSmall) }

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
                Card(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
                        .width(235.dp),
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
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "LIVE CAMERA AI",
                                color = TitanColors.CyberCyan,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Button(
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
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
                                .height(165.dp)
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
        }
    }
}
