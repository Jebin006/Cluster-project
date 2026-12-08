package com.visteon.vista

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.location.Location
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import com.visteon.vista.ui.theme.VistaTheme
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

private val Background = Color(0xFF080D16)
private val Panel = Color(0xFF111B2A)
private val Blue = Color(0xFF35B9FF)
private val Cyan = Color(0xFF42E8D5)
private val Muted = Color(0xFF8292A8)
private val White = Color(0xFFF3F7FF)

private data class TelemetrySnapshot(
    val speedKmh: Int,
    val tripTenths: Int,
    val tripDistanceKm: Float,
    val avgSpeedKmh: Int,
    val leftIndicator: Boolean,
    val rightIndicator: Boolean,
    val speedLimitKmh: Int
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            VistaTheme {
                VistaDashboard()
            }
        }
    }
}

@Composable
fun VistaDashboard() {
    var fuelLevel by remember { mutableFloatStateOf(76f) }
    var batteryLevel by remember { mutableFloatStateOf(82f) }
    var batteryStatus by remember { mutableStateOf("HEALTHY") }
    var gpsSpeed by remember { mutableFloatStateOf(0f) }
    var tripDistance by remember { mutableFloatStateOf(0f) }
    var avgSpeed by remember { mutableFloatStateOf(0f) }
    var simulatedSpeedKmh by remember { mutableFloatStateOf(0f) }
    var simulatedDistanceKm by remember { mutableFloatStateOf(0f) }
    var simulatedAvgSpeedKmh by remember { mutableFloatStateOf(0f) }
    var simSessionId by remember { mutableStateOf(0) }
    var gpsStatus by remember { mutableStateOf("GPS NOT CONNECTED") }
    var isBleConnected by remember { mutableStateOf(false) }
    var isBleServicesReady by remember { mutableStateOf(false) }
    var bleStatusMessage by remember { mutableStateOf("NOT CONNECTED") }
    var speedLimit by remember { mutableStateOf(20) }
    var selectedMode by remember { mutableStateOf("ECO") }
    val currentSelectedMode by rememberUpdatedState(selectedMode)
    var isNightMode by remember { mutableStateOf(true) }
    val dashboardBackground =
        if (isNightMode) Color(0xFF080D16) else Color(0xFFF2F5FA)

    val dashboardPanel =
        if (isNightMode) Color(0xFF111B2A) else Color(0xFFFFFFFF)

    val dashboardText =
        if (isNightMode) Color(0xFFF3F7FF) else Color(0xFF172337)

    val dashboardMuted =
        if (isNightMode) Color(0xFF8292A8) else Color(0xFF52647A)
    var leftIndicator by remember { mutableStateOf(false) }
    var rightIndicator by remember { mutableStateOf(false) }
    var blinkState by remember { mutableStateOf(true) }

    LaunchedEffect(leftIndicator, rightIndicator) {
        while (leftIndicator || rightIndicator) {
            blinkState = !blinkState
            kotlinx.coroutines.delay(500L)
        }
        blinkState = true
    }
    val estimatedRange = if (selectedMode == "ECO") 420 else 320
    val lowFuel = fuelLevel <= 20f
    val criticalFuel = fuelLevel <= 10f
    val lowBattery = batteryLevel <= 20f
    val vehicleAlert = lowFuel || lowBattery
    val context = androidx.compose.ui.platform.LocalContext.current
    val view = LocalView.current

    SideEffect {
        val window = (view.context as Activity).window

        window.statusBarColor = dashboardBackground.toArgb()

        WindowCompat.getInsetsController(window, view)
            .isAppearanceLightStatusBars = !isNightMode
    }

    val currentTime = remember {
        mutableStateOf(java.time.LocalDateTime.now())
    }

    LaunchedEffect(Unit) {
        while (true) {
            currentTime.value = java.time.LocalDateTime.now()
            kotlinx.coroutines.delay(1000L)
        }
    }

    val gpsManager = remember {
        GpsManager(context)
    }
    val bleManager = remember {
        BleManager(context)
    }
    val navigationManager = remember {
        NavigationManager()
    }
    val navState by navigationManager.navState.collectAsState()
    val latestNavState by rememberUpdatedState(navState)
    val isSimulatingNav = navState.isActive && navState.mode == NavMode.SIMULATE
    val displayedSpeed = if (isSimulatingNav) simulatedSpeedKmh else gpsSpeed
    val displayedTripDistance = if (isSimulatingNav) simulatedDistanceKm else tripDistance
    val isOverspeed = displayedSpeed > speedLimit
    val coroutineScope = rememberCoroutineScope()

    var searchQuery by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<PlaceSearchResult>>(emptyList()) }
    var selectedDestination by remember { mutableStateOf<PlaceSearchResult?>(null) }
    var fetchedRouteSteps by remember { mutableStateOf<List<NavStep>>(emptyList()) }
    var isSearchingPlaces by remember { mutableStateOf(false) }
    var isFetchingRoute by remember { mutableStateOf(false) }
    var navMessage by remember { mutableStateOf<String?>(null) }
    var currentLocation by remember { mutableStateOf<Location?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        val fineGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarseGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        if (fineGranted || coarseGranted) {
            gpsManager.startTracking()
        } else {
            gpsStatus = "LOCATION PERMISSION DENIED"
        }
    }

    val blePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        if (bleManager.hasRequiredBluetoothPermissions()) {
            bleManager.connectToClusterPi()
        } else {
            bleStatusMessage = "Bluetooth permission required"
        }
    }

    LaunchedEffect(Unit) {
        val permissionsToRequest = mutableListOf<String>()

        val fineGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarseGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        if (fineGranted || coarseGranted) {
            gpsManager.startTracking()
        } else {
            permissionsToRequest += Manifest.permission.ACCESS_FINE_LOCATION
            permissionsToRequest += Manifest.permission.ACCESS_COARSE_LOCATION
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.BLUETOOTH_SCAN
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                permissionsToRequest += Manifest.permission.BLUETOOTH_SCAN
            }
            if (ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.BLUETOOTH_CONNECT
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                permissionsToRequest += Manifest.permission.BLUETOOTH_CONNECT
            }
        }

        if (permissionsToRequest.isNotEmpty()) {
            permissionLauncher.launch(permissionsToRequest.distinct().toTypedArray())
        }
    }

    DisposableEffect(gpsManager) {
        gpsManager.onSpeedUpdate = {
            gpsSpeed = it
        }
        gpsManager.onDistanceUpdate = { tripDistance = it }
        gpsManager.onAvgSpeedUpdate = { avgSpeed = it }
        gpsManager.onLocationUpdate = { location ->
            currentLocation = location
            navigationManager.onLocationUpdated(location)
        }
        gpsManager.onGpsStatus = { gpsStatus = it }

        onDispose {
            gpsManager.stopTracking()
        }
    }

    DisposableEffect(navigationManager) {
        onDispose {
            navigationManager.close()
        }
    }

    DisposableEffect(bleManager) {
        bleManager.onConnectionChanged = { connected ->
            isBleConnected = connected
            if (!connected) {
                isBleServicesReady = false
            }
        }
        bleManager.onServicesReady = {
            isBleServicesReady = true
            bleManager.sendTheme(currentSelectedMode)
        }
        bleManager.onFuelReceived = { fuel ->
            fuelLevel = fuel
        }
        bleManager.onBatteryReceived = { level, status ->
            batteryLevel = level
            batteryStatus = status
        }
        bleManager.onMessage = { message ->
            bleStatusMessage = message
        }

        onDispose {
            bleManager.close()
        }
    }

    LaunchedEffect(isSimulatingNav, simSessionId) {
        simulatedSpeedKmh = 0f
        simulatedDistanceKm = 0f
        simulatedAvgSpeedKmh = 0f

        if (!isSimulatingNav) return@LaunchedEffect

        var lastTickMs = SystemClock.elapsedRealtime()
        var elapsedSecondsTotal = 0f

        while (true) {
            val currentNav = latestNavState
            val nowMs = SystemClock.elapsedRealtime()
            val deltaSeconds = ((nowMs - lastTickMs) / 1000f).coerceIn(0f, 3f)
            lastTickMs = nowMs

            if (currentNav.hasArrived) {
                simulatedSpeedKmh = 0f
            } else {
                val baseCruiseSpeed = when (currentNav.currentCode) {
                    "U" -> 32f
                    "A" -> 36f
                    "L", "R" -> 45f
                    "SL", "SR" -> 50f
                    else -> 54f + (currentNav.stepIndex % 3) * 5f
                }

                val targetSpeed = when {
                    currentNav.remainingDistanceMeters <= 45f ->
                        if (currentNav.currentCode == "A") 12f else 22f
                    currentNav.remainingDistanceMeters <= 120f -> 34f
                    else -> baseCruiseSpeed
                }

                val speedDelta = targetSpeed - simulatedSpeedKmh
                simulatedSpeedKmh = when {
                    speedDelta > 0f -> (simulatedSpeedKmh + minOf(speedDelta, 12f)).coerceAtMost(65f)
                    speedDelta < 0f -> (simulatedSpeedKmh + maxOf(speedDelta, -14f)).coerceAtLeast(0f)
                    else -> simulatedSpeedKmh
                }

                if (deltaSeconds > 0f) {
                    simulatedDistanceKm += (simulatedSpeedKmh / 3600f) * deltaSeconds
                    elapsedSecondsTotal += deltaSeconds
                    simulatedAvgSpeedKmh = if (elapsedSecondsTotal >= 1f) {
                        simulatedDistanceKm / (elapsedSecondsTotal / 3600f)
                    } else {
                        simulatedSpeedKmh
                    }
                }
            }

            kotlinx.coroutines.delay(1000L)
        }
    }

    LaunchedEffect(isBleConnected, isBleServicesReady) {
        if (!isBleConnected || !isBleServicesReady) return@LaunchedEffect

        var lastSentAtMs = 0L
        snapshotFlow {
            val isSim = navState.isActive && navState.mode == NavMode.SIMULATE
            val speedKmh = (if (isSim) simulatedSpeedKmh else gpsSpeed).toInt().coerceAtLeast(0)
            val clampedTrip = (if (isSim) simulatedDistanceKm else tripDistance).coerceAtLeast(0f)
            val avgSpeedKmh = (if (isSim) simulatedAvgSpeedKmh else avgSpeed).roundToInt().coerceAtLeast(0)
            TelemetrySnapshot(
                speedKmh = speedKmh,
                tripTenths = (clampedTrip * 10f).roundToInt(),
                tripDistanceKm = clampedTrip,
                avgSpeedKmh = avgSpeedKmh,
                leftIndicator = leftIndicator,
                rightIndicator = rightIndicator,
                speedLimitKmh = speedLimit
            )
        }
            .distinctUntilChanged { old, new ->
                old.speedKmh == new.speedKmh &&
                    old.tripTenths == new.tripTenths &&
                    old.avgSpeedKmh == new.avgSpeedKmh &&
                    old.leftIndicator == new.leftIndicator &&
                    old.rightIndicator == new.rightIndicator &&
                    old.speedLimitKmh == new.speedLimitKmh
            }
            .conflate()
            .collect { telemetry ->
                val now = SystemClock.elapsedRealtime()
                val elapsed = now - lastSentAtMs
                if (elapsed < 300L) {
                    kotlinx.coroutines.delay(300L - elapsed)
                }
                bleManager.sendTelemetry(
                    speedKmh = telemetry.speedKmh,
                    tripDistanceKm = telemetry.tripDistanceKm,
                    avgSpeedKmh = telemetry.avgSpeedKmh,
                    leftIndicator = telemetry.leftIndicator,
                    rightIndicator = telemetry.rightIndicator,
                    speedLimitKmh = telemetry.speedLimitKmh
                )
                lastSentAtMs = SystemClock.elapsedRealtime()
            }
    }

    LaunchedEffect(isBleConnected, isBleServicesReady, navState.isActive) {
        if (!isBleConnected || !isBleServicesReady || !navState.isActive) return@LaunchedEffect

        var lastNavSentAtMs = 0L
        snapshotFlow {
            Triple(
                navState.currentCode,
                navState.formattedDistance,
                navState.instruction
            )
        }
            .distinctUntilChanged()
            .conflate()
            .collect { (code, distanceText, instruction) ->
                if (code.isBlank()) return@collect
                val now = SystemClock.elapsedRealtime()
                val elapsed = now - lastNavSentAtMs
                if (elapsed < 1000L) {
                    kotlinx.coroutines.delay(1000L - elapsed)
                }
                bleManager.sendNavigation(code, distanceText, instruction)
                lastNavSentAtMs = SystemClock.elapsedRealtime()
            }
    }

    LaunchedEffect(isOverspeed) {
        if (isOverspeed) {
            val tone = ToneGenerator(AudioManager.STREAM_ALARM, 80)

            try {
                tone.startTone(ToneGenerator.TONE_PROP_BEEP, 700)

                val vibrator = context.getSystemService(
                    android.content.Context.VIBRATOR_SERVICE
                ) as? Vibrator

                vibrator?.vibrate(
                    VibrationEffect.createOneShot(
                        500,
                        VibrationEffect.DEFAULT_AMPLITUDE
                    )
                )

                kotlinx.coroutines.delay(700)
            } finally {
                tone.release()
            }
        }
    }
    LaunchedEffect(vehicleAlert) {
        if (vehicleAlert) {
            val tone = ToneGenerator(AudioManager.STREAM_ALARM, 80)

            try {
                tone.startTone(ToneGenerator.TONE_PROP_BEEP, 700)

                val vibrator = context.getSystemService(
                    android.content.Context.VIBRATOR_SERVICE
                ) as? Vibrator

                vibrator?.vibrate(
                    VibrationEffect.createOneShot(
                        500,
                        VibrationEffect.DEFAULT_AMPLITUDE
                    )
                )

                kotlinx.coroutines.delay(700)
            } finally {
                tone.release()
            }
        }
    }
    LaunchedEffect(isBleConnected) {
        if (!isBleConnected) {
            while (true) {
                kotlinx.coroutines.delay(2000L)

                fuelLevel = if (fuelLevel > 0f) {
                    (fuelLevel - 0.1f).coerceAtLeast(0f)
                } else {
                    76f
                }

                batteryLevel = if (batteryLevel > 15f) {
                    (batteryLevel - 0.5f).coerceAtLeast(15f)
                } else {
                    82f
                }

                batteryStatus = when {
                    batteryLevel <= 20f -> "LOW BATTERY"
                    batteryLevel >= 90f -> "CHARGING"
                    else -> "HEALTHY"
                }
            }
        }
    }
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = dashboardBackground
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp)
        ) {

            Header(
                isBleConnected = isBleConnected,
                onBleClick = {
                    if (isBleConnected) {
                        bleManager.disconnect()
                    } else if (bleManager.hasRequiredBluetoothPermissions()) {
                        bleManager.connectToClusterPi()
                    } else {
                        blePermissionLauncher.launch(
                            bleManager.requiredBluetoothPermissions()
                        )
                    }
                },
                textColor = dashboardText,
                mutedColor = dashboardMuted
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    "◀",
                    color = if (leftIndicator && blinkState) Color.Green else Muted,
                    fontSize = 28.sp,
                    modifier = Modifier.clickable {
                        leftIndicator = !leftIndicator
                        rightIndicator = false
                    }
                )

                Text(
                    "▶",
                    color = if (rightIndicator && blinkState) Color.Green else Muted,
                    fontSize = 28.sp,
                    modifier = Modifier.clickable {
                        rightIndicator = !rightIndicator
                        leftIndicator = false
                    }
                )
            }

            Spacer(Modifier.height(12.dp))

            Text(
                currentTime.value.format(
                    java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss  |  dd MMM yyyy")
                ),
                color = Cyan,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center
            )

            Spacer(Modifier.height(16.dp))

            SpeedDisplay(
                speed = displayedSpeed.toInt(),
                gpsStatus = gpsStatus,
                isOverspeed = isOverspeed,
                textColor = dashboardText,
                mutedColor = dashboardMuted
            )

            if (isOverspeed) {
                Text(
                    "⚠ OVERSPEED WARNING!",
                    color = Color.Red,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Color(0xFF3B1015),
                            RoundedCornerShape(12.dp)
                        )
                        .padding(16.dp),
                    textAlign = TextAlign.Center
                )
            }

            Spacer(Modifier.height(16.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(dashboardPanel, RoundedCornerShape(16.dp))
                    .padding(16.dp)
            ) {
                Text(
                    "SPEED LIMIT: $speedLimit km/h",
                    color = dashboardText,
                    fontWeight = FontWeight.Bold
                )

                Slider(
                    value = speedLimit.toFloat(),
                    onValueChange = {
                        speedLimit = (it / 5).roundToInt() * 5
                    },
                    valueRange = 10f..120f,
                    steps = 21
                )

                Text(
                    "Adjustable speed threshold",
                    color = dashboardMuted,
                    fontSize = 11.sp
                )
            }

            if (lowFuel) {
                Text(
                    if (criticalFuel) "⚠ CRITICAL FUEL LEVEL!"
                    else "⚠ LOW FUEL WARNING!",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            if (criticalFuel) Color(0xFF8B1010)
                            else Color(0xFF704000),
                            RoundedCornerShape(12.dp)
                        )
                        .padding(14.dp),
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(10.dp))
            }

            if (lowBattery) {
                Text(
                    "⚠ LOW BATTERY!",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF8B1010), RoundedCornerShape(12.dp))
                        .padding(14.dp),
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(10.dp))
            }

            Spacer(Modifier.height(22.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                MetricCard(
                    title = "FUEL LEVEL",
                    value = "${fuelLevel.toInt()}%",
                    subtitle = if (isBleConnected) "LIVE SENSOR" else "SIMULATED",
                    progress = fuelLevel / 100f,
                    color = if (lowFuel) Color.Red else Cyan,
                    modifier = Modifier.weight(1f),
                    panelColor = dashboardPanel,
                    textColor = dashboardText,
                    mutedColor = dashboardMuted
                )

                MetricCard(
                    title = "BATTERY",
                    value = "${batteryLevel.toInt()}%",
                    subtitle = if (isBleConnected) {
                        "$batteryStatus • LIVE SENSOR"
                    } else {
                        "$batteryStatus • SIMULATED"
                    },
                    progress = (batteryLevel / 100f).coerceIn(0f, 1f),
                    color = if (lowBattery) Color.Red else Blue,
                    modifier = Modifier.weight(1f),
                    panelColor = dashboardPanel,
                    textColor = dashboardText,
                    mutedColor = dashboardMuted
                )
            }

            Spacer(Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                InfoCard(
                    "TRIP DISTANCE",
                    String.format(Locale.US, "%.2f", displayedTripDistance),
                    "km",
                    Modifier.weight(1f),
                    panelColor = dashboardPanel,
                    textColor = dashboardText,
                    mutedColor = dashboardMuted
                )
                InfoCard(
                    "EST. RANGE",
                    estimatedRange.toString(),
                    "km",
                    Modifier.weight(1f),
                    panelColor = dashboardPanel,
                    textColor = dashboardText,
                    mutedColor = dashboardMuted
                )
            }

            Spacer(Modifier.height(20.dp))

            NavigationCard(
                navState = navState,
                searchQuery = searchQuery,
                onSearchQueryChange = { searchQuery = it },
                searchResults = searchResults,
                selectedDestination = selectedDestination,
                isSearching = isSearchingPlaces,
                isFetchingRoute = isFetchingRoute,
                statusMessage = navMessage,
                onSearchClick = {
                    val query = searchQuery.trim()
                    if (query.isEmpty()) {
                        navMessage = "Enter a destination to search"
                    } else {
                        coroutineScope.launch {
                            isSearchingPlaces = true
                            navMessage = null
                            navigationManager.searchPlaces(query)
                                .onSuccess { results ->
                                    searchResults = results
                                    navMessage = if (results.isEmpty()) {
                                        "No matching places found"
                                    } else {
                                        null
                                    }
                                }
                                .onFailure { error ->
                                    searchResults = emptyList()
                                    navMessage = error.message ?: "Place search failed"
                                }
                            isSearchingPlaces = false
                        }
                    }
                },
                onSelectResult = { place ->
                    selectedDestination = place
                    searchResults = emptyList()
                    searchQuery = place.displayName.substringBefore(",").trim()
                        .ifBlank { place.displayName }
                    fetchedRouteSteps = emptyList()
                    navMessage = "Destination ready"
                },
                onStartNavClick = {
                    val dest = selectedDestination
                    val origin = currentLocation ?: gpsManager.lastLocation
                    when {
                        dest == null -> {
                            navMessage = "Search and select a destination first"
                        }
                        origin == null -> {
                            navMessage = "Waiting for GPS fix (or tap SIMULATE NAV)"
                        }
                        else -> {
                            coroutineScope.launch {
                                isFetchingRoute = true
                                navMessage = "Fetching route..."
                                val stepsResult = if (fetchedRouteSteps.isNotEmpty()) {
                                    Result.success(fetchedRouteSteps)
                                } else {
                                    navigationManager.fetchRoute(
                                        startLat = origin.latitude,
                                        startLon = origin.longitude,
                                        destLat = dest.lat,
                                        destLon = dest.lon
                                    )
                                }
                                isFetchingRoute = false
                                stepsResult
                                    .onSuccess { steps ->
                                        fetchedRouteSteps = steps
                                        navMessage = null
                                        navigationManager.startGpsNavigation(
                                            steps = steps,
                                            destinationName = dest.displayName,
                                            currentLocation = origin
                                        )
                                    }
                                    .onFailure { error ->
                                        navMessage = error.message ?: "Route fetch failed"
                                    }
                            }
                        }
                    }
                },
                onSimulateNavClick = {
                    val dest = selectedDestination
                    val origin = currentLocation ?: gpsManager.lastLocation
                    if (dest != null && fetchedRouteSteps.isEmpty() && origin != null) {
                        coroutineScope.launch {
                            isFetchingRoute = true
                            navMessage = "Loading route for simulation..."
                            val steps = navigationManager.fetchRoute(
                                startLat = origin.latitude,
                                startLon = origin.longitude,
                                destLat = dest.lat,
                                destLon = dest.lon
                            ).getOrNull()
                            isFetchingRoute = false
                            if (!steps.isNullOrEmpty()) {
                                fetchedRouteSteps = steps
                                navMessage = null
                                simSessionId++
                                navigationManager.startSimulatedNavigation(steps, dest.displayName)
                            } else {
                                navMessage = "Using offline 5-step demo route"
                                simSessionId++
                                navigationManager.startSimulatedNavigation(null, dest.displayName)
                            }
                        }
                    } else {
                        val stepsToPlay = fetchedRouteSteps.takeIf { it.isNotEmpty() }
                        navMessage = if (stepsToPlay == null) {
                            "Playing 5-step demo route"
                        } else {
                            null
                        }
                        simSessionId++
                        navigationManager.startSimulatedNavigation(
                            steps = stepsToPlay,
                            destinationName = dest?.displayName ?: "Demo Route"
                        )
                    }
                },
                onStopNavClick = {
                    navigationManager.stopNavigation()
                    simulatedSpeedKmh = 0f
                    simulatedDistanceKm = 0f
                    simulatedAvgSpeedKmh = 0f
                    navMessage = null
                    if (isBleConnected) {
                        bleManager.clearNavigation()
                    }
                },
                panelColor = dashboardPanel,
                textColor = dashboardText,
                mutedColor = dashboardMuted
            )

            Spacer(Modifier.height(20.dp))

            Text(
                "VEHICLE STATUS",
                color = Muted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 2.sp
            )

            Spacer(Modifier.height(10.dp))

            StatusPanel(
                isBleConnected = isBleConnected,
                bleStatusMessage = bleStatusMessage,
                gpsStatus = gpsStatus,
                panelColor = dashboardPanel,
                textColor = dashboardText,
                mutedColor = dashboardMuted
            )

            Spacer(Modifier.height(18.dp))

            ModeSelector(
                selectedMode = selectedMode,
                onModeSelected = { mode ->
                    selectedMode = mode
                    if (isBleConnected) {
                        bleManager.sendTheme(mode)
                    }
                },
                panelColor = dashboardPanel,
                textColor = dashboardText,
                mutedColor = dashboardMuted
            )
            Spacer(Modifier.height(14.dp))

            Button(
                onClick = { isNightMode = !isNightMode },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (isNightMode) "SWITCH TO DAY MODE" else "SWITCH TO NIGHT MODE")
            }

            Spacer(Modifier.height(20.dp))

            Text(
                "VISTA  •  INTELLIGENT DIGITAL COCKPIT",
                color = Muted,
                fontSize = 10.sp,
                letterSpacing = 1.5.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
fun Header(
    isBleConnected: Boolean,
    onBleClick: () -> Unit,
    textColor: Color = White,
    mutedColor: Color = Muted
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column {
            Text(
                "VISTA",
                color = textColor,
                fontSize = 27.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 4.sp
            )
            Text(
                "DIGITAL INSTRUMENT CLUSTER",
                color = mutedColor,
                fontSize = 9.sp,
                letterSpacing = 2.sp
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(CircleShape)
                .background(
                    if (isBleConnected) Color(0xFF102A2B) else Color(0xFF1A2536)
                )
                .border(
                    1.dp,
                    if (isBleConnected) Cyan else Blue.copy(alpha = 0.5f),
                    CircleShape
                )
                .clickable { onBleClick() }
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Box(
                Modifier
                    .size(7.dp)
                    .background(if (isBleConnected) Cyan else Blue, CircleShape)
            )
            Spacer(Modifier.width(7.dp))
            Text(
                if (isBleConnected) "CONNECTED" else "CONNECT PI",
                color = if (isBleConnected) Cyan else Blue,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
fun SpeedDisplay(
    speed: Int,
    gpsStatus: String,
    isOverspeed: Boolean,
    textColor: Color = White,
    mutedColor: Color = Muted
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            "CURRENT SPEED",
            color = mutedColor,
            fontSize = 12.sp,
            letterSpacing = 3.sp
        )

        Spacer(Modifier.height(12.dp))

        Box(
            modifier = Modifier.size(230.dp),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val stroke = 13.dp.toPx()

                drawArc(
                    color = Color(0xFF243247),
                    startAngle = 135f,
                    sweepAngle = 270f,
                    useCenter = false,
                    style = Stroke(stroke, cap = StrokeCap.Round)
                )

                drawArc(
                    color = if (isOverspeed) Color.Red else Cyan,
                    startAngle = 135f,
                    sweepAngle = 270f * (speed / 240f).coerceIn(0f, 1f),
                    useCenter = false,
                    style = Stroke(stroke, cap = StrokeCap.Round)
                )
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    speed.toString(),
                    color = if (isOverspeed) Color.Red else textColor,
                    fontSize = 68.sp,
                    fontWeight = FontWeight.Light
                )
                Text(
                    "km/h",
                    color = Blue,
                    fontSize = 16.sp,
                    letterSpacing = 2.sp
                )
            }
        }

        Text(
            gpsStatus,
            color = Muted,
            fontSize = 10.sp,
            letterSpacing = 2.sp
        )
    }
}

@Composable
fun MetricCard(
    title: String,
    value: String,
    subtitle: String,
    progress: Float,
    color: Color,
    modifier: Modifier = Modifier,
    panelColor: Color = Panel,
    textColor: Color = White,
    mutedColor: Color = Muted
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(panelColor)
            .padding(16.dp)
    ) {
        Text(
            title,
            color = mutedColor,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.5.sp
        )

        Spacer(Modifier.height(12.dp))

        Text(
            value,
            color = textColor,
            fontSize = 27.sp,
            fontWeight = FontWeight.Bold
        )

        Spacer(Modifier.height(12.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(CircleShape)
                .background(Color(0xFF263449))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(progress.coerceIn(0f, 1f))
                    .fillMaxHeight()
                    .background(color, CircleShape)
            )
        }

        Spacer(Modifier.height(10.dp))

        Text(
            subtitle,
            color = Muted,
            fontSize = 8.sp,
            letterSpacing = 1.sp
        )
    }
}

