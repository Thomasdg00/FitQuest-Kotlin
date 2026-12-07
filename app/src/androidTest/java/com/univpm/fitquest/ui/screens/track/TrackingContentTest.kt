package com.univpm.fitquest.ui.screens.track

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.platform.app.InstrumentationRegistry
import com.univpm.fitquest.R
import com.univpm.fitquest.domain.model.Sport
import com.univpm.fitquest.ui.theme.FitQuestTheme
import org.junit.Rule
import org.junit.Test

class TrackingContentTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun idleTrackingShowsSportChoicesAndPermissionStartArea() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext

        composeRule.setContent {
            FitQuestTheme {
                IdleTrackingView(
                    activeSport = Sport.Walking,
                    canStartTracking = false,
                    permissionState = TrackingPermissionState(
                        foregroundLocationGranted = false,
                        notificationPermissionRequired = true,
                        notificationPermissionGranted = false,
                    ),
                    onSportSelected = {},
                    onGrantLocation = {},
                    onGrantNotifications = {},
                    onStartTracking = {},
                )
            }
        }

        composeRule.onNodeWithText(context.getString(R.string.sport_walking)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.sport_running)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.sport_cycling)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.track_permissions_required)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.track_grant_location)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.track_grant_notifications)).assertIsDisplayed()
    }
}
