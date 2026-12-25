package network.orion.core.skills.metadata.reminders

import network.orion.core.model.*
import network.orion.core.skills.metadata.SkillDescriptor

/** A separately confirmed one-shot generic notification; no existing creation consent is reused. */
object OrionDeliverReminderDescriptor {
    const val POLICY_VERSION = "reminder.delivery.v1"
    const val POST_PERMISSION = "android.permission.POST_NOTIFICATIONS"
    val DELIVERY_CAPABILITY = Capability("orion_reminders_deliver")
    val value = SkillDescriptor(
        "reminder.deliver", AuthorizationLevel.SAFE_WRITE, RecoveryStrategy.MANUAL_REVIEW,
        SideEffectClass.EXTERNAL_REVERSIBLE, IdempotencyMode.KEYED, setOf(DELIVERY_CAPABILITY),
        setOf(POST_PERMISSION), false, ConfirmationPolicy.ALWAYS, false, 1,
    )
}

/** An explicit one-shot grant to speak the preview aloud, with a generic notification fallback. */
object OrionSpokenReminderDescriptor {
    const val NAME = "reminder.speak"
    const val POLICY_VERSION = "reminder.speak.v1"
    val value = OrionDeliverReminderDescriptor.value.copy(name = NAME,
        sideEffectClass = SideEffectClass.EXTERNAL_IRREVERSIBLE, recoveryStrategy = RecoveryStrategy.NO_RETRY)
}

/** A single personal grocery notice derived in an active, foreground workday dialogue. */
object OrionWorkdayReminderDescriptor {
    const val NAME = "reminder.workday.speak"
    const val POLICY_VERSION = "reminder.workday.speak.v1"
    val value = OrionSpokenReminderDescriptor.value.copy(name = NAME, confirmationPolicy = ConfirmationPolicy.POLICY_DEPENDENT)
}

/** A self-declared personal meeting in a live foreground conversation. */
object OrionMeetingReminderDescriptor {
    const val NAME = "reminder.meeting.speak"
    const val POLICY_VERSION = "reminder.meeting.speak.v1"
    val value = OrionSpokenReminderDescriptor.value.copy(name = NAME, confirmationPolicy = ConfirmationPolicy.POLICY_DEPENDENT)
}

/** A one-shot generic notification explicitly requested in a foreground dialogue. */
object OrionRequestedReminderDescriptor {
    const val NAME = "reminder.requested.deliver"
    const val POLICY_VERSION = "reminder.requested.deliver.v1"
    val value = OrionDeliverReminderDescriptor.value.copy(name = NAME, confirmationPolicy = ConfirmationPolicy.POLICY_DEPENDENT)
}
