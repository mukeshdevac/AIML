package com.titanrover.ai.core.usb_bridge

import com.titanrover.ai.core.models.SerialProtocol.OutboundCommand
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicReference

/**
 * Non-blocking priority command queue:
 * - E-STOP preempts and flushes pending drive/servo commands.
 * - Drive & Servo commands use latest-wins coalescing so stale frames never lag control.
 * - Heartbeat & REPL snippets are delivered in order.
 */
class CommandQueue {
    private val mutex = Mutex()
    private val latestDrive = AtomicReference<OutboundCommand.Drive?>(null)
    private val latestServo = AtomicReference<OutboundCommand.Servo?>(null)
    private val controlChannel = Channel<OutboundCommand>(capacity = Channel.UNLIMITED)
    private val wakeup = Channel<Unit>(capacity = Channel.CONFLATED)

    suspend fun enqueue(cmd: OutboundCommand) {
        when (cmd) {
            is OutboundCommand.EStop -> {
                if (cmd.cmd.engaged) {
                    latestDrive.set(null)
                    latestServo.set(null)
                }
                controlChannel.send(cmd)
            }
            is OutboundCommand.Drive -> latestDrive.set(cmd)
            is OutboundCommand.Servo -> latestServo.set(cmd)
            is OutboundCommand.Heartbeat,
            is OutboundCommand.Buzzer,
            is OutboundCommand.Led,
            is OutboundCommand.Repl -> controlChannel.send(cmd)
        }
        wakeup.trySend(Unit)
    }

    suspend fun dequeueNext(): OutboundCommand {
        while (true) {
            mutex.withLock {
                // 1. E-STOP / Heartbeat / REPL first
                val urgent = controlChannel.tryReceive().getOrNull()
                if (urgent != null) return urgent

                // 2. Latest Drive
                latestDrive.getAndSet(null)?.let { return it }

                // 3. Latest Servo
                latestServo.getAndSet(null)?.let { return it }
            }
            // Wait until new item arrives
            wakeup.receive()
        }
    }

    fun clearMotionCommands() {
        latestDrive.set(null)
        latestServo.set(null)
    }
}

