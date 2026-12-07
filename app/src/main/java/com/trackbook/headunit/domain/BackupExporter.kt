package com.trackbook.headunit.domain

import com.trackbook.headunit.model.CarSetupProfile
import com.trackbook.headunit.model.CornerSetup
import com.trackbook.headunit.model.RallyMarker
import com.trackbook.headunit.model.ServiceCategory
import com.trackbook.headunit.model.ServiceRecord
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ParsedBackupData(
    val exportedAtMillis: Long,
    val services: List<ServiceRecord>,
    val setups: List<CarSetupProfile>
)

object BackupExporter {

    private const val BACKUP_SCHEMA_VERSION = 1

    fun serializeDatabaseToJson(
        services: List<ServiceRecord>,
        setups: List<CarSetupProfile>,
        nowMillis: Long = System.currentTimeMillis()
    ): String {
        val root = JSONObject()
        root.put("app", "DriversBusyBox-ZC33S")
        root.put("schemaVersion", BACKUP_SCHEMA_VERSION)
        root.put("exportedAtMillis", nowMillis)
        root.put(
            "exportedAtIso",
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(Date(nowMillis))
        )

        val servicesArray = JSONArray()
        for (s in services) {
            val obj = JSONObject()
            obj.put("id", s.id)
            obj.put("mileageKm", s.mileageKm)
            obj.put("dateMillis", s.dateMillis)
            obj.put("category", s.category)
            obj.put("serviceType", s.serviceType)
            obj.put("intervalKm", s.intervalKm)
            if (s.cost != null) obj.put("cost", s.cost) else obj.put("cost", JSONObject.NULL)
            obj.put("workshopNotes", s.workshopNotes)
            obj.put("isEnded", s.isEnded)
            servicesArray.put(obj)
        }
        root.put("serviceRecords", servicesArray)

        val setupsArray = JSONArray()
        for (p in setups) {
            val obj = JSONObject()
            obj.put("id", p.id)
            obj.put("presetName", p.presetName)
            obj.put("loggedAtMileage", p.loggedAtMileage)
            obj.put("createdAtMillis", p.createdAtMillis)
            obj.put("frontLeft", cornerToJson(p.frontLeft))
            obj.put("frontRight", cornerToJson(p.frontRight))
            obj.put("rearLeft", cornerToJson(p.rearLeft))
            obj.put("rearRight", cornerToJson(p.rearRight))
            setupsArray.put(obj)
        }
        root.put("carSetups", setupsArray)

        return root.toString(2)
    }

    fun parseDatabaseFromJson(jsonString: String): ParsedBackupData {
        val root = JSONObject(jsonString)
        val exportedAt = root.optLong("exportedAtMillis", System.currentTimeMillis())

        val services = mutableListOf<ServiceRecord>()
        val servicesArray = root.optJSONArray("serviceRecords") ?: JSONArray()
        for (i in 0 until servicesArray.length()) {
            val obj = servicesArray.getJSONObject(i)
            val costVal = if (obj.isNull("cost")) null else obj.optDouble("cost")
            services.add(
                ServiceRecord(
                    id = 0L, // Auto-generate clean IDs on restore to avoid primary key conflicts
                    mileageKm = obj.getInt("mileageKm"),
                    dateMillis = obj.optLong("dateMillis", System.currentTimeMillis()),
                    category = obj.optString("category", ServiceCategory.ENGINE_OIL.displayName),
                    serviceType = obj.optString("serviceType", "Service"),
                    intervalKm = obj.optInt("intervalKm", 5_000),
                    cost = costVal,
                    workshopNotes = obj.optString("workshopNotes", ""),
                    isEnded = obj.optBoolean("isEnded", false)
                )
            )
        }

        val setups = mutableListOf<CarSetupProfile>()
        val setupsArray = root.optJSONArray("carSetups") ?: JSONArray()
        for (i in 0 until setupsArray.length()) {
            val obj = setupsArray.getJSONObject(i)
            setups.add(
                CarSetupProfile(
                    id = 0L,
                    presetName = obj.optString("presetName", "Restored Setup"),
                    loggedAtMileage = obj.optInt("loggedAtMileage", 0),
                    createdAtMillis = obj.optLong("createdAtMillis", System.currentTimeMillis()),
                    frontLeft = jsonToCorner(obj.optJSONObject("frontLeft")),
                    frontRight = jsonToCorner(obj.optJSONObject("frontRight")),
                    rearLeft = jsonToCorner(obj.optJSONObject("rearLeft")),
                    rearRight = jsonToCorner(obj.optJSONObject("rearRight"))
                )
            )
        }

        return ParsedBackupData(
            exportedAtMillis = exportedAt,
            services = services,
            setups = setups
        )
    }

    fun serializeMarkersToCsv(markers: List<RallyMarker>): String {
        val sb = StringBuilder()
        sb.append("Marker,Stage_Elapsed_Up,Target_Remaining_Down,Latitude,Longitude,Speed_kmh\n")
        for (m in markers) {
            val lat = m.latitude?.let { String.format(Locale.US, "%.6f", it) } ?: ""
            val lon = m.longitude?.let { String.format(Locale.US, "%.6f", it) } ?: ""
            sb.append("${m.markerNumber},${m.countUpFormatted},${m.countDownFormatted},$lat,$lon,${m.speedKmh}\n")
        }
        return sb.toString()
    }

