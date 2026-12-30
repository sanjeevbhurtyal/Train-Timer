package com.brisbane.trainwidget.ui

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.brisbane.trainwidget.R
import com.brisbane.trainwidget.data.Departure
import com.brisbane.trainwidget.data.GtfsScheduleEngine
import com.brisbane.trainwidget.databinding.ItemDepartureBinding
import com.google.android.material.button.MaterialButton

internal class DeparturePage {
    var limit = DepartureAdapter.PAGE_SIZE
    var items: List<Departure> = emptyList()
    val rowCount: Int get() = minOf(items.size, limit + 1)
    fun isFooter(position: Int) = position == limit && items.size > limit
    fun loadMore() {
        limit += DepartureAdapter.PAGE_SIZE
    }
}

class DepartureAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        const val PAGE_SIZE = 10
        private const val LOAD_MORE = 1
    }

    private val page = DeparturePage()

    var limit: Int
        get() = page.limit
        set(value) {
            page.limit = value
            notifyDataSetChanged()
        }

    fun submitList(newItems: List<Departure>) {
        page.items = newItems
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        if (viewType == LOAD_MORE) {
            val button = MaterialButton(parent.context).apply {
                setText(R.string.load_more)
                setOnClickListener {
                    val footer = page.limit
                    if (!page.isFooter(footer)) return@setOnClickListener
                    page.loadMore()
                    notifyItemChanged(footer)
                    notifyItemRangeInserted(footer + 1, page.rowCount - footer - 1)
                }
            }
            return object : RecyclerView.ViewHolder(button) {}
        }
        val binding = ItemDepartureBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun getItemCount(): Int = page.rowCount

    override fun getItemViewType(position: Int): Int = if (page.isFooter(position)) LOAD_MORE else 0

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (holder is ViewHolder) holder.bind(page.items[position])
    }

    class ViewHolder(private val binding: ItemDepartureBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(dep: Departure) {
            val context = binding.root.context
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
                    dep.isCancelled -> context.getColor(R.color.status_cancelled)
                    dep.minutesAway <= 2 -> context.getColor(R.color.status_live)
                    dep.isLive && dep.delaySeconds >= 180 -> context.getColor(R.color.status_late)
                    else -> context.getColor(R.color.text_primary)
                }
            )

            binding.tvItemStatus.text = when {
                dep.isCancelled -> "Cancelled"
                dep.isLive -> "Live"
                else -> "Scheduled"
            }
            binding.tvItemStatus.setTextColor(
                when {
                    dep.isCancelled -> context.getColor(R.color.status_cancelled)
                    dep.isLive -> context.getColor(R.color.status_live)
                    else -> context.getColor(R.color.text_secondary)
                }
            )
        }
    }
}
