package com.brisbane.trainwidget.ui

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.brisbane.trainwidget.R
import com.brisbane.trainwidget.data.RailLineOption
import com.brisbane.trainwidget.data.RailRepository
import com.brisbane.trainwidget.data.Station
import com.brisbane.trainwidget.data.WidgetPrefs
import com.brisbane.trainwidget.databinding.ActivityConfigBinding
import com.brisbane.trainwidget.widget.TrainRefreshWorker
import com.brisbane.trainwidget.widget.TrainWidgetProvider
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

class WidgetConfigActivity : AppCompatActivity() {

    private lateinit var binding: ActivityConfigBinding
    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    private var allStations: List<Station> = emptyList()
    private var orderedStations: List<Station> = emptyList()
    private var selectedStationId: String = WidgetPrefs.DEFAULT_STATION_ID
    private var selectedDestinationId: String? = null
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
        selectedDestinationId = existing.destinationStationId
        selectedLineCodes.addAll(existing.selectedLineCodes)
        binding.switchShowSummary.isChecked = existing.showLineSummary
        if (existing.walkMinutes > 0) binding.etWalkMinutes.setText(existing.walkMinutes.toString())
        if (existing.carMinutes > 0) binding.etCarMinutes.setText(existing.carMinutes.toString())

        stationAdapter = StationPickerAdapter(selectedStationId) { station ->
            selectedStationId = station.id
            if (selectedDestinationId == station.id) selectedDestinationId = null
            stationAdapter.setSelected(station.id)
            updateStationLabels()
        }
        binding.rvStations.layoutManager = LinearLayoutManager(this)
        binding.rvStations.adapter = stationAdapter

        binding.btnConfigDestination.setOnClickListener { showDestinationDialog() }
        binding.btnConfigClearDest.setOnClickListener {
            selectedDestinationId = null
            updateStationLabels()
        }
        binding.btnConfigReverse.setOnClickListener {
            val dest = selectedDestinationId ?: return@setOnClickListener
            if (dest != selectedStationId) {
                selectedDestinationId = selectedStationId
                selectedStationId = dest
                stationAdapter.setSelected(selectedStationId)
                updateStationLabels()
            }
        }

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
            updateStationLabels()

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

    private fun updateStationLabels() {
        val byId = allStations.associateBy { it.id }
        val originName = byId[selectedStationId]?.name ?: "Central"
        binding.tvSelectedStation.text = "From: $originName"

        val destName = selectedDestinationId?.let { byId[it]?.name }
        if (destName != null) {
            binding.tvSelectedDestination.text = destName
            binding.tvSelectedDestination.setTextColor(getColor(R.color.text_primary))
            binding.btnConfigReverse.visibility = View.VISIBLE
            binding.btnConfigClearDest.visibility = View.VISIBLE
        } else {
            binding.tvSelectedDestination.text = getString(R.string.select_destination)
            binding.tvSelectedDestination.setTextColor(getColor(R.color.text_secondary))
            binding.btnConfigReverse.visibility = View.GONE
            binding.btnConfigClearDest.visibility = View.GONE
        }
    }

    private fun showDestinationDialog() {
        if (allStations.isEmpty()) return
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
            layoutManager = LinearLayoutManager(this@WidgetConfigActivity)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (360 * density).toInt(),
            )
        }
        container.addView(search)
        container.addView(listView)

        val candidates = allStations.filter { it.id != selectedStationId }
        val ordered = MainActivity.sortWithPopularFirst(candidates)

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.pick_destination_title))
            .setView(container)
            .setNeutralButton("Any destination") { _, _ ->
                selectedDestinationId = null
                updateStationLabels()
            }
            .setNegativeButton("Close", null)
            .create()

        val recentIds = WidgetPrefs.getRecentDestinationIds(this)
        val pickerAdapter = StationPickerAdapter(selectedDestinationId.orEmpty(), recentIds) { station ->
            WidgetPrefs.rememberDestination(this, station.id)
            selectedDestinationId = station.id
            dialog.dismiss()
            updateStationLabels()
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

    private fun saveAndFinish() {
        val config = WidgetPrefs.getWidgetConfig(this, appWidgetId).copy(
            stationId = selectedStationId,
            destinationStationId = selectedDestinationId?.takeIf { it != selectedStationId },
            selectedLineCodes = selectedLineCodes.toSet(),
            showLineSummary = binding.switchShowSummary.isChecked,
            walkMinutes = binding.etWalkMinutes.text.toString().toIntOrNull() ?: 0,
            carMinutes = binding.etCarMinutes.text.toString().toIntOrNull() ?: 0,
            linePage = 0,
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
