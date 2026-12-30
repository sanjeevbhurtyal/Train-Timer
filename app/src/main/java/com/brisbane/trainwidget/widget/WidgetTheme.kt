package com.brisbane.trainwidget.widget

import android.content.Context
import android.widget.RemoteViews
import com.brisbane.trainwidget.R
import com.brisbane.trainwidget.data.WidgetPrefs

// The launcher inflates RemoteViews with its own night mode. Send explicit colours and drawables.
internal class WidgetTheme(val context: Context, val dark: Boolean = WidgetPrefs.isDarkMode(context)) {
    val layout = if (dark) R.layout.widget_train_schedule_dark else R.layout.widget_train_schedule
    val accent = context.getColor(if (dark) R.color.widget_dark_accent else R.color.widget_light_accent)
    val surface = context.getColor(if (dark) R.color.widget_dark_surface else R.color.widget_light_surface)
    val primary = context.getColor(if (dark) R.color.widget_dark_primary else R.color.widget_light_primary)
    val secondary = context.getColor(if (dark) R.color.widget_dark_secondary else R.color.widget_light_secondary)
    val tertiary = context.getColor(if (dark) R.color.widget_dark_tertiary else R.color.widget_light_tertiary)
    val sync = context.getColor(if (dark) R.color.widget_dark_sync else R.color.widget_light_sync)
    val live = context.getColor(if (dark) R.color.widget_dark_live else R.color.widget_light_live)
    val scheduled = context.getColor(if (dark) R.color.widget_dark_scheduled else R.color.widget_light_scheduled)
    val late = context.getColor(if (dark) R.color.widget_dark_late else R.color.widget_light_late)
    val cancelled = context.getColor(if (dark) R.color.widget_dark_cancelled else R.color.widget_light_cancelled)
    val divider = context.getColor(if (dark) R.color.widget_dark_divider else R.color.widget_light_divider)
    val pill = if (dark) R.drawable.widget_dark_pill else R.drawable.widget_light_pill
    val selected = if (dark) R.drawable.widget_dark_selected else R.drawable.widget_light_selected

    fun applyTo(views: RemoteViews) {
        val card = if (dark) R.drawable.widget_dark_card else R.drawable.widget_light_card
        views.setInt(R.id.widgetRoot, "setBackgroundResource", card)
        for (id in intArrayOf(R.id.widgetStatus, R.id.btnSelectDestination, R.id.btnFavourite,
            R.id.btnReverseDirection, R.id.btnClearDestination, R.id.btnLinePrev, R.id.btnLineNext)) {
            views.setInt(id, "setBackgroundResource", pill)
        }

        views.setTextViewText(R.id.btnWidgetTheme, context.getString(if (dark) R.string.light_mode else R.string.dark_mode))
        views.setContentDescription(
            R.id.btnWidgetTheme,
            context.getString(if (dark) R.string.switch_light else R.string.switch_dark),
        )
        views.setInt(R.id.btnWidgetTheme, "setBackgroundResource", pill)
        views.setTextColor(R.id.btnWidgetTheme, accent)
        views.setTextColor(R.id.tvStationName, primary)
        for (id in intArrayOf(R.id.tvSubtitle, R.id.tvUpdatedAt, R.id.tvLinePage, R.id.tvEmptyState)) {
            views.setTextColor(id, secondary)
        }
        for (id in intArrayOf(R.id.widgetLinesLabel, R.id.tvDeparturesHeader)) {
            views.setTextColor(id, tertiary)
        }
        for (id in intArrayOf(R.id.btnFavourite, R.id.walkCountdown, R.id.carCountdown)) {
            views.setTextColor(id, accent)
        }
        for (id in intArrayOf(R.id.widgetTrainIcon, R.id.btnReverseDirection)) {
            views.setInt(id, "setColorFilter", accent)
        }
        for (id in intArrayOf(R.id.btnConfig, R.id.btnRefresh, R.id.widgetDropDown,
            R.id.btnClearDestination, R.id.btnLinePrev, R.id.btnLineNext,
            R.id.btnFavouritePrev, R.id.btnFavouriteNext)) {
            views.setInt(id, "setColorFilter", secondary)
        }
    }
}
