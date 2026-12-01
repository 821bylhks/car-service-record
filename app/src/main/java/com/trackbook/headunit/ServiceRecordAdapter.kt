package com.trackbook.headunit

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.trackbook.headunit.databinding.ItemServiceRecordBinding
import com.trackbook.headunit.model.ServiceRecord
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.*

class ServiceRecordAdapter :
    ListAdapter<ServiceRecord, ServiceRecordAdapter.ViewHolder>(DIFF_CALLBACK) {

    private val dateFormatter = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())
    private val numberFormat = NumberFormat.getIntegerInstance(Locale.US)

    inner class ViewHolder(private val binding: ItemServiceRecordBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(item: ServiceRecord) {
            binding.tvRowMileage.text = "${numberFormat.format(item.mileageKm)} km"
            binding.tvRowDate.text = dateFormatter.format(Date(item.dateMillis))
            binding.tvRowServiceType.text = item.serviceType
            binding.tvRowCost.text = String.format(Locale.US, "$%.2f", item.cost)
            binding.tvRowNotes.text = "Workshop/Notes: ${item.workshopNotes.ifBlank { "-" }}"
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
