package com.titanrover.ai.cloud_sync

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import com.titanrover.ai.core.models.PhoneSensorFrame
import com.titanrover.ai.core.models.SerialProtocol
import com.titanrover.ai.core.models.TitanTelemetry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@Serializable
data class SynchronizedLogRecord(
    val timestampMs: Long,
    val frameFile: String?,
    val rover: TitanTelemetry,
    val phone: PhoneSensorFrame
)

data class LoggerState(
    val isRecording: Boolean = false,
    val recordCount: Int = 0,
    val sessionDirName: String? = null,
    val lastExportPath: String? = null
)

/**
 * Synchronized sensor/telemetry JSONL + JPEG frame logger with ZIP export.
 */
class SessionLogger(
    private val context: Context,
    private val telemetryProvider: () -> TitanTelemetry,
    private val phoneSensorsProvider: () -> PhoneSensorFrame,
    private val latestJpegProvider: () -> ByteArray?
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(LoggerState())
    val state: StateFlow<LoggerState> = _state.asStateFlow()

    private var logJob: Job? = null
    private var sessionDir: File? = null

    fun startRecording() {
        if (logJob != null) return
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val dir = File(context.filesDir, "rover_logs/session_$stamp").apply { mkdirs() }
        val framesDir = File(dir, "frames").apply { mkdirs() }
        val jsonlFile = File(dir, "telemetry.jsonl")
        sessionDir = dir

        _state.value = LoggerState(
            isRecording = true,
            recordCount = 0,
            sessionDirName = dir.name
        )

        logJob = scope.launch {
            var count = 0
            var lastFrameMs = 0L
            FileWriter(jsonlFile, true).use { writer ->
                while (isActive) {
                    val now = System.currentTimeMillis()
                    var frameName: String? = null
                    if (now - lastFrameMs >= 1000L) {
                        latestJpegProvider()?.let { bytes ->
                            frameName = "frames/f_$now.jpg"
                            File(framesDir, "f_$now.jpg").writeBytes(bytes)
                            lastFrameMs = now
                        }
                    }

                    val rec = SynchronizedLogRecord(
                        timestampMs = now,
                        frameFile = frameName,
                        rover = telemetryProvider(),
                        phone = phoneSensorsProvider()
                    )
                    writer.append(SerialProtocol.json.encodeToString(rec)).append('\n')
                    writer.flush()
                    count++
                    _state.value = _state.value.copy(recordCount = count)
                    delay(200L) // 5 Hz synchronized log
                }
            }
        }
    }

    fun stopRecording() {
        logJob?.cancel()
        logJob = null
        _state.value = _state.value.copy(isRecording = false)
    }

    fun exportSessionZip(onReady: (Uri?) -> Unit) {
        val dir = sessionDir
        if (dir == null || !dir.exists()) {
            onReady(null)
            return
        }
        scope.launch {
            try {
                val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
                val zipFile = File(exportDir, "${dir.name}.zip")
                ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zos ->
                    dir.walkTopDown().filter { it.isFile }.forEach { file ->
                        val rel = file.relativeTo(dir).path.replace('\\', '/')
                        zos.putNextEntry(ZipEntry(rel))
                        file.inputStream().use { it.copyTo(zos) }
                        zos.closeEntry()
                    }
                }
                _state.value = _state.value.copy(lastExportPath = zipFile.absolutePath)
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    zipFile
                )
                onReady(uri)
            } catch (_: Exception) {
                onReady(null)
            }
        }
    }
}

