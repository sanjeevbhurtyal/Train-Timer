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
import com.brisbane.trainwidget.TrainApplication
import com.brisbane.trainwidget.data.FavouriteRoute
import com.brisbane.trainwidget.data.GtfsScheduleEngine
import com.brisbane.trainwidget.data.LineNextSummary
import com.brisbane.trainwidget.data.RailRepository
import com.brisbane.trainwidget.data.Station
import com.brisbane.trainwidget.data.StationBoard
import com.brisbane.trainwidget.data.WidgetPrefs
import com.brisbane.trainwidget.databinding.ActivityMainBinding
import com.brisbane.trainwidget.databinding.ItemStationBinding
import com.brisbane.trainwidget.widget.GtfsUpdateWorker
import com.brisbane.trainwidget.widget.TrainWidgetProvider
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val adapter = DepartureAdapter { binding.btnResetDepartures.visibility = View.VISIBLE }
    private var boardJob: Job? = null
    private val handler = Handler(Looper.getMainLooper())

    private var favouriteWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private var currentStationId: String = WidgetPrefs.DEFAULT_STATION_ID
    private var destinationStationId: String? = null
    private var selectedLineFilter: String? = null
    private val selectedLineCodes: Set<String>
        get() = selectedLineFilter?.split(",")?.toSet().orEmpty()

    private var allStations: List<Station> = emptyList()

    private val autoRefreshRunnable = object : Runnable {
        override fun run() {
            loadBoard(forceRefreshRt = false, silent = true, resetPage = false)
            handler.postDelayed(this, 30_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        GtfsUpdateWorker.schedulePeriodic(this)

        val state = savedInstanceState ?: intent.extras
        currentStationId = state?.getString(EXTRA_STATION_ID) ?: WidgetPrefs.getDefaultStationId(this)
        destinationStationId = state?.getString(EXTRA_DEST_STATION_ID)
            ?.takeIf { it.isNotEmpty() && it != currentStationId }
        selectedLineFilter = state?.getString(EXTRA_LINE_CODE)?.takeIf { it.isNotEmpty() }

        val dark = WidgetPrefs.isDarkMode(this)
        binding.btnTheme.setText(if (dark) R.string.light_mode else R.string.dark_mode)
        binding.btnTheme.contentDescription = getString(if (dark) R.string.switch_light else R.string.switch_dark)
        binding.btnTheme.tooltipText = binding.btnTheme.contentDescription
        binding.btnTheme.setOnClickListener {
            (application as TrainApplication).setDarkMode(!dark)
            TrainWidgetProvider.updateAllWidgets(applicationContext, allowNetwork = false)
        }

        adapter.previousLimit = savedInstanceState?.getInt(STATE_PREVIOUS_LIMIT) ?: 0
        adapter.limit = savedInstanceState?.getInt(STATE_LIMIT) ?: DeparturePage.DEFAULT_LIMIT
        if (adapter.previousLimit > 0 || adapter.limit > DeparturePage.DEFAULT_LIMIT) {
            binding.btnResetDepartures.visibility = View.VISIBLE
        }
        binding.btnResetDepartures.setOnClickListener { resetDepartures() }
        adapter.stateRestorationPolicy = RecyclerView.Adapter.StateRestorationPolicy.PREVENT_WHEN_EMPTY
        binding.rvDepartures.layoutManager = LinearLayoutManager(this)
        binding.rvDepartures.adapter = adapter

        binding.swipeRefresh.setColorSchemeColors(getColor(R.color.eucalyptus))
        binding.swipeRefresh.setProgressBackgroundColorSchemeColor(getColor(R.color.bg_surface_elevated))
        binding.swipeRefresh.setOnChildScrollUpCallback { _, _ -> binding.rvDepartures.canScrollVertically(-1) }
        binding.swipeRefresh.setOnRefreshListener {
            loadBoard(forceRefreshRt = true, silent = false, resetPage = false)
        }

        binding.stationHeaderButton.setOnClickListener { showStationPickerDialog(forDestination = false) }
        binding.btnMainDestination.setOnClickListener { showStationPickerDialog(forDestination = true) }
        binding.btnMainReverse.setOnClickListener {
            val dest = destinationStationId ?: return@setOnClickListener
            if (dest != currentStationId) {
                destinationStationId = currentStationId
                currentStationId = dest
                selectedLineFilter = null
                loadBoard(forceRefreshRt = false, silent = false)
            }
        }
        binding.btnMainClearDest.setOnClickListener {
            destinationStationId = null
            loadBoard(forceRefreshRt = false, silent = true)
        }
        binding.btnClearLineFilter.setOnClickListener {
            selectedLineFilter = null
            loadBoard(forceRefreshRt = false, silent = true)
        }
        binding.btnMainFavourite.setOnClickListener {
            val route = FavouriteRoute(currentStationId, destinationStationId ?: return@setOnClickListener)
            val updated = WidgetPrefs.getWidgetConfig(this, favouriteWidgetId).toggleFavourite(route)
            WidgetPrefs.saveWidgetConfig(this, updated)
            if (favouriteWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                TrainWidgetProvider.updateSingleWidget(applicationContext, favouriteWidgetId)
            }
            renderFavourites()
            if (route in updated.favourites) {
                binding.favouriteScroll.post { binding.favouriteScroll.fullScroll(View.FOCUS_RIGHT) }
            }
        }
        binding.btnPinWidget.setOnClickListener { requestPinWidget() }

        lifecycleScope.launch {
            allStations = RailRepository.getInstance(this@MainActivity).getMetadata().stations
            renderFavourites()
            loadBoard(forceRefreshRt = false, silent = false, resetPage = false)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_LIMIT, adapter.limit)
        outState.putInt(STATE_PREVIOUS_LIMIT, adapter.previousLimit)
        outState.putString(EXTRA_STATION_ID, currentStationId)
        outState.putString(EXTRA_DEST_STATION_ID, destinationStationId)
        outState.putString(EXTRA_LINE_CODE, selectedLineFilter)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val stationExtra = intent.getStringExtra(EXTRA_STATION_ID)
        val destExtra = intent.getStringExtra(EXTRA_DEST_STATION_ID)
        val lineExtra = intent.getStringExtra(EXTRA_LINE_CODE)
        if (!stationExtra.isNullOrEmpty()) {
            currentStationId = stationExtra
            destinationStationId = destExtra?.takeIf { it.isNotEmpty() && it != currentStationId }
            selectedLineFilter = lineExtra?.takeIf { it.isNotEmpty() }
            loadBoard(forceRefreshRt = false, silent = false)
        }
    }

    override fun onResume() {
        super.onResume()
        val ids = AppWidgetManager.getInstance(this)
            .getAppWidgetIds(ComponentName(this, TrainWidgetProvider::class.java))
        val source = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        favouriteWidgetId = ids.firstOrNull { it == source } ?: ids.firstOrNull() ?: AppWidgetManager.INVALID_APPWIDGET_ID
        renderFavourites()
        handler.removeCallbacks(autoRefreshRunnable)
        handler.postDelayed(autoRefreshRunnable, 30_000L)
    }

    override fun onPause() {
        handler.removeCallbacks(autoRefreshRunnable)
        super.onPause()
    }

    private fun resetDepartures() {
        adapter.reset()
        binding.btnResetDepartures.visibility = View.GONE
        binding.rvDepartures.scrollToPosition(0)
    }

    private fun loadBoard(forceRefreshRt: Boolean, silent: Boolean, resetPage: Boolean = true) {
        boardJob?.cancel()
        if (resetPage) {
            renderFavourites()
            resetDepartures()
        }
        if (!silent) binding.swipeRefresh.isRefreshing = true
        boardJob = lifecycleScope.launch {
            val repo = RailRepository.getInstance(this@MainActivity)
            // First show instant bundled timetable if first load
            if (!silent) {
                val quick = repo.getStationBoard(
                    stationId = currentStationId,
                    destinationStationId = destinationStationId,
                    selectedLineCodes = selectedLineCodes,
                    allowNetwork = false,
                )
                renderBoard(quick)
            }
            val board = repo.getStationBoard(
                stationId = currentStationId,
                destinationStationId = destinationStationId,
                selectedLineCodes = selectedLineCodes,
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
            if (board.isLiveFeed) getColor(R.color.status_live) else getColor(R.color.status_sched)
        )

        val dest = board.destinationStation
        if (dest != null) {
            binding.tvMainDestination.text = dest.name
            binding.tvMainDestination.setTextColor(getColor(R.color.text_primary))
            binding.tvMainDestPrefix.setTextColor(getColor(R.color.eucalyptus))
            binding.btnMainReverse.visibility = View.VISIBLE
            binding.btnMainClearDest.visibility = View.VISIBLE
        } else {
            binding.tvMainDestination.text = getString(R.string.select_destination)
            binding.tvMainDestination.setTextColor(getColor(R.color.text_secondary))
            binding.tvMainDestPrefix.setTextColor(getColor(R.color.text_tertiary))
            binding.btnMainReverse.visibility = View.GONE
            binding.btnMainClearDest.visibility = View.GONE
        }

        val filterActive = selectedLineFilter != null
        binding.btnClearLineFilter.visibility = if (filterActive) View.VISIBLE else View.GONE
        binding.tvDeparturesHeading.text = when {
            filterActive -> {
                val lineName = board.availableLines.firstOrNull { it.lineCode == selectedLineFilter }?.lineName
                    ?: selectedLineFilter
                "Upcoming · $lineName"
            }
            dest != null -> "Direct to ${dest.name}"
            else -> getString(R.string.upcoming_departures)
        }

        // Render "Next by line" summary chips
        binding.mainLineSummaryContainer.removeAllViews()
        for (summary in board.lineSummaries) {
            binding.mainLineSummaryContainer.addView(buildLineCard(summary))
        }

        adapter.submitList(board.departures, board.previousDepartures)
        if (board.departures.isEmpty() && board.previousDepartures.isEmpty()) {
            binding.tvMainEmpty.text = getString(
                if (dest != null) R.string.no_direct_departures else R.string.no_departures
            )
            binding.tvMainEmpty.visibility = View.VISIBLE
            binding.rvDepartures.visibility = View.GONE
        } else {
            binding.tvMainEmpty.visibility = View.GONE
            binding.rvDepartures.visibility = View.VISIBLE
        }
    }

    private fun renderFavourites() {
        if (allStations.isEmpty()) return
        val routes = WidgetPrefs.getWidgetConfig(this, favouriteWidgetId).favourites
        val current = destinationStationId?.let { FavouriteRoute(currentStationId, it) }
        val pinned = current in routes
        binding.btnMainFavourite.visibility = if (current == null) View.GONE else View.VISIBLE
        binding.btnMainFavourite.text = if (pinned) "★" else "☆"
        binding.btnMainFavourite.contentDescription = getString(
            if (pinned) R.string.remove_favourite else R.string.add_favourite
        )

        binding.favouriteScroll.visibility = if (routes.isEmpty()) View.GONE else View.VISIBLE
        binding.mainFavourites.removeAllViews()
        for (route in routes) {
            val from = allStations.firstOrNull { it.id == route.from } ?: continue
            val to = allStations.firstOrNull { it.id == route.to } ?: continue
            val chip = Chip(this).apply {
                text = getString(R.string.favourite_route, from.name, to.name)
                setChipBackgroundColorResource(if (route == current) R.color.bg_selected else R.color.bg_surface_elevated)
                setTextColor(getColor(R.color.eucalyptus))
                setOnClickListener {
                    currentStationId = route.from
                    destinationStationId = route.to
                    selectedLineFilter = null
                    loadBoard(forceRefreshRt = false, silent = false)
                }
            }
            binding.mainFavourites.addView(chip)
        }
    }

    private fun buildLineCard(summary: LineNextSummary): View {
        val density = resources.displayMetrics.density
        val padH = (12 * density).toInt()
        val padV = (9 * density).toInt()
        val isSelected = summary.lineCode in selectedLineCodes

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padH, padV, padH, padV)
            setBackgroundResource(if (isSelected) R.drawable.bg_chip_surface_selected else R.drawable.bg_chip_surface)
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
            textSize = 13f
            setTextColor(getColor(R.color.text_primary))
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
            setTextColor(
                if (summary.nextDeparture.minutesAway <= 2) getColor(R.color.status_live)
                else getColor(R.color.eucalyptus)
            )
            setPadding(0, (4 * density).toInt(), 0, 0)
        }

        card.addView(topRow)
        card.addView(mins)
        return card
    }

    private fun showStationPickerDialog(forDestination: Boolean) {
        val density = resources.displayMetrics.density
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * density).toInt(), (8 * density).toInt(), (16 * density).toInt(), 0)
        }
        val search = EditText(this).apply {
            hint = getString(R.string.search_stations_hint)
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.text_tertiary))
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

        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(if (forDestination) getString(R.string.pick_destination_title) else "Select Brisbane Station")
            .setView(container)
            .setNegativeButton("Close", null)
        if (forDestination && destinationStationId != null) {
            builder.setNeutralButton("Any destination") { _, _ ->
                destinationStationId = null
                loadBoard(forceRefreshRt = false, silent = false)
            }
        }
        val dialog = builder.create()

        val candidates = if (forDestination) allStations.filter { it.id != currentStationId } else allStations
        val ordered = sortWithPopularFirst(candidates)
        val initialSelected = if (forDestination) destinationStationId.orEmpty() else currentStationId
        val recentIds = if (forDestination) WidgetPrefs.getRecentDestinationIds(this) else emptyList()
        val pickerAdapter = StationPickerAdapter(initialSelected, recentIds) { station ->
            if (forDestination) {
                WidgetPrefs.rememberDestination(this, station.id)
                destinationStationId = station.id
                selectedLineFilter = null
            } else {
                currentStationId = station.id
                if (destinationStationId == station.id) destinationStationId = null
                selectedLineFilter = null
                WidgetPrefs.setDefaultStationId(this, station.id)
            }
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
                    else candidates.filter { it.name.lowercase().contains(q) }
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
        private const val STATE_LIMIT = "departure_limit"
        private const val STATE_PREVIOUS_LIMIT = "previous_departure_limit"
        const val EXTRA_STATION_ID = "extra_station_id"
        const val EXTRA_DEST_STATION_ID = "extra_dest_station_id"
        const val EXTRA_LINE_CODE = "extra_line_code"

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

internal fun List<Station>.withRecentDestinationsFirst(recentIds: List<String>): List<Station> {
    if (recentIds.isEmpty()) return this
    val recent = recentIds.mapNotNull { id -> firstOrNull { it.id == id } }
    return recent + filterNot { it.id in recentIds }
}

class StationPickerAdapter(
    private var selectedStationId: String,
    private val recentIds: List<String> = emptyList(),
    private val onSelect: (Station) -> Unit,
) : RecyclerView.Adapter<StationPickerAdapter.VH>() {

    private var items: List<Station> = emptyList()

    fun submitList(newItems: List<Station>) {
        items = newItems.withRecentDestinationsFirst(recentIds)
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
