package com.example.healthcollector

import android.app.Application
import com.google.android.material.color.DynamicColors

class HealthCollectorApp : Application() {
    override fun onCreate() {
        super.onCreate()
        DynamicColors.applyToActivitiesIfAvailable(this)
    }
}
