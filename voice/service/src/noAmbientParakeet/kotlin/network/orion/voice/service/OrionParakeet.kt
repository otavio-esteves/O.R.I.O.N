package network.orion.voice.service

import android.content.Context
import java.io.File

internal object OrionParakeet {
    @Suppress("UNUSED_PARAMETER") fun available(context: Context): Boolean = false
    @Suppress("UNUSED_PARAMETER") fun hasHeadroom(context: Context): Boolean = false
    @Suppress("UNUSED_PARAMETER") fun verified(context: Context): File? = null
    @Suppress("UNUSED_PARAMETER")
    @JvmOverloads
    fun open(directory: File, paths: Int = 1, shortTurn: Boolean = false): OrionLocalRecognition? = null
}
