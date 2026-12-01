package com.titanrover.ai.core.mobile_sensors

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Looper
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.titanrover.ai.core.models.GpsReading
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class GpsLocationProvider(private val context: Context) {
    private val fusedClient = LocationServices.getFusedLocationProviderClient(context)
    private val _reading = MutableStateFlow(GpsReading())
    val reading: StateFlow<GpsReading> = _reading.asStateFlow()

    private var started = false

    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val loc = result.lastLocation ?: return
            _reading.value = GpsReading(
                latitude = loc.latitude,
                longitude = loc.longitude,
                altitudeM = loc.altitude,
                speedMps = loc.speed,
                accuracyM = loc.accuracy,
                hasFix = true
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (started) return
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (fine != PackageManager.PERMISSION_GRANTED && coarse != PackageManager.PERMISSION_GRANTED) {
            return
        }
        val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000L)
            .setMinUpdateIntervalMillis(500L)
            .build()
        fusedClient.requestLocationUpdates(req, callback, Looper.getMainLooper())
        started = true
    }

    fun stop() {
        if (!started) return
        fusedClient.removeLocationUpdates(callback)
        started = false
    }
}

