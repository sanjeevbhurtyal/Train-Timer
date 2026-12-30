package com.brisbane.trainwidget

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import com.brisbane.trainwidget.data.WidgetPrefs

class TrainApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        applyTheme(WidgetPrefs.isDarkMode(this))
    }

    fun setDarkMode(dark: Boolean) {
        WidgetPrefs.setDarkMode(this, dark)
        applyTheme(dark)
    }

    private fun applyTheme(dark: Boolean) {
        AppCompatDelegate.setDefaultNightMode(
            if (dark) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        )
    }
}