@Composable
fun InfoCard(
    title: String,
    value: String,
    unit: String,
    modifier: Modifier = Modifier,
    panelColor: Color = Panel,
    textColor: Color = White,
    mutedColor: Color = Muted
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(panelColor)
            .padding(16.dp)
    ) {
        Text(
            title,
            color = mutedColor,
            fontSize = 10.sp,
            letterSpacing = 1.sp
        )

        Spacer(Modifier.height(10.dp))

        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                value,
                color = textColor,
                fontSize = 27.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.width(5.dp))
            Text(
                unit,
                color = Blue,
                fontSize = 12.sp
            )
        }
    }
}

@Composable
fun StatusPanel(
    isBleConnected: Boolean,
    bleStatusMessage: String,
    gpsStatus: String,
    panelColor: Color = Panel,
    textColor: Color = White,
    mutedColor: Color = Muted
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(panelColor)
            .padding(16.dp)
    ) {
        StatusRow(
            label = "Bluetooth",
            value = if (isBleConnected) "CONNECTED" else "NOT CONNECTED",
            color = if (isBleConnected) Cyan else mutedColor,
            textColor = textColor
        )
        if (bleStatusMessage.isNotBlank() && bleStatusMessage != "NOT CONNECTED") {
            Text(
                bleStatusMessage,
                color = mutedColor,
                fontSize = 10.sp,
                modifier = Modifier.padding(bottom = 6.dp)
            )
        }
        DividerLine()
        StatusRow(
            label = "Fuel sensor",
            value = if (isBleConnected) "LIVE SENSOR" else "SIMULATED",
            color = if (isBleConnected) Cyan else mutedColor,
            textColor = textColor
        )
        DividerLine()
        StatusRow(
            label = "Battery sensor",
            value = if (isBleConnected) "LIVE SENSOR" else "SIMULATED",
            color = if (isBleConnected) Cyan else mutedColor,
            textColor = textColor
        )
        DividerLine()
        StatusRow(label = "GPS", value = gpsStatus, color = Cyan, textColor)
    }
}

