package network.orion.app.voice

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import network.orion.app.BuildConfig
import network.orion.voice.service.OrionVoiceControlService
import network.orion.voice.service.OrionVoiceSessionService
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OrionVoiceTopologyTest {
    @Suppress("DEPRECATION")
    @Test fun voiceComponentsArePrivateAndRolesAreSeparated() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val services = listOf(
            OrionCoreGatewayService::class.java to app.packageName,
            OrionVoiceControlService::class.java to "${app.packageName}:voice",
            OrionVoiceSessionService::class.java to "${app.packageName}:voice_session",
        )
        for ((type, process) in services) {
            val service = app.packageManager.getServiceInfo(ComponentName(app, type), 0)
            assertEquals(process, service.processName)
            assertFalse(service.exported)
            assertEquals(0, service.flags and android.content.pm.ServiceInfo.FLAG_ISOLATED_PROCESS)
        }
    }

    @Suppress("DEPRECATION")
    @Test fun ambientMicrophoneAndPauseReceiverArePrivateAndQualificationOnly() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val manager = app.packageManager
        val voicePackage = OrionVoiceSessionService::class.java.packageName
        val microphone = ComponentName(app.packageName, "$voicePackage.OrionAmbientCaptureQualificationService")
        val pause = ComponentName(app.packageName, "$voicePackage.OrionAmbientPauseReceiver")
        if (BuildConfig.ORION_AMBIENT_QUALIFICATION) {
            val service = manager.getServiceInfo(microphone, 0)
            assertFalse(service.exported)
            assertEquals("${app.packageName}:voice_session", service.processName)
            assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE, service.foregroundServiceType)
            val receiver = manager.getReceiverInfo(pause, 0)
            assertFalse(receiver.exported)
            assertEquals(app.packageName, receiver.processName)
        } else {
            assertThrows(PackageManager.NameNotFoundException::class.java) { manager.getServiceInfo(microphone, 0) }
            assertThrows(PackageManager.NameNotFoundException::class.java) { manager.getReceiverInfo(pause, 0) }
        }
    }
}
