package com.trackbook.headunit

import android.Manifest
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.content.ContentValues
import android.annotation.SuppressLint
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
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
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
import com.trackbook.headunit.domain.BackupExporter
import com.trackbook.headunit.domain.HctHardwareProbe
import com.trackbook.headunit.domain.InputValidator
import com.trackbook.headunit.domain.VoltageCandidate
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class MainActivity : AppCompatActivity(), LocationListener {

    private enum class MainTab { SERVICE, REMINDERS, CAR_SETUP, SPEEDOMETER, RALLY_TIMER }

    companion object {
        // In-memory process state: defaults to SPEEDOMETER on cold start / device reboot,
        // and remembers the last active tab while the app stays alive in RAM.
        private var lastSessionTab: MainTab = MainTab.SPEEDOMETER
    }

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
    private var currentTab: MainTab = lastSessionTab

    // GPS Speedometer & Location state
    private var locationManager: LocationManager? = null
    private var gnssCallback: GnssStatus.Callback? = null
    private var maxSpeedKmh: Int = 0
    private var currentSpeedKmh: Int = 0
    private var satellitesLocked: Int = 0
    private var lastKnownLocation: Location? = null

    // Rally Timer state (Default 10:00 + Markers + HCT Native SWC Broadcast Receiver)
    private val timerHandler = Handler(Looper.getMainLooper())
    private var isTimerRunning: Boolean = false
    private var timerStartRealtimeMs: Long = 0L
    private var accumulatedElapsedMs: Long = 0L
    private var targetDurationMs: Long = 10 * 60 * 1000L // Default 10:00
    private val recordedMarkers = mutableListOf<RallyMarker>()
    private var swcTimerControlEnabled: Boolean = true
    private var voiceAnnounceEnabled: Boolean = true
    private var rallyTts: TextToSpeech? = null
    private var isRallyTtsReady: Boolean = false
    private var lastAnnouncedMinute: Int = 0
    private var learnedStartMcuCode: Int = InputValidator.HCT_DEFAULT_VOL_UP_CODE
    private var learnedMarkerMcuCode: Int = InputValidator.HCT_DEFAULT_VOL_DOWN_CODE
    private var learningTargetSlot: Int = 0 // 0 = none, 1 = learning Start/Pause, 2 = learning Marker

    // Live Volt Meter state (Eonon QCM6125 HCTGQ_HCT Multi-Source Reader)
    private val prefs by lazy { getSharedPreferences("drivers_busybox_prefs", Context.MODE_PRIVATE) }
    private var mediaSession: MediaSessionCompat? = null
    private var voltageOffsetVolts: Double = 0.0
    private var preferredVoltageSource: String = ""
    private var lastDetectedRawVoltage: String? = null
    private var lastDetectedVoltageSource: String = "Scanning HCT..."
    private var lastScanCandidates: List<VoltageCandidate> = emptyList()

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

    private val exportBackupJsonLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            lifecycleScope.launch {
                runCatching {
                    val json = buildFullBackupJson()
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(json.toByteArray(Charsets.UTF_8))
                    }
                }.onSuccess {
                    Toast.makeText(this@MainActivity, "Backup saved to selected folder.", Toast.LENGTH_LONG).show()
                }.onFailure { err ->
                    Toast.makeText(this@MainActivity, "Export failed: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private val importBackupJsonLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            lifecycleScope.launch {
                runCatching {
                    val json = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                        it.readText()
                    } ?: error("Unable to read selected file.")
                    val parsed = BackupExporter.parseDatabaseFromJson(json)
                    confirmAndApplyBackupRestore(parsed.services, parsed.setups)
                }.onFailure { err ->
                    Toast.makeText(this@MainActivity, "Invalid backup JSON: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private val exportMarkersLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri != null) {
            runCatching {
                val csv = BackupExporter.serializeMarkersToCsv(recordedMarkers)
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(csv.toByteArray(Charsets.UTF_8))
                }
            }.onSuccess {
                Toast.makeText(this, "Exported ${recordedMarkers.size} markers to CSV.", Toast.LENGTH_LONG).show()
            }.onFailure { err ->
                Toast.makeText(this, "Marker export failed: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private val exportSetupJsonLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            lifecycleScope.launch {
                runCatching {
                    val setups = db.carSetupDao().getAllSetupsOnce()
                    val json = BackupExporter.serializeCarSetupsToJson(setups)
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(json.toByteArray(Charsets.UTF_8))
                    }
                }.onSuccess {
                    Toast.makeText(this@MainActivity, "Car Setups exported to selected folder.", Toast.LENGTH_LONG).show()
                }.onFailure { err ->
                    Toast.makeText(this@MainActivity, "Setup export failed: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private val importSetupJsonLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            lifecycleScope.launch {
                runCatching {
                    val json = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                        it.readText()
                    } ?: error("Unable to read selected file.")
                    val setups = BackupExporter.parseCarSetupsFromJson(json)
                    if (setups.isEmpty()) error("No car setups found in selected JSON file.")
                    confirmAndApplyCarSetupRestore(setups)
                }.onFailure { err ->
                    Toast.makeText(this@MainActivity, "Invalid setup JSON: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // Multi-channel receiver for Eonon HCT (Microntek) voltage broadcasts + native SWC irkeyDown
    private val hctHardwareReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return

            if (action == SwcAccessibilityService.ACTION_SWC_KEY_CAPTURED) {
                val keyCode = intent.getIntExtra(SwcAccessibilityService.EXTRA_KEY_CODE, -1)
                if (keyCode > 0) {
                    handleIncomingSwcKey(keyCode, "AccessibilityService")
                }
                return
            }

            // 1. HCT Native Steering Wheel Control Broadcasts (com.microntek.irkeyDown)
            if (action.contains("irkey", ignoreCase = true) ||
                action.contains("KEY_DOWN", ignoreCase = true) ||
                action.contains("swc", ignoreCase = true)
            ) {
                val mcuCode = extractMcuKeyCode(intent)
                if (mcuCode > 0) {
                    handleIncomingSwcKey(mcuCode, "HCT:$action")
                }
                return
            }

            /* 2. HCT Voltage & Battery Broadcasts (Commented out for future reference)
            if (action == Intent.ACTION_BATTERY_CHANGED) {
                val rawMv = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)
                if (rawMv > 1000) {
                    applyDetectedVoltage(rawMv.toString(), "BatteryManager")
                }
            } else {
                val voltageStr = extractVoltageFromIntent(intent)
                if (voltageStr != null) {
                    applyDetectedVoltage(voltageStr, "Broadcast:$action")
                }
            }
            */
        }
    }

    private val timerTickRunnable = object : Runnable {
        override fun run() {
            if (!isTimerRunning) return
            val nowMs = SystemClock.elapsedRealtime()
            val totalElapsed = accumulatedElapsedMs + (nowMs - timerStartRealtimeMs)
            renderRallyTimer(totalElapsed)

            // Judge minute announcement strictly from the count-up text currently rendered on screen
            val screenCountUpText = binding.tvCountUpValue.text?.toString().orEmpty()
            val crossedMinute = InputValidator.computeScreenCountUpMinuteMilestone(
                displayedCountUpText = screenCountUpText,
                isTimerRunning = isTimerRunning,
                lastAnnouncedMinute = lastAnnouncedMinute
            )
            if (crossedMinute != null) {
                lastAnnouncedMinute = crossedMinute
                speakRallyAnnouncement(
                    phrase = InputValidator.formatMinuteAnnouncementText(crossedMinute),
                    flushQueue = true
                )
            }
            timerHandler.postDelayed(this, 100L)
        }
    }

    private val sidebarClockFormat = SimpleDateFormat("hh:mm a", Locale.getDefault())

    private val engineRuntimeRunnable = object : Runnable {
        override fun run() {
            val uptimeMs = SystemClock.elapsedRealtime()
            binding.tvEngineRuntime.text = InputValidator.formatEngineRuntimeMillis(uptimeMs)
            binding.tvSidebarClock.text = sidebarClockFormat.format(Date())
            timerHandler.postDelayed(this, 1_000L)
        }
    }

    /* Commented out for future OBD2 / telemetry reference
    private val voltagePollRunnable = object : Runnable {
        override fun run() {
            refreshVoltageFromHctHardware()
            timerHandler.postDelayed(this, 1_500L)
        }
    }
    */

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        db = AppDatabase.getInstance(this)
        locationManager = getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        voltageOffsetVolts = prefs.getFloat("voltage_offset", 0.0f).toDouble()
        preferredVoltageSource = prefs.getString("preferred_voltage_source", "") ?: ""
        swcTimerControlEnabled = prefs.getBoolean("swc_timer_enabled", true)
        voiceAnnounceEnabled = prefs.getBoolean("voice_announce_enabled", true)
        setupMediaSessionForSwc()
        initRallyTextToSpeech()
        learnedStartMcuCode = prefs.getInt("learned_start_mcu_code", InputValidator.HCT_DEFAULT_VOL_UP_CODE)
        learnedMarkerMcuCode = prefs.getInt("learned_marker_mcu_code", InputValidator.HCT_DEFAULT_VOL_DOWN_CODE)

        setupRecyclerViews()
        setupNavigation()
        setupServiceFilterToggle()
        setupSpeedometerControls()
        setupRallyTimerControls()
        // setupVoltMeterControls() // Commented out for future OBD2 / reference
        seedDefaultSetupIfEmpty()
        observeDatabase()

        binding.btnBackupRestore.setOnClickListener { showBackupRestoreDialog() }
        binding.btnAddServiceRecord.setOnClickListener { showServiceDialog(existingRecord = null) }
        binding.btnLogServiceFromReminders.setOnClickListener { showServiceDialog(existingRecord = null) }
        binding.btnDeleteSetup.setOnClickListener { confirmDeleteActiveSetup() }
        binding.btnBackupSetup.setOnClickListener { showCarSetupBackupRestoreDialog() }
        binding.btnLogNewSetup.setOnClickListener { cloneOrCreateSetup() }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    override fun onResume() {
        super.onResume()
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(SwcAccessibilityService.ACTION_SWC_KEY_CAPTURED)
            // Eonon HCT (Microntek) native SWC actions
            addAction("com.microntek.irkeyDown")
            addAction("com.microntek.irkeyUp")
            addAction("com.hct.KEY_DOWN")
            addAction("com.microntek.swc")
            // Eonon HCT native voltage / MCU status actions
            addAction("com.microntek.voltage")
            addAction("com.microntek.battery")
            addAction("com.microntek.bootcheck")
            addAction("com.microntek.sync")
            addAction("com.hct.VOLTAGE_CHANGE")
            addAction("com.hct.car.voltage")
            addAction("android.intent.action.BATTERY_VOLTAGE")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(hctHardwareReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(hctHardwareReceiver, filter)
        }

        isAppInForeground = true
        syncAccessibilitySwcState()
        // refreshVoltageFromHctHardware()
        timerHandler.post(engineRuntimeRunnable)
        // timerHandler.postDelayed(voltagePollRunnable, 1_500L)
        ensureLocationPermissionAndStart()
    }

    override fun onPause() {
        super.onPause()
        isAppInForeground = false
        syncAccessibilitySwcState()
        runCatching { unregisterReceiver(hctHardwareReceiver) }
        timerHandler.removeCallbacks(engineRuntimeRunnable)
        // timerHandler.removeCallbacks(voltagePollRunnable)
        stopGpsUpdates()
    }

    override fun onDestroy() {
        super.onDestroy()
        timerHandler.removeCallbacks(timerTickRunnable)
        mediaSession?.isActive = false
        mediaSession?.release()
        rallyTts?.stop()
        rallyTts?.shutdown()
        rallyTts = null
    }

    // Standard Android KeyEvent fallback (for Bluetooth remotes, USB keypads, or SWC keys on ANY tab)
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (isAppInForeground && learningTargetSlot != 0 && event?.repeatCount == 0) {
            saveLearnedMcuCode(keyCode, "KeyEvent")
            return true
        }
        val action = InputValidator.mapSwcKeyToTimerAction(
            keyCode = keyCode,
            isRallyTabActive = isAppInForeground,
            isSwcControlEnabled = swcTimerControlEnabled,
            learnedStartCode = learnedStartMcuCode,
            learnedMarkerCode = learnedMarkerMcuCode
        )
        if (action != SwcTimerAction.NONE) {
            if (event?.repeatCount == 0) {
                handleIncomingSwcKey(keyCode, "KeyEvent")
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        val action = InputValidator.mapSwcKeyToTimerAction(
            keyCode = keyCode,
            isRallyTabActive = isAppInForeground,
            isSwcControlEnabled = swcTimerControlEnabled,
            learnedStartCode = learnedStartMcuCode,
            learnedMarkerCode = learnedMarkerMcuCode
        )
        if (action != SwcTimerAction.NONE) {
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun extractMcuKeyCode(intent: Intent): Int {
        val extras = intent.extras ?: return -1
        val candidateKeys = listOf("keyCode", "keycode", "key", "code", "irkey", "data")
        for (k in candidateKeys) {
            if (extras.containsKey(k)) {
                val v = extras.get(k)
                when (v) {
                    is Int -> if (v > 0) return v
                    is String -> v.toIntOrNull()?.let { if (it > 0) return it }
                }
            }
        }
        return -1
    }

    private fun setupMediaSessionForSwc() {
        val session = MediaSessionCompat(this, "DriversBusyBoxSwcSession").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onMediaButtonEvent(mediaButtonEvent: Intent?): Boolean {
                    val keyEvent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        mediaButtonEvent?.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        mediaButtonEvent?.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
                    }
                    if (keyEvent != null && keyEvent.action == KeyEvent.ACTION_DOWN && keyEvent.repeatCount == 0) {
                        if (isAppInForeground && swcTimerControlEnabled) {
                            handleIncomingSwcKey(keyEvent.keyCode, "MediaSession")
                            return true
                        }
                    }
                    return super.onMediaButtonEvent(mediaButtonEvent)
                }

                override fun onPlay() {
                    if (isAppInForeground && swcTimerControlEnabled) {
                        handleIncomingSwcKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, "MediaSession:Play")
                    }
                }

                override fun onPause() {
                    if (isAppInForeground && swcTimerControlEnabled) {
                        handleIncomingSwcKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, "MediaSession:Pause")
                    }
                }

                override fun onSkipToNext() {
                    if (isAppInForeground && swcTimerControlEnabled) {
                        handleIncomingSwcKey(KeyEvent.KEYCODE_MEDIA_NEXT, "MediaSession:Next")
                    }
                }

                override fun onSkipToPrevious() {
                    if (isAppInForeground && swcTimerControlEnabled) {
                        handleIncomingSwcKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS, "MediaSession:Prev")
                    }
                }
            })
            val state = PlaybackStateCompat.Builder()
                .setActions(
                    PlaybackStateCompat.ACTION_PLAY or
                        PlaybackStateCompat.ACTION_PAUSE or
                        PlaybackStateCompat.ACTION_PLAY_PAUSE or
                        PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                        PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
                )
                .setState(PlaybackStateCompat.STATE_PLAYING, 0L, 1.0f)
                .build()
            setPlaybackState(state)
        }
        mediaSession = session
    }

    private var isAppInForeground: Boolean = false

    private fun syncAccessibilitySwcState() {
        SwcAccessibilityService.isAppForeground = isAppInForeground
        SwcAccessibilityService.isSwcInterceptionEnabled = swcTimerControlEnabled
        SwcAccessibilityService.isLearningModeActive = learningTargetSlot != 0
        val active = isAppInForeground && swcTimerControlEnabled
        mediaSession?.isActive = active
        if (active) {
            val state = PlaybackStateCompat.Builder()
                .setActions(
                    PlaybackStateCompat.ACTION_PLAY or
                        PlaybackStateCompat.ACTION_PAUSE or
                        PlaybackStateCompat.ACTION_PLAY_PAUSE or
                        PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                        PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
                )
                .setState(PlaybackStateCompat.STATE_PLAYING, SystemClock.elapsedRealtime(), 1.0f)
                .build()
            mediaSession?.setPlaybackState(state)
        }
    }

    private fun handleIncomingSwcKey(keyCode: Int, source: String) {
        if (!isAppInForeground) return

        if (learningTargetSlot != 0) {
            saveLearnedMcuCode(keyCode, source)
            return
        }

        val action = InputValidator.mapSwcKeyToTimerAction(
            keyCode = keyCode,
            isRallyTabActive = true,
            isSwcControlEnabled = swcTimerControlEnabled,
            learnedStartCode = learnedStartMcuCode,
            learnedMarkerCode = learnedMarkerMcuCode
        )
        if (action == SwcTimerAction.NONE) return

        val liveElapsedMs = if (isTimerRunning) {
            accumulatedElapsedMs + (SystemClock.elapsedRealtime() - timerStartRealtimeMs)
        } else {
            accumulatedElapsedMs
        }

        val plan = InputValidator.resolveGlobalSwcExecution(
            action = action,
            isOnRallyTab = currentTab == MainTab.RALLY_TIMER,
            isTimerRunning = isTimerRunning,
            elapsedMs = liveElapsedMs
        )
        if (plan.switchToRallyTab) {
            selectTab(MainTab.RALLY_TIMER)
        }
        if (plan.startTimer && !isTimerRunning) {
            toggleRallyTimerStartPause()
        } else if (plan.toggleStartPause) {
            toggleRallyTimerStartPause()
        }
        if (plan.dropMarker) {
            recordRallyMarker()
        }
    }

    private fun saveLearnedMcuCode(code: Int, source: String = "SWC") {
        if (learningTargetSlot == 1) {
            learnedStartMcuCode = code
            prefs.edit().putInt("learned_start_mcu_code", code).apply()
            Toast.makeText(this, "Bound Start/Pause to #$code ($source)", Toast.LENGTH_SHORT).show()
        } else if (learningTargetSlot == 2) {
            learnedMarkerMcuCode = code
            prefs.edit().putInt("learned_marker_mcu_code", code).apply()
            Toast.makeText(this, "Bound Marker to #$code ($source)", Toast.LENGTH_SHORT).show()
        }
        learningTargetSlot = 0
        syncAccessibilitySwcState()
        updateSwcBadgeUi()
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
        selectTab(lastSessionTab)

        binding.btnNavServiceHistory.setOnClickListener { selectTab(MainTab.SERVICE) }
        binding.btnNavReminders.setOnClickListener { selectTab(MainTab.REMINDERS) }
        binding.btnNavCarSetup.setOnClickListener { selectTab(MainTab.CAR_SETUP) }
        binding.btnNavSpeedometer.setOnClickListener { selectTab(MainTab.SPEEDOMETER) }
        binding.btnNavRallyTimer.setOnClickListener { selectTab(MainTab.RALLY_TIMER) }
    }

    private fun selectTab(tab: MainTab) {
        currentTab = tab
        lastSessionTab = tab
        syncAccessibilitySwcState()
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
        binding.tvRallySpeedValue.text = speedKmh.toString()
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

    // --- RALLY TIMER (DEFAULT 10:00 + MARKERS + HCT NATIVE SWC VOL+/VOL-) ---
    private fun setupRallyTimerControls() {
        renderRallyTimer(0L)
        updateSwcBadgeUi()
        updateMarkerHeaderUi()

        binding.btnSwcToggle.setOnClickListener {
            swcTimerControlEnabled = !swcTimerControlEnabled
            prefs.edit().putBoolean("swc_timer_enabled", swcTimerControlEnabled).apply()
            updateSwcBadgeUi()
        }

        binding.btnSwcToggle.setOnLongClickListener {
            showSwcLearnDialog()
            true
        }

        binding.btnViewMarkers.setOnClickListener {
            showAllMarkersDialog()
        }

        binding.btnPresetTarget.setOnClickListener {
            targetDurationMs = 10 * 60 * 1000L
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
            stopRallyAnnouncements()
            accumulatedElapsedMs = 0L
            lastAnnouncedMinute = 0
            recordedMarkers.clear()
            binding.btnRallyStartPause.text = "START / PAUSE"
            updateMarkerHeaderUi()
            renderRallyTimer(0L)
        }

        updateVoiceAnnounceBadgeUi()
        binding.btnVoiceAnnounceToggle.setOnClickListener {
            voiceAnnounceEnabled = !voiceAnnounceEnabled
            prefs.edit().putBoolean("voice_announce_enabled", voiceAnnounceEnabled).apply()
            updateVoiceAnnounceBadgeUi()
            if (voiceAnnounceEnabled) {
                speakRallyAnnouncement("Voice on")
            }
        }
    }

    private fun showSwcLearnDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 24, 40, 12)
        }
        val info = TextView(this).apply {
            text = "Bound SWC codes:\n" +
                "• Start / Pause: Track Next (or #$learnedStartMcuCode)\n" +
                "• Marker: Track Previous (or #$learnedMarkerMcuCode)\n\n" +
                "Optional: enable 'Driver's BusyBox SWC Helper' in Accessibility Settings to capture extra buttons:"
            textSize = 14f
        }
        val btnAccessibility = com.google.android.material.button.MaterialButton(this).apply {
            text = "Open Accessibility Settings"
            setOnClickListener {
                runCatching {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
            }
        }
        layout.addView(info)
        layout.addView(btnAccessibility)

        AlertDialog.Builder(this)
            .setTitle("Bind ZC33S Steering Wheel Buttons")
            .setView(layout)
            .setPositiveButton("Learn Start/Pause") { _, _ ->
                learningTargetSlot = 1
                syncAccessibilitySwcState()
                binding.btnSwcToggle.text = "PRESS BUTTON..."
                binding.btnSwcToggle.setTextColor(ContextCompat.getColor(this, R.color.accent_amber))
            }
            .setNeutralButton("Learn Marker") { _, _ ->
                learningTargetSlot = 2
                syncAccessibilitySwcState()
                binding.btnSwcToggle.text = "PRESS BUTTON..."
                binding.btnSwcToggle.setTextColor(ContextCompat.getColor(this, R.color.accent_amber))
            }
            .setNegativeButton("Close") { _, _ ->
                learningTargetSlot = 0
                syncAccessibilitySwcState()
                updateSwcBadgeUi()
            }
            .show()
    }

    private fun updateSwcBadgeUi() {
        val green = ContextCompat.getColor(this, R.color.accent_green)
        val muted = ContextCompat.getColor(this, R.color.text_secondary)
        if (swcTimerControlEnabled) {
            binding.btnSwcToggle.text = "SWC PREV/NEXT: ON"
            binding.btnSwcToggle.setTextColor(green)
        } else {
            binding.btnSwcToggle.text = "SWC PREV/NEXT: OFF"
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

    private fun initRallyTextToSpeech() {
        rallyTts = TextToSpeech(applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val tts = rallyTts ?: return@TextToSpeech
                val langResult = tts.setLanguage(Locale.US)
                if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts.setLanguage(Locale.getDefault())
                }
                tts.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                tts.setSpeechRate(1.08f)
                isRallyTtsReady = true
            } else {
                isRallyTtsReady = false
            }
        }
    }

    private fun updateVoiceAnnounceBadgeUi() {
        val green = ContextCompat.getColor(this, R.color.accent_green)
        val muted = ContextCompat.getColor(this, R.color.text_secondary)
        if (voiceAnnounceEnabled) {
            binding.btnVoiceAnnounceToggle.text = "VOICE: ON"
            binding.btnVoiceAnnounceToggle.setTextColor(green)
        } else {
            binding.btnVoiceAnnounceToggle.text = "VOICE: OFF"
            binding.btnVoiceAnnounceToggle.setTextColor(muted)
        }
    }

    private fun speakRallyAnnouncement(phrase: String, flushQueue: Boolean = true) {
        if (!voiceAnnounceEnabled || !isRallyTtsReady) return
        val queueMode = if (flushQueue) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        val utteranceId = "rally_${SystemClock.elapsedRealtime()}"
        rallyTts?.speak(phrase, queueMode, null, utteranceId)
    }

    private fun stopRallyAnnouncements() {
        rallyTts?.stop()
    }

    private fun toggleRallyTimerStartPause() {
        if (isTimerRunning) {
            accumulatedElapsedMs += SystemClock.elapsedRealtime() - timerStartRealtimeMs
            isTimerRunning = false
            timerHandler.removeCallbacks(timerTickRunnable)
            renderRallyTimer(accumulatedElapsedMs)
            binding.btnRallyStartPause.text = "START"
            stopRallyAnnouncements()
            speakRallyAnnouncement("Timer pause", flushQueue = true)
        } else {
            timerStartRealtimeMs = SystemClock.elapsedRealtime()
            isTimerRunning = true
            binding.btnRallyStartPause.text = "PAUSE"
            speakRallyAnnouncement("Timer start", flushQueue = true)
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
        speakRallyAnnouncement("Marked", flushQueue = false)
    }

    private fun showAllMarkersDialog() {
        val report = InputValidator.formatMarkersReport(recordedMarkers)
        val builder = AlertDialog.Builder(this)
            .setTitle("Recorded Markers (${recordedMarkers.size})")
            .setMessage(report)
            .setPositiveButton("Close", null)

        if (recordedMarkers.isNotEmpty()) {
            builder.setNeutralButton("Export to Downloads") { _, _ ->
                exportMarkersDirectToDownloads()
            }
            builder.setNegativeButton("Save As (USB / Folder)") { _, _ ->
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                exportMarkersLauncher.launch("RallyMarkers_$stamp.csv")
            }
        }
        builder.show()
    }

    private fun exportMarkersDirectToDownloads() {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val csvName = "RallyMarkers_$stamp.csv"
        val jsonName = "RallyMarkers_$stamp.json"
        val csvContent = BackupExporter.serializeMarkersToCsv(recordedMarkers)
        val jsonContent = BackupExporter.serializeMarkersToJson(
            markers = recordedMarkers,
            targetFormatted = InputValidator.formatTimerMillis(targetDurationMs)
        )

        val savedCsv = writeTextToPublicDownloads(csvName, "text/csv", csvContent)
        val savedJson = writeTextToPublicDownloads(jsonName, "application/json", jsonContent)

        if (savedCsv || savedJson) {
            Toast.makeText(
                this,
                "Saved $csvName & $jsonName to Download/",
                Toast.LENGTH_LONG
            ).show()
        } else {
            exportMarkersLauncher.launch(csvName)
        }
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

    // --- LIVE VOLT METER (COMMENTED OUT FOR FUTURE OBD2 / REFERENCE) ---
    /*
    // --- LIVE VOLT METER (EONON QCM6125 HCTGQ_HCT MULTI-SOURCE READER) ---
    private fun setupVoltMeterControls() {
        binding.cardVoltMeter.setOnClickListener {
            showVoltageCalibrationDialog()
        }
    }

    private fun extractVoltageFromIntent(intent: Intent): String? {
        val extras = intent.extras ?: return null
        val keys = listOf("voltage", "battery_voltage", "mcu_voltage", "value", "data", "vol")
        for (key in keys) {
            if (extras.containsKey(key)) {
                val raw = extras.get(key)?.toString()
                if (InputValidator.parseVoltageReading(raw, 0.0) != null) {
                    return raw
                }
            }
        }
        return null
    }

    private fun refreshVoltageFromHctHardware() {
        val candidates = HctHardwareProbe.scanAllVoltageSources(this, voltageOffsetVolts)
        lastScanCandidates = candidates

        val chosen = if (preferredVoltageSource.isNotBlank()) {
            candidates.firstOrNull { it.source == preferredVoltageSource } ?: candidates.firstOrNull()
        } else {
            candidates.firstOrNull()
        }

        if (chosen != null) {
            applyDetectedVoltage(chosen.rawValue, chosen.source)
        } else if (lastDetectedRawVoltage != null) {
            applyDetectedVoltage(lastDetectedRawVoltage!!, lastDetectedVoltageSource)
        }
    }

    private fun applyDetectedVoltage(rawReading: String, source: String) {
        val volts = InputValidator.parseVoltageReading(rawReading, voltageOffsetVolts) ?: return
        lastDetectedRawVoltage = rawReading
        lastDetectedVoltageSource = source
        binding.tvBatteryVoltage.text = String.format(Locale.US, "%.1f V", volts)

        val green = ContextCompat.getColor(this, R.color.accent_green)
        val amber = ContextCompat.getColor(this, R.color.accent_amber)
        val red = ContextCompat.getColor(this, R.color.accent_blue)

        when {
            volts in 13.4..14.9 -> {
                binding.tvVoltageStatus.text = "CHARGING"
                binding.tvVoltageStatus.setTextColor(green)
            }
            volts in 12.0..13.39 -> {
                binding.tvVoltageStatus.text = "ACC / NORMAL"
                binding.tvVoltageStatus.setTextColor(amber)
            }
            volts >= 15.0 -> {
                binding.tvVoltageStatus.text = "OVER VOLTAGE"
                binding.tvVoltageStatus.setTextColor(red)
            }
            else -> {
                binding.tvVoltageStatus.text = "LOW (<12V)"
                binding.tvVoltageStatus.setTextColor(red)
            }
        }
    }

    private fun showVoltageCalibrationDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 20, 40, 12)
        }

        val candidates = HctHardwareProbe.scanAllVoltageSources(this, voltageOffsetVolts)
        lastScanCandidates = candidates

        val summary = TextView(this).apply {
            text = if (candidates.isEmpty()) {
                "Active feed: $lastDetectedVoltageSource\nNo voltage nodes matched yet. Enter manual offset or check HCT parameters."
            } else {
                "Active feed: $lastDetectedVoltageSource\nDetected ${candidates.size} voltage source(s) on Eonon QCM6125:"
            }
            textSize = 13.5f
        }
        container.addView(summary)

        if (candidates.isNotEmpty()) {
            val spinner = Spinner(this).apply {
                val labels = candidates.map {
                    String.format(Locale.US, "%.1f V  [%s = %s]", it.parsedVolts, it.source, it.rawValue)
                }
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, labels)
                val idx = candidates.indexOfFirst { it.source == preferredVoltageSource }.coerceAtLeast(0)
                setSelection(idx)
                onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                        val picked = candidates.getOrNull(pos) ?: return
                        preferredVoltageSource = picked.source
                        prefs.edit().putString("preferred_voltage_source", preferredVoltageSource).apply()
                        applyDetectedVoltage(picked.rawValue, picked.source)
                    }
                    override fun onNothingSelected(parent: AdapterView<*>?) {}
                }
            }
            container.addView(spinner)
        }

        val input = EditText(this).apply {
            hint = "Calibration Offset in Volts (e.g. 0.0 or +0.3)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
            setText(String.format(Locale.US, "%.2f", voltageOffsetVolts))
        }
        container.addView(input)

        AlertDialog.Builder(this)
            .setTitle("Volt Meter HCT Scanner & Calibration")
            .setView(container)
            .setPositiveButton("Save") { _, _ ->
                voltageOffsetVolts = input.text.toString().toDoubleOrNull() ?: 0.0
                prefs.edit().putFloat("voltage_offset", voltageOffsetVolts.toFloat()).apply()
                refreshVoltageFromHctHardware()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    */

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
                val names = setups.map { it.presetName }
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

    // --- JSON BACKUP & RESTORE (INTERNAL DOWNLOADS OR USB DRIVE) ---
    private suspend fun buildFullBackupJson(): String {
        val services = db.serviceDao().getAllServicesOnce()
        val setups = db.carSetupDao().getAllSetupsOnce()
        return BackupExporter.serializeDatabaseToJson(services, setups)
    }

    private fun showBackupRestoreDialog() {
        val serviceCount = allServiceRecords.size
        val setupCount = loadedSetups.size
        val msg = "Current database:\n" +
            "• Service Records (Active + Log): $serviceCount\n" +
            "• 4-Corner Car Setups: $setupCount\n\n" +
            "Quick Export writes directly to Download/DriversBusyBox_Backup.json, or choose USB / custom folder:"

        AlertDialog.Builder(this)
            .setTitle("Database JSON Backup & Restore")
            .setMessage(msg)
            .setPositiveButton("Export to Downloads") { _, _ ->
                lifecycleScope.launch {
                    val json = buildFullBackupJson()
                    val ok = writeTextToPublicDownloads(
                        fileName = "DriversBusyBox_Backup.json",
                        mimeType = "application/json",
                        content = json
                    )
                    if (ok) {
                        Toast.makeText(
                            this@MainActivity,
                            "Exported $serviceCount records & $setupCount setups to Download/DriversBusyBox_Backup.json",
                            Toast.LENGTH_LONG
                        ).show()
                    } else {
                        exportBackupJsonLauncher.launch("DriversBusyBox_Backup.json")
                    }
                }
            }
            .setNeutralButton("Export to USB / Folder") { _, _ ->
                exportBackupJsonLauncher.launch("DriversBusyBox_Backup.json")
            }
            .setNegativeButton("Import / Restore JSON") { _, _ ->
                importBackupJsonLauncher.launch(arrayOf("application/json", "*/*"))
            }
            .show()
    }

    private fun confirmAndApplyBackupRestore(
        services: List<ServiceRecord>,
        setups: List<CarSetupProfile>
    ) {
        AlertDialog.Builder(this)
            .setTitle("Confirm Database Restore")
            .setMessage(
                "Backup contains ${services.size} service record(s) and ${setups.size} car setup(s).\n\n" +
                    "How would you like to restore?"
            )
            .setPositiveButton("Replace Existing") { _, _ ->
                lifecycleScope.launch {
                    db.serviceDao().deleteAll()
                    db.serviceDao().insertAll(services)
                    if (setups.isNotEmpty()) {
                        db.carSetupDao().deleteAll()
                        db.carSetupDao().insertAll(setups)
                    }
                    Toast.makeText(
                        this@MainActivity,
                        "Restored ${services.size} records & ${setups.size} setups.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            .setNeutralButton("Merge (Keep Current)") { _, _ ->
                lifecycleScope.launch {
                    db.serviceDao().insertAll(services)
                    db.carSetupDao().insertAll(setups)
                    Toast.makeText(
                        this@MainActivity,
                        "Merged ${services.size} records & ${setups.size} setups.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun writeTextToPublicDownloads(
        fileName: String,
        mimeType: String,
        content: String
    ): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching {
                    contentResolver.delete(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        "${MediaStore.MediaColumns.DISPLAY_NAME} = ?",
                        arrayOf(fileName)
                    )
                }
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val itemUri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return false
                contentResolver.openOutputStream(itemUri)?.use { out ->
                    out.write(content.toByteArray(Charsets.UTF_8))
                } ?: return false
                true
            } else {
                @Suppress("DEPRECATION")
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!dir.exists()) dir.mkdirs()
                File(dir, fileName).writeText(content, Charsets.UTF_8)
                true
            }
        }.getOrDefault(false)
    }

    // --- CAR SETUP DELETE, EXPORT & IMPORT ---
    private fun confirmDeleteActiveSetup() {
        val pos = binding.spinnerSetupPresets.selectedItemPosition
        val active = loadedSetups.getOrNull(pos) ?: loadedSetups.firstOrNull() ?: return
        AlertDialog.Builder(this)
            .setTitle("Delete Car Setup")
            .setMessage("Delete '${active.presetName}'? This cannot be undone.")
            .setPositiveButton("Delete") { _, _ ->
                lifecycleScope.launch {
                    db.carSetupDao().delete(active)
                    val remaining = db.carSetupDao().getAllSetupsOnce()
                    if (remaining.isEmpty()) {
                        db.carSetupDao().insert(defaultSepangProfile())
                    }
                    Toast.makeText(
                        this@MainActivity,
                        "Deleted '${active.presetName}'",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showCarSetupBackupRestoreDialog() {
        val setupCount = loadedSetups.size
        val msg = "Saved Car Setups: $setupCount\n\n" +
            "Export writes directly to Download/DriversBusyBox_CarSetup_Backup.json, or choose USB / custom folder:"

        AlertDialog.Builder(this)
            .setTitle("Car Setup JSON Backup & Restore")
            .setMessage(msg)
            .setPositiveButton("Export to Downloads") { _, _ ->
                lifecycleScope.launch {
                    val setups = db.carSetupDao().getAllSetupsOnce()
                    val json = BackupExporter.serializeCarSetupsToJson(setups)
                    val ok = writeTextToPublicDownloads(
                        fileName = "DriversBusyBox_CarSetup_Backup.json",
                        mimeType = "application/json",
                        content = json
                    )
                    if (ok) {
                        Toast.makeText(
                            this@MainActivity,
                            "Exported ${setups.size} setup(s) to Download/DriversBusyBox_CarSetup_Backup.json",
                            Toast.LENGTH_LONG
                        ).show()
                    } else {
                        exportSetupJsonLauncher.launch("DriversBusyBox_CarSetup_Backup.json")
                    }
                }
            }
            .setNeutralButton("Export to USB / Folder") { _, _ ->
                exportSetupJsonLauncher.launch("DriversBusyBox_CarSetup_Backup.json")
            }
            .setNegativeButton("Import / Restore JSON") { _, _ ->
                importSetupJsonLauncher.launch(arrayOf("application/json", "*/*"))
            }
            .show()
    }

    private fun confirmAndApplyCarSetupRestore(setups: List<CarSetupProfile>) {
        AlertDialog.Builder(this)
            .setTitle("Confirm Car Setup Restore")
            .setMessage(
                "Backup contains ${setups.size} car setup profile(s).\n\n" +
                    "How would you like to restore?"
            )
            .setPositiveButton("Replace Existing") { _, _ ->
                lifecycleScope.launch {
                    db.carSetupDao().deleteAll()
                    db.carSetupDao().insertAll(setups)
                    Toast.makeText(
                        this@MainActivity,
                        "Restored ${setups.size} car setup(s).",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            .setNeutralButton("Merge (Keep Current)") { _, _ ->
                lifecycleScope.launch {
                    db.carSetupDao().insertAll(setups)
                    Toast.makeText(
                        this@MainActivity,
                        "Merged ${setups.size} car setup(s).",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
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
