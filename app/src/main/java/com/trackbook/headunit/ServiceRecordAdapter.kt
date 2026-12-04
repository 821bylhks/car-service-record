package com.trackbook.headunit

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.trackbook.headunit.databinding.ItemServiceRecordBinding
import com.trackbook.headunit.model.ServiceRecord
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.*

class ServiceRecordAdapter(
    private val onEndCycleClick: (ServiceRecord) -> Unit,
    private val onPermanentDeleteClick: (ServiceRecord) -> Unit
) : ListAdapter<ServiceRecord, ServiceRecordAdapter.ViewHolder>(DIFF_CALLBACK) {

    private val dateFormatter = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())
    private val numberFormat = NumberFormat.getIntegerInstance(Locale.US)

    inner class ViewHolder(private val binding: ItemServiceRecordBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(item: ServiceRecord) {
            binding.tvRowMileage.text = "${numberFormat.format(item.mileageKm)} km"
            binding.tvRowDate.text = dateFormatter.format(Date(item.dateMillis))
            val label = if (item.serviceType.isBlank() || item.serviceType.equals(item.category, true)) {
                item.category
            } else {
                "${item.category} • ${item.serviceType}"
            }
            binding.tvRowServiceType.text = label
            binding.tvRowCost.text = String.format(Locale.US, "$%.2f", item.cost)

            val intervalInfo = "Interval: ${numberFormat.format(item.intervalKm)} km"
            val notesText = item.workshopNotes.ifBlank { "-" }
            binding.tvRowNotes.text = "$intervalInfo  |  Notes: $notesText"

            if (item.isEnded) {
                binding.btnMarkEnded.visibility = View.GONE
                binding.tvEndedBadge.visibility = View.VISIBLE
                binding.btnPermanentDelete.visibility = View.VISIBLE
                binding.btnPermanentDelete.setOnClickListener { onPermanentDeleteClick(item) }
            } else {
                binding.btnMarkEnded.visibility = View.VISIBLE
                binding.tvEndedBadge.visibility = View.GONE
                binding.btnPermanentDelete.visibility = View.GONE
                binding.btnMarkEnded.setOnClickListener { onEndCycleClick(item) }
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemServiceRecordBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    companion object {
        private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<ServiceRecord>() {
            override fun areItemsTheSame(oldItem: ServiceRecord, newItem: ServiceRecord) =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: ServiceRecord, newItem: ServiceRecord) =
                oldItem == newItem
        }
    }
}
