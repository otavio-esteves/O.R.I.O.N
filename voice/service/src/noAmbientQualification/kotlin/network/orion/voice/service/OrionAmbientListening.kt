package network.orion.voice.service

import android.content.Context

@Suppress("UNUSED_PARAMETER")
object OrionAmbientListening {
    fun status(context: Context) = OrionAmbientListeningState.WAITING
    suspend fun allow(context: Context) = false
    suspend fun pause(context: Context) = false
    fun startIfAllowed(context: Context) = Unit
    fun eligible(context: Context) = false
    internal fun stop(context: Context) = Unit
}
