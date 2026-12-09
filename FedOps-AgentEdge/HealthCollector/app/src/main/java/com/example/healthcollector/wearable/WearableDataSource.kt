package com.example.healthcollector.wearable

interface WearableDataSource {

    val sourceId: String

    suspend fun connect(): Boolean

    suspend fun syncToLocalDatabase(): Int
}