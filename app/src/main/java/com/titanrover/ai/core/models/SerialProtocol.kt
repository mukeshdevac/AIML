package com.titanrover.ai.core.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * NDJSON (115200 baud, '\n'-delimited) protocol codec for App <-> LoF Titan.
 */
object SerialProtocol {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    sealed class OutboundCommand {
        abstract val seq: Long
        abstract val priority: Int

        data class Heartbeat(override val seq: Long, val ts: Long) : OutboundCommand() {
            override val priority: Int = 1
        }

        data class EStop(override val seq: Long, val cmd: EStopCommand) : OutboundCommand() {
            override val priority: Int = 0 // Highest priority
        }

        data class Drive(override val seq: Long, val cmd: DriveCommand) : OutboundCommand() {
            override val priority: Int = 2
        }

        data class Servo(override val seq: Long, val cmd: ServoCommand) : OutboundCommand() {
            override val priority: Int = 2
        }

        data class Repl(override val seq: Long, val code: String) : OutboundCommand() {
            override val priority: Int = 3
        }

        data class Buzzer(override val seq: Long, val freqHz: Int, val durationMs: Int) : OutboundCommand() {
            override val priority: Int = 2
        }

        data class Led(override val seq: Long, val r: Int, val g: Int, val b: Int, val on: Boolean) : OutboundCommand() {
            override val priority: Int = 2
        }
    }

    sealed class InboundMessage {
        data class Telemetry(val packet: TitanTelemetry) : InboundMessage()
        data class Repl(val output: ReplOutput) : InboundMessage()
        data class Ack(val seq: Long, val ok: Boolean, val msg: String?) : InboundMessage()
        data class RawLine(val line: String) : InboundMessage()
    }

    @Serializable
    private data class HeartbeatWire(val type: String = "hb", val seq: Long, val ts: Long)

    @Serializable
    private data class EStopWire(
        val type: String = "estop",
        val seq: Long,
        val engaged: Boolean,
        val reason: String
    )

    @Serializable
    private data class DriveWire(
        val type: String = "drive",
        val seq: Long,
        val m1: Int,
        val m2: Int,
        val m3: Int,
        val m4: Int
    )

    @Serializable
    private data class ServoWire(
        val type: String = "servo",
        val seq: Long,
        val pan: Float,
        val tilt: Float,
        val aux: Float
    )

    @Serializable
    private data class ReplWire(
        val type: String = "repl",
        val seq: Long,
        val code: String
    )

    @Serializable
    private data class BuzzerWire(
        val type: String = "buzzer",
        val seq: Long,
        val freq: Int,
        val ms: Int
    )

    @Serializable
    private data class LedWire(
        val type: String = "led",
        val seq: Long,
        val r: Int,
        val g: Int,
        val b: Int,
        val on: Boolean
    )

    fun encodeLine(cmd: OutboundCommand): String {
        val payload = when (cmd) {
            is OutboundCommand.Heartbeat -> json.encodeToString(HeartbeatWire(seq = cmd.seq, ts = cmd.ts))
            is OutboundCommand.EStop -> json.encodeToString(
                EStopWire(seq = cmd.seq, engaged = cmd.cmd.engaged, reason = cmd.cmd.reason)
            )
            is OutboundCommand.Drive -> {
                val c = cmd.cmd.clamped()
                json.encodeToString(DriveWire(seq = cmd.seq, m1 = c.m1, m2 = c.m2, m3 = c.m3, m4 = c.m4))
            }
            is OutboundCommand.Servo -> {
                val c = cmd.cmd.clamped().command
                json.encodeToString(ServoWire(seq = cmd.seq, pan = c.pan, tilt = c.tilt, aux = c.aux))
            }
            is OutboundCommand.Repl -> json.encodeToString(ReplWire(seq = cmd.seq, code = cmd.code))
            is OutboundCommand.Buzzer -> json.encodeToString(
                BuzzerWire(seq = cmd.seq, freq = cmd.freqHz.coerceIn(100, 5000), ms = cmd.durationMs.coerceIn(20, 3000))
            )
            is OutboundCommand.Led -> json.encodeToString(
                LedWire(seq = cmd.seq, r = cmd.r.coerceIn(0, 255), g = cmd.g.coerceIn(0, 255), b = cmd.b.coerceIn(0, 255), on = cmd.on)
            )
        }
        return "$payload\n"
    }

