package com.brisbane.trainwidget.ui

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.brisbane.trainwidget.data.Departure
import com.brisbane.trainwidget.data.GtfsScheduleEngine
import com.brisbane.trainwidget.databinding.ItemDepartureBinding

class DepartureAdapter : RecyclerView.Adapter<DepartureAdapter.ViewHolder>() {

    private var items: List<Departure> = emptyList()

    fun submitList(newItems: List<Departure>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemDepartureBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position])
    }

    class ViewHolder(private val binding: ItemDepartureBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(dep: Departure) {
            val bg = try { Color.parseColor(dep.lineColorHex) } catch (_: Exception) { Color.parseColor("#1E6BB8") }
            val fg = try { Color.parseColor(dep.lineTextColorHex) } catch (_: Exception) { Color.WHITE }

            val pill = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 16f
                setColor(bg)
            }
            binding.tvItemLineCode.background = pill
            binding.tvItemLineCode.text = dep.lineCode
            binding.tvItemLineCode.setTextColor(fg)

            binding.tvItemDestination.text = if (dep.headsign.equals(dep.lineName, ignoreCase = true)) {
                dep.lineName
            } else {
                "${dep.headsign} (${dep.lineName})"
            }

            val meta = mutableListOf<String>()
            if (dep.platform.isNotEmpty()) meta.add("Platform ${dep.platform}")
            meta.add(dep.routeShort)
            meta.add(GtfsScheduleEngine.formatTime(dep.predictedEpochSec))
            if (dep.isCancelled) {
                meta.add("Cancelled")
            } else if (dep.isLive && dep.delaySeconds >= 60) {
                meta.add("+${dep.delaySeconds / 60} min late")
            } else if (dep.isLive && dep.delaySeconds <= -60) {
                meta.add("${dep.delaySeconds / 60} min early")
            }
            binding.tvItemMeta.text = meta.joinToString(" · ")

            binding.tvItemMinutes.text = dep.minutesLabel()
            binding.tvItemMinutes.setTextColor(
                when {
                    dep.isCancelled -> Color.parseColor("#F87171")
                    dep.minutesAway <= 2 -> Color.parseColor("#4ADE80")
                    dep.isLive && dep.delaySeconds >= 180 -> Color.parseColor("#FB923C")
                    else -> Color.parseColor("#F8FAFC")
                }
            )

            binding.tvItemStatus.text = when {
                dep.isCancelled -> "CANCELLED"
                dep.isLive -> "LIVE"
                else -> "SCHEDULED"
            }
            binding.tvItemStatus.setTextColor(
                when {
                    dep.isCancelled -> Color.parseColor("#F87171")
                    dep.isLive -> Color.parseColor("#4ADE80")
                    else -> Color.parseColor("#94A3B8")
                }
            )
        }
    }
}
