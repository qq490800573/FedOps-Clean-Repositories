package com.example.llamacppondevice.federated.device

import android.content.Context
import java.io.File

/**
 * Local cache convention shared by participation checks and training.
 * The authenticated downloader must stage, verify and atomically publish the
 * bundle into this folder. This class never fetches artifacts itself.
 */
object DeviceReleaseLocator {
    private val safeSegment = Regex("[A-Za-z0-9_-]+")

    fun directory(context: Context, taskId: String, releaseId: String): File {
        require(safeSegment.matches(taskId)) { "Invalid registry Task ID" }
        require(safeSegment.matches(releaseId)) { "Invalid Release ID" }
        return File(context.applicationContext.filesDir,
            "fedops/device-releases/$taskId/$releaseId")
    }

    fun findSource(context: Context, taskId: String, releaseId: String): DeviceReleaseSource? {
        val directory = directory(context, taskId, releaseId)
        if (!File(directory, "metadata/DeviceTaskManifest.json").isFile) return null
        return FileDeviceReleaseSource(directory)
    }
}
