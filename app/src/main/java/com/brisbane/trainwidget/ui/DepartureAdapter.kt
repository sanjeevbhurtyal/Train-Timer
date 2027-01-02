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
import com.brisbane.trainwidget.databinding.WidgetLoadMoreBinding

internal class DeparturePage {
    var limit = DEFAULT_LIMIT
    var items: List<Departure> = emptyList()
    var previous: List<Departure> = emptyList()
    var previousLimit = 0
    val isExpanded get() = previousLimit > 0 || limit > DEFAULT_LIMIT
    private val hasHeader get() = previous.size > previousLimit
    private val firstUpcoming get() = minOf(previous.size, previousLimit) + if (hasHeader) 1 else 0
    val rowCount: Int get() = firstUpcoming + minOf(items.size, limit + 1)

    fun isHeader(position: Int) = position == 0 && hasHeader
    fun isFooter(position: Int) = position == firstUpcoming + limit && items.size > limit

    fun departureAt(position: Int): Departure? {
        if (isHeader(position) || isFooter(position)) return null
        val offset = position - firstUpcoming
        return if (offset < 0) previous.getOrNull(previous.size + offset) else items.getOrNull(offset)
    }

    fun reset() {
        previousLimit = 0
        limit = DEFAULT_LIMIT
    }

    fun loadPrevious() {
        previousLimit += PREVIOUS_PAGE_SIZE
    }

    fun loadMore() {
        limit += DepartureAdapter.PAGE_SIZE
    }

    companion object {
        const val DEFAULT_LIMIT = 4
        const val PREVIOUS_PAGE_SIZE = 4
    }
}

class DepartureAdapter(private val onExpanded: () -> Unit) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        const val PAGE_SIZE = 10
        private const val LOAD_MORE = 1
        private const val LOAD_PREVIOUS = 2
    }

    private val page = DeparturePage()

    var limit: Int
        get() = page.limit
        set(value) {
            page.limit = value
            notifyDataSetChanged()
        }

    var previousLimit: Int
        get() = page.previousLimit
        set(value) {
            page.previousLimit = value
            notifyDataSetChanged()
        }

    fun reset() {
        page.reset()
        notifyDataSetChanged()
    }

    fun submitList(newItems: List<Departure>, previous: List<Departure>) {
        page.previous = previous
        page.items = newItems
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        if (viewType == LOAD_MORE || viewType == LOAD_PREVIOUS) {
            val button = WidgetLoadMoreBinding.inflate(LayoutInflater.from(parent.context), parent, false).root.apply {
                isFocusable = true
                layoutParams.height = (48 * resources.displayMetrics.density).toInt()
                setText(if (viewType == LOAD_PREVIOUS) R.string.load_previous else R.string.load_more)
                setOnClickListener {
                    if (viewType == LOAD_PREVIOUS) {
                        page.loadPrevious()
                        onExpanded()
                        notifyDataSetChanged()
                        return@setOnClickListener
                    }
                    val footer = page.rowCount - 1
                    if (!page.isFooter(footer)) return@setOnClickListener
                    page.loadMore()
                    onExpanded()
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

    override fun getItemViewType(position: Int): Int = when {
        page.isHeader(position) -> LOAD_PREVIOUS
        page.isFooter(position) -> LOAD_MORE
        else -> 0
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (holder is ViewHolder) holder.bind(checkNotNull(page.departureAt(position)))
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
                    dep.minutesAway in 0..2 -> context.getColor(R.color.status_live)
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
