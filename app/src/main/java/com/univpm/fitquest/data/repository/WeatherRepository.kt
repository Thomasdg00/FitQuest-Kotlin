package com.univpm.fitquest.data.repository

import com.univpm.fitquest.data.remote.OPEN_METEO_DAILY_FIELDS
import com.univpm.fitquest.data.remote.OPEN_METEO_FORECAST_DAYS
import com.univpm.fitquest.data.remote.OPEN_METEO_TIMEZONE
import com.univpm.fitquest.data.remote.OpenMeteoApi
import com.univpm.fitquest.data.remote.toDailyForecasts
import com.univpm.fitquest.domain.model.WeatherForecastResult

/**
 * Recupera le previsioni meteo giornaliere (3 giorni) da Open-Meteo tramite Retrofit
 * e traduce la risposta o eventuali errori di rete/parsing in un [WeatherForecastResult]
 * sicuro da consumare direttamente nella UI.
 */
class WeatherRepository(
    private val api: OpenMeteoApi,
) {

    suspend fun fetchDailyForecast(
        latitude: Double,
        longitude: Double,
    ): WeatherForecastResult {
        return runCatching {
            api.dailyForecast(
                latitude = latitude,
                longitude = longitude,
                daily = OPEN_METEO_DAILY_FIELDS,
                forecastDays = OPEN_METEO_FORECAST_DAYS,
                timezone = OPEN_METEO_TIMEZONE,
            ).toDailyForecasts()
        }.fold(
            onSuccess = { forecasts ->
                if (forecasts.isEmpty()) {
                    WeatherForecastResult.Empty
                } else {
                    WeatherForecastResult.Success(forecasts)
                }
            },
            onFailure = { WeatherForecastResult.Error },
        )
    }
}
