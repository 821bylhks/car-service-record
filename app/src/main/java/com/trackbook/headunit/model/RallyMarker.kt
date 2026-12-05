package com.trackbook.headunit.model

data class RallyMarker(
    val markerNumber: Int,
    val countUpFormatted: String,
    val countDownFormatted: String,
    val latitude: Double?,
    val longitude: Double?,
    val speedKmh: Int
) {
    fun formattedLocation(): String {
        return if (latitude != null && longitude != null) {
            String.format(java.util.Locale.US, "%.6f, %.6f (%d km/h)", latitude, longitude, speedKmh)
        } else {
            "No GPS Fix ($speedKmh km/h)"
        }
    }
}
