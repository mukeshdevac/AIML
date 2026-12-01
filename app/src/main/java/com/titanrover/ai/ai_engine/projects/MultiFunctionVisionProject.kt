
package com.titanrover.ai.ai_engine.projects

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.camera.core.ImageProxy
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.titanrover.ai.ai_engine.AiCapability
import com.titanrover.ai.ai_engine.AiModelOption
import com.titanrover.ai.ai_engine.DepthObjectEstimate
import com.titanrover.ai.ai_engine.NormalizedBox
import com.titanrover.ai.ai_engine.RoverProject
import com.titanrover.ai.ai_engine.RoverProjectContext
import com.titanrover.ai.ai_engine.VisionOverlayState
import com.titanrover.ai.ai_engine.depth.MultiLensDepthEngine
import com.titanrover.ai.ai_engine.gesture.HandGesture
import com.titanrover.ai.ai_engine.gesture.HandGestureDetector
import com.titanrover.ai.ai_engine.teachable.ExternalModelFormat
import com.titanrover.ai.ai_engine.teachable.FaceEmbeddingExtractor
import com.titanrover.ai.ai_engine.teachable.TeachableFaceStore
import com.titanrover.ai.ai_engine.yolo.Yolo26Detector
import com.titanrover.ai.core.models.DriveCommand
import com.titanrover.ai.core.models.PhoneSensorFrame
import com.titanrover.ai.core.models.ServoCommand
import com.titanrover.ai.core.models.TitanTelemetry
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Multi-function AI project driven by the selected [AiModelOption] and active [AiCapability] set.
 * Can run Face Tracking, Object Detection, Pan-Tilt Follow, Obstacle Avoidance, and Audio Alerts
 * concurrently without blocking CameraX or USB serial threads.
 */
