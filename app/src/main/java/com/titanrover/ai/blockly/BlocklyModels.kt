package com.titanrover.ai.blockly

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class BlockConditionType(val label: String) {
    ALWAYS("Always (True)"),
    GESTURE_2_FINGERS("Hand Gesture == 2 Fingers"),
    GESTURE_5_FINGERS("Hand Gesture == 5 Fingers"),
    GESTURE_FIST("Hand Gesture == Fist (0)"),
    FACE_SMILING("Face Feature == Smiling"),
    FACE_EYES_CLOSED("Face Feature == Eyes Closed"),
    FACE_RECOGNIZED("Teachable Face Recognized"),
    VOICE_FORWARD("Voice Command == 'forward'"),
    VOICE_STOP("Voice Command == 'stop'"),
    VOICE_BEEP("Voice Command == 'beep'"),
    ULTRASONIC_LT_25("Ultrasonic s3 < 25 cm"),
    PHONE_TILT_LEFT("Phone Tilted Left"),
    PHONE_TILT_RIGHT("Phone Tilted Right"),
    SENSOR_S1_HIGH("Rover Sensor s1 == 1")
}

@Serializable
enum class ServoAxisTarget(val label: String) {
    PAN("Pan (S3/GPIO3)"),
    TILT("Tilt (S5/GPIO5)"),
    AUX("Aux (S4/GPIO4)")
}

@Serializable
sealed class BlockNode {
    abstract val id: String

    @Serializable
    data class WhileLoop(
        override val id: String = UUID.randomUUID().toString().take(8),
        val condition: BlockConditionType = BlockConditionType.ALWAYS,
        val body: List<BlockNode> = emptyList()
    ) : BlockNode()

    @Serializable
    data class IfBlock(
        override val id: String = UUID.randomUUID().toString().take(8),
        val condition: BlockConditionType = BlockConditionType.GESTURE_2_FINGERS,
        val thenBody: List<BlockNode> = emptyList()
    ) : BlockNode()

    @Serializable
    data class SetMotors(
        override val id: String = UUID.randomUUID().toString().take(8),
        val label: String = "Drive Forward",
        val m1: Int = 55,
        val m2: Int = 55,
        val m3: Int = 55,
        val m4: Int = 55
    ) : BlockNode()

    @Serializable
    data class SetServo(
        override val id: String = UUID.randomUUID().toString().take(8),
        val axis: ServoAxisTarget = ServoAxisTarget.PAN,
        val angleDeg: Float = 30f
    ) : BlockNode()

    @Serializable
    data class PlayBuzzer(
        override val id: String = UUID.randomUUID().toString().take(8),
        val freqHz: Int = 880,
        val durationMs: Int = 200
    ) : BlockNode()

    @Serializable
    data class SetLed(
        override val id: String = UUID.randomUUID().toString().take(8),
        val colorName: String = "Cyan",
        val r: Int = 0,
        val g: Int = 229,
        val b: Int = 255,
        val on: Boolean = true
    ) : BlockNode()

    @Serializable
    data class WaitMs(
        override val id: String = UUID.randomUUID().toString().take(8),
        val ms: Long = 250L
    ) : BlockNode()
}

@Serializable
data class BlocklyProgram(
    val id: String,
    val name: String,
    val category: String,
    val tagline: String,
    val difficulty: String = "Advanced",
    val age: String = "10+",
    val rating: Float = 4.9f,
    val isPremade: Boolean = false,
    val blocks: List<BlockNode> = emptyList(),
    val workspaceJson: String? = null
)

