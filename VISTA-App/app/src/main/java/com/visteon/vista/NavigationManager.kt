package com.visteon.vista

import android.location.Location
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class PlaceSearchResult(
    val displayName: String,
    val lat: Double,
    val lon: Double
)

data class NavStep(
    val code: String,
    val distanceMeters: Float,
    val instruction: String,
    val targetLat: Double,
    val targetLon: Double
)

enum class NavMode {
    IDLE,
    GPS,
    SIMULATE
}

data class NavUiState(
    val isActive: Boolean = false,
    val mode: NavMode = NavMode.IDLE,
    val destinationName: String = "",
    val currentCode: String = "",
    val remainingDistanceMeters: Float = 0f,
    val formattedDistance: String = "",
    val instruction: String = "",
    val stepIndex: Int = 0,
    val totalSteps: Int = 0,
    val hasArrived: Boolean = false
)

class NavigationManager {

    companion object {
        private const val USER_AGENT = "VISTA-Cluster-App/1.0"
        private const val ARRIVAL_THRESHOLD_METERS = 25f
        private const val HTTP_TIMEOUT_MS = 8000

        fun formatDistance(meters: Float): String {
            val clamped = meters.coerceAtLeast(0f)
            val roundedMeters = clamped.roundToInt()
            return if (roundedMeters < 1000) {
                "$roundedMeters m"
            } else {
                String.format(Locale.US, "%.1f km", clamped / 1000f)
            }
        }

        fun mapManeuverCode(type: String?, modifier: String?): String {
            val normType = type?.trim()?.lowercase(Locale.US).orEmpty()
            val normModifier = modifier?.trim()?.lowercase(Locale.US).orEmpty()

            return when {
                normType == "arrive" -> "A"
                normType == "uturn" || normModifier == "uturn" -> "U"
                normModifier == "slight left" -> "SL"
                normModifier == "slight right" -> "SR"
                normModifier == "left" || normModifier == "sharp left" -> "L"
                normModifier == "right" || normModifier == "sharp right" -> "R"
                else -> "S"
            }
        }

        fun buildShortInstruction(
            code: String,
            roadName: String?,
            maneuverType: String?
        ): String {
            if (code == "A") return "Arrived"

            val cleanRoad = roadName?.trim().orEmpty()
            if (cleanRoad.isNotEmpty()) {
                return cleanRoad.take(16)
            }

            val fallback = when (code) {
                "U" -> "Make U-Turn"
                "SL" -> "Slight Left"
                "SR" -> "Slight Right"
                "L" -> "Turn Left"
                "R" -> "Turn Right"
                else -> if (maneuverType.equals("depart", ignoreCase = true)) {
                    "Head Straight"
                } else {
                    "Continue"
                }
            }
            return fallback.take(16)
        }

        fun defaultDemoRoute(): List<NavStep> = listOf(
            NavStep(
                code = "S",
                distanceMeters = 400f,
                instruction = "Avinashi Rd",
                targetLat = 11.0168,
                targetLon = 76.9558
            ),
            NavStep(
                code = "SR",
                distanceMeters = 250f,
                instruction = "Peelamedu Rd",
                targetLat = 11.0245,
                targetLon = 77.0012
            ),
            NavStep(
                code = "R",
                distanceMeters = 180f,
                instruction = "Trichy Rd",
                targetLat = 11.0018,
                targetLon = 76.9628
            ),
            NavStep(
                code = "L",
                distanceMeters = 120f,
                instruction = "Race Course Rd",
                targetLat = 11.0005,
                targetLon = 76.9702
            ),
            NavStep(
                code = "A",
                distanceMeters = 80f,
                instruction = "Arrived",
                targetLat = 11.0010,
                targetLon = 76.9715
            )
        )
    }

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var simulationJob: Job? = null

    private var activeSteps: List<NavStep> = emptyList()
    private var currentStepIndex = 0

    private val _navState = MutableStateFlow(NavUiState())
    val navState: StateFlow<NavUiState> = _navState.asStateFlow()

    suspend fun searchPlaces(query: String): Result<List<PlaceSearchResult>> =
        withContext(Dispatchers.IO) {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) {
                return@withContext Result.success(emptyList())
            }

            var connection: HttpURLConnection? = null
            try {
                val encoded = URLEncoder.encode(trimmed, "UTF-8")
                val url = URL(
                    "https://nominatim.openstreetmap.org/search?q=$encoded&format=json&limit=5"
                )
                connection = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = HTTP_TIMEOUT_MS
                    readTimeout = HTTP_TIMEOUT_MS
                    setRequestProperty("User-Agent", USER_AGENT)
                    setRequestProperty("Accept", "application/json")
                }

