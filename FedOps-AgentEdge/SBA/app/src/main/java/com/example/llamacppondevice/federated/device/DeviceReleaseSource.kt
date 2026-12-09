package com.example.llamacppondevice.federated.device

import android.content.Context
import java.io.File
import java.io.InputStream

/**
 * Read-only source for one converted Device Release.
 *
 * Today:
 *   AssetDeviceReleaseSource
 *      -> app/src/main/assets/device_releases/...
 *
 * Later:
 *   FileDeviceReleaseSource
 *      -> filesDir/device_releases/... downloaded from FedOps Registry
 *
 * The rest of the runtime does not need to know where the Release came from.
 */
interface DeviceReleaseSource {

    val description: String

    fun readText(
        relativePath: String
    ): String

    fun open(
        relativePath: String
    ): InputStream

    fun exists(
        relativePath: String
    ): Boolean
}


/**
 * Development / manual-integration source.
 *
 * root examples:
 *
 * device_releases/ecgtoolai/release-v4
 */
class AssetDeviceReleaseSource(
    context: Context,
    private val root: String
) : DeviceReleaseSource {

    private val assets =
        context.applicationContext.assets

    override val description: String =
        "asset://$root"

    private fun fullPath(
        relativePath: String
    ): String {

        val normalizedRoot =
            root.trim('/')

        val normalizedRelative =
            relativePath.trim('/')

        return "$normalizedRoot/$normalizedRelative"
    }

    override fun readText(
        relativePath: String
    ): String {

        return open(
            relativePath
        )
            .bufferedReader()
            .use {
                it.readText()
            }
    }

    override fun open(
        relativePath: String
    ): InputStream {

        return assets.open(
            fullPath(
                relativePath
            )
        )
    }

    override fun exists(
        relativePath: String
    ): Boolean {

        return try {

            open(
                relativePath
            ).use {
                // existence check only
            }

            true

        } catch (
            _: Throwable
        ) {

            false
        }
    }
}


/**
 * Production-ready local-cache source.
 *
 * The future Registry downloader only needs to place one immutable converted
 * Release below filesDir and pass that folder to this source.
 *
 * No training/runtime code needs to change.
 */
class FileDeviceReleaseSource(
    private val root: File
) : DeviceReleaseSource {

    override val description: String =
        root.absolutePath

    private fun resolve(
        relativePath: String
    ): File {

        val target =
            File(
                root,
                relativePath
            )
                .canonicalFile

        val canonicalRoot =
            root.canonicalFile

        require(
            target.path ==
                canonicalRoot.path ||
                target.path.startsWith(
                    canonicalRoot.path +
                        File.separator
                )
        ) {
            "Device Release path escapes root: $relativePath"
        }

        return target
    }

    override fun readText(
        relativePath: String
    ): String {

        return resolve(
            relativePath
        ).readText(
            Charsets.UTF_8
        )
    }

    override fun open(
        relativePath: String
    ): InputStream {

        return resolve(
            relativePath
        ).inputStream()
    }

    override fun exists(
        relativePath: String
    ): Boolean {

        return resolve(
            relativePath
        ).isFile
    }
}
