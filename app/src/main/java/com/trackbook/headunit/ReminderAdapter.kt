package com.trackbook.headunit

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.trackbook.headunit.databinding.ItemReminderCardBinding
import com.trackbook.headunit.domain.CategoryReminder
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs

class ReminderAdapter :
    ListAdapter<CategoryReminder, ReminderAdapter.ViewHolder>(DIFF_CALLBACK) {

    private val numberFormat = NumberFormat.getIntegerInstance(Locale.US)

    inner class ViewHolder(private val binding: ItemReminderCardBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(item: CategoryReminder) {
            val ctx = binding.root.context
            binding.tvReminderCategory.text = item.category
            binding.tvReminderMeta.text =
                "Last: ${numberFormat.format(item.lastMileageKm)} km  |  Interval: ${numberFormat.format(item.intervalKm)} km  |  Due: ${numberFormat.format(item.dueMileageKm)} km"

            val redColor = ContextCompat.getColor(ctx, R.color.accent_blue)
            val greenColor = ContextCompat.getColor(ctx, R.color.accent_green)

            val usedKm = (item.intervalKm - item.remainingKm).coerceAtLeast(0)
            val pct = ((usedKm.toFloat() / item.intervalKm.coerceAtLeast(1)) * 100f)
                .toInt()
                .coerceIn(0, 100)
            binding.progressLife.progress = pct

            if (item.isOverdue) {
                val over = numberFormat.format(abs(item.remainingKm))
                binding.tvReminderStatusBadge.text = "OVERDUE -$over km"
                binding.tvReminderStatusBadge.setTextColor(redColor)
                binding.progressLife.progressTintList = ColorStateList.valueOf(redColor)
            } else {
                val left = numberFormat.format(item.remainingKm)
                binding.tvReminderStatusBadge.text = "$left km left"
                binding.tvReminderStatusBadge.setTextColor(greenColor)
                binding.progressLife.progressTintList = ColorStateList.valueOf(greenColor)
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemReminderCardBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    companion object {
        private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<CategoryReminder>() {
            override fun areItemsTheSame(oldItem: CategoryReminder, newItem: CategoryReminder) =
                oldItem.category == newItem.category

            override fun areContentsTheSame(oldItem: CategoryReminder, newItem: CategoryReminder) =
                oldItem == newItem
        }
    }
}
