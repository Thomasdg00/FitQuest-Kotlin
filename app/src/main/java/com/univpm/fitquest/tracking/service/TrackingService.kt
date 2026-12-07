package com.univpm.fitquest.tracking.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.univpm.fitquest.FitQuestApplication
import com.univpm.fitquest.R
import com.univpm.fitquest.domain.model.Sport
import com.univpm.fitquest.tracking.calories.MetCalorieCalculator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Foreground Service che gestisce l'intero ciclo di vita di una sessione di allenamento:
 * riceve aggiornamenti GPS continui da FusedLocationProviderClient, calcola in tempo reale
 * durata attiva, distanza, velocità, dislivello e calorie (MET), aggiorna la notifica
 * persistente e salva l'allenamento completo con il percorso su Room allo stop.
 *
 * Lo stato corrente viene pubblicato verso la UI tramite [TrackingServiceController].
 */
class TrackingService : Service() {
    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private lateinit var notificationHelper: TrackingNotificationHelper
    private val appContainer by lazy {
        (application as FitQuestApplication).appContainer
    }
    private val workoutRepository by lazy {
        appContainer.workoutRepository
    }
    private val userSettingsRepository by lazy {
        appContainer.userSettingsRepository
    }
    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(serviceJob + Dispatchers.Main.immediate)
    private val routePoints = mutableListOf<InMemoryRoutePoint>()

    private var currentState = TrackingServiceState()
    private var sessionStartedAtMillis: Long? = null
    private var lastAcceptedLocation: Location? = null
    private var hasLocationBaseline: Boolean = false
    private var activeStartedAtElapsedRealtime: Long? = null
    private var accumulatedElapsedMillis: Long = 0L
    private var elapsedTicker: Job? = null
    private var bodyWeightKg: Double = DEFAULT_BODY_WEIGHT_KG
    private var elevationGainMeters: Double = 0.0
    private var elevationLossMeters: Double = 0.0
    private var saveJob: Job? = null
    private var activeLocationCallback: LocationCallback? = null

    override fun onCreate() {
        super.onCreate()
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
        notificationHelper = TrackingNotificationHelper(applicationContext)
        notificationHelper.createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startTracking(intent)
            ACTION_PAUSE -> pauseTracking()
            ACTION_RESUME -> resumeTracking()
            ACTION_STOP -> stopTracking()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        hasLocationBaseline = false
        stopLocationUpdates()
        elapsedTicker?.cancel()
        serviceJob.cancel()
        if (currentState.errorMessage == null) {
            TrackingServiceController.updateState(TrackingServiceState())
        }
        super.onDestroy()
    }

    /**
     * Avvia una nuova sessione di tracking: verifica i permessi, azzera i contatori,
     * promuove il servizio in foreground con notifica persistente, carica il peso utente
     * per la stima MET e attiva ticker del timer e aggiornamenti GPS.
     */
    private fun startTracking(intent: Intent) {
        if (currentState.lifecycleState != TrackingLifecycleState.Idle) return
        hasLocationBaseline = false
        stopLocationUpdates()

        if (!canStartForegroundTracking()) {
            stopWithError(getString(R.string.tracking_error_permissions_required))
            return
        }

        routePoints.clear()
        sessionStartedAtMillis = System.currentTimeMillis()
        lastAcceptedLocation = null
        accumulatedElapsedMillis = 0L
        activeStartedAtElapsedRealtime = SystemClock.elapsedRealtime()
        bodyWeightKg = DEFAULT_BODY_WEIGHT_KG
        resetElevationMetrics()

        val sport = Sport.fromRouteValue(intent.getStringExtra(EXTRA_SPORT))
        currentState = TrackingServiceState(
            lifecycleState = TrackingLifecycleState.Running,
            sport = sport,
        )
        TrackingServiceController.updateState(currentState)
        // Android requires a foreground service and ongoing notification for long-running location work.
        startForeground(NOTIFICATION_ID, notificationHelper.buildNotification(currentState))
        loadBodyWeight()
        startElapsedTicker()
        startLocationUpdates()
    }

    /**
     * Mette in pausa la sessione: consolida il tempo trascorso in [accumulatedElapsedMillis],
     * ferma gli aggiornamenti GPS e azzera [hasLocationBaseline] così alla ripresa non verrà
     * sommata come distanza lo spostamento avvenuto durante la pausa.
     */
    private fun pauseTracking() {
        if (currentState.lifecycleState != TrackingLifecycleState.Running) return
        hasLocationBaseline = false

        activeStartedAtElapsedRealtime?.let { startedAt ->
            accumulatedElapsedMillis += SystemClock.elapsedRealtime() - startedAt
        }
        activeStartedAtElapsedRealtime = null
        stopLocationUpdates()
        currentState = currentState.copy(
            lifecycleState = TrackingLifecycleState.Paused,
            elapsedMillis = accumulatedElapsedMillis,
        )
        publishState(updateNotification = true)
    }

