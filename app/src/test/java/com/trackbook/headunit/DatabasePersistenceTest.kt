package com.trackbook.headunit

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.trackbook.headunit.data.AppDatabase
import com.trackbook.headunit.model.CarSetupProfile
import com.trackbook.headunit.model.CornerSetup
import com.trackbook.headunit.model.ServiceCategory
import com.trackbook.headunit.model.ServiceRecord
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class DatabasePersistenceTest {

    private lateinit var db: AppDatabase

    @Before
    fun createDb() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun closeDb() {
        db.close()
    }

    @Test
    fun insertEndAndDeleteServiceRecord() = runTest {
        val record = ServiceRecord(
            mileageKm = 69_000,
            dateMillis = 1_791_936_000_000L,
            category = ServiceCategory.ENGINE_OIL.displayName,
            serviceType = "Motul 300V 5W-30",
            intervalKm = 5_000,
            cost = 120.0,
            workshopNotes = "Speedy Auto Garage"
        )
        val insertedId = db.serviceDao().insert(record)

        db.serviceDao().markEnded(insertedId)
        val afterEnd = db.serviceDao().observeAllServices().first()
        assertEquals(1, afterEnd.size)
        assertTrue(afterEnd[0].isEnded)
        assertEquals(69_000, db.serviceDao().getMaxMileage())

        db.serviceDao().delete(afterEnd[0])
        val afterDelete = db.serviceDao().observeAllServices().first()
        assertEquals(0, afterDelete.size)
    }

    @Test
    fun insertAndRetrieveFourCornerCarSetup() = runTest {
        val setup = CarSetupProfile(
            presetName = "Sepang International Circuit - Dry",
            loggedAtMileage = 84_320,
            frontLeft = CornerSetup(28.5, -2.8, -0.05, 8, 10),
            frontRight = CornerSetup(28.5, -2.8, -0.05, 8, 10),
            rearLeft = CornerSetup(28.5, -2.2, 0.12, 8, 10),
            rearRight = CornerSetup(28.5, -2.2, 0.12, 8, 10)
        )
        db.carSetupDao().insert(setup)

        val storedSetups = db.carSetupDao().observeAllSetups().first()
        assertEquals(1, storedSetups.size)
        assertEquals(-2.8, storedSetups[0].frontLeft.camberDeg, 0.001)
        assertEquals(0.12, storedSetups[0].rearRight.toeDeg, 0.001)
        assertEquals(8, storedSetups[0].frontLeft.compressionClicks)
    }
}
