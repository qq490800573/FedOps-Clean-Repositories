package com.example.llamacppondevice.memory.server

import android.content.Context
import java.util.UUID

class UserIdProvider(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("server_memory", Context.MODE_PRIVATE)

    fun getOrCreateUserId(): String {
        val existing = prefs.getString("user_id", null)
        if (!existing.isNullOrBlank()) return existing

        val created = "device-" + UUID.randomUUID().toString()
        prefs.edit().putString("user_id", created).apply()
        return created
    }
}