    fun serializeMarkersToJson(
        markers: List<RallyMarker>,
        targetFormatted: String,
        exportedAtMillis: Long = System.currentTimeMillis()
    ): String {
        val root = JSONObject()
        root.put("app", "DriversBusyBox-RallyTimer")
        root.put("exportedAtMillis", exportedAtMillis)
        root.put("stageTarget", targetFormatted)
        root.put("markerCount", markers.size)

        val arr = JSONArray()
        for (m in markers) {
            val obj = JSONObject()
            obj.put("markerNumber", m.markerNumber)
            obj.put("countUp", m.countUpFormatted)
            obj.put("countDown", m.countDownFormatted)
            if (m.latitude != null) obj.put("latitude", m.latitude) else obj.put("latitude", JSONObject.NULL)
            if (m.longitude != null) obj.put("longitude", m.longitude) else obj.put("longitude", JSONObject.NULL)
            obj.put("speedKmh", m.speedKmh)
            arr.put(obj)
        }
        root.put("markers", arr)
        return root.toString(2)
    }

    private fun cornerToJson(c: CornerSetup): JSONObject {
        return JSONObject().apply {
            put("pressureBar", c.pressureBar ?: JSONObject.NULL)
            put("camberDeg", c.camberDeg ?: JSONObject.NULL)
            put("toeDeg", c.toeDeg ?: JSONObject.NULL)
            put("springPreloadMm", c.springPreloadMm ?: JSONObject.NULL)
            put("linkedDamper", c.linkedDamper)
            put("compressionClicks", c.compressionClicks ?: JSONObject.NULL)
            put("reboundClicks", c.reboundClicks ?: JSONObject.NULL)
        }
    }

    fun serializeCarSetupsToJson(
        setups: List<CarSetupProfile>,
        nowMillis: Long = System.currentTimeMillis()
    ): String {
        val root = JSONObject()
        root.put("app", "DriversBusyBox-CarSetup")
        root.put("schemaVersion", BACKUP_SCHEMA_VERSION)
        root.put("exportedAtMillis", nowMillis)
        root.put(
            "exportedAtIso",
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(Date(nowMillis))
        )

        val setupsArray = JSONArray()
        for (p in setups) {
            val obj = JSONObject()
            obj.put("id", p.id)
            obj.put("presetName", p.presetName)
            obj.put("loggedAtMileage", p.loggedAtMileage)
            obj.put("createdAtMillis", p.createdAtMillis)
            obj.put("frontLeft", cornerToJson(p.frontLeft))
            obj.put("frontRight", cornerToJson(p.frontRight))
            obj.put("rearLeft", cornerToJson(p.rearLeft))
            obj.put("rearRight", cornerToJson(p.rearRight))
            setupsArray.put(obj)
        }
        root.put("carSetups", setupsArray)
        return root.toString(2)
    }

    fun parseCarSetupsFromJson(jsonString: String): List<CarSetupProfile> {
        val root = JSONObject(jsonString)
        val setups = mutableListOf<CarSetupProfile>()
        val setupsArray = root.optJSONArray("carSetups") ?: JSONArray()
        for (i in 0 until setupsArray.length()) {
            val obj = setupsArray.getJSONObject(i)
            setups.add(
                CarSetupProfile(
                    id = 0L,
                    presetName = obj.optString("presetName", "Restored Setup"),
                    loggedAtMileage = obj.optInt("loggedAtMileage", 0),
                    createdAtMillis = obj.optLong("createdAtMillis", System.currentTimeMillis()),
                    frontLeft = jsonToCorner(obj.optJSONObject("frontLeft")),
                    frontRight = jsonToCorner(obj.optJSONObject("frontRight")),
                    rearLeft = jsonToCorner(obj.optJSONObject("rearLeft")),
                    rearRight = jsonToCorner(obj.optJSONObject("rearRight"))
                )
            )
        }
        return setups
    }

    private fun jsonToCorner(obj: JSONObject?): CornerSetup {
        if (obj == null) return CornerSetup()
        return CornerSetup(
            pressureBar = if (obj.isNull("pressureBar")) null else obj.optDouble("pressureBar"),
            camberDeg = if (obj.isNull("camberDeg")) null else obj.optDouble("camberDeg"),
            toeDeg = if (obj.isNull("toeDeg")) null else obj.optDouble("toeDeg"),
            springPreloadMm = if (obj.isNull("springPreloadMm")) null else obj.optDouble("springPreloadMm"),
            linkedDamper = obj.optBoolean("linkedDamper", true),
            compressionClicks = if (obj.isNull("compressionClicks")) null else obj.optInt("compressionClicks"),
            reboundClicks = if (obj.isNull("reboundClicks")) null else obj.optInt("reboundClicks")
        )
    }
}
