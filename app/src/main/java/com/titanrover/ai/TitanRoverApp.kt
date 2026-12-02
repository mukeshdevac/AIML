package com.titanrover.ai

import android.app.Application
import com.titanrover.ai.ai_engine.ProjectRunner
import com.titanrover.ai.ai_engine.gesture.HandGestureDetector
import com.titanrover.ai.ai_engine.teachable.ExternalModelManager
import com.titanrover.ai.ai_engine.teachable.FaceEmbeddingExtractor
import com.titanrover.ai.ai_engine.teachable.TeachableFaceStore
import com.titanrover.ai.ai_engine.teachable.TeachableObjectStore
import com.titanrover.ai.ai_engine.voice.TeachableVoiceStore
import com.titanrover.ai.ai_engine.voice.VoiceCommandService
import com.titanrover.ai.ai_engine.yolo.Yolo26Detector
import com.titanrover.ai.blockly.BlocklyLibraryStore
import com.titanrover.ai.cloud_sync.CloudVisionClient
import com.titanrover.ai.cloud_sync.NetworkStateMonitor
import com.titanrover.ai.cloud_sync.SessionLogger
import com.titanrover.ai.cloud_sync.TelemetryStreamer
import com.titanrover.ai.core.mobile_sensors.MobileSensorService
import com.titanrover.ai.core.usb_bridge.UsbBridge
import com.titanrover.ai.core.usb_bridge.UsbSerialBridge

class TitanRoverApp : Application() {
    lateinit var usbBridge: UsbBridge
        private set
    lateinit var mobileSensors: MobileSensorService
        private set
    lateinit var projectRunner: ProjectRunner
        private set
    lateinit var teachableFaceStore: TeachableFaceStore
        private set
    lateinit var teachableObjectStore: TeachableObjectStore
        private set
    lateinit var teachableVoiceStore: TeachableVoiceStore
        private set
    lateinit var externalModelManager: ExternalModelManager
        private set
    lateinit var yolo26Detector: Yolo26Detector
        private set
    lateinit var voiceCommandService: VoiceCommandService
        private set
    lateinit var blocklyLibraryStore: BlocklyLibraryStore
        private set
    lateinit var networkMonitor: NetworkStateMonitor
        private set
    lateinit var telemetryStreamer: TelemetryStreamer
        private set
    lateinit var cloudVisionClient: CloudVisionClient
        private set
    lateinit var sessionLogger: SessionLogger
        private set

    override fun onCreate() {
        super.onCreate()
        usbBridge = UsbSerialBridge(this).apply { start() }
        mobileSensors = MobileSensorService(this).apply { start() }
        projectRunner = ProjectRunner(usbBridge, mobileSensors)
        teachableFaceStore = TeachableFaceStore(this)
        teachableObjectStore = TeachableObjectStore(this)
        teachableVoiceStore = TeachableVoiceStore(this)
        externalModelManager = ExternalModelManager(this).also {
            FaceEmbeddingExtractor.externalModelManager = it
        }
        yolo26Detector = Yolo26Detector(this)
        HandGestureDetector.init(this)
        voiceCommandService = VoiceCommandService(this)
        blocklyLibraryStore = BlocklyLibraryStore(this)
        networkMonitor = NetworkStateMonitor(this).apply { start() }
        telemetryStreamer = TelemetryStreamer(
            networkMonitor = networkMonitor,
            bridge = usbBridge,
            telemetryProvider = { usbBridge.telemetry.value },
            phoneSensorsProvider = { mobileSensors.sensorFrame.value },
            latestJpegProvider = { projectRunner.latestJpegFrame.value }
        )
        cloudVisionClient = CloudVisionClient(this, networkMonitor)
        sessionLogger = SessionLogger(
            context = this,
            telemetryProvider = { usbBridge.telemetry.value },
            phoneSensorsProvider = { mobileSensors.sensorFrame.value },
            latestJpegProvider = { projectRunner.latestJpegFrame.value }
        )
    }

    override fun onTerminate() {
        super.onTerminate()
        sessionLogger.stopRecording()
        yolo26Detector.close()
        HandGestureDetector.close()
        voiceCommandService.destroy()
        telemetryStreamer.stop()
        projectRunner.shutdown()
        networkMonitor.stop()
        mobileSensors.stop()
        usbBridge.stop()
    }
}

