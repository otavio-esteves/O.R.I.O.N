package network.orion.voice.service

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.UserManager
import android.service.voice.VoiceInteractionService
import android.util.Log
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object OrionAmbientListening {
    internal const val TAG = "orion_ambient_probe"
    internal const val NOTIFICATION_ID = 2_910
    internal const val NOTIFICATION_STATE = "orion_ambient_state"
    internal const val PAUSE_ACTION = "network.orion.voice.PAUSE_AMBIENT"

    fun status(context: Context): OrionAmbientListeningState {
        restriction(context)?.let { return it }
        val notification = context.getSystemService(NotificationManager::class.java).activeNotifications
            .firstOrNull { it.id == NOTIFICATION_ID }
        val state = notification?.notification?.extras?.getString(NOTIFICATION_STATE)
        return OrionAmbientListeningState.entries.firstOrNull { it.name == state }
            ?: OrionAmbientListeningState.WAITING
    }

    suspend fun allow(context: Context): Boolean = withContext(Dispatchers.IO) {
        change(context, OrionAmbientConsent.ALLOWED)
    }

    suspend fun pause(context: Context): Boolean = withContext(Dispatchers.IO) {
        change(context, OrionAmbientConsent.PAUSED)
    }

    /** Call only from the selected VoiceInteractionService or a visible Activity. */
    fun startIfAllowed(context: Context) {
        if (!eligible(context)) return
        try {
            context.startForegroundService(intent(context))
        } catch (_: RuntimeException) {
            Log.i(TAG, "START_DENIED")
        }
    }

    internal fun stop(context: Context) {
        context.stopService(intent(context))
    }

    fun eligible(context: Context) = restriction(context) == null

    private fun restriction(context: Context): OrionAmbientListeningState? {
        if (context.getSystemService(UserManager::class.java)?.isUserUnlocked != true)
            return OrionAmbientListeningState.WAITING
        return read(context).restriction(true, permissionGranted(context),
            VoiceInteractionService.isActiveService(context, ComponentName(context, OrionVoiceInteractionService::class.java)))
    }

    private fun permissionGranted(context: Context) =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun file(context: Context) = File(context.noBackupFilesDir, "orion_ambient_consent")

    private fun read(context: Context): OrionAmbientConsent {
        val record = try { file(context).readText() } catch (_: IOException) { null }
        return OrionAmbientConsent.read(record)
    }

    // MAIN is the only writer. Auxiliary voice processes read the completed record without opening Core storage.
    @Synchronized
    private fun change(context: Context, consent: OrionAmbientConsent): Boolean {
        check(Application.getProcessName() == context.packageName)
        when (consent) {
            OrionAmbientConsent.ALLOWED -> if (!permissionGranted(context)) return false
            OrionAmbientConsent.PAUSED -> if (read(context) == OrionAmbientConsent.UNKNOWN) return false
            OrionAmbientConsent.UNKNOWN -> return false
        }
        val target = file(context)
        val staged = File(target.parentFile, "orion_ambient_consent.tmp")
        return try {
            staged.outputStream().use { output ->
                output.write(consent.record.toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            Files.move(staged.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            if (consent == OrionAmbientConsent.PAUSED) stop(context)
            true
        } catch (_: IOException) {
            false
        } finally {
            staged.delete()
        }
    }

    private fun intent(context: Context) = Intent(context, OrionAmbientCaptureQualificationService::class.java)
}

class OrionAmbientPauseReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != OrionAmbientListening.PAUSE_ACTION) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try { OrionAmbientListening.pause(context.applicationContext) }
            finally { pending.finish() }
        }
    }
}
