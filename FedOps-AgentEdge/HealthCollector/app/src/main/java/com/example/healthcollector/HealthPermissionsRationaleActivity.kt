package com.example.healthcollector

import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity

class HealthPermissionsRationaleActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(48, 48, 48, 48)
        }
        val title = TextView(this).apply {
            text = "SBA HealthCollector Data Access"
            textSize = 22f
        }
        val body = TextView(this).apply {
            text = "SBA HealthCollector reads user-approved Health Connect data such as body measurements, activity, sleep, vitals, nutrition, and cycle tracking records. The data is stored in the app database for health summaries and downstream model inputs."
            textSize = 16f
            setPadding(0, 24, 0, 0)
        }

        root.addView(title)
        root.addView(body)
        setContentView(root)
    }
}
