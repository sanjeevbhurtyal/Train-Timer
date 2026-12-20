package com.brisbane.trainwidget.ui

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.brisbane.trainwidget.data.RailLineOption
import com.brisbane.trainwidget.data.RailRepository
import com.brisbane.trainwidget.data.Station
import com.brisbane.trainwidget.data.WidgetConfig
import com.brisbane.trainwidget.data.WidgetPrefs
import com.brisbane.trainwidget.databinding.ActivityConfigBinding
import com.brisbane.trainwidget.widget.TrainRefreshWorker
import com.brisbane.trainwidget.widget.TrainWidgetProvider
import com.google.android.material.chip.Chip
import kotlinx.coroutines.launch

class WidgetConfigActivity : AppCompatActivity() {

    private lateinit var binding: ActivityConfigBinding
    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    private var allStations: List<Station> = emptyList()
    private var orderedStations: List<Station> = emptyList()
    private var selectedStationId: String = WidgetPrefs.DEFAULT_STATION_ID
    private val selectedLineCodes = mutableSetOf<String>()

    private lateinit var stationAdapter: StationPickerAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)

        appWidgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID,
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID

        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }

        binding = ActivityConfigBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val existing = WidgetPrefs.getWidgetConfig(this, appWidgetId)
        selectedStationId = existing.stationId
        selectedLineCodes.addAll(existing.selectedLineCodes)
        binding.switchShowSummary.isChecked = existing.showLineSummary

        stationAdapter = StationPickerAdapter(selectedStationId) { station ->
            selectedStationId = station.id
            stationAdapter.setSelected(station.id)
            binding.tvSelectedStation.text = "Station: ${station.name}"
        }
        binding.rvStations.layoutManager = LinearLayoutManager(this)
        binding.rvStations.adapter = stationAdapter

        binding.etSearchStation.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim().orEmpty().lowercase()
                stationAdapter.submitList(
                    if (q.isEmpty()) orderedStations
                    else allStations.filter { it.name.lowercase().contains(q) }
                )
            }
        })

        binding.btnSaveConfig.setOnClickListener { saveAndFinish() }

        lifecycleScope.launch {
            val meta = RailRepository.getInstance(this@WidgetConfigActivity).getMetadata()
            allStations = meta.stations
            orderedStations = MainActivity.sortWithPopularFirst(allStations)
            stationAdapter.submitList(orderedStations)
            val currentName = meta.stationById[selectedStationId]?.name ?: "Central"
            binding.tvSelectedStation.text = "Station: $currentName"

            val lines = meta.routes
                .distinctBy { it.lineCode }
                .map { RailLineOption(it.lineCode, it.lineName, it.colorHex, it.textColorHex) }
                .sortedBy { it.lineName }
            populateLineChips(lines)
        }
    }

    private fun populateLineChips(lines: List<RailLineOption>) {
        binding.lineFilterChipGroup.removeAllViews()
        for (line in lines) {
            val chip = Chip(this).apply {
                text = line.lineName
                isCheckable = true
                isChecked = line.lineCode in selectedLineCodes
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selectedLineCodes.add(line.lineCode)
                    else selectedLineCodes.remove(line.lineCode)
                }
            }
            binding.lineFilterChipGroup.addView(chip)
        }
    }

    private fun saveAndFinish() {
        val config = WidgetConfig(
            appWidgetId = appWidgetId,
            stationId = selectedStationId,
            selectedLineCodes = selectedLineCodes.toSet(),
            showLineSummary = binding.switchShowSummary.isChecked,
        )
        WidgetPrefs.saveWidgetConfig(this, config)
        WidgetPrefs.setDefaultStationId(this, selectedStationId)

        TrainRefreshWorker.schedulePeriodic(this)
        TrainWidgetProvider.updateSingleWidget(this, appWidgetId, forceRefresh = false)

        val resultIntent = Intent().apply {
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        }
        setResult(RESULT_OK, resultIntent)
        finish()
    }
}
