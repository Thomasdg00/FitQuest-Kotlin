package com.univpm.fitquest.ui.screens.track

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.univpm.fitquest.domain.model.Sport
import com.univpm.fitquest.tracking.service.TrackingLifecycleState
import com.univpm.fitquest.viewmodel.TrackViewModel

/**
 * Schermata di tracciamento allenamento: combina [LiveRouteMap] sullo sfondo con una card
 * inferiore che cambia contenuto in base a [TrackingLifecycleState] (selezione sport e richiesta
 * permessi in `Idle`, metriche live e controlli Pausa/Riprendi/Stop durante la sessione).
 */
@SuppressLint("MissingPermission")
@Composable
fun TrackScreen(
    initialSport: Sport = Sport.Walking,
    viewModel: TrackViewModel,
    fusedLocationClient: FusedLocationProviderClient,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var permissionState by remember {
        mutableStateOf(readTrackingPermissionState(context))
    }
    val foregroundLocationLauncher = rememberLauncherForActivityResult(
        contract = RequestMultiplePermissions(),
    ) {
        permissionState = readTrackingPermissionState(context)
    }
    val notificationLauncher = rememberLauncherForActivityResult(
        contract = RequestPermission(),
    ) {
        permissionState = readTrackingPermissionState(context)
    }
    val trackingState by viewModel.trackingState.collectAsState()
    val previewLocation by viewModel.previewLocation.collectAsState()

    val canStartTracking = permissionState.foregroundLocationGranted &&
        permissionState.notificationPermissionGranted

    var localSport by rememberSaveable(initialSport) { mutableStateOf(initialSport) }
    val activeSport = trackingState.sport ?: localSport

    // Appena il permesso di posizione è attivo, legge l'ultima posizione nota per centrare la mappa.
    LaunchedEffect(permissionState.foregroundLocationGranted) {
        if (permissionState.foregroundLocationGranted) {
            fusedLocationClient.lastLocation.addOnSuccessListener { location ->
                if (location != null) {
                    viewModel.setInitialPreviewLocation(PreviewLocation(location.latitude, location.longitude))
                }
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        LiveRouteMap(
            routePoints = trackingState.routePoints,
            lifecycleState = trackingState.lifecycleState,
            previewLocation = previewLocation,
            locationPermissionGranted = permissionState.foregroundLocationGranted,
            modifier = Modifier.fillMaxSize(),
        )


        Card(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 24.dp)
                .fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.95f),
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = 10.dp),
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
            ) {
                when (trackingState.lifecycleState) {
                    TrackingLifecycleState.Idle -> IdleTrackingView(
                        activeSport = localSport,
                        canStartTracking = canStartTracking,
                        permissionState = permissionState,
                        onSportSelected = { localSport = it },
                        onGrantLocation = {
                            foregroundLocationLauncher.launch(
                                arrayOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION,
                                ),
                            )
                        },
                        onGrantNotifications = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        },
                        onStartTracking = { viewModel.startTracking(context, localSport) },
                        errorMessage = trackingState.errorMessage,
                    )
                    TrackingLifecycleState.Paused -> ActiveTrackingView(
                        state = trackingState,
                        fallbackSport = activeSport,
                        onPause = {},
                        onResume = { viewModel.resumeTracking(context) },
                        onStop = { viewModel.stopTracking(context) },
                    )
                    TrackingLifecycleState.Running,
                    TrackingLifecycleState.Stopping,
                    -> ActiveTrackingView(
                        state = trackingState,
                        fallbackSport = activeSport,
                        onPause = { viewModel.pauseTracking(context) },
                        onResume = { viewModel.resumeTracking(context) },
                        onStop = { viewModel.stopTracking(context) },
                    )
                }
            }
        }
    }
}

internal data class TrackingPermissionState(
    val foregroundLocationGranted: Boolean,
    val notificationPermissionRequired: Boolean,
    val notificationPermissionGranted: Boolean,
)

private fun readTrackingPermissionState(context: Context): TrackingPermissionState {
    val notificationRequired = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    return TrackingPermissionState(
        foregroundLocationGranted = context.hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ||
            context.hasPermission(Manifest.permission.ACCESS_FINE_LOCATION),
        notificationPermissionRequired = notificationRequired,
        notificationPermissionGranted = !notificationRequired ||
            context.hasPermission(Manifest.permission.POST_NOTIFICATIONS),
    )
}

private fun Context.hasPermission(permission: String): Boolean {
    return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
}
