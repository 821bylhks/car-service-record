package com.trackbook.headunit

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.trackbook.headunit.data.AppDatabase
import com.trackbook.headunit.domain.BackupExporter
import com.trackbook.headunit.model.CarSetupProfile
import com.trackbook.headunit.model.CornerSetup
import com.trackbook.headunit.model.RallyMarker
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

        db.serviceDao().setEnded(insertedId, true)
        val afterEnd = db.serviceDao().observeAllServices().first()
        assertTrue(afterEnd[0].isEnded)
        assertNull(afterEnd[0].cost)

        db.serviceDao().setEnded(insertedId, false)
        val afterRestore = db.serviceDao().observeAllServices().first()
        assertFalse(afterRestore[0].isEnded)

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

    @Test
    fun verifyDatabaseJsonBackupRoundTripAndMarkerExport() {
        val now = 1_791_936_000_000L
        val services = listOf(
            ServiceRecord(
                id = 7,
                mileageKm = 84_500,
                dateMillis = now,
                category = ServiceCategory.ENGINE_OIL.displayName,
                serviceType = "Motul 300V 5W-30",
                intervalKm = 5_000,
                cost = 135.50,
                workshopNotes = "Penang Workshop",
                isEnded = false
            )
        )
        val setups = listOf(
            CarSetupProfile(
                id = 3,
                presetName = "Sepang Dry",
                loggedAtMileage = 84_320,
                createdAtMillis = now,
                frontLeft = CornerSetup(2.00, -2.8, -0.05, 5.0, true, 8, 8),
                frontRight = CornerSetup(2.00, -2.8, -0.05, 5.0, true, 8, 8),
                rearLeft = CornerSetup(1.90, -2.2, 0.12, 5.0, false, 8, 10),
                rearRight = CornerSetup(1.90, -2.2, 0.12, 5.0, false, 8, 10)
            )
        )

        val json = BackupExporter.serializeDatabaseToJson(services, setups, now)
        val restored = BackupExporter.parseDatabaseFromJson(json)
        assertEquals(1, restored.services.size)
        assertEquals(84_500, restored.services[0].mileageKm)
        assertEquals(135.50, restored.services[0].cost!!, 0.01)
        assertEquals(1, restored.setups.size)
        assertEquals("Sepang Dry", restored.setups[0].presetName)
        assertEquals(10, restored.setups[0].rearRight.reboundClicks)

        val markers = listOf(
            RallyMarker(1, "01:12.4", "08:47.6", 5.297123, 100.265432, 94)
        )
        val csv = BackupExporter.serializeMarkersToCsv(markers)
        assertTrue(csv.contains("Marker,Stage_Elapsed_Up,Target_Remaining_Down,Latitude,Longitude,Speed_kmh"))
        assertTrue(csv.contains("1,01:12.4,08:47.6,5.297123,100.265432,94"))

        val markerJson = BackupExporter.serializeMarkersToJson(markers, "10:00.0", now)
        assertTrue(markerJson.contains("DriversBusyBox-RallyTimer"))
        assertTrue(markerJson.contains("01:12.4"))
    }

    @Test
    fun verifyCarSetupStandaloneJsonExportAndImport() {
        val now = 1_791_936_000_000L
        val setup = CarSetupProfile(
            id = 5,
            presetName = "Touge Wet",
            loggedAtMileage = 85_000,
            createdAtMillis = now,
            frontLeft = CornerSetup(1.95, -2.5, -0.04, 5.0, true, 6, 6),
            frontRight = CornerSetup(1.95, -2.5, -0.04, 5.0, true, 6, 6),
            rearLeft = CornerSetup(1.85, -2.0, 0.10, 5.0, false, 6, 8),
            rearRight = CornerSetup(1.85, -2.0, 0.10, 5.0, false, 6, 8)
        )
        val json = BackupExporter.serializeCarSetupsToJson(listOf(setup), now)
        val parsed = BackupExporter.parseCarSetupsFromJson(json)
        assertEquals(1, parsed.size)
        assertEquals("Touge Wet", parsed[0].presetName)
        assertEquals(8, parsed[0].rearLeft.reboundClicks)
    }
}
