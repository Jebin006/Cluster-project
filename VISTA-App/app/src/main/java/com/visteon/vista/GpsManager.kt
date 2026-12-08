package com.visteon.vista

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat

class GpsManager(private val context: Context) {

    private val locationManager =
        context.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    var onSpeedUpdate: ((Float) -> Unit)? = null
    var onDistanceUpdate: ((Float) -> Unit)? = null
    var onAvgSpeedUpdate: ((Float) -> Unit)? = null
    var onLocationUpdate: ((Location) -> Unit)? = null
    var onGpsStatus: ((String) -> Unit)? = null

    var lastLocation: Location? = null
        private set

    private var previousLocation: Location? = null
    private var totalDistance = 0f
    private var tripStartTimeMs: Long? = null

    private fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        val coarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        return fine || coarse
    }

    @SuppressLint("MissingPermission")
    fun startTracking(): Boolean {
        if (!hasLocationPermission()) {
            onGpsStatus?.invoke("LOCATION PERMISSION REQUIRED")
            return false
        }

        return try {
            val provider = when {
                locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) ->
                    LocationManager.GPS_PROVIDER

                locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) ->
                    LocationManager.NETWORK_PROVIDER

                else -> {
                    onGpsStatus?.invoke("GPS DISABLED")
                    return false
                }
            }

            locationManager.requestLocationUpdates(
                provider,
                1000L,
                1f,
                locationListener,
                Looper.getMainLooper()
            )

            val knownLocation = locationManager.getLastKnownLocation(provider)
                ?: if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                    locationManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                } else {
                    null
                }
            if (knownLocation != null && lastLocation == null) {
                lastLocation = knownLocation
                onLocationUpdate?.invoke(knownLocation)
            }

            onGpsStatus?.invoke("WAITING FOR GPS")
            true

        } catch (e: SecurityException) {
            onGpsStatus?.invoke("LOCATION PERMISSION DENIED")
            false
        } catch (e: IllegalArgumentException) {
            onGpsStatus?.invoke("GPS PROVIDER UNAVAILABLE")
            false
        }
    }

    private val locationListener = LocationListener { location ->
        if (location.hasAccuracy() && location.accuracy > 35f) {
            onGpsStatus?.invoke("GPS SIGNAL WEAK")
            return@LocationListener
        }

        val nowElapsedMs = SystemClock.elapsedRealtime()
        val startTimeMs = tripStartTimeMs ?: nowElapsedMs.also {
            tripStartTimeMs = it
        }

        val speedKmh = if (location.hasSpeed()) {
            location.speed * 3.6f
        } else {
            previousLocation?.let {
                val seconds = (location.time - it.time) / 1000f
                if (seconds > 0f) {
                    it.distanceTo(location) / seconds * 3.6f
                } else 0f
            } ?: 0f
        }

        onSpeedUpdate?.invoke(speedKmh.coerceAtLeast(0f))

        previousLocation?.let { previous ->
            val distance = previous.distanceTo(location)

            // Ignore implausibly large GPS jumps.
            if (distance in 1f..100f) {
                totalDistance += distance
                onDistanceUpdate?.invoke(totalDistance / 1000f)
            }
        }

        val elapsedMs = nowElapsedMs - startTimeMs
        val avgSpeedKmh = if (elapsedMs >= 1000L && totalDistance > 0f) {
            (totalDistance / 1000f) / (elapsedMs / 3_600_000f)
        } else {
            0f
        }
        onAvgSpeedUpdate?.invoke(avgSpeedKmh.coerceAtLeast(0f))

        previousLocation = location
        lastLocation = location
        onLocationUpdate?.invoke(location)
        onGpsStatus?.invoke("GPS CONNECTED")
    }

    fun stopTracking() {
        if (hasLocationPermission()) {
            try {
                locationManager.removeUpdates(locationListener)
            } catch (_: SecurityException) {
                onGpsStatus?.invoke("LOCATION PERMISSION DENIED")
            }
        }
    }

    fun resetTrip() {
        totalDistance = 0f
        previousLocation = null
        tripStartTimeMs = null
        onDistanceUpdate?.invoke(0f)
        onAvgSpeedUpdate?.invoke(0f)
    }
}
