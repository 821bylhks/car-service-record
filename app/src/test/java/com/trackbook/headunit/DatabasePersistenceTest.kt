package com.trackbook.headunit

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.trackbook.headunit.data.AppDatabase
import com.trackbook.headunit.model.CarSetupProfile
import com.trackbook.headunit.model.CornerSetup
import com.trackbook.headunit.model.ServiceRecord
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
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
    fun insertServiceRecord_retrievesSuccessfully() = runTest {
        val record = ServiceRecord(
            mileageKm = 82_450,
            dateMillis = 1_791_936_000_000L,
            serviceType = "Engine Oil & Filter Change",
            cost = 120.0,
            workshopNotes = "Speedy Auto Garage - 5W-30"
        )
        db.serviceDao().insert(record)

        val stored = db.serviceDao().observeAllServices().first()
        assertEquals(1, stored.size)
        assertEquals(82_450, stored[0].mileageKm)
        assertEquals(82_450, db.serviceDao().getMaxMileage())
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
