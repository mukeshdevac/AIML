package com.titanrover.ai.features.dashboard

import android.Manifest
import android.content.pm.PackageManager
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.titanrover.ai.ai_engine.VisionOverlayState
import java.util.concurrent.ExecutorService

@Composable
fun HeadlessCameraAnalyzer(
    imageAnalyzer: ImageAnalysis.Analyzer,
    analysisExecutor: ExecutorService
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val hasCamera = remember {
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
    }

    DisposableEffect(lifecycleOwner, hasCamera) {
        if (!hasCamera) return@DisposableEffect onDispose {}
        var boundProvider: ProcessCameraProvider? = null
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        cameraProviderFuture.addListener({
            runCatching {
                val provider = cameraProviderFuture.get()
                @Suppress("DEPRECATION")
                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(android.util.Size(480, 360))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also { it.setAnalyzer(analysisExecutor, imageAnalyzer) }
                provider.unbindAll()
                provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    analysis
                )
                boundProvider = provider
            }
        }, ContextCompat.getMainExecutor(context))

        onDispose {
            runCatching { boundProvider?.unbindAll() }
        }
    }
}

@Composable
fun CameraOverlayView(
    overlayState: VisionOverlayState,
    imageAnalyzer: ImageAnalysis.Analyzer,
    analysisExecutor: ExecutorService,
    showCenterSquareGuide: Boolean = false,
    requestedZoomRatio: Float = 1.0f,
    requestedFocusPoint: Pair<Float, Float>? = null,
    onZoomRatioObserved: (Float) -> Unit = {},
    onTapNormalized: (Float, Float) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val textMeasurer = rememberTextMeasurer()
    var cameraRef by remember { mutableStateOf<Camera?>(null) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }

    LaunchedEffect(cameraRef, requestedZoomRatio) {
        val cam = cameraRef ?: return@LaunchedEffect
        val zs = cam.cameraInfo.zoomState.value
        val minZ = zs?.minZoomRatio ?: 0.5f
        val maxZ = zs?.maxZoomRatio ?: 4.0f
        val clamped = requestedZoomRatio.coerceIn(minZ, maxZ)
        cam.cameraControl.setZoomRatio(clamped)
        onZoomRatioObserved(clamped)
    }

    LaunchedEffect(cameraRef, previewViewRef, requestedFocusPoint) {
        val cam = cameraRef ?: return@LaunchedEffect
        val pv = previewViewRef ?: return@LaunchedEffect
        val pt = requestedFocusPoint ?: return@LaunchedEffect
        if (pv.width > 0 && pv.height > 0) {
            val mp = pv.meteringPointFactory.createPoint(pt.first * pv.width, pt.second * pv.height)
            val action = FocusMeteringAction.Builder(mp, FocusMeteringAction.FLAG_AF)
                .disableAutoCancel()
                .build()
            runCatching { cam.cameraControl.startFocusAndMetering(action) }
        }
    }

    var hasCamera by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasCamera = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                    PackageManager.PERMISSION_GRANTED
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(280.dp)
            .background(Color.Black, RoundedCornerShape(12.dp))
    ) {
        if (hasCamera) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    val previewView = PreviewView(ctx).apply {
                        scaleType = PreviewView.ScaleType.FIT_CENTER
                    }
                    val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                    cameraProviderFuture.addListener({
                        val provider = cameraProviderFuture.get()
                        val preview = Preview.Builder().build().also {
                            it.setSurfaceProvider(previewView.surfaceProvider)
                        }
                        @Suppress("DEPRECATION")
                        val analysis = ImageAnalysis.Builder()
                            .setTargetResolution(android.util.Size(480, 360))
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .build()
                            .also {
                                it.setAnalyzer(analysisExecutor, imageAnalyzer)
                            }
                        try {
                            provider.unbindAll()
                            val cam = provider.bindToLifecycle(
                                lifecycleOwner,
                                CameraSelector.DEFAULT_BACK_CAMERA,
                                preview,
                                analysis
                            )
                            cameraRef = cam
                            previewViewRef = previewView
                        } catch (_: Exception) {
                        }
                    }, ContextCompat.getMainExecutor(ctx))
                    previewView
                }
            )
        } else {
            Text(
                text = "Camera permission required",
                color = Color.LightGray,
                modifier = Modifier.align(Alignment.Center)
            )
        }

        // Vision & Scan Sector HUD Overlay (mapped to FIT_CENTER 3:4 portrait video rect)
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures { tapOffset ->
                        val videoAspect = 3f / 4f
                        val containerAspect = size.width.toFloat() / size.height.coerceAtLeast(1).toFloat()
                        val drawW: Float
                        val drawH: Float
                        if (containerAspect > videoAspect) {
                            drawH = size.height.toFloat()
                            drawW = drawH * videoAspect
                        } else {
                            drawW = size.width.toFloat()
                            drawH = drawW / videoAspect
                        }
                        val offX = (size.width - drawW) * 0.5f
                        val offY = (size.height - drawH) * 0.5f
                        val nx = ((tapOffset.x - offX) / drawW).coerceIn(0f, 1f)
                        val ny = ((tapOffset.y - offY) / drawH).coerceIn(0f, 1f)
                        onTapNormalized(nx, ny)
                    }
                }
        ) {
            val videoAspect = 3f / 4f
            val containerAspect = size.width / size.height.coerceAtLeast(1f)
            val drawW: Float
            val drawH: Float
            if (containerAspect > videoAspect) {
                drawH = size.height
                drawW = drawH * videoAspect
            } else {
                drawW = size.width
                drawH = drawW / videoAspect
            }
            val offX = (size.width - drawW) * 0.5f
            val offY = (size.height - drawH) * 0.5f

            if (showCenterSquareGuide) {
                val side = minOf(drawW, drawH) * 0.62f
                val sqLeft = offX + (drawW - side) * 0.5f
                val sqTop = offY + (drawH - side) * 0.5f
                val maskColor = Color.Black.copy(alpha = 0.55f)
                // Dim outside the center square
                drawRect(color = maskColor, topLeft = Offset.Zero, size = Size(size.width, sqTop))
                drawRect(color = maskColor, topLeft = Offset(0f, sqTop + side), size = Size(size.width, size.height - (sqTop + side)))
                drawRect(color = maskColor, topLeft = Offset(0f, sqTop), size = Size(sqLeft, side))
                drawRect(color = maskColor, topLeft = Offset(sqLeft + side, sqTop), size = Size(size.width - (sqLeft + side), side))
                // Bright center square frame
                drawRect(
                    color = Color(0xFF00E5FF),
                    topLeft = Offset(sqLeft, sqTop),
                    size = Size(side, side),
                    style = Stroke(width = 5f)
                )
            }

            if (overlayState.depthObjects.isNotEmpty()) {
                overlayState.depthObjects.forEach { est ->
                    val l = offX + est.box.left * drawW
                    val t = offY + est.box.top * drawH
                    val w = (est.box.right - est.box.left) * drawW
                    val h = (est.box.bottom - est.box.top) * drawH
                    val proxColor = when {
                        est.distanceMeters < 0.75f -> Color(0xFFFF5252)
                        est.distanceMeters < 1.8f -> Color(0xFFFFD600)
                        else -> Color(0xFF00E676)
                    }
                    // Apply depth color across the ENTIRE object
                    drawRect(
                        color = proxColor.copy(alpha = if (est.isFixated) 0.28f else 0.16f),
                        topLeft = Offset(l, t),
                        size = Size(w, h)
                    )
                    // AR/VR corner lock brackets
                    val bLen = (minOf(w, h) * 0.22f).coerceIn(10f, 26f)
                    val strokeW = if (est.isFixated) 6f else 3.5f
                    drawLine(proxColor, Offset(l, t), Offset(l + bLen, t), strokeW)
                    drawLine(proxColor, Offset(l, t), Offset(l, t + bLen), strokeW)
                    drawLine(proxColor, Offset(l + w, t), Offset(l + w - bLen, t), strokeW)
                    drawLine(proxColor, Offset(l + w, t), Offset(l + w, t + bLen), strokeW)
                    drawLine(proxColor, Offset(l, t + h), Offset(l + bLen, t + h), strokeW)
                    drawLine(proxColor, Offset(l, t + h), Offset(l, t + h - bLen), strokeW)
                    drawLine(proxColor, Offset(l + w, t + h), Offset(l + w - bLen, t + h), strokeW)
                    drawLine(proxColor, Offset(l + w, t + h), Offset(l + w, t + h - bLen), strokeW)
                }
            }

            overlayState.boxes.forEach { box ->
                val l = offX + box.left * drawW
                val t = offY + box.top * drawH
                val w = (box.right - box.left) * drawW
                val h = (box.bottom - box.top) * drawH
                val isFace = box.label.startsWith("Face", ignoreCase = true)
                val boxColor = if (isFace) Color(0xFF00E5FF) else Color(0xFFFFD600)

                drawRect(
                    color = boxColor,
                    topLeft = Offset(l, t),
                    size = Size(w, h),
                    style = Stroke(width = 4f)
                )

                if (box.label.isNotEmpty()) {
                    val measured = textMeasurer.measure(
                        text = box.label,
                        style = TextStyle(
                            color = Color.Black,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    )
                    val labelTop = (t - measured.size.height - 6f).coerceAtLeast(0f)
                    drawRect(
                        color = boxColor,
                        topLeft = Offset(l, labelTop),
                        size = Size(measured.size.width + 10f, measured.size.height + 6f)
                    )
                    drawText(
                        textLayoutResult = measured,
                        topLeft = Offset(l + 5f, labelTop + 3f)
                    )
                }
            }

            // Target crosshair
            overlayState.targetCrosshair?.let { (cx, cy) ->
                val x = offX + cx * drawW
                val y = offY + cy * drawH
                drawCircle(
                    color = Color(0xFF76FF03),
                    radius = 16f,
                    center = Offset(x, y),
                    style = Stroke(width = 3f)
                )
            }

            // MediaPipe 21-Landmark Hand Skeleton
            if (overlayState.handLandmarks.size >= 21) {
                val lm = overlayState.handLandmarks
                val connections = listOf(
                    0 to 1, 1 to 2, 2 to 3, 3 to 4,
                    0 to 5, 5 to 6, 6 to 7, 7 to 8,
                    0 to 9, 9 to 10, 10 to 11, 11 to 12,
                    0 to 13, 13 to 14, 14 to 15, 15 to 16,
                    0 to 17, 17 to 18, 18 to 19, 19 to 20,
                    5 to 9, 9 to 13, 13 to 17
                )
                connections.forEach { (a, b) ->
                    drawLine(
                        color = Color(0xFF00E5FF),
                        start = Offset(offX + lm[a].first * drawW, offY + lm[a].second * drawH),
                        end = Offset(offX + lm[b].first * drawW, offY + lm[b].second * drawH),
                        strokeWidth = 3f
                    )
                }
                lm.forEach { (px, py) ->
                    drawCircle(
                        color = Color(0xFF76FF03),
                        radius = 5f,
                        center = Offset(offX + px * drawW, offY + py * drawH)
                    )
                }
            }

            // Pan-scan -35° / 0° / +35° sector bars at bottom
            if (overlayState.scanSectors.isNotEmpty()) {
                val barW = size.width / 5f
                overlayState.scanSectors.forEachIndexed { idx, sector ->
                    val x = size.width * (0.2f + idx * 0.25f)
                    val barColor = if (sector.isBlocked) Color(0xFFFF5252) else Color(0xFF69F0AE)
                    val norm = (sector.distanceCm / 150f).coerceIn(0.1f, 1f)
                    drawRect(
                        color = barColor.copy(alpha = 0.75f),
                        topLeft = Offset(x, size.height - 16f - norm * 48f),
                        size = Size(barW * 0.6f, norm * 48f)
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(8.dp)
                .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Text(
                text = "${overlayState.projectName}: ${overlayState.statusText}",
                color = Color.White,
                style = MaterialTheme.typography.labelMedium
            )
            val aiTags = listOfNotNull(
                overlayState.gestureLabel?.let { "Hand: $it" },
                overlayState.faceFeatureLabel?.let { "Expr: $it" },
                overlayState.recognizedPerson?.let { "ID: $it" },
                overlayState.detectedObjects.takeIf { it.isNotEmpty() }?.let { "Obj: ${it.take(3).joinToString(", ")}" },
                overlayState.detectedText.takeIf { it.isNotBlank() }?.let { "OCR: ${it.take(35)}" }
            ).joinToString(" | ")
            if (aiTags.isNotEmpty()) {
                Text(
                    text = aiTags,
                    color = Color(0xFF00E5FF),
                    style = MaterialTheme.typography.labelSmall
                )
            }
            overlayState.hazardAlert?.let { alert ->
                Text(
                    text = alert,
                    color = Color(0xFFFF5252),
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }
    }
}
