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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    fun insertEditEndRestoreAndDeleteServiceRecord() = runTest {
        val record = ServiceRecord(
            mileageKm = 69_000,
            dateMillis = 1_791_936_000_000L,
            category = ServiceCategory.ENGINE_OIL.displayName,
            serviceType = "Motul 300V 5W-30",
            intervalKm = 5_000,
            cost = null,
            workshopNotes = ""
        )
        val insertedId = db.serviceDao().insert(record)

        // End cycle -> Service Log
        db.serviceDao().setEnded(insertedId, true)
        val afterEnd = db.serviceDao().observeAllServices().first()
        assertTrue(afterEnd[0].isEnded)
        assertNull(afterEnd[0].cost)

        // Restore back to Active
        db.serviceDao().setEnded(insertedId, false)
        val afterRestore = db.serviceDao().observeAllServices().first()
        assertFalse(afterRestore[0].isEnded)

        // Permanent delete
        db.serviceDao().delete(afterRestore[0])
        assertEquals(0, db.serviceDao().observeAllServices().first().size)
    }

    @Test
    fun insertAndRetrieveFourCornerCarSetupInBarWithPreload() = runTest {
        val setup = CarSetupProfile(
            presetName = "Sepang International Circuit - Dry",
            loggedAtMileage = 84_320,
            frontLeft = CornerSetup(2.00, -2.8, -0.05, 5.0, linkedDamper = true, compressionClicks = 8, reboundClicks = 8),
            frontRight = CornerSetup(2.00, -2.8, -0.05, 5.0, linkedDamper = true, compressionClicks = 8, reboundClicks = 8),
            rearLeft = CornerSetup(1.90, -2.2, 0.12, 4.0, linkedDamper = false, compressionClicks = 8, reboundClicks = 10),
            rearRight = CornerSetup(1.90, -2.2, 0.12, 4.0, linkedDamper = false, compressionClicks = 8, reboundClicks = 10)
        )
        db.carSetupDao().insert(setup)

        val storedSetups = db.carSetupDao().observeAllSetups().first()
        assertEquals(1, storedSetups.size)
        assertEquals(2.00, storedSetups[0].frontLeft.pressureBar!!, 0.001)
        assertEquals(5.0, storedSetups[0].frontLeft.springPreloadMm!!, 0.001)
        assertTrue(storedSetups[0].frontLeft.linkedDamper)
        assertFalse(storedSetups[0].rearRight.linkedDamper)
        assertEquals(10, storedSetups[0].rearRight.reboundClicks)
    }
}
