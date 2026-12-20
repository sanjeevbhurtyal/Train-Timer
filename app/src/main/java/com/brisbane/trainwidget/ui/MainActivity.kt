package com.brisbane.trainwidget.ui

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.brisbane.trainwidget.R
import com.brisbane.trainwidget.data.GtfsScheduleEngine
import com.brisbane.trainwidget.data.LineNextSummary
import com.brisbane.trainwidget.data.RailRepository
import com.brisbane.trainwidget.data.Station
import com.brisbane.trainwidget.data.StationBoard
import com.brisbane.trainwidget.data.WidgetPrefs
import com.brisbane.trainwidget.databinding.ActivityMainBinding
import com.brisbane.trainwidget.databinding.ItemStationBinding
import com.brisbane.trainwidget.widget.TrainWidgetProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val adapter = DepartureAdapter()
    private val handler = Handler(Looper.getMainLooper())

    private var currentStationId: String = WidgetPrefs.DEFAULT_STATION_ID
    private var selectedLineFilter: String? = null
    private var allStations: List<Station> = emptyList()

    private val autoRefreshRunnable = object : Runnable {
        override fun run() {
            loadBoard(forceRefreshRt = false, silent = true)
            handler.postDelayed(this, 30_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        currentStationId = intent.getStringExtra(EXTRA_STATION_ID)
            ?: WidgetPrefs.getDefaultStationId(this)

        binding.rvDepartures.layoutManager = LinearLayoutManager(this)
        binding.rvDepartures.adapter = adapter

        binding.swipeRefresh.setColorSchemeColors(Color.parseColor("#FFC425"))
        binding.swipeRefresh.setProgressBackgroundColorSchemeColor(Color.parseColor("#1C2635"))
        binding.swipeRefresh.setOnRefreshListener {
            loadBoard(forceRefreshRt = true, silent = false)
        }

        binding.stationHeaderButton.setOnClickListener { showStationPickerDialog() }
        binding.btnClearLineFilter.setOnClickListener {
            selectedLineFilter = null
            loadBoard(forceRefreshRt = false, silent = true)
        }
        binding.btnPinWidget.setOnClickListener { requestPinWidget() }

        lifecycleScope.launch {
            allStations = RailRepository.getInstance(this@MainActivity).getMetadata().stations
            loadBoard(forceRefreshRt = false, silent = false)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val stationExtra = intent.getStringExtra(EXTRA_STATION_ID)
        if (!stationExtra.isNullOrEmpty() && stationExtra != currentStationId) {
            currentStationId = stationExtra
            selectedLineFilter = null
            loadBoard(forceRefreshRt = false, silent = false)
        }
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(autoRefreshRunnable)
        handler.postDelayed(autoRefreshRunnable, 30_000L)
    }

    override fun onPause() {
        handler.removeCallbacks(autoRefreshRunnable)
        super.onPause()
    }

    private fun loadBoard(forceRefreshRt: Boolean, silent: Boolean) {
        if (!silent) binding.swipeRefresh.isRefreshing = true
        lifecycleScope.launch {
            val repo = RailRepository.getInstance(this@MainActivity)
            // First show instant bundled timetable if first load
            if (!silent) {
                val quick = repo.getStationBoard(
                    stationId = currentStationId,
                    selectedLineCodes = selectedLineFilter?.let { setOf(it) } ?: emptySet(),
                    allowNetwork = false,
                )
                renderBoard(quick)
            }
            val board = repo.getStationBoard(
                stationId = currentStationId,
                selectedLineCodes = selectedLineFilter?.let { setOf(it) } ?: emptySet(),
                forceRefreshRt = forceRefreshRt,
                allowNetwork = true,
            )
            renderBoard(board)
            binding.swipeRefresh.isRefreshing = false
        }
    }

    private fun renderBoard(board: StationBoard) {
        binding.tvMainStation.text = "${board.station.name} ▾"
        val timeText = GtfsScheduleEngine.formatTime(board.generatedEpochSec)
        val statusText = when {
            board.statusMessage != null -> "${board.statusMessage} • $timeText"
            board.isLiveFeed -> "Live Translink updates • $timeText"
            else -> "Scheduled timetable • $timeText"
        }
        binding.tvMainStatus.text = statusText
        binding.tvMainStatus.setTextColor(
            if (board.isLiveFeed) Color.parseColor("#4ADE80") else Color.parseColor("#FBBF24")
        )

        val filterActive = selectedLineFilter != null
        binding.btnClearLineFilter.visibility = if (filterActive) View.VISIBLE else View.GONE
        binding.tvDeparturesHeading.text = if (filterActive) {
            val lineName = board.availableLines.firstOrNull { it.lineCode == selectedLineFilter }?.lineName
                ?: selectedLineFilter
            "UPCOMING • ${lineName?.uppercase()}"
        } else {
            getString(R.string.upcoming_departures)
        }

        // Render "Next by line" summary chips
        binding.mainLineSummaryContainer.removeAllViews()
        for (summary in board.lineSummaries) {
            binding.mainLineSummaryContainer.addView(buildLineCard(summary))
        }

        val items = board.departures.take(40)
        if (items.isEmpty()) {
            binding.tvMainEmpty.visibility = View.VISIBLE
            binding.rvDepartures.visibility = View.GONE
        } else {
            binding.tvMainEmpty.visibility = View.GONE
            binding.rvDepartures.visibility = View.VISIBLE
            adapter.submitList(items)
        }
    }

    private fun buildLineCard(summary: LineNextSummary): View {
        val density = resources.displayMetrics.density
        val padH = (12 * density).toInt()
        val padV = (9 * density).toInt()
        val isSelected = selectedLineFilter == summary.lineCode

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 14 * density
                setColor(if (isSelected) Color.parseColor("#243349") else Color.parseColor("#141C27"))
                setStroke(
                    (if (isSelected) 2 else 1) * density.toInt().coerceAtLeast(1),
                    if (isSelected) Color.parseColor("#FFC425") else Color.parseColor("#263244"),
                )
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginEnd = (8 * density).toInt()
            }
            setOnClickListener {
                selectedLineFilter = if (selectedLineFilter == summary.lineCode) null else summary.lineCode
                loadBoard(forceRefreshRt = false, silent = true)
            }
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }

        val bg = try { Color.parseColor(summary.colorHex) } catch (_: Exception) { Color.parseColor("#1E6BB8") }
        val fg = try { Color.parseColor(summary.textColorHex) } catch (_: Exception) { Color.WHITE }

        val badge = TextView(this).apply {
            text = summary.lineCode
            textSize = 10f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(fg)
            gravity = android.view.Gravity.CENTER
            setPadding((6 * density).toInt(), (2 * density).toInt(), (6 * density).toInt(), (2 * density).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 6 * density
                setColor(bg)
            }
        }

        val name = TextView(this).apply {
            text = summary.lineName
            textSize = 12f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.parseColor("#F8FAFC"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = (6 * density).toInt()
            }
        }

        topRow.addView(badge)
        topRow.addView(name)

        val mins = TextView(this).apply {
            val nextLabel = summary.nextDeparture.minutesLabel()
            text = if (summary.followingMinutes != null) {
                "$nextLabel  •  then ${summary.followingMinutes}m"
            } else {
                nextLabel
            }
            textSize = 13f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(
                if (summary.nextDeparture.minutesAway <= 2) Color.parseColor("#4ADE80")
                else Color.parseColor("#FFC425")
            )
            setPadding(0, (4 * density).toInt(), 0, 0)
        }

        card.addView(topRow)
        card.addView(mins)
        return card
    }

    private fun showStationPickerDialog() {
        val density = resources.displayMetrics.density
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * density).toInt(), (8 * density).toInt(), (16 * density).toInt(), 0)
        }
        val search = EditText(this).apply {
            hint = getString(R.string.search_stations_hint)
            setTextColor(Color.parseColor("#F8FAFC"))
            setHintTextColor(Color.parseColor("#64748B"))
        }
        val listView = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (380 * density).toInt(),
            )
        }
        container.addView(search)
        container.addView(listView)

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Select Brisbane Station")
            .setView(container)
            .setNegativeButton("Close", null)
            .create()

        val ordered = sortWithPopularFirst(allStations)
        val pickerAdapter = StationPickerAdapter(currentStationId) { station ->
            currentStationId = station.id
            selectedLineFilter = null
            WidgetPrefs.setDefaultStationId(this, station.id)
            dialog.dismiss()
            loadBoard(forceRefreshRt = false, silent = false)
        }
        pickerAdapter.submitList(ordered)
        listView.adapter = pickerAdapter

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim().orEmpty().lowercase()
                pickerAdapter.submitList(
                    if (q.isEmpty()) ordered
                    else allStations.filter { it.name.lowercase().contains(q) }
                )
            }
        })

        dialog.show()
    }

    private fun requestPinWidget() {
        val manager = AppWidgetManager.getInstance(this)
        val provider = ComponentName(this, TrainWidgetProvider::class.java)
        if (manager.isRequestPinAppWidgetSupported) {
            WidgetPrefs.setDefaultStationId(this, currentStationId)
            manager.requestPinAppWidget(provider, null, null)
        } else {
            Toast.makeText(
                this,
                "Long-press your home screen → Widgets → Brisbane Train Times",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    companion object {
        const val EXTRA_STATION_ID = "extra_station_id"

        val POPULAR_STATION_IDS = listOf(
            "place_censta", // Central
            "place_romsta", // Roma Street
            "place_forsta", // Fortitude Valley
            "place_bowsta", // Bowen Hills
            "place_sousta", // South Brisbane
            "place_sbasta", // South Bank
            "place_parsta", // Boggo Road
            "place_indsta", // Indooroopilly
            "place_egjsta", // Eagle Junction
            "place_milsta", // Milton
            "place_twgsta", // Toowong
            "place_intsta", // International Airport
            "place_domsta", // Domestic Airport
            "place_clesta", // Cleveland
            "place_beesta", // Beenleigh
            "place_cabstn", // Caboolture
            "place_ipssta", // Ipswich
            "place_shnsta", // Shorncliffe
            "place_varsta", // Varsity Lakes
        )

        fun sortWithPopularFirst(stations: List<Station>): List<Station> {
            val rank = POPULAR_STATION_IDS.withIndex().associate { (i, id) -> id to i }
            return stations.sortedWith(
                compareBy<Station> { rank[it.id] ?: Int.MAX_VALUE }.thenBy { it.name.lowercase() }
            )
        }
    }
}

class StationPickerAdapter(
    private var selectedStationId: String,
    private val onSelect: (Station) -> Unit,
) : RecyclerView.Adapter<StationPickerAdapter.VH>() {

    private var items: List<Station> = emptyList()

    fun submitList(newItems: List<Station>) {
        items = newItems
        notifyDataSetChanged()
    }

    fun setSelected(stationId: String) {
        selectedStationId = stationId
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemStationBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val station = items[position]
        holder.binding.tvStationItemName.text = station.name
        holder.binding.tvStationItemSelected.visibility =
            if (station.id == selectedStationId) View.VISIBLE else View.GONE
        holder.binding.root.setOnClickListener { onSelect(station) }
    }

    class VH(val binding: ItemStationBinding) : RecyclerView.ViewHolder(binding.root)
}
