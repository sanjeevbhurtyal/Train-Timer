package com.brisbane.trainwidget.ui

import android.appwidget.AppWidgetManager
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.brisbane.trainwidget.R
import com.brisbane.trainwidget.data.RailRepository
import com.brisbane.trainwidget.data.Station
import com.brisbane.trainwidget.data.WidgetPrefs
import com.brisbane.trainwidget.databinding.ActivityDestinationPickerBinding
import com.brisbane.trainwidget.widget.TrainWidgetProvider
import kotlinx.coroutines.launch

/**
 * Lightweight floating station picker launched directly from the home-screen widget's
 * destination pill so users can pick a destination station (or clear it) without leaving
 * their launcher context.
 */
class DestinationPickerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDestinationPickerBinding
    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private var originStationId: String = WidgetPrefs.DEFAULT_STATION_ID
    private var currentDestId: String? = null
    private var allCandidates: List<Station> = emptyList()
    private var orderedCandidates: List<Station> = emptyList()
    private lateinit var adapter: StationPickerAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        appWidgetId = intent?.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID,
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID

        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }

        binding = ActivityDestinationPickerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.92f).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
        )

        val config = WidgetPrefs.getWidgetConfig(this, appWidgetId)
        originStationId = config.stationId
        currentDestId = config.destinationStationId

        val recentIds = WidgetPrefs.getRecentDestinationIds(this)
        adapter = StationPickerAdapter(currentDestId.orEmpty(), recentIds) { station ->
            applyDestination(station.id)
        }
        binding.rvDestStations.layoutManager = LinearLayoutManager(this)
        binding.rvDestStations.adapter = adapter

        binding.btnPickerClose.setOnClickListener { finish() }
        binding.btnAnyDestination.setOnClickListener { applyDestination(null) }
        binding.btnAnyDestination.setBackgroundResource(
            if (currentDestId == null) R.drawable.bg_chip_surface_selected else R.drawable.bg_route_pill
        )

        binding.etSearchDest.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim().orEmpty().lowercase()
                adapter.submitList(
                    if (q.isEmpty()) orderedCandidates
                    else allCandidates.filter { it.name.lowercase().contains(q) }
                )
            }
        })

        lifecycleScope.launch {
            val meta = RailRepository.getInstance(this@DestinationPickerActivity).getMetadata()
            val originName = meta.stationById[originStationId]?.name ?: "Central"
            binding.tvPickerOrigin.text = "From: $originName"
            allCandidates = meta.stations.filter { it.id != originStationId }
            orderedCandidates = MainActivity.sortWithPopularFirst(allCandidates)
            adapter.submitList(orderedCandidates)
        }
    }

    private fun applyDestination(destStationId: String?) {
        val current = WidgetPrefs.getWidgetConfig(this, appWidgetId)
        val cleanDest = destStationId?.takeIf { it != current.stationId }
        val updated = current.copy(
            destinationStationId = cleanDest,
            // Reset line filter when changing destination so the user immediately sees
            // all services running between the chosen pair of stations.
            selectedLineCodes = if (cleanDest != current.destinationStationId) emptySet() else current.selectedLineCodes,
            linePage = 0,
        )
        if (cleanDest != null) WidgetPrefs.rememberDestination(this, cleanDest)
        WidgetPrefs.saveWidgetConfig(this, updated)
        TrainWidgetProvider.updateSingleWidget(this, appWidgetId, forceRefresh = false)
        finish()
    }
}
