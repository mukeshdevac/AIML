package com.titanrover.ai

import android.Manifest
import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.lifecycle.viewmodel.compose.viewModel
import com.titanrover.ai.features.dashboard.DashboardScreen
import com.titanrover.ai.features.dashboard.DashboardViewModel
import com.titanrover.ai.features.dashboard.TitanDarkColorScheme

class MainActivity : ComponentActivity() {

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        (application as TitanRoverApp).mobileSensors.refreshPermissions()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val perms = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        permissionLauncher.launch(perms.toTypedArray())

        val app = application as TitanRoverApp
        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            app.usbBridge.connectUsb()
        }

        setContent {
            val vm: DashboardViewModel = viewModel(
                factory = DashboardViewModel.factory(app)
            )
            MaterialTheme(colorScheme = TitanDarkColorScheme) {
                DashboardScreen(viewModel = vm)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            (application as TitanRoverApp).usbBridge.connectUsb()
        }
    }
}

