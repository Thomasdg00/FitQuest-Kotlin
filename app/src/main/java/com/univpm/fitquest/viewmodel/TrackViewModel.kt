package com.univpm.fitquest.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import com.univpm.fitquest.domain.model.Sport
import com.univpm.fitquest.tracking.service.TrackingLifecycleState
import com.univpm.fitquest.tracking.service.TrackingServiceController
import com.univpm.fitquest.tracking.service.TrackingServiceState
import com.univpm.fitquest.ui.screens.track.PreviewLocation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * ViewModel della schermata Track: espone direttamente lo stato live di [TrackingService]
 * e mantiene la posizione iniziale di anteprima (`previewLocation`) usata per centrare la mappa
 * prima che l'allenamento venga avviato.
 */
class TrackViewModel : ViewModel() {
    val trackingState: StateFlow<TrackingServiceState> = TrackingServiceController.state

    private val _previewLocation = MutableStateFlow<PreviewLocation?>(null)
    val previewLocation: StateFlow<PreviewLocation?> = _previewLocation.asStateFlow()

    fun setInitialPreviewLocation(location: PreviewLocation?) {
        if (location == null) return
        val state = trackingState.value
        if (state.lifecycleState == TrackingLifecycleState.Idle && state.routePoints.isEmpty()) {
            _previewLocation.value = location
        }
    }

    fun startTracking(context: Context, sport: Sport) = TrackingServiceController.startTracking(context, sport)
    fun pauseTracking(context: Context) = TrackingServiceController.pauseTracking(context)
    fun resumeTracking(context: Context) = TrackingServiceController.resumeTracking(context)
    fun stopTracking(context: Context) = TrackingServiceController.stopTracking(context)
}