@Composable
fun StatusRow(
    label: String,
    value: String,
    color: Color,
    textColor: Color = White
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, color = textColor, fontSize = 13.sp)
        Text(
            value,
            color = color,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
fun DividerLine() {
    Box(
        Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(Color(0xFF263449))
    )
}

@Composable
fun ModeSelector(
    selectedMode: String,
    onModeSelected: (String) -> Unit,
    panelColor: Color = Panel,
    textColor: Color = White,
    mutedColor: Color = Muted
) {
    Column {
        Text(
            "DRIVE MODE",
            color = Muted,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 2.sp
        )

        Spacer(Modifier.height(10.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ModeChip(
                label = "ECO",
                selected = selectedMode == "ECO",
                modifier = Modifier.weight(1f),
                onClick = { onModeSelected("ECO") },
                panelColor = panelColor,
                textColor = textColor,
                mutedColor = mutedColor
            )

            ModeChip(
                label = "SPORT",
                selected = selectedMode == "SPORT",
                modifier = Modifier.weight(1f),
                onClick = { onModeSelected("SPORT") },
                panelColor = panelColor,
                textColor = textColor,
                mutedColor = mutedColor
            )
        }
    }
}

@Composable
fun ModeChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    panelColor: Color = Panel,
    textColor: Color = White,
    mutedColor: Color = Muted
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (selected) Color(0xFF103A3A) else panelColor
            )
            .border(
                1.dp,
                if (selected) Cyan else Color(0xFF263449),
                RoundedCornerShape(12.dp)
            )
            .clickable { onClick() }
            .padding(14.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            color = if (selected) Cyan else mutedColor,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 2.sp
        )
    }
}

