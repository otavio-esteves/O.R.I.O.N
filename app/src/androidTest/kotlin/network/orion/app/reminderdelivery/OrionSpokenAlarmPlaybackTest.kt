package network.orion.app.reminderdelivery

import android.app.AlarmManager
import android.app.NotificationManager
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import network.orion.app.MainActivity
import network.orion.app.OrionApplication
import network.orion.app.voice.OrionReminderDialogue
import network.orion.app.voice.OrionReminderQuestion
import network.orion.app.voice.OrionSpokenReminder
import network.orion.core.commands.reminders.CreateReminderResult
import network.orion.core.orchestrator.reminders.*
import network.orion.core.queries.reminders.ReminderState
import network.orion.core.time.AndroidOrionClock
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in on a disposable installation with an offline Portuguese Android engine and exact alarm access. */
@RunWith(AndroidJUnit4::class)
class OrionSpokenAlarmPlaybackTest {
    @Test fun androidAlarmReadsTheAuthorizedErrandWithTheActivityClosed() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("orion_speech_playback") == "offline")
        val app = ApplicationProvider.getApplicationContext<OrionApplication>()
        val runtime = checkNotNull(app.mainRuntime)
        val clock = AndroidOrionClock(app.contentResolver)
        val zone = ZoneId.systemDefault()
        val alarm = app.getSystemService(AlarmManager::class.java)!!
        assertTrue("Requires user-approved exact alarms", alarm.canScheduleExactAlarms())
        val notifications = app.getSystemService(NotificationManager::class.java)!!
        assertTrue("Requires notifications", notifications.areNotificationsEnabled())
        val id = UUID.randomUUID()
        val activity = ActivityScenario.launch(MainActivity::class.java)
        try {
            withTimeout(30_000) {
                while (true) {
                    var focused = false
                    activity.onActivity { focused = it.hasWindowFocus() }
                    if (focused && runtime.taskStartupBarrier.isOpen()) break
                    delay(100)
                }
            }
            val channel = runtime.reminderAdmissions.openUiChannel().apply { onResumed(true); onWindowFocus(true) }
            val reminders = runtime.reminderGateway(channel)
            val alerts = runtime.deliveryGateway().apply { onResumed(true); onWindowFocus(true) }
            val now = clock.wallNow()
            val due = now.plusSeconds(85).truncatedTo(ChronoUnit.MINUTES)
            assertTrue("Run during eligible speaking hours", OrionReminderDeliveryPolicy.maySpeak(due, due, zone))
            val dialogue = OrionReminderDialogue()
            assertTrue(dialogue.interpret("Preciso ir ao mercado depois do trabalho", now, zone) is OrionReminderQuestion)
            val hour = DateTimeFormatter.ofPattern("HH:mm").withZone(zone).format(due)
            val answer = dialogue.interpret("Saio às $hour", now, zone) as OrionSpokenReminder
            val command = checkNotNull(answer.prepare(reminders, id, UUID.randomUUID()))
            assertEquals(due, command.scheduledAt)
            assertEquals(CreateReminderResult.QUEUED, reminders.create(command))
            reminders.processPending()
            val create = reminders.pending().single { it.targetId == id }
            assertTrue(reminders.confirm(create.actionId, create.version) in
                setOf(ReminderOperationOutcome.QUEUED, ReminderOperationOutcome.APPLIED))
            reminders.processPending()
            val saved = checkNotNull(reminders.find(id))
            val preview = (alerts.prepareSpoken(id, saved.version) as ReminderDeliveryPreparation.Ready).preview
            assertTrue(preview.spokenText!!.contains("Ir ao mercado"))
            assertEquals(ReminderDeliveryOutcome.ENABLED, alerts.confirm(preview))
            val scheduled = checkNotNull(reminders.find(id))
            assertEquals("EXACT", scheduled.precision)
            assertEquals(network.orion.core.queries.reminders.ReminderAlertState.SCHEDULED, scheduled.alertState)
            alerts.close()
            channel.close()
            activity.close()
            withTimeout(110_000) {
                while (reminders.find(id)?.state != ReminderState.FIRED) delay(250)
            }
            SQLiteDatabase.openDatabase(app.getDatabasePath("orion.db").path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("""SELECT eventType FROM orion_domain_event_outbox WHERE aggregateId = ?
                    AND correlationId = ? AND eventType IN ('REMINDER_SPOKEN', 'REMINDER_SPEECH_FALLBACK',
                    'REMINDER_SPEECH_SUPPRESSED')""", arrayOf(id.toString(), preview.actionId.toString())).use { cursor ->
                    assertTrue("Missing committed playback evidence", cursor.moveToFirst())
                    assertEquals("REMINDER_SPOKEN", cursor.getString(0))
                    assertFalse("More than one audio outcome for this delivery", cursor.moveToNext())
                }
            }
            assertFalse("A textual fallback cannot pass the playback test",
                notifications.activeNotifications.any { it.tag == preview.actionId.toString() })
        } finally { activity.close() }
    }
}
