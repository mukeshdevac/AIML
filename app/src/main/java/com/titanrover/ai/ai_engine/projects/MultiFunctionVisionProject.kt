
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
import com.titanrover.ai.ai_engine.teachable.TeachableObjectStore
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
    private val activeZoomProvider: () -> Float = { 1.0f },
    private val teachableObjectStore: TeachableObjectStore? = null,
    private val useCustomObjectModelOnly: Boolean = false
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
    private val processingColorQr = AtomicBoolean(false)
    private val labelHistory = ArrayDeque<List<String>>(3)
    private val qrDetector by lazy { org.opencv.objdetect.QRCodeDetector() }
    @Volatile
    private var openCvLoaded: Boolean? = null

    private fun ensureOpenCvLoaded(): Boolean {
        openCvLoaded?.let { return it }
        val ok = try {
            org.opencv.android.OpenCVLoader.initLocal()
        } catch (_: Throwable) {
            try {
                System.loadLibrary("opencv_java4")
                true
            } catch (_: Throwable) {
                false
            }
        }
        openCvLoaded = ok
        return ok
    }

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
    @Volatile
    private var latestDetectedColor: String? = null
    @Volatile
    private var latestColorPosition: String? = null
    @Volatile
    private var latestLinePosition: String? = null
    @Volatile
    private var latestLineErrorPct: Int = 0
    @Volatile
    private var latestDetectedQrText: String = ""
    @Volatile
    private var latestColorQrBoxes: List<NormalizedBox> = emptyList()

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
            (yolo26Detector != null || (teachableObjectStore != null && teachableObjectStore.isTrained)) &&
            processingObj.compareAndSet(false, true)
        ) {
            val bmpForObj = toUprightBitmap(imageProxy, rotation)
            if (bmpForObj != null) {
                try {
                    val customTrained = teachableObjectStore != null && teachableObjectStore.isTrained
                    val customMatch = if (customTrained) teachableObjectStore!!.classifyBitmap(bmpForObj) else null
                    val yoloBoxes = if (useCustomObjectModelOnly && customTrained) {
                        emptyList()
                    } else {
                        yolo26Detector?.detect(bmpForObj).orEmpty()
                    }
                    val customBoxes = if (customMatch != null && customMatch.isKnown) {
                        listOf(
                            NormalizedBox(
                                left = 0.22f,
                                top = 0.20f,
                                right = 0.78f,
                                bottom = 0.80f,
                                label = "${customMatch.label} (${(customMatch.confidence * 100).toInt()}%)",
                                confidence = customMatch.confidence
                            )
                        )
                    } else {
                        emptyList()
                    }
                    val combinedDetBoxes = customBoxes + yoloBoxes
                    lastInferMs = (System.nanoTime() - startNs) / 1_000_000L
                    val depthList = depthEngine?.estimateSceneDepth(
                        yoloBoxes = combinedDetBoxes,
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
                        combinedDetBoxes
                    }
                    val names = combinedDetBoxes.map { it.label.substringBefore(" (") }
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

        if ((AiCapability.COLOR_LINE in activeCapabilities || AiCapability.QR_TAG in activeCapabilities) &&
            processingColorQr.compareAndSet(false, true)
        ) {
            val bmpCv = toUprightBitmap(imageProxy, rotation)
            if (bmpCv != null) {
                try {
                    val cvBoxes = mutableListOf<NormalizedBox>()
                    if (AiCapability.COLOR_LINE in activeCapabilities) {
                        analyzeColorAndLine(bmpCv, cvBoxes)
                    }
                    if (AiCapability.QR_TAG in activeCapabilities) {
                        analyzeQrCode(bmpCv, cvBoxes)
                    }
                    latestColorQrBoxes = cvBoxes
                    lastInferMs = (System.nanoTime() - startNs) / 1_000_000L
                    publishVisionAndControl(context, phoneSensors)
                } finally {
                    bmpCv.recycle()
                    processingColorQr.set(false)
                }
            } else {
                processingColorQr.set(false)
            }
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
            if (AiCapability.COLOR_LINE in activeCapabilities || AiCapability.QR_TAG in activeCapabilities) addAll(latestColorQrBoxes)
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
                detectedColor = latestDetectedColor,
                colorPosition = latestColorPosition,
                linePosition = latestLinePosition,
                lineErrorPct = latestLineErrorPct,
                detectedQrText = latestDetectedQrText,
                activeZoomRatio = activeZoomProvider(),
                handLandmarks = if (AiCapability.GESTURE_RECOGNITION in activeCapabilities) latestHandLandmarks else emptyList()
            )
        )
    }

    override fun stop() {
        ctx?.sendDrive(DriveCommand.STOP)
        ctx = null
    }

    private fun analyzeColorAndLine(bitmap: Bitmap, outBoxes: MutableList<NormalizedBox>) {
        val w = 64
        val h = 48
        val small = Bitmap.createScaledBitmap(bitmap, w, h, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        small.recycle()

        val hsv = FloatArray(3)
        val counts = IntArray(4) // 0=Red, 1=Green, 2=Blue, 3=Yellow
        val sumX = FloatArray(4)
        val minX = IntArray(4) { w }
        val maxX = IntArray(4) { -1 }
        val minY = IntArray(4) { h }
        val maxY = IntArray(4) { -1 }

        var lineCount = 0
        var lineSumX = 0f

        for (y in 0 until h) {
            for (x in 0 until w) {
                val c = px[y * w + x]
                val r = android.graphics.Color.red(c)
                val g = android.graphics.Color.green(c)
                val b = android.graphics.Color.blue(c)
                android.graphics.Color.RGBToHSV(r, g, b, hsv)
                val hue = hsv[0]
                val sat = hsv[1]
                val v = hsv[2]

                if (sat >= 0.42f && v >= 0.25f) {
                    val idx = when {
                        hue < 18f || hue >= 340f -> 0 // Red
                        hue in 80f..155f -> 1 // Green
                        hue in 185f..255f -> 2 // Blue
                        hue in 35f..68f -> 3 // Yellow
                        else -> -1
                    }
                    if (idx >= 0) {
                        counts[idx]++
                        sumX[idx] += x.toFloat()
                        if (x < minX[idx]) minX[idx] = x
                        if (x > maxX[idx]) maxX[idx] = x
                        if (y < minY[idx]) minY[idx] = y
                        if (y > maxY[idx]) maxY[idx] = y
                    }
                }

                // Bottom 35% dark line scan
                if (y >= (h * 65) / 100) {
                    val lum = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
                    if (lum < 0.28f) {
                        lineCount++
                        lineSumX += x.toFloat()
                    }
                }
            }
        }

        val names = arrayOf("Red", "Green", "Blue", "Yellow")
        var bestIdx = -1
        var bestCount = 45
        for (i in 0..3) {
            if (counts[i] > bestCount) {
                bestCount = counts[i]
                bestIdx = i
            }
        }
        if (bestIdx >= 0) {
            val cx = (sumX[bestIdx] / bestCount) / w
            val pos = when {
                cx < 0.36f -> "Left"
                cx > 0.64f -> "Right"
                else -> "Center"
            }
            latestDetectedColor = names[bestIdx]
            latestColorPosition = pos
            outBoxes += NormalizedBox(
                left = (minX[bestIdx].toFloat() / w).coerceIn(0f, 1f),
                top = (minY[bestIdx].toFloat() / h).coerceIn(0f, 1f),
                right = ((maxX[bestIdx] + 1).toFloat() / w).coerceIn(0f, 1f),
                bottom = ((maxY[bestIdx] + 1).toFloat() / h).coerceIn(0f, 1f),
                label = "${names[bestIdx]} ($pos)",
                confidence = 0.9f
            )
        } else {
            latestDetectedColor = null
            latestColorPosition = null
        }

        if (lineCount >= 18) {
            val lcx = (lineSumX / lineCount) / w
            val err = ((lcx - 0.5f) * 200f).toInt().coerceIn(-100, 100)
            latestLineErrorPct = err
            latestLinePosition = when {
                err < -25 -> "Line Left"
                err > 25 -> "Line Right"
                else -> "Line Center"
            }
            val lx = (lcx - 0.08f).coerceIn(0f, 0.84f)
            outBoxes += NormalizedBox(
                left = lx,
                top = 0.65f,
                right = (lx + 0.16f).coerceIn(0f, 1f),
                bottom = 0.96f,
                label = "${latestLinePosition} ($err%)",
                confidence = 0.85f
            )
        } else {
            latestLineErrorPct = 0
            latestLinePosition = "Line Lost"
        }
    }

    private fun analyzeQrCode(bitmap: Bitmap, outBoxes: MutableList<NormalizedBox>) {
        if (!ensureOpenCvLoaded()) return
        try {
            val mat = org.opencv.core.Mat()
            org.opencv.android.Utils.bitmapToMat(bitmap, mat)
            val points = org.opencv.core.Mat()
            val decoded = qrDetector.detectAndDecode(mat, points)
            if (!decoded.isNullOrBlank()) {
                latestDetectedQrText = decoded.trim()
                if (!points.empty() && points.cols() >= 4) {
                    var minX = Float.MAX_VALUE
                    var minY = Float.MAX_VALUE
                    var maxX = 0f
                    var maxY = 0f
                    for (i in 0 until 4) {
                        val pt = points.get(0, i) ?: continue
                        val x = (pt[0].toFloat() / bitmap.width).coerceIn(0f, 1f)
                        val y = (pt[1].toFloat() / bitmap.height).coerceIn(0f, 1f)
                        if (x < minX) minX = x
                        if (y < minY) minY = y
                        if (x > maxX) maxX = x
                        if (y > maxY) maxY = y
                    }
                    if (maxX > minX && maxY > minY) {
                        outBoxes += NormalizedBox(minX, minY, maxX, maxY, "QR: ${latestDetectedQrText.take(18)}", 0.95f)
                    }
                }
            } else {
                latestDetectedQrText = ""
            }
            points.release()
            mat.release()
        } catch (_: Throwable) {
        }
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

