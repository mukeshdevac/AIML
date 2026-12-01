package com.titanrover.ai

import com.titanrover.ai.core.models.DriveCommand
import com.titanrover.ai.core.models.RoverSensors
import com.titanrover.ai.core.models.SerialProtocol
import com.titanrover.ai.core.models.ServoCommand
import com.titanrover.ai.core.models.TitanTelemetry
import com.titanrover.ai.navigation.LocalSafetyGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyAndProtocolTest {

    @Test
    fun driveCommandClampsToMotorRange() {
        val cmd = DriveCommand(150, -140, 50, -25).clamped()
        assertEquals(100, cmd.m1)
        assertEquals(-100, cmd.m2)
        assertEquals(50, cmd.m3)
        assertEquals(-25, cmd.m4)
    }

    @Test
    fun servoCommandClampsToProtectUsbCable() {
        val result = ServoCommand(pan = 120f, tilt = -80f, aux = 0f).clamped()
        assertTrue(result.wasClamped)
        assertEquals(75f, result.command.pan)
        assertEquals(-35f, result.command.tilt)
    }

    @Test
    fun localSafetyGuardStopsForwardMotionOnUltrasonicHazard() {
        val guard = LocalSafetyGuard(hardStopDistanceCm = 20f)
        val telem = TitanTelemetry(sensors = RoverSensors(s1 = 0, s2 = 0, s3Cm = 14.5f))
        val res = guard.filterDrive(DriveCommand.arcade(60, 0), telem)
        assertTrue(res.safeCommand.isStopped)
        assertNotNull(res.hazardReason)
    }

    @Test
    fun localSafetyGuardAllowsReverseOnForwardHazard() {
        val guard = LocalSafetyGuard(hardStopDistanceCm = 20f)
        val telem = TitanTelemetry(sensors = RoverSensors(s1 = 0, s2 = 0, s3Cm = 14.5f))
        val res = guard.filterDrive(DriveCommand.arcade(-40, 0), telem)
        assertFalse(res.safeCommand.isStopped)
    }

    @Test
    fun ndjsonTelemetryRoundTripParsesCorrectly() {
        val line = """{"type":"telem","seq":42,"ts_ms":1200,"motors":{"m1":20,"m2":20,"m3":20,"m4":20},"servos":{"pan":-35.0,"aux":0.0,"tilt":10.0},"sensors":{"s1":0,"s2":1,"s3_cm":55.4},"i2c_devs":[60],"uart_rx":"OK","batt_mv":7900,"estop":false,"wd_ok":true}"""
        val msg = SerialProtocol.decodeLine(line) as SerialProtocol.InboundMessage.Telemetry
        assertEquals(42L, msg.packet.seq)
        assertEquals(55.4f, msg.packet.sensors.s3Cm, 0.01f)
        assertEquals(1, msg.packet.sensors.s2)
        assertEquals(listOf(60), msg.packet.i2cDevs)
    }
}