object PremadeBlocklyProjects {
    val all: List<BlocklyProgram> = listOf(
        BlocklyProgram(
            id = "premade_2finger_bot",
            name = "2-Finger Gesture Bot",
            category = "Vision AI + Robotics",
            tagline = "Show 2 fingers on camera to drive motors, wave Pan servo, beep & glow green!",
            difficulty = "Advanced",
            age = "10+",
            rating = 4.9f,
            isPremade = true,
            blocks = listOf(
                BlockNode.WhileLoop(
                    condition = BlockConditionType.ALWAYS,
                    body = listOf(
                        BlockNode.IfBlock(
                            condition = BlockConditionType.GESTURE_2_FINGERS,
                            thenBody = listOf(
                                BlockNode.SetLed(colorName = "Green", r = 0, g = 255, b = 128, on = true),
                                BlockNode.PlayBuzzer(freqHz = 1046, durationMs = 150),
                                BlockNode.SetServo(axis = ServoAxisTarget.PAN, angleDeg = 35f),
                                BlockNode.SetMotors(label = "Forward 60%", m1 = 60, m2 = 60, m3 = 60, m4 = 60)
                            )
                        ),
                        BlockNode.IfBlock(
                            condition = BlockConditionType.GESTURE_FIST,
                            thenBody = listOf(
                                BlockNode.SetMotors(label = "Stop Motors", m1 = 0, m2 = 0, m3 = 0, m4 = 0),
                                BlockNode.SetLed(colorName = "Red", r = 255, g = 40, b = 80, on = true)
                            )
                        ),
                        BlockNode.WaitMs(ms = 120L)
                    )
                )
            )
        ),
        BlocklyProgram(
            id = "premade_smile_guard",
            name = "Smile & Blink Face Guard",
            category = "Face Feature AI",
            tagline = "Detects smile or closed eyes to trigger happy buzzer tones & servo salute.",
            difficulty = "Intermediate",
            age = "9+",
            rating = 4.8f,
            isPremade = true,
            blocks = listOf(
                BlockNode.WhileLoop(
                    condition = BlockConditionType.ALWAYS,
                    body = listOf(
                        BlockNode.IfBlock(
                            condition = BlockConditionType.FACE_SMILING,
                            thenBody = listOf(
                                BlockNode.SetLed(colorName = "Cyan", r = 0, g = 229, b = 255, on = true),
                                BlockNode.PlayBuzzer(freqHz = 1318, durationMs = 120),
                                BlockNode.SetServo(axis = ServoAxisTarget.TILT, angleDeg = 20f)
                            )
                        ),
                        BlockNode.IfBlock(
                            condition = BlockConditionType.FACE_EYES_CLOSED,
                            thenBody = listOf(
                                BlockNode.SetLed(colorName = "Purple", r = 168, g = 85, b = 247, on = true),
                                BlockNode.SetServo(axis = ServoAxisTarget.TILT, angleDeg = 0f)
                            )
                        ),
                        BlockNode.WaitMs(ms = 150L)
                    )
                )
            )
        ),
        BlocklyProgram(
            id = "premade_voice_rover",
            name = "AI Voice Command Rover",
            category = "Speech AI",
            tagline = "Speak 'forward', 'stop', or 'beep' to control Titan motors & buzzer hands-free.",
            difficulty = "Advanced",
            age = "10+",
            rating = 4.9f,
            isPremade = true,
            blocks = listOf(
                BlockNode.WhileLoop(
                    condition = BlockConditionType.ALWAYS,
                    body = listOf(
                        BlockNode.IfBlock(
                            condition = BlockConditionType.VOICE_FORWARD,
                            thenBody = listOf(
                                BlockNode.SetMotors(label = "Forward 55%", m1 = 55, m2 = 55, m3 = 55, m4 = 55),
                                BlockNode.SetLed(colorName = "Green", r = 0, g = 255, b = 128, on = true)
                            )
                        ),
                        BlockNode.IfBlock(
                            condition = BlockConditionType.VOICE_STOP,
                            thenBody = listOf(
                                BlockNode.SetMotors(label = "Stop Motors", m1 = 0, m2 = 0, m3 = 0, m4 = 0),
                                BlockNode.SetLed(colorName = "Red", r = 255, g = 40, b = 80, on = true)
                            )
                        ),
                        BlockNode.IfBlock(
                            condition = BlockConditionType.VOICE_BEEP,
                            thenBody = listOf(
                                BlockNode.PlayBuzzer(freqHz = 880, durationMs = 200)
                            )
                        ),
                        BlockNode.WaitMs(ms = 150L)
                    )
                )
            )
        ),
        BlocklyProgram(
            id = "premade_teachable_greeter",
            name = "Teachable Face Greeter",
            category = "Teachable Machine",
            tagline = "Recognizes your trained face model and greets you with LED + buzzer chime.",
            difficulty = "Advanced",
            age = "11+",
            rating = 5.0f,
            isPremade = true,
            blocks = listOf(
                BlockNode.WhileLoop(
                    condition = BlockConditionType.ALWAYS,
                    body = listOf(
                        BlockNode.IfBlock(
                            condition = BlockConditionType.FACE_RECOGNIZED,
                            thenBody = listOf(
                                BlockNode.SetLed(colorName = "Gold", r = 255, g = 214, b = 0, on = true),
                                BlockNode.PlayBuzzer(freqHz = 1568, durationMs = 150),
                                BlockNode.SetServo(axis = ServoAxisTarget.PAN, angleDeg = 25f)
                            )
                        ),
                        BlockNode.WaitMs(ms = 200L)
                    )
                )
            )
        ),
        BlocklyProgram(
            id = "premade_object_finder",
            name = "Day-to-Day Object Finder",
            category = "Object AI",
            tagline = "Detects everyday objects (Bottle, Cup, Phone, Laptop, Book) and triggers LED + Buzzer!",
            difficulty = "Advanced",
            age = "10+",
            rating = 4.9f,
            isPremade = true
        ),
        BlocklyProgram(
            id = "premade_multi_model_ai",
            name = "RF-DETR vs YOLOv12 Explorer",
            category = "Object AI",
            tagline = "Compare RF-DETR (Transformer) & YOLOv12 (Area-Attention) object detection blocks side by side!",
            difficulty = "Intermediate",
            age = "10+",
            rating = 4.9f,
            isPremade = true
        ),
        BlocklyProgram(
            id = "premade_tilt_imu",
            name = "Mobile IMU Tilt Pilot",
            category = "Mobile Sensors",
            tagline = "Tilt your phone left/right to steer Titan motors and Pan servo in real time.",
            difficulty = "Intermediate",
            age = "9+",
            rating = 4.7f,
            isPremade = true,
            blocks = listOf(
                BlockNode.WhileLoop(
                    condition = BlockConditionType.ALWAYS,
                    body = listOf(
                        BlockNode.IfBlock(
                            condition = BlockConditionType.PHONE_TILT_LEFT,
                            thenBody = listOf(
                                BlockNode.SetMotors(label = "Turn Left", m1 = -45, m2 = 45, m3 = -45, m4 = 45),
                                BlockNode.SetServo(axis = ServoAxisTarget.PAN, angleDeg = -35f)
                            )
                        ),
                        BlockNode.IfBlock(
                            condition = BlockConditionType.PHONE_TILT_RIGHT,
                            thenBody = listOf(
                                BlockNode.SetMotors(label = "Turn Right", m1 = 45, m2 = -45, m3 = 45, m4 = -45),
                                BlockNode.SetServo(axis = ServoAxisTarget.PAN, angleDeg = 35f)
                            )
                        ),
                        BlockNode.WaitMs(ms = 120L)
                    )
                )
            )
        )
    )
}
