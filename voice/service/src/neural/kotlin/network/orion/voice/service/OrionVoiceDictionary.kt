package network.orion.voice.service

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Publish the pronunciation dictionary atomically so a killed first session can rebuild it. */
internal fun installOrionVoiceDictionary(context: Context, assetRoot: String, target: File): String {
    if (target.isDirectory) return target.absolutePath
    val parent = checkNotNull(target.parentFile)
    check(parent.isDirectory || parent.mkdirs())
    val staging = File(parent, "${target.name}.part")
    staging.deleteRecursively()
    fun copy(asset: String, destination: File) {
        val entries = context.assets.list(asset).orEmpty()
        if (entries.isEmpty()) {
            context.assets.open(asset).use { input -> destination.outputStream().use { input.copyTo(it) } }
        } else {
            check(destination.mkdirs())
            entries.forEach { copy("$asset/$it", File(destination, it)) }
        }
    }
    try {
        copy(assetRoot, staging)
        Files.move(staging.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        return target.absolutePath
    } finally { staging.deleteRecursively() }
}
