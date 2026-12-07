package com.univpm.fitquest.data.repository

import com.univpm.fitquest.data.local.dao.UserSettingsDao
import com.univpm.fitquest.data.local.entity.UserSettingsEntity
import com.univpm.fitquest.domain.model.ThemeMode
import kotlinx.coroutines.flow.Flow

/**
 * Gestisce le impostazioni utente salvate su una singola riga in Room (peso corporeo e tema).
 * Gli aggiornamenti leggono sempre la riga corrente prima dell'upsert così modificare un campo
 * non sovrascrive l'altro.
 */
class UserSettingsRepository(
    private val userSettingsDao: UserSettingsDao
) {
    fun observeSettings(): Flow<UserSettingsEntity?> = userSettingsDao.observe()

    suspend fun getSettings(): UserSettingsEntity? = userSettingsDao.get()

    suspend fun ensureSettings() {
        if (userSettingsDao.get() == null) {
            userSettingsDao.upsert(UserSettingsEntity())
        }
    }

    suspend fun updateBodyWeight(bodyWeightKg: Double) = updateSettings {
        it.copy(bodyWeightKg = bodyWeightKg)
    }

    suspend fun updateThemeMode(themeMode: ThemeMode) = updateSettings {
        it.copy(themeMode = themeMode.storageValue)
    }

    private suspend fun updateSettings(update: (UserSettingsEntity) -> UserSettingsEntity) {
        val current = userSettingsDao.get() ?: UserSettingsEntity()
        userSettingsDao.upsert(update(current))
    }
}
