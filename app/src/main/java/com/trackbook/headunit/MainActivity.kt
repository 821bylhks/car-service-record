package com.trackbook.headunit

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.trackbook.headunit.data.AppDatabase
import com.trackbook.headunit.databinding.ActivityMainBinding
import com.trackbook.headunit.databinding.ItemCornerCardBinding
import com.trackbook.headunit.domain.InputValidator
import com.trackbook.headunit.domain.SwcTimerAction
import com.trackbook.headunit.domain.ValidationResult
import com.trackbook.headunit.model.CarSetupProfile
import com.trackbook.headunit.model.CornerSetup
import com.trackbook.headunit.model.RallyMarker
import com.trackbook.headunit.model.ServiceCategory
import com.trackbook.headunit.model.ServiceRecord
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs

class MainActivity : AppCompatActivity(), LocationListener {

    private enum class MainTab { SERVICE, REMINDERS, CAR_SETUP, SPEEDOMETER, RALLY_TIMER }

    private lateinit var binding: ActivityMainBinding
    private lateinit var db: AppDatabase
    private val serviceAdapter = ServiceRecordAdapter(
        onEditClick = { record -> showServiceDialog(existingRecord = record) },
        onEndCycleClick = { record -> confirmEndCycle(record) },
        onRestoreClick = { record -> confirmRestoreCycle(record) },
        onPermanentDeleteClick = { record -> confirmPermanentDelete(record) }
    )
    private val reminderAdapter = ReminderAdapter()
    private val numberFormat = NumberFormat.getIntegerInstance(Locale.US)
    private var loadedSetups: List<CarSetupProfile> = emptyList()
    private var allServiceRecords: List<ServiceRecord> = emptyList()
    private var showingServiceLogArchive: Boolean = false
    private var currentTab: MainTab = MainTab.SERVICE

    // GPS Speedometer & Location state
    private var locationManager: LocationManager? = null
    private var gnssCallback: GnssStatus.Callback? = null
    private var maxSpeedKmh: Int = 0
    private var currentSpeedKmh: Int = 0
    private var satellitesLocked: Int = 0
    private var lastKnownLocation: Location? = null

    // Rally Timer state (simultaneous Count Up & Count Down + Markers + SWC VOL+/VOL-)
    private val timerHandler = Handler(Looper.getMainLooper())
    private var isTimerRunning: Boolean = false
    private var timerStartRealtimeMs: Long = 0L
    private var accumulatedElapsedMs: Long = 0L
    private var targetDurationMs: Long = 5 * 60 * 1000L
    private val recordedMarkers = mutableListOf<RallyMarker>()
    private var swcTimerControlEnabled: Boolean = true

