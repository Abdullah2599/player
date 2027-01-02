package app.boobplayer

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import java.io.File

data class StorageRoot(val directory: File, val name: String)

/**
 * The raw-storage root that contains an app-specific external directory.
 * Android gives every mounted volume a writable directory at
 * /storage/<volume>/Android/data/<package>/files, even though the public
 * StorageVolume directory API only arrived in Android 11.
 */
internal fun externalStorageRoot(path: String): String? {
    val marker = "/Android/"
    if (!path.startsWith("/storage/") || marker !in path) return null
    return path.substringBefore(marker).takeIf { it.length > "/storage/".length }
}

private fun volumePath(volume: StorageVolume): File? {
    if (Build.VERSION.SDK_INT >= 30) return volume.directory
    // getPathFile exists on older Android releases but is not part of the public SDK.
    return runCatching { volume.javaClass.getMethod("getPathFile").invoke(volume) as? File }.getOrNull()
        ?: runCatching { volume.javaClass.getMethod("getPath").invoke(volume) as? String }
            ?.getOrNull()?.let(::File)
}

/**
 * Every mounted volume the app can browse, including USB drives on Android 9.
 * Keeping this independent of the Activity makes storage discovery easy to test.
 */
fun storageRoots(context: Context): List<StorageRoot> {
    val manager = context.getSystemService(StorageManager::class.java)
    val volumes = runCatching { manager.storageVolumes }.getOrElse { emptyList() }
    val namesByPath = volumes.associate { volume ->
        volumePath(volume)?.absolutePath to volume.getDescription(context)
    }
    val roots = linkedMapOf<String, StorageRoot>()

    fun add(directory: File?, fallbackName: String) {
        if (directory == null) return
        val key = runCatching { directory.canonicalPath }.getOrElse { directory.absolutePath }
        if (key !in roots) roots[key] = StorageRoot(File(key), namesByPath[key] ?: fallbackName)
    }

    val primary = Environment.getExternalStorageDirectory()
    add(primary, tr("Internal storage"))

    // getExternalFilesDirs returns one entry for every mounted shared volume.
    // Its /Android/data/... suffix is the reliable pre-Android-11 way to find
    // the public volume root without relying on hidden StorageVolume methods.
    val externalDirs = runCatching { context.getExternalFilesDirs(null).filterNotNull() }.getOrElse { emptyList() }
    externalDirs.forEachIndexed { index, appDir ->
        externalStorageRoot(appDir.absolutePath)?.let { path ->
            add(File(path), if (index == 0) tr("Internal storage") else tr("USB storage"))
        }
    }

    // A final fallback for vendor firmware that hides a mount from
    // getExternalFilesDirs. /storage/<uuid> is where Android mounts USB media.
    val storage = File("/storage")
    storage.listFiles().orEmpty()
        .filter { it.isDirectory && it.name !in setOf("emulated", "self", "sdcard") }
        .forEach { add(it, tr("USB storage")) }

    return roots.values.sortedWith(compareBy<StorageRoot> { it.directory.absolutePath != primary.absolutePath }.thenBy { it.name.lowercase() })
}
