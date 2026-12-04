package com.trackbook.headunit.data

import android.content.Context
import androidx.room.*
import com.trackbook.headunit.model.CarSetupProfile
import com.trackbook.headunit.model.ServiceRecord
import kotlinx.coroutines.flow.Flow

@Dao
interface ServiceDao {
    @Query("SELECT * FROM service_records ORDER BY mileageKm DESC, dateMillis DESC")
    fun observeAllServices(): Flow<List<ServiceRecord>>

    @Query("SELECT MAX(mileageKm) FROM service_records")
    suspend fun getMaxMileage(): Int?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(record: ServiceRecord): Long

    @Query("UPDATE service_records SET isEnded = :ended WHERE id = :id")
    suspend fun setEnded(id: Long, ended: Boolean)

    @Delete
    suspend fun delete(record: ServiceRecord)
}

@Dao
interface CarSetupDao {
    @Query("SELECT * FROM car_setups ORDER BY createdAtMillis DESC")
    fun observeAllSetups(): Flow<List<CarSetupProfile>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(profile: CarSetupProfile): Long
}

@Database(
    entities = [ServiceRecord::class, CarSetupProfile::class],
    version = 3,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun serviceDao(): ServiceDao
    abstract fun carSetupDao(): CarSetupDao

    companion object {
        @Volatile private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "headunit_garage.db"
                )
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
