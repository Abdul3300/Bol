package com.example.appguard

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.appguard.databinding.ItemAppBinding

class AppAdapter(
    private val onBlockToggled: (AppEntry, Boolean) -> Unit,
    private val onHardFreezeToggled: (AppEntry, Boolean) -> Unit,
    private val onOpenAppInfo: (AppEntry) -> Unit
) : ListAdapter<AppEntry, AppAdapter.AppViewHolder>(DiffCallback) {

    var isDeviceOwnerMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                notifyDataSetChanged()
            }
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppViewHolder {
        val binding = ItemAppBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return AppViewHolder(binding)
    }

    override fun onBindViewHolder(holder: AppViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class AppViewHolder(
        private val binding: ItemAppBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: AppEntry) {
            binding.ivAppIcon.setImageDrawable(item.icon)
            binding.tvAppName.text = item.appName
            binding.tvPackageName.text = item.packageName

            val hasRisks = item.riskFlags.isNotEmpty()
            binding.riskBadgeContainer.isVisible = hasRisks
            if (hasRisks) {
                binding.tvRiskBadge.text = item.riskFlags.joinToString("  •  ")
            }

            // Detach listener before setting checked state to avoid recycled callback triggers.
            binding.switchBlock.setOnCheckedChangeListener(null)
            binding.switchBlock.isChecked = item.isBlocked
            binding.switchBlock.setOnCheckedChangeListener { _, isChecked ->
                onBlockToggled(item, isChecked)
            }

            binding.hardFreezeContainer.isVisible = isDeviceOwnerMode
            binding.spacerNoFreeze.isVisible = !isDeviceOwnerMode
            binding.switchHardFreeze.setOnCheckedChangeListener(null)
            if (isDeviceOwnerMode) {
                binding.switchHardFreeze.isChecked = item.isHardFrozen
                binding.switchHardFreeze.setOnCheckedChangeListener { _, isChecked ->
                    onHardFreezeToggled(item, isChecked)
                }
            }

            binding.btnAppInfo.setOnClickListener {
                onOpenAppInfo(item)
            }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<AppEntry>() {
        override fun areItemsTheSame(oldItem: AppEntry, newItem: AppEntry): Boolean =
            oldItem.packageName == newItem.packageName

        override fun areContentsTheSame(oldItem: AppEntry, newItem: AppEntry): Boolean =
            oldItem.appName == newItem.appName &&
                oldItem.isBlocked == newItem.isBlocked &&
                oldItem.isHardFrozen == newItem.isHardFrozen &&
                oldItem.riskFlags == newItem.riskFlags &&
                oldItem.hasActiveHighRisk == newItem.hasActiveHighRisk
    }
}