    fun decodeLine(rawLine: String): InboundMessage {
        val trimmed = rawLine.trim()
        if (!trimmed.startsWith("{")) return InboundMessage.RawLine(trimmed)
        return try {
            val obj = json.parseToJsonElement(trimmed).jsonObject
            when (obj["type"]?.jsonPrimitive?.contentOrNull) {
                "telem" -> InboundMessage.Telemetry(parseTelemetry(obj))
                "repl_out" -> InboundMessage.Repl(
                    ReplOutput(
                        seq = obj["seq"]?.jsonPrimitive?.longOrNull ?: 0L,
                        out = obj["out"]?.jsonPrimitive?.contentOrNull ?: "",
                        err = obj["err"]?.jsonPrimitive?.contentOrNull
                    )
                )
                "ack", "err" -> InboundMessage.Ack(
                    seq = obj["seq"]?.jsonPrimitive?.longOrNull ?: 0L,
                    ok = obj["type"]?.jsonPrimitive?.contentOrNull == "ack",
                    msg = obj["msg"]?.jsonPrimitive?.contentOrNull
                )
                else -> InboundMessage.RawLine(trimmed)
            }
        } catch (_: Exception) {
            InboundMessage.RawLine(trimmed)
        }
    }

    private fun parseTelemetry(obj: JsonObject): TitanTelemetry {
        val motorsObj = obj["motors"]?.jsonObject
        val servosObj = obj["servos"]?.jsonObject
        val sensorsObj = obj["sensors"]?.jsonObject
        val i2cList = obj["i2c_devs"]?.jsonArray?.mapNotNull { it.jsonPrimitive.intOrNull } ?: emptyList()

        return TitanTelemetry(
            seq = obj["seq"]?.jsonPrimitive?.longOrNull ?: 0L,
            tsMs = obj["ts_ms"]?.jsonPrimitive?.longOrNull ?: 0L,
            motors = MotorTelemetry(
                m1 = motorsObj?.get("m1")?.jsonPrimitive?.intOrNull ?: 0,
                m2 = motorsObj?.get("m2")?.jsonPrimitive?.intOrNull ?: 0,
                m3 = motorsObj?.get("m3")?.jsonPrimitive?.intOrNull ?: 0,
                m4 = motorsObj?.get("m4")?.jsonPrimitive?.intOrNull ?: 0
            ),
            servos = ServoTelemetry(
                pan = servosObj?.get("pan")?.jsonPrimitive?.floatOrNull ?: 0f,
                aux = servosObj?.get("aux")?.jsonPrimitive?.floatOrNull ?: 0f,
                tilt = servosObj?.get("tilt")?.jsonPrimitive?.floatOrNull ?: 0f
            ),
            sensors = RoverSensors(
                s1 = sensorsObj?.get("s1")?.jsonPrimitive?.intOrNull ?: 0,
                s2 = sensorsObj?.get("s2")?.jsonPrimitive?.intOrNull ?: 0,
                s3Cm = sensorsObj?.get("s3_cm")?.jsonPrimitive?.floatOrNull ?: -1f
            ),
            i2cDevs = i2cList,
            uartRx = obj["uart_rx"]?.jsonPrimitive?.contentOrNull ?: "",
            battMv = obj["batt_mv"]?.jsonPrimitive?.intOrNull ?: 0,
            estop = obj["estop"]?.jsonPrimitive?.booleanOrNull ?: false,
            wdOk = obj["wd_ok"]?.jsonPrimitive?.booleanOrNull ?: true,
            receivedAtMs = System.currentTimeMillis()
        )
    }
}