    // Live Volt Meter state
    private val prefs by lazy { getSharedPreferences("drivers_busybox_prefs", Context.MODE_PRIVATE) }
    private var voltageOffsetVolts: Double = 0.0
    private var lastRawBatteryMv: Int = 0

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val granted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            permissions[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) {
            startGpsUpdates()
        } else {
            binding.tvGpsSatellites.text = "GPS PERMISSION DENIED"
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val rawMv = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1) ?: -1
            if (rawMv > 0) {
                lastRawBatteryMv = rawMv
                updateVoltageUi(rawMv)
            }
        }
    }

    private val timerTickRunnable = object : Runnable {
        override fun run() {
            if (!isTimerRunning) return
            val nowMs = SystemClock.elapsedRealtime()
            val totalElapsed = accumulatedElapsedMs + (nowMs - timerStartRealtimeMs)
            renderRallyTimer(totalElapsed)
            timerHandler.postDelayed(this, 100L)
        }
    }

    private val voltagePollRunnable = object : Runnable {
        override fun run() {
            refreshVoltageFromHardware()
            timerHandler.postDelayed(this, 2_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        db = AppDatabase.getInstance(this)
        locationManager = getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        voltageOffsetVolts = prefs.getFloat("voltage_offset", 0.0f).toDouble()
        swcTimerControlEnabled = prefs.getBoolean("swc_timer_enabled", true)

        setupRecyclerViews()
        setupNavigation()
        setupServiceFilterToggle()
        setupSpeedometerControls()
        setupRallyTimerControls()
        setupVoltMeterControls()
        seedDefaultSetupIfEmpty()
        observeDatabase()

        binding.btnAddServiceRecord.setOnClickListener { showServiceDialog(existingRecord = null) }
        binding.btnLogServiceFromReminders.setOnClickListener { showServiceDialog(existingRecord = null) }
        binding.btnLogNewSetup.setOnClickListener { cloneOrCreateSetup() }
    }

    override fun onResume() {
        super.onResume()
        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        refreshVoltageFromHardware()
        timerHandler.postDelayed(voltagePollRunnable, 2_000L)
        ensureLocationPermissionAndStart()
    }

    override fun onPause() {
        super.onPause()
        runCatching { unregisterReceiver(batteryReceiver) }
        timerHandler.removeCallbacks(voltagePollRunnable)
        stopGpsUpdates()
    }

    override fun onDestroy() {
        super.onDestroy()
        timerHandler.removeCallbacks(timerTickRunnable)
    }

    // Intercept ZC33S steering wheel VOL+ / VOL- when Rally Timer tab is active
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val action = InputValidator.mapSwcKeyToTimerAction(
            keyCode = keyCode,
            isRallyTabActive = currentTab == MainTab.RALLY_TIMER,
            isSwcControlEnabled = swcTimerControlEnabled
        )
        if (action != SwcTimerAction.NONE) {
            if (event?.repeatCount == 0) {
                when (action) {
                    SwcTimerAction.START_PAUSE -> toggleRallyTimerStartPause()
                    SwcTimerAction.DROP_MARKER -> recordRallyMarker()
                    SwcTimerAction.NONE -> Unit
                }
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        val action = InputValidator.mapSwcKeyToTimerAction(
            keyCode = keyCode,
            isRallyTabActive = currentTab == MainTab.RALLY_TIMER,
            isSwcControlEnabled = swcTimerControlEnabled
        )
        if (action != SwcTimerAction.NONE) {
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun setupRecyclerViews() {
        binding.rvServiceRecords.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = serviceAdapter
        }
        binding.rvReminders.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = reminderAdapter
        }
    }

    private fun setupNavigation() {
        selectTab(MainTab.SERVICE)

        binding.btnNavServiceHistory.setOnClickListener { selectTab(MainTab.SERVICE) }
        binding.btnNavReminders.setOnClickListener { selectTab(MainTab.REMINDERS) }
        binding.btnNavCarSetup.setOnClickListener { selectTab(MainTab.CAR_SETUP) }
        binding.btnNavSpeedometer.setOnClickListener { selectTab(MainTab.SPEEDOMETER) }
        binding.btnNavRallyTimer.setOnClickListener { selectTab(MainTab.RALLY_TIMER) }
    }

    private fun selectTab(tab: MainTab) {
        currentTab = tab
        val activeColor = ContextCompat.getColor(this, R.color.accent_blue)
        val inactiveColor = ContextCompat.getColor(this, R.color.text_secondary)
        val activeBg = ContextCompat.getColor(this, R.color.accent_blue_glow)
        val transparent = android.graphics.Color.TRANSPARENT

        binding.layoutServiceHistory.visibility = if (tab == MainTab.SERVICE) View.VISIBLE else View.GONE
        binding.layoutReminders.visibility = if (tab == MainTab.REMINDERS) View.VISIBLE else View.GONE
        binding.layoutCarSetup.visibility = if (tab == MainTab.CAR_SETUP) View.VISIBLE else View.GONE
        binding.layoutSpeedometer.visibility = if (tab == MainTab.SPEEDOMETER) View.VISIBLE else View.GONE
        binding.layoutRallyTimer.visibility = if (tab == MainTab.RALLY_TIMER) View.VISIBLE else View.GONE

        val navPairs = listOf(
            binding.btnNavServiceHistory to MainTab.SERVICE,
            binding.btnNavReminders to MainTab.REMINDERS,
            binding.btnNavCarSetup to MainTab.CAR_SETUP,
            binding.btnNavSpeedometer to MainTab.SPEEDOMETER,
            binding.btnNavRallyTimer to MainTab.RALLY_TIMER
        )
        navPairs.forEach { (button, targetTab) ->
            val isSelected = tab == targetTab
            button.setTextColor(if (isSelected) activeColor else inactiveColor)
            button.setBackgroundColor(if (isSelected) activeBg else transparent)
        }
    }

    // --- SPEEDOMETER ---
    private fun setupSpeedometerControls() {
        binding.btnResetMaxSpeed.setOnClickListener {
            maxSpeedKmh = 0
            binding.tvMaxSpeed.text = "0 km/h"
        }
    }

    private fun ensureLocationPermissionAndStart() {
        val fineGranted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (fineGranted) {
            startGpsUpdates()
        } else {
            locationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
    }

    @Suppress("MissingPermission")
    private fun startGpsUpdates() {
        val lm = locationManager ?: return
        runCatching {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 250L, 0f, this)
                lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let {
                    if (lastKnownLocation == null) lastKnownLocation = it
                }
            }
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 1000L, 0f, this)
                lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)?.let {
                    if (lastKnownLocation == null) lastKnownLocation = it
                }
            }
            val callback = object : GnssStatus.Callback() {
                override fun onSatelliteStatusChanged(status: GnssStatus) {
                    var used = 0
                    for (i in 0 until status.satelliteCount) {
                        if (status.usedInFix(i)) used++
                    }
                    satellitesLocked = used
                    runOnUiThread {
                        binding.tvGpsSatellites.text = if (used > 0) {
                            "$used LOCKED"
                        } else {
                            "SEARCHING..."
                        }
                    }
                }
            }
            gnssCallback = callback
            lm.registerGnssStatusCallback(callback, Handler(Looper.getMainLooper()))
        }
    }

    private fun stopGpsUpdates() {
        val lm = locationManager ?: return
        runCatching {
            lm.removeUpdates(this)
            gnssCallback?.let { lm.unregisterGnssStatusCallback(it) }
        }
    }

    override fun onLocationChanged(location: Location) {
        lastKnownLocation = location
        val speedKmh = InputValidator.metersPerSecondToKmh(location.speed)
        currentSpeedKmh = speedKmh
        binding.tvSpeedDigital.text = speedKmh.toString()
        binding.progressSpeedBar.progress = speedKmh.coerceIn(0, 240)

        if (speedKmh > maxSpeedKmh) {
            maxSpeedKmh = speedKmh
            binding.tvMaxSpeed.text = "$maxSpeedKmh km/h"
        }

        if (location.hasAltitude()) {
            binding.tvGpsAltitude.text = "${location.altitude.toInt()} m"
        }
        if (satellitesLocked == 0) {
            binding.tvGpsSatellites.text = "GPS LOCKED"
        }
    }

    // --- RALLY TIMER (SIMULTANEOUS COUNT UP & COUNT DOWN + MARKERS + SWC VOL+/VOL-) ---
    private fun setupRallyTimerControls() {
        renderRallyTimer(0L)
        updateSwcBadgeUi()
        updateMarkerHeaderUi()

        binding.btnSwcToggle.setOnClickListener {
            swcTimerControlEnabled = !swcTimerControlEnabled
            prefs.edit().putBoolean("swc_timer_enabled", swcTimerControlEnabled).apply()
            updateSwcBadgeUi()
        }

        binding.btnViewMarkers.setOnClickListener {
            showAllMarkersDialog()
        }

        binding.btnPresetTarget.setOnClickListener {
            targetDurationMs = 5 * 60 * 1000L
            val currentElapsed = if (isTimerRunning) {
                accumulatedElapsedMs + (SystemClock.elapsedRealtime() - timerStartRealtimeMs)
            } else {
                accumulatedElapsedMs
            }
            renderRallyTimer(currentElapsed)
        }

        binding.btnCustomTarget.setOnClickListener {
            showCustomTargetDialog()
        }

        binding.btnRallyStartPause.setOnClickListener {
            toggleRallyTimerStartPause()
        }

        binding.btnRallyMarker.setOnClickListener {
            recordRallyMarker()
        }

        binding.btnRallyReset.setOnClickListener {
            isTimerRunning = false
            timerHandler.removeCallbacks(timerTickRunnable)
            accumulatedElapsedMs = 0L
            recordedMarkers.clear()
            binding.btnRallyStartPause.text = "START / PAUSE"
            updateMarkerHeaderUi()
            renderRallyTimer(0L)
        }
    }

    private fun updateSwcBadgeUi() {
        val green = ContextCompat.getColor(this, R.color.accent_green)
        val muted = ContextCompat.getColor(this, R.color.text_secondary)
        if (swcTimerControlEnabled) {
            binding.btnSwcToggle.text = "SWC VOL+/−: ON"
            binding.btnSwcToggle.setTextColor(green)
        } else {
            binding.btnSwcToggle.text = "SWC VOL+/−: OFF"
            binding.btnSwcToggle.setTextColor(muted)
        }
    }

    private fun updateMarkerHeaderUi() {
        binding.btnViewMarkers.text = "Markers (${recordedMarkers.size})"
        val latest = recordedMarkers.lastOrNull()
        binding.tvLastSplitInfo.text = if (latest == null) {
            "Marker: --"
        } else {
            val locTag = if (latest.latitude != null && latest.longitude != null) {
                String.format(Locale.US, "%.4f, %.4f", latest.latitude, latest.longitude)
            } else {
                "No GPS"
            }
            "#${latest.markerNumber}  Up ${latest.countUpFormatted} | $locTag"
        }
    }

    private fun toggleRallyTimerStartPause() {
        if (isTimerRunning) {
            accumulatedElapsedMs += SystemClock.elapsedRealtime() - timerStartRealtimeMs
            isTimerRunning = false
            timerHandler.removeCallbacks(timerTickRunnable)
            binding.btnRallyStartPause.text = "START"
        } else {
            timerStartRealtimeMs = SystemClock.elapsedRealtime()
            isTimerRunning = true
            binding.btnRallyStartPause.text = "PAUSE"
            timerHandler.post(timerTickRunnable)
        }
    }

    private fun recordRallyMarker() {
        val currentElapsed = if (isTimerRunning) {
            accumulatedElapsedMs + (SystemClock.elapsedRealtime() - timerStartRealtimeMs)
        } else {
            accumulatedElapsedMs
        }
        val markerNum = recordedMarkers.size + 1
        val upText = InputValidator.formatTimerMillis(currentElapsed)
        val downText = InputValidator.formatTimerMillis(targetDurationMs - currentElapsed)
        val loc = lastKnownLocation

        val marker = RallyMarker(
            markerNumber = markerNum,
            countUpFormatted = upText,
            countDownFormatted = downText,
            latitude = loc?.latitude,
            longitude = loc?.longitude,
            speedKmh = currentSpeedKmh
        )
        recordedMarkers.add(marker)
        updateMarkerHeaderUi()
    }

    private fun showAllMarkersDialog() {
        val report = InputValidator.formatMarkersReport(recordedMarkers)
        AlertDialog.Builder(this)
            .setTitle("Recorded Markers (${recordedMarkers.size})")
            .setMessage(report)
            .setPositiveButton("Close", null)
            .show()
    }

    private fun renderRallyTimer(elapsedMs: Long) {
        binding.tvCountUpValue.text = InputValidator.formatTimerMillis(elapsedMs)
        val remainingMs = targetDurationMs - elapsedMs
        binding.tvCountDownValue.text = InputValidator.formatTimerMillis(remainingMs)

        val downColor = if (remainingMs < 0L) {
            ContextCompat.getColor(this, R.color.accent_blue)
        } else {
            ContextCompat.getColor(this, R.color.accent_amber)
        }
        binding.tvCountDownValue.setTextColor(downColor)
    }

    private fun showCustomTargetDialog() {
        val currentMins = (targetDurationMs / 60_000L).toInt()
        val currentSecs = ((targetDurationMs % 60_000L) / 1_000L).toInt()

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(36, 20, 36, 12)
        }
        val etMin = EditText(this).apply {
            hint = "MM"
            inputType = InputType.TYPE_CLASS_NUMBER
            gravity = Gravity.CENTER
            textSize = 20f
            setText(String.format(Locale.US, "%02d", currentMins))
            layoutParams = LinearLayout.LayoutParams(140, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        val colon = TextView(this).apply {
            text = "  :  "
            textSize = 20f
        }
        val etSec = EditText(this).apply {
            hint = "SS"
            inputType = InputType.TYPE_CLASS_NUMBER
            gravity = Gravity.CENTER
            textSize = 20f
            setText(String.format(Locale.US, "%02d", currentSecs))
            layoutParams = LinearLayout.LayoutParams(140, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        row.addView(etMin)
        row.addView(colon)
        row.addView(etSec)

        AlertDialog.Builder(this)
            .setTitle("Set Custom Stage Target (MM:SS)")
            .setView(row)
            .setPositiveButton("Apply") { _, _ ->
                val mins = (etMin.text.toString().toIntOrNull() ?: 0).coerceIn(0, 999)
                val secs = (etSec.text.toString().toIntOrNull() ?: 0).coerceIn(0, 59)
                targetDurationMs = ((mins * 60L) + secs) * 1000L
                val currentElapsed = if (isTimerRunning) {
                    accumulatedElapsedMs + (SystemClock.elapsedRealtime() - timerStartRealtimeMs)
                } else {
                    accumulatedElapsedMs
                }
                renderRallyTimer(currentElapsed)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // --- LIVE VOLT METER ---
    private fun setupVoltMeterControls() {
        binding.cardVoltMeter.setOnClickListener {
            showVoltageCalibrationDialog()
        }
    }

    private fun refreshVoltageFromHardware() {
        val sysfsPaths = listOf(
            "/sys/class/power_supply/battery/voltage_now",
            "/sys/class/power_supply/ac/voltage_now",
            "/sys/class/power_supply/usb/voltage_now"
        )
        var rawReading = 0
        for (path in sysfsPaths) {
            val file = File(path)
            if (file.exists() && file.canRead()) {
                val parsed = runCatching { file.readText().trim().toIntOrNull() }.getOrNull()
                if (parsed != null && parsed > 0) {
                    rawReading = parsed
                    break
                }
            }
        }
        if (rawReading == 0 && lastRawBatteryMv > 0) {
            rawReading = lastRawBatteryMv
        }
        if (rawReading == 0) {
            val batteryIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            rawReading = batteryIntent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
        }
        if (rawReading > 0) {
            lastRawBatteryMv = rawReading
            updateVoltageUi(rawReading)
        }
    }

    private fun updateVoltageUi(rawReading: Int) {
        val volts = InputValidator.rawBatteryVoltageToVolts(rawReading, voltageOffsetVolts)
        binding.tvBatteryVoltage.text = String.format(Locale.US, "%.1f V", volts)

        val green = ContextCompat.getColor(this, R.color.accent_green)
        val amber = ContextCompat.getColor(this, R.color.accent_amber)
        val red = ContextCompat.getColor(this, R.color.accent_blue)

        when {
            volts in 13.5..14.9 -> {
                binding.tvVoltageStatus.text = "CHARGING"
                binding.tvVoltageStatus.setTextColor(green)
            }
            volts in 12.1..13.49 -> {
                binding.tvVoltageStatus.text = "ACC / NORMAL"
                binding.tvVoltageStatus.setTextColor(amber)
            }
            volts >= 15.0 -> {
                binding.tvVoltageStatus.text = "OVER VOLTAGE"
                binding.tvVoltageStatus.setTextColor(red)
            }
            else -> {
                binding.tvVoltageStatus.text = "LOW / MCU"
                binding.tvVoltageStatus.setTextColor(amber)
            }
        }
    }

    private fun showVoltageCalibrationDialog() {
        val input = EditText(this).apply {
            hint = "Calibration Offset in Volts (e.g. 0.0 or +9.8)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
            setText(String.format(Locale.US, "%.2f", voltageOffsetVolts))
            setPadding(40, 20, 40, 20)
        }
        AlertDialog.Builder(this)
            .setTitle("Calibrate Volt Meter Offset")
            .setMessage("Adjust offset (V) to match actual car battery voltage:")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                voltageOffsetVolts = input.text.toString().toDoubleOrNull() ?: 0.0
                prefs.edit().putFloat("voltage_offset", voltageOffsetVolts.toFloat()).apply()
                if (lastRawBatteryMv > 0) updateVoltageUi(lastRawBatteryMv)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // --- SERVICE HISTORY & CAR SETUP ---
    private fun setupServiceFilterToggle() {
        updateToggleVisuals()
        binding.btnFilterActive.setOnClickListener {
            showingServiceLogArchive = false
            updateToggleVisuals()
            refreshFilteredServiceList()
        }
        binding.btnFilterServiceLog.setOnClickListener {
            showingServiceLogArchive = true
            updateToggleVisuals()
            refreshFilteredServiceList()
        }
    }

    private fun updateToggleVisuals() {
        val activeBg = ContextCompat.getColor(this, R.color.accent_blue)
        val inactiveBg = ContextCompat.getColor(this, R.color.bg_card)
        val activeText = ContextCompat.getColor(this, R.color.text_primary)
        val inactiveText = ContextCompat.getColor(this, R.color.text_secondary)

        binding.btnFilterActive.setBackgroundColor(if (!showingServiceLogArchive) activeBg else inactiveBg)
        binding.btnFilterActive.setTextColor(if (!showingServiceLogArchive) activeText else inactiveText)

        binding.btnFilterServiceLog.setBackgroundColor(if (showingServiceLogArchive) activeBg else inactiveBg)
        binding.btnFilterServiceLog.setTextColor(if (showingServiceLogArchive) activeText else inactiveText)
    }

    private fun refreshFilteredServiceList() {
        val filtered = allServiceRecords.filter { it.isEnded == showingServiceLogArchive }
        serviceAdapter.submitList(filtered)
    }

    private fun observeDatabase() {
        lifecycleScope.launch {
            db.serviceDao().observeAllServices().collect { records ->
                allServiceRecords = records
                refreshFilteredServiceList()

                val activeCount = records.count { !it.isEnded }
                binding.tvTotalServiceCount.text = "$activeCount active / ${records.size} total"

                val lastMileage = records.maxOfOrNull { it.mileageKm } ?: 0
                binding.tvLastMileage.text = "${numberFormat.format(lastMileage)} km"

                val reminders = InputValidator.computeReminders(records)
                reminderAdapter.submitList(reminders)

                val earliest = reminders.firstOrNull()
                if (earliest == null) {
                    val fallbackNext = InputValidator.calculateNextServiceMileage(lastMileage, 5_000)
                    binding.tvEstimatedNext.text = "${numberFormat.format(fallbackNext)} km"
                    binding.tvEstimatedNext.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.accent_amber))
                    binding.tvEstimatedNextDetail.text = "No active cycle"
                    binding.tvEstimatedNextDetail.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
                } else {
                    binding.tvEstimatedNext.text = "${numberFormat.format(earliest.dueMileageKm)} km"
                    if (earliest.isOverdue) {
                        val over = numberFormat.format(abs(earliest.remainingKm))
                        binding.tvEstimatedNext.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.accent_blue))
                        binding.tvEstimatedNextDetail.text = "${earliest.category} (OVERDUE $over km)"
                        binding.tvEstimatedNextDetail.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.accent_blue))
                    } else {
                        val left = numberFormat.format(earliest.remainingKm)
                        binding.tvEstimatedNext.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.accent_amber))
                        binding.tvEstimatedNextDetail.text = "${earliest.category} ($left km left)"
                        binding.tvEstimatedNextDetail.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
                    }
                }
            }
        }

        lifecycleScope.launch {
            db.carSetupDao().observeAllSetups().collect { setups ->
                loadedSetups = setups
                val names = setups.map { "${it.presetName} (${numberFormat.format(it.loggedAtMileage)} km)" }
                val spinnerAdapter = ArrayAdapter(
                    this@MainActivity,
                    android.R.layout.simple_spinner_dropdown_item,
                    names
                )
                binding.spinnerSetupPresets.adapter = spinnerAdapter
                binding.spinnerSetupPresets.onItemSelectedListener =
                    object : AdapterView.OnItemSelectedListener {
                        override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                            loadedSetups.getOrNull(pos)?.let { renderSetupProfile(it) }
                        }
                        override fun onNothingSelected(parent: AdapterView<*>?) {}
                    }
                setups.firstOrNull()?.let { renderSetupProfile(it) }
            }
        }
    }

    private fun confirmEndCycle(record: ServiceRecord) {
        AlertDialog.Builder(this)
            .setTitle("End Service Cycle?")
            .setMessage("Move ${record.category} (${numberFormat.format(record.mileageKm)} km) to Service Log? It will no longer trigger reminders.")
            .setPositiveButton("Ended") { _, _ ->
                lifecycleScope.launch { db.serviceDao().setEnded(record.id, true) }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmRestoreCycle(record: ServiceRecord) {
        AlertDialog.Builder(this)
            .setTitle("Send Back to Active?")
            .setMessage("Restore ${record.category} (${numberFormat.format(record.mileageKm)} km) to Active service tracking?")
            .setPositiveButton("Restore") { _, _ ->
                lifecycleScope.launch { db.serviceDao().setEnded(record.id, false) }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmPermanentDelete(record: ServiceRecord) {
        AlertDialog.Builder(this)
            .setTitle("Permanently Delete Record?")
            .setMessage("Erase ${record.category} (${numberFormat.format(record.mileageKm)} km) from Service Log? This cannot be undone.")
            .setPositiveButton("Delete") { _, _ ->
                lifecycleScope.launch { db.serviceDao().delete(record) }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun renderSetupProfile(profile: CarSetupProfile) {
        bindCorner(binding.cardFL, "FL", profile.frontLeft, alignRight = false) { updated ->
            saveUpdatedCorner(profile.copy(frontLeft = updated))
        }
        bindCorner(binding.cardFR, "FR", profile.frontRight, alignRight = true) { updated ->
            saveUpdatedCorner(profile.copy(frontRight = updated))
        }
        bindCorner(binding.cardRL, "RL", profile.rearLeft, alignRight = false) { updated ->
            saveUpdatedCorner(profile.copy(rearLeft = updated))
        }
        bindCorner(binding.cardRR, "RR", profile.rearRight, alignRight = true) { updated ->
            saveUpdatedCorner(profile.copy(rearRight = updated))
        }
    }

    private fun bindCorner(
        card: ItemCornerCardBinding,
        label: String,
        corner: CornerSetup,
        alignRight: Boolean,
        onSave: (CornerSetup) -> Unit
    ) {
        val gravity = if (alignRight) Gravity.END else Gravity.START
        card.tvCornerTitle.text = label
        card.tvCornerTitle.gravity = gravity

        if (corner.pressureBar != null) {
            card.tvPressure.visibility = View.VISIBLE
            card.tvPressure.text = String.format(Locale.US, "Pressure: %.2f bar", corner.pressureBar)
        } else {
            card.tvPressure.visibility = View.GONE
        }

        if (corner.camberDeg != null) {
            card.tvCamber.visibility = View.VISIBLE
            card.tvCamber.text = String.format(Locale.US, "Camber: %+.1f°", corner.camberDeg)
        } else {
            card.tvCamber.visibility = View.GONE
        }

        if (corner.toeDeg != null) {
            card.tvToe.visibility = View.VISIBLE
            card.tvToe.text = String.format(Locale.US, "Toe: %+.2f°", corner.toeDeg)
        } else {
            card.tvToe.visibility = View.GONE
        }

        if (corner.springPreloadMm != null) {
            card.tvPreload.visibility = View.VISIBLE
            card.tvPreload.text = String.format(Locale.US, "Preload: %.1f mm", corner.springPreloadMm)
        } else {
            card.tvPreload.visibility = View.GONE
        }

        val damperText: String? = if (corner.linkedDamper) {
            corner.compressionClicks?.let { "Damper: $it clicks" }
        } else {
            val c = corner.compressionClicks
            val r = corner.reboundClicks
            when {
                c != null && r != null -> "Damper: C $c / R $r"
                c != null -> "Damper: C $c"
                r != null -> "Damper: R $r"
                else -> null
            }
        }

        if (damperText != null) {
            card.tvDamper.visibility = View.VISIBLE
            card.tvDamper.text = damperText
        } else {
            card.tvDamper.visibility = View.GONE
        }

        listOf(card.tvPressure, card.tvCamber, card.tvToe, card.tvPreload, card.tvDamper).forEach {
            it.gravity = gravity
        }

        if (alignRight) {
            card.cornerContentContainer.setPadding(52, 6, 12, 6)
        } else {
            card.cornerContentContainer.setPadding(12, 6, 52, 6)
        }

        card.root.setOnClickListener {
            showCornerEditDialog(label, corner, onSave)
        }
    }

    private fun showCornerEditDialog(
        cornerLabel: String,
        current: CornerSetup,
        onSave: (CornerSetup) -> Unit
    ) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_edit_corner, null)
        val etPressure = dialogView.findViewById<EditText>(R.id.etCornerPressure)
        val etCamber = dialogView.findViewById<EditText>(R.id.etCornerCamber)
        val etToe = dialogView.findViewById<EditText>(R.id.etCornerToe)
        val etPreload = dialogView.findViewById<EditText>(R.id.etCornerPreload)
        val cbLinkedDamper = dialogView.findViewById<CheckBox>(R.id.cbLinkedDamper)
        val rowSingleDamper = dialogView.findViewById<LinearLayout>(R.id.rowSingleDamper)
        val rowSplitDamper = dialogView.findViewById<LinearLayout>(R.id.rowSplitDamper)
        val etSingleDamper = dialogView.findViewById<EditText>(R.id.etSingleDamper)
        val etCompDamper = dialogView.findViewById<EditText>(R.id.etCompDamper)
        val etRebDamper = dialogView.findViewById<EditText>(R.id.etRebDamper)

        etPressure.setText(current.pressureBar?.toString() ?: "")
        etCamber.setText(current.camberDeg?.toString() ?: "")
        etToe.setText(current.toeDeg?.toString() ?: "")
        etPreload.setText(current.springPreloadMm?.toString() ?: "")

        cbLinkedDamper.isChecked = current.linkedDamper
        etSingleDamper.setText(current.compressionClicks?.toString() ?: "")
        etCompDamper.setText(current.compressionClicks?.toString() ?: "")
        etRebDamper.setText(current.reboundClicks?.toString() ?: "")

        fun updateDamperVisibility(linked: Boolean) {
            rowSingleDamper.visibility = if (linked) View.VISIBLE else View.GONE
            rowSplitDamper.visibility = if (linked) View.GONE else View.VISIBLE
        }
        updateDamperVisibility(current.linkedDamper)

        cbLinkedDamper.setOnCheckedChangeListener { _, isChecked ->
            updateDamperVisibility(isChecked)
        }

        AlertDialog.Builder(this)
            .setTitle("Edit $cornerLabel Setup")
            .setView(dialogView)
            .setPositiveButton("Save") { _, _ ->
                val isLinked = cbLinkedDamper.isChecked
                val compVal = if (isLinked) {
                    etSingleDamper.text.toString().trim().toIntOrNull()
                } else {
                    etCompDamper.text.toString().trim().toIntOrNull()
                }
                val rebVal = if (isLinked) {
                    compVal
                } else {
                    etRebDamper.text.toString().trim().toIntOrNull()
                }

                val updated = CornerSetup(
                    pressureBar = etPressure.text.toString().trim().toDoubleOrNull(),
                    camberDeg = etCamber.text.toString().trim().toDoubleOrNull(),
                    toeDeg = etToe.text.toString().trim().toDoubleOrNull(),
                    springPreloadMm = etPreload.text.toString().trim().toDoubleOrNull(),
                    linkedDamper = isLinked,
                    compressionClicks = compVal,
                    reboundClicks = rebVal
                )
                when (val result = InputValidator.validateCornerSetup(updated)) {
                    is ValidationResult.Valid -> onSave(updated)
                    is ValidationResult.Invalid -> Toast.makeText(this, result.reason, Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun saveUpdatedCorner(updatedProfile: CarSetupProfile) {
        lifecycleScope.launch { db.carSetupDao().insert(updatedProfile) }
    }

    private fun showServiceDialog(existingRecord: ServiceRecord?) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_add_service, null)
        val spinnerCategory = dialogView.findViewById<Spinner>(R.id.spinnerServiceCategory)
        val etMileage = dialogView.findViewById<EditText>(R.id.etMileage)
        val etInterval = dialogView.findViewById<EditText>(R.id.etIntervalKm)
        val etServiceType = dialogView.findViewById<EditText>(R.id.etServiceType)
        val etCost = dialogView.findViewById<EditText>(R.id.etCost)
        val etNotes = dialogView.findViewById<EditText>(R.id.etNotes)

        val categories = ServiceCategory.entries
        val catAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            categories.map { it.displayName }
        )
        spinnerCategory.adapter = catAdapter

        var isInitialBind = existingRecord != null
        if (existingRecord != null) {
            val catIdx = categories.indexOfFirst { it.displayName.equals(existingRecord.category, true) }
                .coerceAtLeast(0)
            spinnerCategory.setSelection(catIdx)
            etMileage.setText(existingRecord.mileageKm.toString())
            etInterval.setText(existingRecord.intervalKm.toString())
            etServiceType.setText(
                if (existingRecord.serviceType.equals(existingRecord.category, true)) "" else existingRecord.serviceType
            )
            etCost.setText(existingRecord.cost?.toString() ?: "")
            etNotes.setText(existingRecord.workshopNotes)
        }

        spinnerCategory.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (isInitialBind) {
                    isInitialBind = false
                    return
                }
                etInterval.setText(categories[pos].defaultIntervalKm.toString())
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        val dialogTitle = if (existingRecord == null) "Log Car Service" else "Edit Service Record"
        val positiveLabel = if (existingRecord == null) "Save Record" else "Update Record"

        AlertDialog.Builder(this)
            .setTitle(dialogTitle)
            .setView(dialogView)
            .setPositiveButton(positiveLabel) { _, _ ->
                lifecycleScope.launch {
                    val selectedCategory = categories[spinnerCategory.selectedItemPosition]
                    val mileage = etMileage.text.toString().trim().toIntOrNull() ?: -1
                    val interval = etInterval.text.toString().trim().toIntOrNull() ?: selectedCategory.defaultIntervalKm
                    val type = etServiceType.text.toString().trim()
                    val cost = etCost.text.toString().trim().toDoubleOrNull()
                    val notes = etNotes.text.toString().trim()
                    val now = existingRecord?.dateMillis ?: System.currentTimeMillis()
                    val prevMax = db.serviceDao().getMaxMileage()

                    when (val check = InputValidator.validateServiceEntry(mileage, prevMax, now, System.currentTimeMillis(), cost, interval)) {
                        is ValidationResult.Valid -> {
                            val recordToSave = ServiceRecord(
                                id = existingRecord?.id ?: 0,
                                mileageKm = mileage,
                                dateMillis = now,
                                category = selectedCategory.displayName,
                                serviceType = type.ifBlank { selectedCategory.displayName },
                                intervalKm = interval,
                                cost = cost,
                                workshopNotes = notes,
                                isEnded = existingRecord?.isEnded ?: false
                            )
                            db.serviceDao().insert(recordToSave)
                        }
                        is ValidationResult.Invalid -> {
                            Toast.makeText(this@MainActivity, check.reason, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun cloneOrCreateSetup() {
        val inputName = EditText(this).apply {
            hint = "Preset Name (e.g., Sepang - Wet / Touge)"
            setPadding(40, 20, 40, 20)
        }
        AlertDialog.Builder(this)
            .setTitle("Log New Track / Street Setup")
            .setView(inputName)
            .setPositiveButton("Create") { _, _ ->
                lifecycleScope.launch {
                    val base = loadedSetups.firstOrNull()
                    val currentKm = db.serviceDao().getMaxMileage() ?: 0
                    val name = inputName.text.toString().ifBlank { "Track Day Setup" }
                    val newProfile = (base ?: defaultSepangProfile()).copy(
                        id = 0,
                        presetName = name,
                        loggedAtMileage = currentKm,
                        createdAtMillis = System.currentTimeMillis()
                    )
                    db.carSetupDao().insert(newProfile)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun seedDefaultSetupIfEmpty() {
        lifecycleScope.launch {
            if (db.carSetupDao().observeAllSetups().first().isEmpty()) {
                db.carSetupDao().insert(defaultSepangProfile())
            }
        }
    }

    private fun defaultSepangProfile() = CarSetupProfile(
        presetName = "Sepang International Circuit - Dry",
        loggedAtMileage = 84320,
        frontLeft = CornerSetup(2.00, -2.8, -0.05, 5.0, linkedDamper = true, compressionClicks = 8, reboundClicks = 8),
        frontRight = CornerSetup(2.00, -2.8, -0.05, 5.0, linkedDamper = true, compressionClicks = 8, reboundClicks = 8),
        rearLeft = CornerSetup(1.90, -2.2, 0.12, 5.0, linkedDamper = true, compressionClicks = 8, reboundClicks = 8),
        rearRight = CornerSetup(1.90, -2.2, 0.12, 5.0, linkedDamper = true, compressionClicks = 8, reboundClicks = 8)
    )
}
