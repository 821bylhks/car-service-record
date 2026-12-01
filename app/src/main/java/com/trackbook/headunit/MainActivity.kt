package com.trackbook.headunit

import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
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
import com.trackbook.headunit.model.ServiceRecord
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var db: AppDatabase
    private val serviceAdapter = ServiceRecordAdapter()
    private val numberFormat = NumberFormat.getIntegerInstance(Locale.US)
    private var loadedSetups: List<CarSetupProfile> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        db = AppDatabase.getInstance(this)
        setupRecyclerView()
        setupNavigation()
        seedDefaultSetupIfEmpty()
        observeDatabase()

        binding.btnAddServiceRecord.setOnClickListener { showAddServiceDialog() }
        binding.btnLogNewSetup.setOnClickListener { cloneOrCreateSetup() }
    }

    private fun setupRecyclerView() {
        binding.rvServiceRecords.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = serviceAdapter
        }
    }

    private fun setupNavigation() {
        selectTab(isServiceHistory = true)

        binding.btnNavServiceHistory.setOnClickListener {
            selectTab(isServiceHistory = true)
        }
        binding.btnNavCarSetup.setOnClickListener {
            selectTab(isServiceHistory = false)
        }
        binding.btnNavReminders.setOnClickListener {
            Toast.makeText(this, "Next service due at ${binding.tvEstimatedNext.text}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun selectTab(isServiceHistory: Boolean) {
        val activeColor = ContextCompat.getColor(this, R.color.accent_blue)
        val inactiveColor = ContextCompat.getColor(this, R.color.text_secondary)
        val activeBg = ContextCompat.getColor(this, R.color.accent_blue_glow)
        val transparent = android.graphics.Color.TRANSPARENT

        binding.layoutServiceHistory.visibility = if (isServiceHistory) View.VISIBLE else View.GONE
        binding.layoutCarSetup.visibility = if (isServiceHistory) View.GONE else View.VISIBLE

        binding.btnNavServiceHistory.setTextColor(if (isServiceHistory) activeColor else inactiveColor)
        binding.btnNavServiceHistory.setBackgroundColor(if (isServiceHistory) activeBg else transparent)

        binding.btnNavCarSetup.setTextColor(if (!isServiceHistory) activeColor else inactiveColor)
        binding.btnNavCarSetup.setBackgroundColor(if (!isServiceHistory) activeBg else transparent)
    }

    private fun observeDatabase() {
        lifecycleScope.launch {
            db.serviceDao().observeAllServices().collect { records ->
                serviceAdapter.submitList(records)
                binding.tvTotalServiceCount.text = records.size.toString()

                val lastMileage = records.maxOfOrNull { it.mileageKm } ?: 0
                val nextMileage = InputValidator.calculateNextServiceMileage(lastMileage)
                binding.tvLastMileage.text = "${numberFormat.format(lastMileage)} km"
                binding.tvEstimatedNext.text = "${numberFormat.format(nextMileage)} km"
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

    private fun renderSetupProfile(profile: CarSetupProfile) {
        bindCorner(binding.cardFL, "FL", profile.frontLeft) { updated ->
            saveUpdatedCorner(profile.copy(frontLeft = updated))
        }
        bindCorner(binding.cardFR, "FR", profile.frontRight) { updated ->
            saveUpdatedCorner(profile.copy(frontRight = updated))
        }
        bindCorner(binding.cardRL, "RL", profile.rearLeft) { updated ->
            saveUpdatedCorner(profile.copy(rearLeft = updated))
        }
        bindCorner(binding.cardRR, "RR", profile.rearRight) { updated ->
            saveUpdatedCorner(profile.copy(rearRight = updated))
        }
    }

    private fun bindCorner(
        card: ItemCornerCardBinding,
        label: String,
        corner: CornerSetup,
        onSave: (CornerSetup) -> Unit
    ) {
        card.tvCornerTitle.text = label
        card.tvPressure.text = String.format(Locale.US, "Pressure: %.1f PSI", corner.coldPressurePsi)
        card.tvCamber.text = String.format(Locale.US, "Camber: %+.1f°", corner.camberDeg)
        card.tvToe.text = String.format(Locale.US, "Toe: %+.2f°", corner.toeDeg)
        card.tvDamper.text = "Damper: C ${corner.compressionClicks} / R ${corner.reboundClicks}"

        card.root.setOnClickListener {
            showCornerEditDialog(label, corner, onSave)
        }
    }

    private fun showCornerEditDialog(
        cornerLabel: String,
        current: CornerSetup,
        onSave: (CornerSetup) -> Unit
    ) {
        val layout = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        val etPsi = EditText(this).apply {
            hint = "Cold Pressure (PSI)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(current.coldPressurePsi.toString())
        }
        val etCamber = EditText(this).apply {
            hint = "Camber (deg, e.g. -2.8)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
            setText(current.camberDeg.toString())
        }
        val etToe = EditText(this).apply {
            hint = "Toe (deg, e.g. -0.05 or 0.12)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
            setText(current.toeDeg.toString())
        }
        val etComp = EditText(this).apply {
            hint = "Compression Clicks (from full stiff)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(current.compressionClicks.toString())
        }
        val etReb = EditText(this).apply {
            hint = "Rebound Clicks (from full stiff)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(current.reboundClicks.toString())
        }

        listOf(etPsi, etCamber, etToe, etComp, etReb).forEach { layout.addView(it) }

        AlertDialog.Builder(this)
            .setTitle("Edit $cornerLabel Setup")
            .setView(layout)
            .setPositiveButton("Save") { _, _ ->
                val updated = CornerSetup(
                    coldPressurePsi = etPsi.text.toString().toDoubleOrNull() ?: current.coldPressurePsi,
                    camberDeg = etCamber.text.toString().toDoubleOrNull() ?: current.camberDeg,
                    toeDeg = etToe.text.toString().toDoubleOrNull() ?: current.toeDeg,
                    compressionClicks = etComp.text.toString().toIntOrNull() ?: current.compressionClicks,
                    reboundClicks = etReb.text.toString().toIntOrNull() ?: current.reboundClicks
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

    private fun showAddServiceDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_add_service, null)
        val etMileage = dialogView.findViewById<EditText>(R.id.etMileage)
        val etServiceType = dialogView.findViewById<EditText>(R.id.etServiceType)
        val etCost = dialogView.findViewById<EditText>(R.id.etCost)
        val etNotes = dialogView.findViewById<EditText>(R.id.etNotes)

        AlertDialog.Builder(this)
            .setTitle("Log Car Service")
            .setView(dialogView)
            .setPositiveButton("Save Record") { _, _ ->
                lifecycleScope.launch {
                    val mileage = etMileage.text.toString().toIntOrNull() ?: -1
                    val type = etServiceType.text.toString().ifBlank { "General Service" }
                    val cost = etCost.text.toString().toDoubleOrNull() ?: 0.0
                    val notes = etNotes.text.toString()
                    val now = System.currentTimeMillis()
                    val prevMax = db.serviceDao().getMaxMileage()

                    when (val check = InputValidator.validateServiceEntry(mileage, prevMax, now, now, cost)) {
                        is ValidationResult.Valid -> {
                            db.serviceDao().insert(
                                ServiceRecord(
                                    mileageKm = mileage,
                                    dateMillis = now,
                                    serviceType = type,
                                    cost = cost,
                                    workshopNotes = notes
                                )
                            )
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
            setPadding(48, 24, 48, 24)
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
        frontLeft = CornerSetup(28.5, -2.8, -0.05, 8, 10),
        frontRight = CornerSetup(28.5, -2.8, -0.05, 8, 10),
        rearLeft = CornerSetup(28.5, -2.2, 0.12, 8, 10),
        rearRight = CornerSetup(28.5, -2.2, 0.12, 8, 10)
    )
}