class MultiFunctionVisionProject(
    private val model: AiModelOption,
    private val activeCapabilities: Set<AiCapability>,
    private val teachableFaceStore: TeachableFaceStore? = null,
    private val yolo26Detector: Yolo26Detector? = null,
    private val depthEngine: MultiLensDepthEngine? = null,
    private val activeZoomProvider: () -> Float = { 1.0f }
) : RoverProject {

    override val id: String = "ai_model_${model.id}"
    override val name: String = model.name
    override val description: String =
        "Active functions: ${activeCapabilities.joinToString { it.label }}"

    private val faceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
            .setMinFaceSize(0.12f)
            .build()
    )

    private val textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    private val processingFace = AtomicBoolean(false)
    private val processingObj = AtomicBoolean(false)
    private val processingGesture = AtomicBoolean(false)
    private val processingOcr = AtomicBoolean(false)
    private val labelHistory = ArrayDeque<List<String>>(3)

    @Volatile
    private var latestFaceBoxes: List<NormalizedBox> = emptyList()
    @Volatile
    private var latestObjBoxes: List<NormalizedBox> = emptyList()
    @Volatile
    private var obstacleHazard: String? = null
    @Volatile
    private var audioAlertText: String? = null
    @Volatile
    private var latestGestureLabel: String? = null
    @Volatile
    private var latestHandBox: NormalizedBox? = null
    @Volatile
    private var latestHandLandmarks: List<Pair<Float, Float>> = emptyList()
    @Volatile
    private var latestFeatureLabel: String? = null
    @Volatile
    private var latestRecognizedPerson: String? = null
    @Volatile
    private var latestObjectLabels: List<String> = emptyList()
    @Volatile
    private var latestDetectedText: String = ""
    @Volatile
    private var latestDepthObjects: List<DepthObjectEstimate> = emptyList()

    private var ctx: RoverProjectContext? = null
    private var panDeg = 0f
    private var tiltDeg = 5f
    private var scanDir = 1
    @Volatile
    private var lastInferMs = 0L
    @Volatile
    private var lastFrameTickMs = 0L
    @Volatile
    private var approxFps = 0

    override fun start(context: RoverProjectContext) {
        ctx = context
        panDeg = 0f
        tiltDeg = 5f
        latestFaceBoxes = emptyList()
        latestObjBoxes = emptyList()
        latestObjectLabels = emptyList()
        latestGestureLabel = null
        latestHandBox = null
        latestHandLandmarks = emptyList()
        latestFeatureLabel = null
        labelHistory.clear()
        latestRecognizedPerson = null
        latestDetectedText = ""
        context.sendServo(ServoCommand(pan = panDeg, tilt = tiltDeg, aux = 0f))
        context.updateOverlay(
            VisionOverlayState(
                projectName = model.name,
                statusText = if (AiCapability.AUDIO_ALERT in activeCapabilities &&
                    AiCapability.FACE_TRACKING !in activeCapabilities &&
                    AiCapability.OBJECT_DETECTION !in activeCapabilities
                ) "Listening for voice commands..." else "Active — scanning..."
            )
        )
    }

    @SuppressLint("UnsafeOptInUsageError")
    override fun onFrame(imageProxy: ImageProxy, phoneSensors: PhoneSensorFrame): Boolean {
        val context = ctx ?: return false
        val mediaImage = imageProxy.image ?: return false

        val rotation = imageProxy.imageInfo.rotationDegrees
        val imgW = if (rotation == 90 || rotation == 270) imageProxy.height.toFloat() else imageProxy.width.toFloat()
        val imgH = if (rotation == 90 || rotation == 270) imageProxy.width.toFloat() else imageProxy.height.toFloat()
        val inputImage = InputImage.fromMediaImage(mediaImage, rotation)

        val startNs = System.nanoTime()
        val nowMs = System.currentTimeMillis()
        val dt = nowMs - lastFrameTickMs
        if (dt in 1..1000) approxFps = (1000L / dt).toInt()
        lastFrameTickMs = nowMs

        val extMgr = FaceEmbeddingExtractor.externalModelManager
        val activeExt = extMgr?.activeModel?.value
        if (AiCapability.FACE_RECOGNITION in activeCapabilities &&
            activeExt?.format == ExternalModelFormat.OPENCV_XML
        ) {
            val isEyeCascade = activeExt.name.contains("eye", ignoreCase = true)
            if (isEyeCascade && processingFace.compareAndSet(false, true)) {
                val faceTask = faceDetector.process(inputImage)
                    .addOnSuccessListener { faces ->
                        val bmp = toUprightBitmap(imageProxy, rotation)
                        if (bmp != null) {
                            val face = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
                            val roi = face?.boundingBox?.let { fb ->
                                // Upper 60% of detected face for fast, accurate eye detection
                                android.graphics.Rect(fb.left, fb.top, fb.right, fb.top + (fb.height() * 0.62f).toInt())
                            }
                            val xmlBoxes = extMgr.detectWithOpenCvCascade(bmp, roi).orEmpty()
                            bmp.recycle()
                            lastInferMs = (System.nanoTime() - startNs) / 1_000_000L
                            latestObjBoxes = xmlBoxes
                            latestObjectLabels = xmlBoxes.map { it.label }
                            publishVisionAndControl(context, phoneSensors)
                        }
                    }
                    .addOnCompleteListener { processingFace.set(false) }
                return true.also { faceTask.addOnCompleteListener { imageProxy.close() } }
            } else if (!isEyeCascade) {
                val bmp = toUprightBitmap(imageProxy, rotation)
                if (bmp != null) {
                    val xmlBoxes = extMgr.detectWithOpenCvCascade(bmp).orEmpty()
                    bmp.recycle()
                    lastInferMs = (System.nanoTime() - startNs) / 1_000_000L
                    latestObjBoxes = xmlBoxes
                    latestObjectLabels = xmlBoxes.map { it.label }
                    publishVisionAndControl(context, phoneSensors)
                }
            }
            return false
        }

        val pendingTasks = mutableListOf<Task<*>>()

        if ((AiCapability.FACE_TRACKING in activeCapabilities ||
                AiCapability.FACE_RECOGNITION in activeCapabilities ||
                AiCapability.FACE_FEATURES in activeCapabilities) &&
            processingFace.compareAndSet(false, true)
        ) {
            val shouldRecognize = AiCapability.FACE_RECOGNITION in activeCapabilities &&
                teachableFaceStore?.isTrained == true
            val checkFeatures = AiCapability.FACE_FEATURES in activeCapabilities
            val faceTask = faceDetector.process(inputImage)
                .addOnSuccessListener { faces ->
                    lastInferMs = (System.nanoTime() - startNs) / 1_000_000L
                    val uprightBmp = if (shouldRecognize && faces.isNotEmpty()) {
                        toUprightBitmap(imageProxy, rotation)
                    } else null

                    var featureTag: String? = null
                    var personTag: String? = null

                    try {
                        latestFaceBoxes = faces.mapIndexed { idx, f ->
                            val b = f.boundingBox
                            if (idx == 0 && checkFeatures) {
                                val smile = (f.smilingProbability ?: 0f) > 0.65f
                                val eyesClosed = (f.leftEyeOpenProbability ?: 1f) < 0.3f &&
                                    (f.rightEyeOpenProbability ?: 1f) < 0.3f
                                val headYaw = f.headEulerAngleY
                                featureTag = when {
                                    smile -> "Smiling"
                                    eyesClosed -> "Eyes Closed"
                                    headYaw > 18f -> "Head Left"
                                    headYaw < -18f -> "Head Right"
                                    else -> "Neutral"
                                }
                            }
                            val baseLabel = if (uprightBmp != null && teachableFaceStore != null) {
                                val emb = FaceEmbeddingExtractor.extractFromCrop(uprightBmp, b, f)
                                val match = teachableFaceStore.classifyEmbedding(emb)
                                if (idx == 0 && match.isKnown) personTag = match.label
                                "${match.label} (${(match.confidence * 100).toInt()}%)"
                            } else {
                                "Face #${idx + 1}"
                            }
                            val fullLabel = if (idx == 0 && featureTag != null) "$baseLabel • $featureTag" else baseLabel
                            NormalizedBox(
                                left = (b.left / imgW).coerceIn(0f, 1f),
                                top = (b.top / imgH).coerceIn(0f, 1f),
                                right = (b.right / imgW).coerceIn(0f, 1f),
                                bottom = (b.bottom / imgH).coerceIn(0f, 1f),
                                label = fullLabel
                            )
                        }
                    } finally {
                        uprightBmp?.recycle()
                    }
                    latestFeatureLabel = featureTag
                    latestRecognizedPerson = personTag
                    publishVisionAndControl(context, phoneSensors)
                }
                .addOnCompleteListener { processingFace.set(false) }
            pendingTasks.add(faceTask)
        }

        if (AiCapability.GESTURE_RECOGNITION in activeCapabilities &&
            processingGesture.compareAndSet(false, true)
        ) {
            val gBmp = toUprightBitmap(imageProxy, rotation)
            if (gBmp != null) {
                try {
                    val res = HandGestureDetector.detect(gBmp)
                    lastInferMs = (System.nanoTime() - startNs) / 1_000_000L
                    latestGestureLabel = if (res.gesture != HandGesture.NONE) res.gesture.label else null
                    latestHandBox = res.handBox
                    latestHandLandmarks = res.landmarks
                    publishVisionAndControl(context, phoneSensors)
                } finally {
                    gBmp.recycle()
                    processingGesture.set(false)
                }
            } else {
                processingGesture.set(false)
            }
        }

        if (AiCapability.OBJECT_DETECTION in activeCapabilities &&
            yolo26Detector != null &&
            processingObj.compareAndSet(false, true)
        ) {
            val bmpForObj = toUprightBitmap(imageProxy, rotation)
            if (bmpForObj != null) {
                try {
                    val yoloBoxes = yolo26Detector.detect(bmpForObj)
                    lastInferMs = (System.nanoTime() - startNs) / 1_000_000L
                    val depthList = depthEngine?.estimateSceneDepth(
                        yoloBoxes = yoloBoxes,
                        frameWidthPx = bmpForObj.width,
                        frameHeightPx = bmpForObj.height,
                        activeZoomRatio = activeZoomProvider(),
                        imu = phoneSensors.imu,
                        frameBitmap = bmpForObj
                    ).orEmpty()
                    latestDepthObjects = depthList
                    latestObjBoxes = if (depthList.isNotEmpty()) {
                        depthList.map { d ->
                            val prefix = if (d.isFixated) "◎ " else if (d.isImuLocked) "🔒#${d.anchorId} " else ""
                            d.box.copy(label = "$prefix${d.label} • ${"%.2f".format(d.distanceMeters)}m")
                        }
                    } else {
                        yoloBoxes
                    }
                    val names = yoloBoxes.map { it.label.substringBefore(" (") }
                    updateSmoothedLabels(names)
                    publishVisionAndControl(context, phoneSensors)
                } finally {
                    bmpForObj.recycle()
                    processingObj.set(false)
                }
            } else {
                processingObj.set(false)
            }
        }

        if (AiCapability.TEXT_OCR in activeCapabilities && processingOcr.compareAndSet(false, true)) {
            val ocrTask = textRecognizer.process(inputImage)
                .addOnSuccessListener { visionText ->
                    latestDetectedText = visionText.text
                        .lineSequence()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .joinToString(" ")
                    lastInferMs = (System.nanoTime() - startNs) / 1_000_000L
                    publishVisionAndControl(context, phoneSensors)
                }
                .addOnCompleteListener {
                    processingOcr.set(false)
                }
            pendingTasks += ocrTask
        }

        if (pendingTasks.isEmpty()) return false
        Tasks.whenAllComplete(pendingTasks).addOnCompleteListener {
            imageProxy.close()
        }
        return true
    }

    private fun updateSmoothedLabels(nowNames: List<String>) {
        if (labelHistory.size >= 3) labelHistory.removeFirst()
        labelHistory.addLast(nowNames)
        val counts = labelHistory.flatten().groupingBy { it }.eachCount()
        latestObjectLabels = if (nowNames.isNotEmpty()) {
            nowNames.distinct().sortedByDescending { counts[it] ?: 0 }.take(3)
        } else {
            emptyList()
        }
    }

    override fun onTelemetry(telemetry: TitanTelemetry, phoneSensors: PhoneSensorFrame) {
        val context = ctx ?: return

        if (AiCapability.AUDIO_ALERT in activeCapabilities) {
            audioAlertText = if (phoneSensors.micDb > -15f) {
                "Loud sound (${phoneSensors.micDb.toInt()} dBFS)"
            } else null
        } else {
            audioAlertText = null
        }

        if (AiCapability.OBSTACLE_AVOIDANCE in activeCapabilities) {
            val s3 = telemetry.sensors.s3Cm
            val bumper = telemetry.sensors.s1 != 0 || telemetry.sensors.s2 != 0
            if (bumper || (s3 in 0.1f..28f)) {
                obstacleHazard = "Obstacle ${"%.1f".format(s3)}cm — steering clear"
                context.sendDrive(DriveCommand.arcade(-30, 50))
            } else {
                obstacleHazard = null
                // If no vision target is active, gently pan-scan
                if (AiCapability.FACE_TRACKING !in activeCapabilities &&
                    AiCapability.OBJECT_DETECTION !in activeCapabilities
                ) {
                    panDeg = (panDeg + scanDir * 5f).coerceIn(-35f, 35f)
                    if (panDeg >= 35f || panDeg <= -35f) scanDir = -scanDir
                    context.sendServo(ServoCommand(pan = panDeg, tilt = 0f))
                    context.sendDrive(DriveCommand.arcade(42, 0))
                    publishVisionAndControl(context, phoneSensors)
                }
            }
        }
    }

    private fun publishVisionAndControl(context: RoverProjectContext, phoneSensors: PhoneSensorFrame) {
        val isXmlActive = AiCapability.FACE_RECOGNITION in activeCapabilities &&
            FaceEmbeddingExtractor.externalModelManager?.activeModel?.value?.format == ExternalModelFormat.OPENCV_XML
        val combinedBoxes = buildList {
            if (AiCapability.FACE_TRACKING in activeCapabilities &&
                AiCapability.GESTURE_RECOGNITION !in activeCapabilities
            ) {
                addAll(latestFaceBoxes)
            }
            if (AiCapability.GESTURE_RECOGNITION in activeCapabilities) {
                latestHandBox?.let { add(it) }
            }
            if (AiCapability.OBJECT_DETECTION in activeCapabilities || isXmlActive) addAll(latestObjBoxes)
        }

        val primary = combinedBoxes.maxByOrNull { it.area }
        if (primary != null && AiCapability.PAN_TILT_FOLLOW in activeCapabilities) {
            val errX = primary.centerX - 0.5f
            val errY = primary.centerY - 0.5f
            if (abs(errX) > 0.04f) panDeg -= errX * 20f
            if (abs(errY) > 0.04f) tiltDeg -= errY * 15f
            val clamped = ServoCommand(pan = panDeg, tilt = tiltDeg).clamped().command
            panDeg = clamped.pan
            tiltDeg = clamped.tilt
            context.sendServo(clamped)

            if (obstacleHazard == null) {
                val turn = (panDeg * 0.85f).toInt().coerceIn(-50, 50)
                val throttle = if (primary.area < 0.07f) 36 else 0
                context.sendDrive(DriveCommand.arcade(throttle, turn))
            }
        }

        val errAlert = HandGestureDetector.initError?.let { "MediaPipe err: $it" }
        val alert = listOfNotNull(errAlert, obstacleHazard, audioAlertText).joinToString(" | ").ifEmpty { null }
        context.updateOverlay(
            VisionOverlayState(
                projectName = model.name,
                boxes = combinedBoxes,
                targetCrosshair = primary?.let { it.centerX to it.centerY },
                activePanDeg = panDeg,
                statusText = "${approxFps} FPS (${lastInferMs}ms) | boxes=${combinedBoxes.size} | hdg=${phoneSensors.imu.azimuthDeg.toInt()}°",
                hazardAlert = alert,
                gestureLabel = latestGestureLabel,
                faceFeatureLabel = latestFeatureLabel,
                recognizedPerson = latestRecognizedPerson,
                detectedObjects = latestObjectLabels,
                detectedText = latestDetectedText,
                depthObjects = latestDepthObjects,
                fixatedObjectLabel = latestDepthObjects.firstOrNull { it.isFixated }?.let { "${it.label} (${"%.2f".format(it.distanceMeters)}m)" },
                activeZoomRatio = activeZoomProvider(),
                handLandmarks = if (AiCapability.GESTURE_RECOGNITION in activeCapabilities) latestHandLandmarks else emptyList()
            )
        )
    }

    override fun stop() {
        ctx?.sendDrive(DriveCommand.STOP)
        ctx = null
    }

    private fun toUprightBitmap(imageProxy: ImageProxy, rotationDeg: Int): Bitmap? {
        return try {
            val raw = imageProxy.toBitmap()
            if (rotationDeg == 0) {
                raw
            } else {
                val matrix = Matrix().apply { postRotate(rotationDeg.toFloat()) }
                val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
                raw.recycle()
                rotated
            }
        } catch (_: Exception) {
            null
        }
    }
}