@Composable
fun NavigationCard(
    navState: NavUiState,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    searchResults: List<PlaceSearchResult>,
    selectedDestination: PlaceSearchResult?,
    isSearching: Boolean,
    isFetchingRoute: Boolean,
    statusMessage: String?,
    onSearchClick: () -> Unit,
    onSelectResult: (PlaceSearchResult) -> Unit,
    onStartNavClick: () -> Unit,
    onSimulateNavClick: () -> Unit,
    onStopNavClick: () -> Unit,
    panelColor: Color = Panel,
    textColor: Color = White,
    mutedColor: Color = Muted
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(panelColor)
            .border(1.dp, Color(0xFF263449), RoundedCornerShape(18.dp))
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "NAVIGATION",
                color = mutedColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 2.sp
            )

            val badgeText = when {
                navState.isActive && navState.mode == NavMode.GPS -> "GPS LIVE"
                navState.isActive && navState.mode == NavMode.SIMULATE -> "SIMULATING"
                else -> "READY"
            }
            val badgeColor = if (navState.isActive) Cyan else mutedColor

            Text(
                badgeText,
                color = badgeColor,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp
            )
        }

        if (navState.isActive) {
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF0D2533))
                    .border(1.dp, Cyan.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Cyan.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        navArrowSymbol(navState.currentCode),
                        color = Cyan,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(Modifier.width(14.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        navState.formattedDistance.ifBlank { "0 m" },
                        color = White,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        navState.instruction.ifBlank { "Continue" },
                        color = Cyan,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (navState.totalSteps > 0) {
                        Text(
                            "Step ${navState.stepIndex + 1}/${navState.totalSteps}  •  ${navState.currentCode}",
                            color = Muted,
                            fontSize = 10.sp
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = {
                    Text("Search destination...", color = mutedColor, fontSize = 13.sp)
                },
                singleLine = true,
                modifier = Modifier.weight(1f),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = textColor,
                    unfocusedTextColor = textColor,
                    focusedBorderColor = Cyan,
                    unfocusedBorderColor = Color(0xFF263449)
                )
            )

            Button(
                onClick = onSearchClick,
                enabled = !isSearching && !isFetchingRoute,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp)
            ) {
                Text(
                    if (isSearching) "..." else "SEARCH",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        if (searchResults.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, Color(0xFF263449), RoundedCornerShape(12.dp))
            ) {
                searchResults.forEachIndexed { index, place ->
                    Text(
                        text = place.displayName,
                        color = textColor,
                        fontSize = 12.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectResult(place) }
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    )
                    if (index < searchResults.lastIndex) {
                        DividerLine()
                    }
                }
            }
        }

        if (selectedDestination != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                "Destination: ${selectedDestination.displayName}",
                color = Blue,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (!statusMessage.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                statusMessage,
                color = mutedColor,
                fontSize = 11.sp
            )
        }

        Spacer(Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onStartNavClick,
                enabled = !isFetchingRoute,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
            ) {
                Text("START NAV", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }

            OutlinedButton(
                onClick = onSimulateNavClick,
                enabled = !isFetchingRoute,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
            ) {
                Text("SIMULATE NAV", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }

            if (navState.isActive) {
                Button(
                    onClick = onStopNavClick,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF8B1010)),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Text("STOP", color = White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

private fun navArrowSymbol(code: String): String {
    return when (code) {
        "A" -> "★"
        "U" -> "↩"
        "SL" -> "↖"
        "SR" -> "↗"
        "L" -> "←"
        "R" -> "→"
        else -> "↑"
    }
}
