package com.example.healthcollector.agent

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.example.healthcollector.database.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray

/** Minimal HealthCollector-side test UI using the first stored real ECG beat. */
class EcgAgentTestActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            var status by remember { mutableStateOf("Ready to call SBA ECG Agent") }
            var busy by remember { mutableStateOf(false) }
            Column(Modifier.fillMaxSize().padding(24.dp)) {
                Text("HealthCollector → SBA ECG Agent")
                Button(enabled = !busy, onClick = {
                    lifecycleScope.launch {
                        busy = true
                        status = "Loading first local ECG beat..."
                        try {
                            val signal = withContext(Dispatchers.IO) {
                                val records = AppDatabase.getInstance(applicationContext).ecgBeatDao().getAll()
                                require(records.isNotEmpty()) { "No ECG beat data in HealthCollector" }
                                val arr = JSONArray(records.first().signalJson)
                                require(arr.length() == 256) { "ECG beat must have 256 samples" }
                                FloatArray(256) { index -> arr.getDouble(index).toFloat() }
                            }
                            status = EcgAgentClient(applicationContext).predict(signal)
                        } catch (e: Exception) { status = "Agent error: ${e.message}" }
                        finally { busy = false }
                    }
                }) { Text("Call SBA Agent with real ECG") }
                Text(status)
            }
        }
    }
}