                val responseCode = connection.responseCode
                if (responseCode !in 200..299) {
                    return@withContext Result.failure(
                        IllegalStateException("Search failed (HTTP $responseCode)")
                    )
                }

                val body = connection.inputStream.bufferedReader().use { it.readText() }
                val jsonArray = JSONArray(body)
                val results = buildList {
                    for (i in 0 until jsonArray.length()) {
                        val item = jsonArray.getJSONObject(i)
                        val displayName = item.optString("display_name", "").trim()
                        val lat = item.optString("lat", "").toDoubleOrNull()
                        val lon = item.optString("lon", "").toDoubleOrNull()
                        if (displayName.isNotEmpty() && lat != null && lon != null) {
                            add(PlaceSearchResult(displayName, lat, lon))
                        }
                    }
                }
                Result.success(results)
            } catch (e: Exception) {
                Result.failure(e)
            } finally {
                connection?.disconnect()
            }
        }

    suspend fun fetchRoute(
        startLat: Double,
        startLon: Double,
        destLat: Double,
        destLon: Double
    ): Result<List<NavStep>> = withContext(Dispatchers.IO) {
        var connection: HttpURLConnection? = null
        try {
            val url = URL(
                String.format(
                    Locale.US,
                    "https://router.project-osrm.org/route/v1/driving/%.6f,%.6f;%.6f,%.6f?steps=true&overview=false",
                    startLon,
                    startLat,
                    destLon,
                    destLat
                )
            )
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = HTTP_TIMEOUT_MS
                readTimeout = HTTP_TIMEOUT_MS
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/json")
            }

            val responseCode = connection.responseCode
            if (responseCode !in 200..299) {
                return@withContext Result.failure(
                    IllegalStateException("Route request failed (HTTP $responseCode)")
                )
            }

            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val root = JSONObject(body)
            val routes = root.optJSONArray("routes")
            if (routes == null || routes.length() == 0) {
                return@withContext Result.failure(IllegalStateException("No route found"))
            }

            val legs = routes.getJSONObject(0).optJSONArray("legs")
            if (legs == null || legs.length() == 0) {
                return@withContext Result.failure(IllegalStateException("Route legs unavailable"))
            }

            val stepsArray = legs.getJSONObject(0).optJSONArray("steps")
            if (stepsArray == null || stepsArray.length() == 0) {
                return@withContext Result.failure(IllegalStateException("Route steps unavailable"))
            }

            val parsedSteps = parseOsrmSteps(stepsArray)
            if (parsedSteps.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Empty route steps"))
            }
            Result.success(parsedSteps)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            connection?.disconnect()
        }
    }

    private fun parseOsrmSteps(stepsArray: JSONArray): List<NavStep> {
        val rawCount = stepsArray.length()
        if (rawCount == 0) return emptyList()

        val startIndex = if (rawCount > 1) {
            val firstType = stepsArray.getJSONObject(0)
                .optJSONObject("maneuver")
                ?.optString("type", "")
            if (firstType.equals("depart", ignoreCase = true)) 1 else 0
        } else {
            0
        }

        return buildList {
            for (i in startIndex until rawCount) {
                val stepObj = stepsArray.getJSONObject(i)
                val maneuver = stepObj.optJSONObject("maneuver")
                val type = maneuver?.optString("type", "")
                val modifier = maneuver?.optString("modifier", "")
                val code = mapManeuverCode(type, modifier)

                val roadName = stepObj.optString("name", "")
                    .ifBlank { stepObj.optString("ref", "") }
                val instruction = buildShortInstruction(code, roadName, type)

                val locationArray = maneuver?.optJSONArray("location")
                val lon = locationArray?.optDouble(0, 0.0) ?: 0.0
                val lat = locationArray?.optDouble(1, 0.0) ?: 0.0

                val leadingDistance = if (i > 0) {
                    stepsArray.getJSONObject(i - 1).optDouble("distance", 0.0).toFloat()
                } else {
                    stepObj.optDouble("distance", 0.0).toFloat()
                }.coerceAtLeast(0f)

                add(
                    NavStep(
                        code = code,
                        distanceMeters = leadingDistance,
                        instruction = instruction,
                        targetLat = lat,
                        targetLon = lon
                    )
                )
            }
        }
    }

    fun startGpsNavigation(
        steps: List<NavStep>,
        destinationName: String,
        currentLocation: Location?
    ) {
        if (steps.isEmpty()) return
        simulationJob?.cancel()
        activeSteps = steps
        currentStepIndex = 0

        if (currentLocation != null) {
            updateGpsProgress(currentLocation, destinationName)
        } else {
            val first = steps.first()
            _navState.value = NavUiState(
                isActive = true,
                mode = NavMode.GPS,
                destinationName = destinationName,
                currentCode = first.code,
                remainingDistanceMeters = first.distanceMeters,
                formattedDistance = formatDistance(first.distanceMeters),
                instruction = first.instruction,
                stepIndex = 0,
                totalSteps = steps.size,
                hasArrived = false
            )
        }
    }

    fun onLocationUpdated(location: Location) {
        val currentState = _navState.value
        if (!currentState.isActive || currentState.mode != NavMode.GPS || activeSteps.isEmpty()) {
            return
        }
        if (currentState.hasArrived) return

        updateGpsProgress(location, currentState.destinationName)
    }

    private fun updateGpsProgress(location: Location, destinationName: String) {
        var step = activeSteps[currentStepIndex]
        var remainingMeters = distanceBetweenMeters(
            location.latitude,
            location.longitude,
            step.targetLat,
            step.targetLon
        )

        while (remainingMeters <= ARRIVAL_THRESHOLD_METERS &&
            currentStepIndex < activeSteps.lastIndex
        ) {
            currentStepIndex++
            step = activeSteps[currentStepIndex]
            remainingMeters = distanceBetweenMeters(
                location.latitude,
                location.longitude,
                step.targetLat,
                step.targetLon
            )
        }

        val arrived = currentStepIndex == activeSteps.lastIndex &&
            remainingMeters <= ARRIVAL_THRESHOLD_METERS

        if (arrived) {
            _navState.value = NavUiState(
                isActive = true,
                mode = NavMode.GPS,
                destinationName = destinationName,
                currentCode = "A",
                remainingDistanceMeters = 0f,
                formattedDistance = "0 m",
                instruction = "Arrived",
                stepIndex = currentStepIndex,
                totalSteps = activeSteps.size,
                hasArrived = true
            )
        } else {
            _navState.value = NavUiState(
                isActive = true,
                mode = NavMode.GPS,
                destinationName = destinationName,
                currentCode = step.code,
                remainingDistanceMeters = remainingMeters,
                formattedDistance = formatDistance(remainingMeters),
                instruction = step.instruction,
                stepIndex = currentStepIndex,
                totalSteps = activeSteps.size,
                hasArrived = false
            )
        }
    }

    fun startSimulatedNavigation(
        steps: List<NavStep>?,
        destinationName: String
    ) {
        val route = if (!steps.isNullOrEmpty()) steps else defaultDemoRoute()
        val label = destinationName.ifBlank { "Demo Route" }

        simulationJob?.cancel()
        activeSteps = route
        currentStepIndex = 0

        simulationJob = scope.launch {
            var remaining = route.first().distanceMeters.coerceAtLeast(25f)
            var stepDecrement = maxOf(25f, remaining / 6f)

            while (isActive) {
                val step = route[currentStepIndex]
                val isFinalArrive = currentStepIndex == route.lastIndex && remaining <= 0f

                if (isFinalArrive) {
                    _navState.value = NavUiState(
                        isActive = true,
                        mode = NavMode.SIMULATE,
                        destinationName = label,
                        currentCode = "A",
                        remainingDistanceMeters = 0f,
                        formattedDistance = "0 m",
                        instruction = "Arrived",
                        stepIndex = currentStepIndex,
                        totalSteps = route.size,
                        hasArrived = true
                    )
                    break
                }

                _navState.value = NavUiState(
                    isActive = true,
                    mode = NavMode.SIMULATE,
                    destinationName = label,
                    currentCode = step.code,
                    remainingDistanceMeters = remaining,
                    formattedDistance = formatDistance(remaining),
                    instruction = step.instruction,
                    stepIndex = currentStepIndex,
                    totalSteps = route.size,
                    hasArrived = false
                )

                delay(1000L)
                remaining -= stepDecrement

                if (remaining <= 0f) {
                    if (currentStepIndex < route.lastIndex) {
                        currentStepIndex++
                        remaining = route[currentStepIndex].distanceMeters.coerceAtLeast(25f)
                        stepDecrement = maxOf(25f, remaining / 6f)
                    } else {
                        remaining = 0f
                    }
                }
            }
        }
    }

    fun stopNavigation() {
        simulationJob?.cancel()
        simulationJob = null
        activeSteps = emptyList()
        currentStepIndex = 0
        _navState.value = NavUiState()
    }

    fun close() {
        stopNavigation()
        scope.cancel()
    }

    private fun distanceBetweenMeters(
        startLat: Double,
        startLon: Double,
        endLat: Double,
        endLon: Double
    ): Float {
        val result = FloatArray(1)
        Location.distanceBetween(startLat, startLon, endLat, endLon, result)
        return result[0]
    }
}
