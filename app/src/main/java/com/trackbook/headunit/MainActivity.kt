package com.trackbook.headunit

import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.trackbook.headunit.data.AppDatabase
import com.trackbook.headunit.databinding.ActivityMainBinding
import com.trackbook.headunit.databinding.ItemCornerCardBinding
import com.trackbook.headunit.domain.InputValidator
import com.trackbook.headunit.domain.ValidationResult
import com.trackbook.headunit.model.CarSetupProfile
import com.trackbook.headunit.model.CornerSetup
import com.trackbook.headunit.model.ServiceCategory
import com.trackbook.headunit.model.ServiceRecord
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private enum class MainTab { SERVICE, CAR_SETUP, REMINDERS }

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        db = AppDatabase.getInstance(this)
        setupRecyclerViews()
        setupNavigation()
        setupServiceFilterToggle()
        seedDefaultSetupIfEmpty()
        observeDatabase()

        binding.btnAddServiceRecord.setOnClickListener { showServiceDialog(existingRecord = null) }
        binding.btnLogServiceFromReminders.setOnClickListener { showServiceDialog(existingRecord = null) }
        binding.btnLogNewSetup.setOnClickListener { cloneOrCreateSetup() }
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
        binding.btnNavCarSetup.setOnClickListener { selectTab(MainTab.CAR_SETUP) }
        binding.btnNavReminders.setOnClickListener { selectTab(MainTab.REMINDERS) }
    }

    private fun selectTab(tab: MainTab) {
        val activeColor = ContextCompat.getColor(this, R.color.accent_blue)
        val inactiveColor = ContextCompat.getColor(this, R.color.text_secondary)
        val activeBg = ContextCompat.getColor(this, R.color.accent_blue_glow)
        val transparent = android.graphics.Color.TRANSPARENT

        binding.layoutServiceHistory.visibility = if (tab == MainTab.SERVICE) View.VISIBLE else View.GONE
        binding.layoutCarSetup.visibility = if (tab == MainTab.CAR_SETUP) View.VISIBLE else View.GONE
        binding.layoutReminders.visibility = if (tab == MainTab.REMINDERS) View.VISIBLE else View.GONE

        binding.btnNavServiceHistory.setTextColor(if (tab == MainTab.SERVICE) activeColor else inactiveColor)
        binding.btnNavServiceHistory.setBackgroundColor(if (tab == MainTab.SERVICE) activeBg else transparent)

        binding.btnNavCarSetup.setTextColor(if (tab == MainTab.CAR_SETUP) activeColor else inactiveColor)
        binding.btnNavCarSetup.setBackgroundColor(if (tab == MainTab.CAR_SETUP) activeBg else transparent)

        binding.btnNavReminders.setTextColor(if (tab == MainTab.REMINDERS) activeColor else inactiveColor)
        binding.btnNavReminders.setBackgroundColor(if (tab == MainTab.REMINDERS) activeBg else transparent)
    }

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
                lifecycleScope.launch {
                    db.serviceDao().setEnded(record.id, true)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmRestoreCycle(record: ServiceRecord) {
        AlertDialog.Builder(this)
            .setTitle("Send Back to Active?")
            .setMessage("Restore ${record.category} (${numberFormat.format(record.mileageKm)} km) to Active service tracking?")
            .setPositiveButton("Restore") { _, _ ->
                lifecycleScope.launch {
                    db.serviceDao().setEnded(record.id, false)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmPermanentDelete(record: ServiceRecord) {
        AlertDialog.Builder(this)
            .setTitle("Permanently Delete Record?")
            .setMessage("Erase ${record.category} (${numberFormat.format(record.mileageKm)} km) from Service Log? This cannot be undone.")
            .setPositiveButton("Delete") { _, _ ->
                lifecycleScope.launch {
                    db.serviceDao().delete(record)
                }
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
        lifecycleScope.launch {
            db.carSetupDao().insert(updatedProfile)
        }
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
