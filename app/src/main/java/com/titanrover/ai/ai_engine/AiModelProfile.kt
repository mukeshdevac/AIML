package com.titanrover.ai.ai_engine

enum class AiCapability(val label: String) {
    FACE_TRACKING("Face Track"),
    FACE_RECOGNITION("Face Recognize"),
    FACE_FEATURES("Face Features"),
    GESTURE_RECOGNITION("Hand Gesture"),
    OBJECT_DETECTION("Object Detect"),
    PAN_TILT_FOLLOW("Pan-Tilt Follow"),
    OBSTACLE_AVOIDANCE("Obstacle Avoid"),
    AUDIO_ALERT("Voice / Audio"),
    SCENE_CAPTIONING("Scene Caption"),
    TEXT_OCR("Text / Sign OCR"),
    COLOR_LINE("Color & Line"),
    QR_TAG("QR / Tag")
}

enum class AiModelRuntime(val label: String) {
    ON_DEVICE_MLKIT("On-Device ML Kit"),
    LOCAL_SENSOR_FUSION("Voice & Speech AI"),
    HYBRID_EDGE_CLOUD("Hybrid Edge + Cloud")
}

data class AiModelOption(
    val id: String,
    val name: String,
    val runtime: AiModelRuntime,
    val capabilities: Set<AiCapability>,
    val description: String,
    val offlineCapable: Boolean
) {
    val isMultiFunction: Boolean get() = capabilities.size > 1
}

object AiModelRegistry {
    val models: List<AiModelOption> = listOf(
        AiModelOption(
            id = "object_detect",
            name = "YOLO26n Object Detection",
            runtime = AiModelRuntime.ON_DEVICE_MLKIT,
            capabilities = setOf(
                AiCapability.OBJECT_DETECTION,
                AiCapability.PAN_TILT_FOLLOW
            ),
            description = "Ultralytics YOLO26n ONNX (80 COCO indoor/everyday classes: bottle, cup, chair, laptop, phone).",
            offlineCapable = true
        ),
        AiModelOption(
            id = "finger_gesture",
            name = "MediaPipe Finger & Hand AI",
            runtime = AiModelRuntime.ON_DEVICE_MLKIT,
            capabilities = setOf(
                AiCapability.GESTURE_RECOGNITION
            ),
            description = "MediaPipe 21-Landmark Hand & Finger counter (Fist, 1-5 Fingers) in any lighting.",
            offlineCapable = true
        ),
        AiModelOption(
            id = "face_detect",
            name = "Face Detection & Features",
            runtime = AiModelRuntime.ON_DEVICE_MLKIT,
            capabilities = setOf(
                AiCapability.FACE_TRACKING,
                AiCapability.FACE_FEATURES,
                AiCapability.PAN_TILT_FOLLOW
            ),
            description = "Tracks faces and detects smiling, closed eyes, and head turns on the 2-axis rig.",
            offlineCapable = true
        ),
        AiModelOption(
            id = "teachable_face_id",
            name = "Student Trainable Face Model",
            runtime = AiModelRuntime.ON_DEVICE_MLKIT,
            capabilities = setOf(
                AiCapability.FACE_TRACKING,
                AiCapability.FACE_RECOGNITION,
                AiCapability.PAN_TILT_FOLLOW
            ),
            description = "Recognizes custom faces trained by students in the Train AI tab.",
            offlineCapable = true
        ),
        AiModelOption(
            id = "voice_command",
            name = "Moonshine Tiny Voice AI",
            runtime = AiModelRuntime.LOCAL_SENSOR_FUSION,
            capabilities = setOf(
                AiCapability.AUDIO_ALERT
            ),
            description = "Offline Moonshine Tiny ONNX speech recognition ('forward', 'stop', 'beep') for Blockly & robot.",
            offlineCapable = true
        ),
        AiModelOption(
            id = "robot_agent_vision",
            name = "Robot Agent Sign & Object Vision",
            runtime = AiModelRuntime.ON_DEVICE_MLKIT,
            capabilities = setOf(
                AiCapability.TEXT_OCR,
                AiCapability.OBJECT_DETECTION,
                AiCapability.FACE_TRACKING
            ),
            description = "On-device ML Kit Text OCR + YOLO26n objects + Face tracking for autonomous Robot AI navigation.",
            offlineCapable = true
        )
    )
}
