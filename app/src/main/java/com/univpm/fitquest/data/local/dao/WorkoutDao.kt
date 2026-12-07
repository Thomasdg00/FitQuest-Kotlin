package com.univpm.fitquest.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.univpm.fitquest.data.local.entity.RoutePointEntity
import com.univpm.fitquest.data.local.entity.WorkoutEntity
import kotlinx.coroutines.flow.Flow

/**
 * DAO per gli allenamenti. Espone query reattive via [Flow] e garantisce il salvataggio
 * atomico di allenamento + punti GPS tramite transazione SQLite.
 */
@Dao
abstract class WorkoutDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertWorkout(workout: WorkoutEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertRoutePoints(points: List<RoutePointEntity>)

    /**
     * Inserisce prima il [WorkoutEntity] per ottenere l'ID autogenerato, poi assegna quell'ID
     * a tutti i [RoutePointEntity] e li salva nella stessa transazione: se fallisce un inserimento
     * viene eseguito il rollback completo (nessun dato orfano).
     */
    @Transaction
    open suspend fun insertWithRoutePoints(
        workout: WorkoutEntity,
        routePoints: List<RoutePointEntity>,
    ): Long {
        val workoutId = insertWorkout(workout)
        if (routePoints.isNotEmpty()) {
            insertRoutePoints(routePoints.map { it.copy(workoutId = workoutId) })
        }
        return workoutId
    }

    @Query("DELETE FROM workouts WHERE id = :workoutId")
    abstract suspend fun deleteById(workoutId: Long): Int

    @Query("SELECT * FROM workouts WHERE id = :workoutId")
    abstract fun observeById(workoutId: Long): Flow<WorkoutEntity?>

    @Query("SELECT * FROM workouts ORDER BY startedAtMillis DESC")
    abstract fun observeAll(): Flow<List<WorkoutEntity>>
}