    /**
     * Riprende una sessione in pausa riavviando il cronometro (da [SystemClock.elapsedRealtime]),
     * il ticker e il listener GPS.
     */
    private fun resumeTracking() {
        if (currentState.lifecycleState != TrackingLifecycleState.Paused) return
        if (!hasForegroundLocationPermission()) {
            stopWithError(getString(R.string.tracking_error_location_missing))
            return
        }
        hasLocationBaseline = false

        activeStartedAtElapsedRealtime = SystemClock.elapsedRealtime()
        currentState = currentState.copy(
            lifecycleState = TrackingLifecycleState.Running,
            errorMessage = null,
        )
        publishState(updateNotification = true)
        startElapsedTicker()
        startLocationUpdates()
    }

    /**
     * Termina la sessione attiva, costruisce [WorkoutEntity] e la lista dei punti GPS,
     * li salva in una transazione Room su [Dispatchers.IO] e arresta il foreground service.
     * In caso di errore di salvataggio ferma comunque il servizio pubblicando l'errore in UI.
     */
    private fun stopTracking() {
        when (currentState.lifecycleState) {
            TrackingLifecycleState.Idle -> {
                stopSelf()
                return
            }
            TrackingLifecycleState.Stopping -> return
            TrackingLifecycleState.Running,
            TrackingLifecycleState.Paused,
            -> Unit
        }

        val sport = currentState.sport
        val startedAtMillis = sessionStartedAtMillis
        if (sport == null || startedAtMillis == null) {
            stopWithError(getString(R.string.tracking_error_missing_start_data))
            return
        }
        val durationMillis = currentElapsedMillis()
        if (durationMillis <= 0L) {
            stopWithError(getString(R.string.tracking_error_too_short))
            return
        }
        if (saveJob?.isActive == true) return

        val workout = buildTrackedWorkoutEntity(
            sport = sport,
            startedAtMillis = startedAtMillis,
            endedAtMillis = System.currentTimeMillis(),
            durationMillis = durationMillis,
            distanceMeters = currentState.distanceMeters,
            caloriesKcal = MetCalorieCalculator.estimateKcal(
                sport = sport,
                activeDurationMillis = durationMillis,
                distanceMeters = currentState.distanceMeters,
                bodyWeightKg = bodyWeightKg,
            ),
            elevationGainMeters = currentState.elevationGainMeters,
            elevationLossMeters = currentState.elevationLossMeters,
        )
        val routeEntities = routePoints.toRoutePointEntities(workoutId = 0L)

        hasLocationBaseline = false
        stopLocationUpdates()
        elapsedTicker?.cancel()
        currentState = currentState.copy(
            lifecycleState = TrackingLifecycleState.Stopping,
            elapsedMillis = durationMillis,
        )
        publishState(updateNotification = true)

        saveJob = serviceScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    workoutRepository.saveWorkout(workout, routeEntities)
                }
                clearSession()
                currentState = TrackingServiceState()
                TrackingServiceController.updateState(currentState)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                stopWithError(getString(R.string.tracking_error_save_failed))
            }
        }
    }

    private fun stopWithError(message: String) {
        hasLocationBaseline = false
        stopLocationUpdates()
        elapsedTicker?.cancel()
        clearSession()
        currentState = TrackingServiceState(errorMessage = message)
        TrackingServiceController.updateState(currentState)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun clearSession() {
        routePoints.clear()
        sessionStartedAtMillis = null
        lastAcceptedLocation = null
        hasLocationBaseline = false
        activeStartedAtElapsedRealtime = null
        accumulatedElapsedMillis = 0L
        resetElevationMetrics()
    }

    /**
     * Registra il callback continuo su FusedLocationProviderClient (alta precisione,
     * intervallo target 5s, spostamento minimo 3m) sul main looper.
     */
    @SuppressLint("MissingPermission")
    private fun startLocationUpdates() {
        if (!hasForegroundLocationPermission()) {
            stopWithError(getString(R.string.tracking_error_location_missing))
            return
        }

        val callback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                result.locations.forEach(::handleLocation)
            }
        }
        activeLocationCallback = callback

        fusedLocationClient.requestLocationUpdates(
            trackingLocationRequest(),
            callback,
            Looper.getMainLooper(),
        )
    }

    private fun stopLocationUpdates() {
        if (::fusedLocationClient.isInitialized) {
            activeLocationCallback?.let(fusedLocationClient::removeLocationUpdates)
        }
        activeLocationCallback = null
    }

    /**
     * Elabora ogni campione GPS ricevuto durante lo stato [TrackingLifecycleState.Running]:
     * 1. Scarta campioni fuori ordine temporale, con coordinate/accuratezza non valide o salti
     *    implausibili (> 80 m/s, tipici di glitch GPS).
     * 2. Il primo campione valido dopo start/resume funge solo da baseline (distanza delta = 0)
     *    per evitare salti di distanza all'avvio o dopo una pausa.
     * 3. Aggiorna percorso in memoria, dislivello positivo/negativo (filtrando micro-oscillazioni
     *    < 1m), distanza totale, calorie stimate e pubblica lo stato verso la UI.
     */
    private fun handleLocation(location: Location) {
        if (currentState.lifecycleState != TrackingLifecycleState.Running) return
        val previous = lastAcceptedLocation
        if (location.elapsedRealtimeNanos <= 0L) return
        if (previous != null && location.elapsedRealtimeNanos <= previous.elapsedRealtimeNanos) return
        if (!isUsableLocation(location)) return

        val baseline = previous.takeIf { hasLocationBaseline }
        val distanceDelta = baseline?.distanceTo(location)?.toDouble() ?: 0.0
        val altitudeMeters = if (location.hasAltitude()) location.altitude else null
        val speed = when {
            location.hasSpeed() -> location.speed
            baseline != null -> calculatedSpeed(baseline, location, distanceDelta)
            else -> null
        }

        if (baseline != null && isImplausibleJump(baseline, location, distanceDelta)) return

        lastAcceptedLocation = location
        val hadBaseline = hasLocationBaseline
        hasLocationBaseline = true
        routePoints += InMemoryRoutePoint(
            latitude = location.latitude,
            longitude = location.longitude,
            recordedAtMillis = location.time,
            altitudeMeters = altitudeMeters,
            accuracyMeters = if (location.hasAccuracy()) location.accuracy else null,
            speedMetersPerSecond = speed,
        )

        val prevAlt = currentState.currentAltitudeMeters.takeIf { baseline != null }
        if (altitudeMeters != null && prevAlt != null) {
            val delta = altitudeMeters - prevAlt
            if (kotlin.math.abs(delta) >= MIN_ALTITUDE_DELTA_METERS) {
                if (delta > 0.0) elevationGainMeters += delta
                else elevationLossMeters += -delta
            }
        }

        val updatedDistanceMeters = currentState.distanceMeters + if (hadBaseline) distanceDelta else 0.0
        val updatedElapsedMillis = currentElapsedMillis()
        currentState = currentState.copy(
            elapsedMillis = updatedElapsedMillis,
            distanceMeters = updatedDistanceMeters,
            currentSpeedMetersPerSecond = speed,
            currentAltitudeMeters = altitudeMeters,
            routePoints = routePoints.toList(),
            elevationGainMeters = elevationGainMeters,
            elevationLossMeters = elevationLossMeters,
            estimatedCaloriesKcal = estimateCalories(
                durationMillis = updatedElapsedMillis,
                distanceMeters = updatedDistanceMeters,
            ),
            errorMessage = null,
        )
        publishState(updateNotification = false)
    }

    /**
     * Verifica validità delle coordinate e soglia di accuratezza GPS:
     * accetta una soglia più permissiva (500m) solo per il primo fix iniziale,
     * poi richiede <= 30m durante il tracking vero e proprio.
     */
    private fun isUsableLocation(location: Location): Boolean {
        val validCoords = location.latitude in -90.0..90.0 && location.longitude in -180.0..180.0
        val maxAccuracy = if (!hasLocationBaseline) MAX_INITIAL_ACCURACY_METERS else MAX_TRACKING_ACCURACY_METERS
        return validCoords && (!location.hasAccuracy() || location.accuracy <= maxAccuracy)
    }

    /**
     * Rileva teleport/glitch GPS controllando se la velocità media tra due punti consecutivi
     * supera [MAX_REASONABLE_SPEED_METERS_PER_SECOND] (80 m/s ≈ 288 km/h).
     */
    private fun isImplausibleJump(
        previous: Location,
        current: Location,
        distanceDelta: Double,
    ): Boolean {
        val elapsedSeconds = (current.elapsedRealtimeNanos - previous.elapsedRealtimeNanos) / 1_000_000_000.0
        if (elapsedSeconds <= 0.0) return true
        return distanceDelta / elapsedSeconds > MAX_REASONABLE_SPEED_METERS_PER_SECOND
    }

    private fun calculatedSpeed(
        previous: Location,
        current: Location,
        distanceDelta: Double,
    ): Float? {
        val elapsedSeconds = (current.elapsedRealtimeNanos - previous.elapsedRealtimeNanos) / 1_000_000_000.0
        if (elapsedSeconds <= 0.0) return null
        return (distanceDelta / elapsedSeconds).toFloat()
    }

    private fun loadBodyWeight() {
        serviceScope.launch {
            bodyWeightKg = runCatching {
                withContext(Dispatchers.IO) {
                    userSettingsRepository.getSettings()?.bodyWeightKg
                        ?.takeIf { it.isFinite() && it in 20.0..300.0 }
                        ?: DEFAULT_BODY_WEIGHT_KG
                }
            }.getOrDefault(DEFAULT_BODY_WEIGHT_KG)
        }
    }

    private fun resetElevationMetrics() {
        elevationGainMeters = 0.0
        elevationLossMeters = 0.0
    }

    private fun estimateCalories(
        durationMillis: Long,
        distanceMeters: Double,
    ): Double {
        val sport = currentState.sport ?: return 0.0
        return MetCalorieCalculator.estimateKcal(
            sport = sport,
            activeDurationMillis = durationMillis,
            distanceMeters = distanceMeters,
            bodyWeightKg = bodyWeightKg,
        )
    }

    /**
     * Coroutine che aggiorna il timer e ricalcola le calorie ogni secondo finché la sessione
     * resta in stato [TrackingLifecycleState.Running], anche quando l'utente è fermo e non
     * arrivano nuovi punti GPS.
     */
    private fun startElapsedTicker() {
        elapsedTicker?.cancel()
        elapsedTicker = serviceScope.launch {
            while (isActive && currentState.lifecycleState == TrackingLifecycleState.Running) {
                val elapsedMillis = currentElapsedMillis()
                currentState = currentState.copy(
                    elapsedMillis = elapsedMillis,
                    estimatedCaloriesKcal = estimateCalories(
                        durationMillis = elapsedMillis,
                        distanceMeters = currentState.distanceMeters,
                    ),
                )
                publishState(updateNotification = false)
                delay(1_000)
            }
        }
    }

    /**
     * Calcola il tempo attivo totale combinando i segmenti già accumulati prima delle pause
     * con il segmento corrente (usando [SystemClock.elapsedRealtime], immune a cambi d'orologio).
     */
    private fun currentElapsedMillis(): Long {
        val activeMillis = activeStartedAtElapsedRealtime?.let { startedAt ->
            SystemClock.elapsedRealtime() - startedAt
        } ?: 0L
        return accumulatedElapsedMillis + activeMillis
    }

    private fun publishState(updateNotification: Boolean) {
        TrackingServiceController.updateState(currentState)
        if (updateNotification && currentState.lifecycleState != TrackingLifecycleState.Idle) {
            val notificationManager = getSystemService(NotificationManager::class.java)
            notificationManager.notify(NOTIFICATION_ID, notificationHelper.buildNotification(currentState))
        }
    }

    private fun canStartForegroundTracking(): Boolean {
        val hasNotifications = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            hasPermission(Manifest.permission.POST_NOTIFICATIONS)
        return hasForegroundLocationPermission() && hasNotifications
    }

    private fun hasForegroundLocationPermission(): Boolean {
        return hasPermission(Manifest.permission.ACCESS_FINE_LOCATION) ||
            hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    private fun trackingLocationRequest(): LocationRequest {
        return LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, LOCATION_INTERVAL_MILLIS)
            .setMinUpdateIntervalMillis(LOCATION_FASTEST_INTERVAL_MILLIS)
            .setMinUpdateDistanceMeters(MIN_DISTANCE_METERS)
            .build()
    }

    private fun Context.hasPermission(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        const val ACTION_START = "com.univpm.fitquest.tracking.action.START"
        const val ACTION_PAUSE = "com.univpm.fitquest.tracking.action.PAUSE"
        const val ACTION_RESUME = "com.univpm.fitquest.tracking.action.RESUME"
        const val ACTION_STOP = "com.univpm.fitquest.tracking.action.STOP"
        const val EXTRA_SPORT = "sport"

        private const val NOTIFICATION_ID = 1001
        private const val LOCATION_INTERVAL_MILLIS = 5_000L
        private const val LOCATION_FASTEST_INTERVAL_MILLIS = 2_000L
        private const val MIN_DISTANCE_METERS = 3f
        private const val MAX_TRACKING_ACCURACY_METERS = 30f
        private const val MAX_INITIAL_ACCURACY_METERS = 500f
        private const val MAX_REASONABLE_SPEED_METERS_PER_SECOND = 80.0
        private const val MIN_ALTITUDE_DELTA_METERS = 1.0
        private const val DEFAULT_BODY_WEIGHT_KG = 70.0
    }
}
