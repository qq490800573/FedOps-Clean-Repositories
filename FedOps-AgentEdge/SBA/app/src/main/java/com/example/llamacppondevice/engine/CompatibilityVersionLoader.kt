package com.example.llamacppondevice.engine

import android.content.Context
import android.util.Log

object CompatibilityVersionLoader {
    private const val TAG = "EngineVersionLoader"
    private const val ASSET_NAME = "compatibility_version.txt"
    private const val FALLBACK_VERSION = "unknown"

    fun load(context: Context): String {
        return runCatching {
            context.assets.open(ASSET_NAME)
                .bufferedReader()
                .use { it.readText() }
                .trim()
                .ifBlank { FALLBACK_VERSION }
        }.onFailure { error ->
            Log.w(TAG, "Failed to load compatibility version asset: ${error.message}")
        }.getOrDefault(FALLBACK_VERSION)
    }
}
