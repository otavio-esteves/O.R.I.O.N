package network.orion.app

import android.app.ActivityManager
import android.app.KeyguardManager
import android.content.Context
import android.content.ComponentName
import android.os.Build
import android.os.Process
import java.util.concurrent.TimeUnit
import network.orion.data.memory.OrionMemoryIndexProgress
import network.orion.app.scheduling.*
import network.orion.app.reminderdelivery.AndroidOrionReminderSpeaker
import network.orion.app.reminderdelivery.OrionReminderDeliveryPipeline
import network.orion.app.reminderdelivery.OrionQualifiedAmbientGrant
import network.orion.scheduler.alarms.*
import network.orion.scheduler.workers.OrionMaintenanceScheduler
import android.os.PowerManager
import android.util.Log
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import network.orion.core.actions.UnavailableActionEngine
import network.orion.core.exitinfo.ApplicationExitMonitor
import network.orion.core.exitinfo.ProcessExitSignal
import network.orion.core.health.*
import network.orion.core.ingress.FoundationIngressCoordinator
import network.orion.core.ingress.StartupBarrier
import network.orion.core.common.appearance.OrionAppearance
import network.orion.core.common.process.OrionProcessRole
import network.orion.core.policy.tasks.OrionPolicyEvidence
import network.orion.app.tasks.*
import network.orion.app.reminders.*
import network.orion.app.timers.*
import network.orion.app.memories.*
import network.orion.app.notifications.*
import network.orion.app.resources.OrionAndroidResourceProfileObserver
import network.orion.app.ai.OrionS21CortexPreview
import network.orion.app.ai.OrionS21ModelStatus
import network.orion.app.ai.OrionCortexRunResult
import network.orion.ai.api.OrionInferenceTerminal
import network.orion.app.sentinel.OrionSentinelRuntime
import network.orion.app.voice.OrionAmbientCommitment
import network.orion.app.voice.OrionAmbientReminderReview
import network.orion.app.voice.OrionAssistantRole
import network.orion.app.voice.OrionTranscriptHistory
import network.orion.app.voice.OrionVoiceTranscriptPreview
import network.orion.core.sentinel.OrionProactivityFeedbackKind
import network.orion.core.resources.OrionResourceProfile
import network.orion.core.orchestrator.notifications.NotificationAvailability
import network.orion.core.skills.metadata.notifications.OrionPostNotificationDescriptor
import network.orion.core.skills.metadata.memories.OrionCreateMemoryDescriptor
import network.orion.core.skills.metadata.timers.OrionCreateTimerDescriptor
import network.orion.core.policy.reminders.OrionPolicyEvidence as ReminderEvidence
import network.orion.core.skills.metadata.reminders.OrionCreateReminderDescriptor
import network.orion.core.ingress.IngressCoordinator
import network.orion.core.model.CapabilityRegistry
import network.orion.core.model.OrionMemoryOrigin
import network.orion.core.commands.reminders.CreateReminder
import network.orion.core.ipc.VoiceUtteranceRequest
import network.orion.core.skills.metadata.tasks.OrionCreateTaskDescriptor
import network.orion.core.observability.*
import network.orion.core.recovery.RecoveryCoordinator
import network.orion.core.resources.UnavailableResourceGovernor
import network.orion.core.security.*
import network.orion.core.time.AndroidOrionClock
import network.orion.data.database.OrionDatabase
import network.orion.data.database.RetentionResult
import network.orion.data.repository.models.OrionModelImportCoordinator
import network.orion.data.repository.models.OrionModelImportResult
import network.orion.data.database.OrionDatabaseFactory
import network.orion.data.datastore.OrionPreferencesStore
import network.orion.data.repository.OrionHomeAgenda
import network.orion.data.repository.readHomeAgenda
import network.orion.data.repository.OrionPrivatePayloadStore
import network.orion.voice.ipc.OrionVoiceAdmission
import network.orion.voice.service.OrionAmbientListening
import network.orion.app.chat.OrionWrittenDraft
import network.orion.app.voice.OrionVoiceDialogueHandoff
import network.orion.core.commands.tasks.CreateTask
import network.orion.core.commands.timers.CreateTimer
import network.orion.core.orchestrator.tasks.TaskOperationOutcome
import network.orion.core.orchestrator.timers.TimerOperationOutcome

/** MAIN-owned transactional Core and deterministic domains. UI receives selected Core ports only. */
class OrionFoundationRuntime internal constructor(
    context: Context,
    qualifiedAmbientGrant: OrionQualifiedAmbientGrant? = null,
) : RecoveryCoordinator {
    private val app = context.applicationContext
    private val ambientGrant = qualifiedAmbientGrant?.let { qualified ->
        object : OrionQualifiedAmbientGrant {
            override fun currentRevision() = if (OrionAmbientListening.eligible(app)) qualified.currentRevision() else null
            override fun attributedRevision(request: VoiceUtteranceRequest) =
                if (OrionAmbientListening.eligible(app)) qualified.attributedRevision(request) else null
        }
    }
    private val clock = AndroidOrionClock(app.contentResolver)
    private val resourceObserver = OrionAndroidResourceProfileObserver(app)
    @Volatile internal var voiceIngress: network.orion.app.voice.OrionVoiceIngress? = null
        private set
    private val mutableTranscriptHistory = MutableStateFlow<OrionTranscriptHistory?>(null)
    internal val transcriptHistory = mutableTranscriptHistory.asStateFlow()
    internal val voiceTranscriptPreview = OrionVoiceTranscriptPreview()
    private val ambientReminderReview = OrionAmbientReminderReview(clock)
    internal val ambientReminderDraft = ambientReminderReview.draft
    private var sentinel: OrionSentinelRuntime? = null
    private val mutableAppearance = MutableStateFlow<OrionAppearance?>(null)
    internal val appearance = mutableAppearance.asStateFlow()
    private val mutableSentinelEnabled = MutableStateFlow<Boolean?>(null)
    internal val sentinelEnabled = mutableSentinelEnabled.asStateFlow()
    private val mutablePersonalizationEnabled = MutableStateFlow<Boolean?>(null)
    internal val personalizationEnabled = mutablePersonalizationEnabled.asStateFlow()
    private val mutableResourceProfile = MutableStateFlow<OrionResourceProfile?>(null)
    internal val resourceProfile = mutableResourceProfile.asStateFlow()
    private val mutablePreviewModel = MutableStateFlow(OrionS21ModelStatus.CHECKING)
    internal val previewModel = mutablePreviewModel.asStateFlow()
    private val mutableAssistantRoleState = MutableStateFlow(OrionAssistantRoleState.UNAVAILABLE)
    internal val assistantRoleState = mutableAssistantRoleState.asStateFlow()
    @Volatile private var lastForegroundInteraction: Instant? = null
    private val notificationPoster = OrionAndroidNotificationPoster(app, clock)
    private val reminderPoster = OrionAndroidNotificationPoster(app, clock, OrionAndroidNotificationPoster.REMINDER_CHANNEL)
    private val alarmBackend = AndroidOrionAlarmBackend(app, ComponentName(app, OrionReminderAlarmReceiver::class.java))
    private val reminderAlarms = OrionReminderAlarms(alarmBackend)
    @Volatile internal var reminderDelivery: OrionReminderDeliveryPipeline? = null
        private set
    private var scheduling: OrionSchedulingCoordinator? = null
    private var maintenance: OrionMaintenanceScheduler? = null
    private var heartbeatRegistered = false
    @Volatile internal var maintenanceNeedsContinuation = false
        private set
    private val forceStopEvidence = network.orion.core.exitinfo.OrionForceStopStartupEvidence()
    private var forceStopListenerRegistered = false
    private var forceStopCompletionListener: java.util.function.Consumer<android.app.ApplicationStartInfo>? = null
    private var forceStopSignal = "UNAVAILABLE"
    private var lastExitReason: Int? = null
    private var lastExitKind: String? = null
    @Volatile private var recentMemoryLimiterObserved: Boolean? = null
    private val memoryLimiterReason = dedicatedMemoryLimiterReason()
    private val maintenanceObservationSequence = java.util.concurrent.atomic.AtomicLong()
    internal fun platformDiagnostics() = OrionPlatformDiagnostics.from(
        app.getString(R.string.orion_native_qualification_status), memoryLimiterReason != null, recentMemoryLimiterObserved)
    internal fun deliveryGateway() = OrionReminderDeliveryUiGateway({ reminderDelivery },
        { id -> reconcileAuthorizedReminder(id) }, { nudgeUiMaintenance() })
    internal val deviceGateway = network.orion.app.device.OrionDeviceUiGateway(app, clock)
    internal val activityGateway = network.orion.app.device.OrionActivityUiGateway { database }
    private val logger = OrionLogger(clock, OrionLogSink { record ->
        val priority = when (record.severity) {
            OrionLogSeverity.INFO -> Log.INFO
            OrionLogSeverity.WARN -> Log.WARN
            OrionLogSeverity.ERROR -> Log.ERROR
        }
        Log.println(priority, "orion_core", record.toString())
    })
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val maintenancePasses = OrionMaintenancePasses(mutex)
    private val initial = OrionSubsystem.entries.associateWith { OrionHealthStatus.UNAVAILABLE }
    private val mutableHealth = MutableStateFlow(OrionHealthAggregator.aggregate(initial, clock.wallNow()))
    val health: StateFlow<OrionHealthReport> = mutableHealth.asStateFlow()
    val ingress: IngressCoordinator get() = taskKernel?.ingress ?: FoundationIngressCoordinator { health.value.core.readiness }
    val actions = UnavailableActionEngine()
    @Volatile private var taskWriteReady = false
    @Volatile private var taskStorageReady = false
    @Volatile internal var taskKernel: OrionTaskKernel? = null
        private set
    @Volatile internal var reminderKernel: OrionReminderKernel? = null
        private set
    @Volatile internal var timerKernel: OrionTimerKernel? = null
        private set
    @Volatile internal var memoryKernel: OrionMemoryKernel? = null
        private set
    @Volatile internal var notificationKernel: OrionNotificationKernel? = null
        private set
    val capabilities = CapabilityRegistry { capability ->
        // The UI observation never substitutes for live role and platform checks.
        if (capability == OrionAssistantRole.capability) {
            return@CapabilityRegistry OrionAssistantRole.observe(app) == OrionAssistantRoleState.ACTIVE
        }
        (capability in setOf(OrionCreateTaskDescriptor.WRITE_CAPABILITY, OrionCreateReminderDescriptor.WRITE_CAPABILITY,
            OrionCreateTimerDescriptor.WRITE_CAPABILITY, OrionCreateMemoryDescriptor.WRITE_CAPABILITY) ||
            capability == OrionPostNotificationDescriptor.WRITE_CAPABILITY &&
                notificationPoster.availability() == NotificationAvailability.AVAILABLE ||
            capability == network.orion.core.skills.metadata.reminders.OrionDeliverReminderDescriptor.DELIVERY_CAPABILITY &&
                reminderPoster.availability() == NotificationAvailability.AVAILABLE) &&
            taskWriteReady && taskStartupBarrier.isOpen() && clock.monotonicNow().bootSessionId != null
    }
    internal fun taskGateway(channel: OrionTaskAdmissionOwner.UiChannel) = OrionTaskUiGateway(channel, { taskKernel }, clock, ::taskOperationFailed)
    internal fun reminderGateway(channel: OrionReminderAdmissionOwner.UiChannel) =
        OrionReminderUiGateway(channel, { reminderKernel }, clock, ::taskOperationFailed)
    internal fun timerGateway(channel: OrionTimerAdmissionOwner.UiChannel) =
        OrionTimerUiGateway(channel, { timerKernel }, clock, ::taskOperationFailed)
    internal fun memoryGateway(channel: OrionMemoryAdmissionOwner.UiChannel) =
        OrionMemoryUiGateway(channel, { memoryKernel }, clock, ::taskOperationFailed)
    internal fun notificationGateway(channel: OrionNotificationAdmissionOwner.UiChannel) =
        OrionNotificationUiGateway(channel, { notificationKernel }, clock, ::taskOperationFailed)
    // One operational barrier for recovery and every deterministic domain.
    internal val taskStartupBarrier = StartupBarrier()
    internal val taskAdmissions = OrionTaskAdmissionOwner(
        OrionProcessRole.fromProcessName(app.packageName, android.app.Application.getProcessName()),
        taskStartupBarrier,
        writeCapability = ::writeEvidence,
        devicePresence = ::presenceEvidence,
    )
    internal val reminderAdmissions = OrionReminderAdmissionOwner(
        OrionProcessRole.fromProcessName(app.packageName, android.app.Application.getProcessName()),
        taskStartupBarrier,
        writeCapability = { reminderEvidence(writeEvidence()) },
        devicePresence = { reminderEvidence(presenceEvidence()) },
    )
    internal val timerAdmissions = OrionTimerAdmissionOwner(
        OrionProcessRole.fromProcessName(app.packageName, android.app.Application.getProcessName()),
        taskStartupBarrier, ::writeEvidence, ::presenceEvidence,
    )
    internal val memoryAdmissions = OrionMemoryAdmissionOwner(
        OrionProcessRole.fromProcessName(app.packageName, android.app.Application.getProcessName()),
        taskStartupBarrier, ::writeEvidence, ::presenceEvidence,
    )
    internal val notificationAdmissions = OrionNotificationAdmissionOwner(
        OrionProcessRole.fromProcessName(app.packageName, android.app.Application.getProcessName()), taskStartupBarrier,
        writeCapability = {
            val core = writeEvidence()
            if (core != OrionPolicyEvidence.SATISFIED) core
            else when (notificationPoster.availability()) {
                NotificationAvailability.AVAILABLE -> OrionPolicyEvidence.SATISFIED
                NotificationAvailability.UNAVAILABLE -> OrionPolicyEvidence.UNAVAILABLE
                else -> OrionPolicyEvidence.NOT_SATISFIED
            }
        },
        devicePresence = ::presenceEvidence,
        permission = ::notificationPermissionEvidence,
    )

    // Re-sampled at every domain observation; these values never cache consent or grant execution.
    private fun writeEvidence(): OrionPolicyEvidence =
        if (!taskWriteReady) OrionPolicyEvidence.NOT_SATISFIED
        else if (clock.monotonicNow().bootSessionId == null) OrionPolicyEvidence.UNAVAILABLE
        else OrionPolicyEvidence.SATISFIED

    private fun presenceEvidence(): OrionPolicyEvidence {
        val power = app.getSystemService(PowerManager::class.java)
        val keyguard = app.getSystemService(KeyguardManager::class.java)
        return if (power == null || keyguard == null) OrionPolicyEvidence.UNAVAILABLE
        else if (power.isInteractive && !keyguard.isDeviceLocked) OrionPolicyEvidence.SATISFIED
        else OrionPolicyEvidence.NOT_SATISFIED
    }

    private fun reminderEvidence(value: OrionPolicyEvidence): ReminderEvidence = when (value) {
        OrionPolicyEvidence.SATISFIED -> ReminderEvidence.SATISFIED
        OrionPolicyEvidence.NOT_SATISFIED -> ReminderEvidence.NOT_SATISFIED
        OrionPolicyEvidence.UNAVAILABLE -> ReminderEvidence.UNAVAILABLE
    }

    private fun notificationPermissionEvidence(): OrionPolicyEvidence = try {
        if (notificationPoster.permissionGranted()) OrionPolicyEvidence.SATISFIED else OrionPolicyEvidence.NOT_SATISFIED
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (interrupted: InterruptedException) {
        Thread.currentThread().interrupt()
        throw interrupted
    } catch (_: Exception) {
        OrionPolicyEvidence.UNAVAILABLE
    }
    private var governor = UnavailableResourceGovernor()
    private var database: OrionDatabase? = null
    internal fun archiveChanges(vararg tables: String) = database?.archiveChanges(*tables)
        ?: kotlinx.coroutines.flow.flowOf(Unit)
    private var retentionMaintenance: OrionCoreRetentionMaintenance? = null
    private val cortexOwnershipLock = Any()
    private var cortexOwner: network.orion.app.ai.OrionCortexRuntimeOwner? = null
    private val cortexCycleObserver: network.orion.app.ai.OrionCortexCycleObserver? =
        if (!BuildConfig.ORION_CORTEX_SINGLE_ATTEMPT) null else try {
            network.orion.app.ai.OrionCortexCycleObserver(1)
        } catch (_: Throwable) { null }

    private val cortexQualificationResourceFacts: network.orion.app.resources.OrionCortexResourceFactBuffer? =
        if (!BuildConfig.ORION_CORTEX_INSTRUMENTED_WORKLOAD) null else try {
            network.orion.app.resources.OrionCortexResourceFactBuffer(64)
        } catch (_: Throwable) { null }

    internal suspend fun homeAgenda(now: Instant): OrionHomeAgenda? = withContext(Dispatchers.IO) {
        fun ready(): Boolean {
            val report = health.value
            return taskStartupBarrier.isOpen() && report.core.readiness.isStartupBarrierOpen &&
                report.subsystems[OrionSubsystem.DATABASE] == OrionHealthStatus.HEALTHY
        }
        if (!ready()) return@withContext null
        val db = database ?: return@withContext null
        try {
            readHomeAgenda(db, now).takeIf { ready() }
        } catch (_: android.database.sqlite.SQLiteException) {
            null
        }
    }

    /** Optional on-demand port. No approved production profile ships with this candidate. */
    internal suspend fun chatMemories(text: String): List<network.orion.core.orchestrator.chat.OrionChatMemory> =
        withContext(Dispatchers.IO) {
            if (!taskStartupBarrier.isOpen()) return@withContext emptyList()
            val query = memoryKernel?.query ?: return@withContext emptyList()
            val request = network.orion.core.queries.memories.SearchMemories.forChat(text) ?: return@withContext emptyList()
            query.currentContextMemories(query.search(request).hits).mapNotNull { memory ->
                memory.content?.let { network.orion.core.orchestrator.chat.OrionChatMemory(memory.memoryId, memory.version, it) }
            }
        }

    internal suspend fun cortexRuntime(): network.orion.app.ai.OrionCortexRuntimeOwner? = withContext(Dispatchers.IO) {
        synchronized(cortexOwnershipLock) {
            if (!taskStartupBarrier.isOpen() || !health.value.core.readiness.isStartupBarrierOpen) return@synchronized null
            val db = database ?: return@synchronized null
            cortexOwner ?: run {
                val importer = newCortexImporter(db)
                val ready = { taskStartupBarrier.isOpen() && health.value.core.readiness.isStartupBarrierOpen }
                OrionS21CortexPreview.createOwner(app, importer, db, clock, ready)
                    ?: network.orion.app.ai.OrionCortexRuntimeOwner(app, importer, db, clock, coreReady = ready,
                        cycleObservations = cortexCycleObserver, resourceFacts = cortexQualificationResourceFacts)
            }.also { cortexOwner = it }
        }
    }

    /** Trusted development provisioning reads one fixed, app-private build input. */
    private suspend fun provisionPreviewModel() {
        if (!OrionS21CortexPreview.enabled || !taskStartupBarrier.isOpen()) return
        val db = database ?: return
        val current = currentCoroutineContext()
        val previous = mutablePreviewModel.value
        mutablePreviewModel.value = OrionS21ModelStatus.CHECKING
        try {
            val expected = OrionS21CortexPreview.expectedModel
            val staged = java.io.File(app.filesDir, "orion_preview_model.gguf")
            val row = db.models().find(expected.sha256)
            mutablePreviewModel.value = when {
                row?.status == "READY" && row.sizeBytes == expected.sizeBytes -> OrionS21ModelStatus.READY
                !staged.isFile -> OrionS21ModelStatus.MISSING
                else -> {
                    val importer = newCortexImporter(db)
                    importer.recoverSelected(expected.sha256, current::ensureActive)
                    if (importer.importModel(expected, staged::inputStream, current::ensureActive) is OrionModelImportResult.Ready) {
                        staged.delete()
                        OrionS21ModelStatus.READY
                    } else OrionS21ModelStatus.REJECTED
                }
            }
        } catch (cancelled: CancellationException) {
            mutablePreviewModel.value = previous
            throw cancelled
        } catch (_: Exception) {
            mutablePreviewModel.value = OrionS21ModelStatus.REJECTED
        }
        val status = when (mutablePreviewModel.value) {
            OrionS21ModelStatus.READY -> OrionHealthStatus.HEALTHY
            OrionS21ModelStatus.REJECTED -> OrionHealthStatus.DEGRADED
            else -> OrionHealthStatus.UNAVAILABLE
        }
        mutableHealth.publishSubsystemObservations(clock, mapOf(OrionSubsystem.CORTEX to status))
    }

    internal fun recordPreviewInference(result: OrionCortexRunResult) {
        if (!OrionS21CortexPreview.enabled || mutablePreviewModel.value != OrionS21ModelStatus.READY) return
        val terminal = (result as? OrionCortexRunResult.Completed)?.status?.terminal
        if (terminal == OrionInferenceTerminal.CANCELLED) return
        val status = if (terminal == OrionInferenceTerminal.SUCCEEDED) OrionHealthStatus.HEALTHY
            else OrionHealthStatus.DEGRADED
        mutableHealth.publishSubsystemObservations(clock, mapOf(OrionSubsystem.CORTEX to status))
    }

    private fun newCortexImporter(db: OrionDatabase) = OrionModelImportCoordinator.open(app, db, clock,
        maximumModelBytes = 4L * 1024 * 1024 * 1024, reserveBytes = 512L * 1024 * 1024)

    /** Explicit qualification-only aggregate query; ordinary graphs expose no new business surface. */
    internal fun instrumentedWorkloadQueues(): network.orion.app.ai.OrionInstrumentedQueueCounts? {
        if (!BuildConfig.ORION_CORTEX_INSTRUMENTED_WORKLOAD || !taskStartupBarrier.isOpen() ||
            !health.value.core.readiness.isStartupBarrierOpen || android.app.Application.getProcessName() != app.packageName) return null
        val selected = database ?: return null
        val value = network.orion.app.ai.readInstrumentedWorkloadQueues(selected)
        return if (database === selected && taskStartupBarrier.isOpen() && health.value.core.readiness.isStartupBarrierOpen) value else null
    }

    private var preferences: OrionPreferencesStore? = null
    private var startupJob: Job? = null
    @Volatile var databaseFormatVersion: Int? = null
        private set
    @Volatile var databaseSchemaVersion: Int? = null
        private set
    @Volatile var configurationFormatVersion: Int? = null
        private set

    internal fun refreshVoiceHealth(failure: Boolean = false) {
        val status = if (failure) OrionHealthStatus.DEGRADED else voiceAvailability()
        mutableHealth.publishSubsystemObservations(clock, mapOf(OrionSubsystem.VOICE to status))
    }

    internal fun refreshAssistantRole() {
        mutableAssistantRoleState.value = OrionAssistantRole.observe(app)
    }

    internal fun offerAmbientReminderReview(commitment: OrionAmbientCommitment, request: VoiceUtteranceRequest): OrionVoiceAdmission =
        taskStartupBarrier.whileOpen {
            if (!taskStorageReady || !health.value.core.readiness.isStartupBarrierOpen || !OrionAmbientListening.eligible(app)) {
                return@whileOpen OrionVoiceAdmission.CORE_UNAVAILABLE
            }
            if (ambientReminderReview.offer(commitment, request.capturedAt, request.requestId, request.correlationId)) {
                OrionVoiceAdmission.ACCEPTED
            } else OrionVoiceAdmission.REJECTED_INVALID
        } ?: OrionVoiceAdmission.CORE_UNAVAILABLE

    internal fun canReviewAmbientReminder(draft: CreateReminder): Boolean =
        taskStartupBarrier.isOpen() && ambientReminderReview.isCurrent(draft) && OrionAmbientListening.eligible(app)

    internal fun dismissAmbientReminder(draft: CreateReminder) = ambientReminderReview.dismiss(draft)

    private fun drainVoiceIngress() {
        transcriptHistory.value?.drain()
        try {
            voiceIngress?.drain()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw interrupted
        } catch (_: Exception) {
            refreshVoiceHealth(failure = true)
        } finally {
            reminderDelivery?.flushAuthorized()
        }
    }

    private suspend fun answerVoiceQuestion(question: String, correlationId: UUID, session: UUID): String? {
        if (!OrionS21CortexPreview.enabled) return null
        val owner = cortexRuntime() ?: return null
        val adapter = network.orion.app.chat.OrionChatCortexAdapter(clock) {
            network.orion.app.chat.OrionOwnedChatRuntime(owner, ::recordPreviewInference)
        }
        val model = adapter.configuration() ?: return null
        if (model.promptStyle != network.orion.core.orchestrator.chat.OrionChatPromptStyle.PLAIN_TEXT) return null
        val history = voiceTranscriptPreview.conversationBefore(session)
        val prompt = network.orion.core.orchestrator.chat.OrionChatContext.build(question, history, model)?.prompt ?: return null
        val output = StringBuilder()
        val generation = adapter.generate(model, prompt, correlationId.toString()) { delta ->
            require(output.length + delta.length <= 4_096)
            output.append(delta)
        }
        generation.failureMessage?.let { return it }
        val answer = network.orion.core.orchestrator.chat.OrionStructuredResponse.plainTextMessage(output.toString(), question)?.text
            ?: return network.orion.core.orchestrator.chat.OrionStructuredResponse.PLAIN_TEXT_FAILURE_MESSAGE
        voiceTranscriptPreview.stageExchange(session, question, answer, OrionMemoryOrigin.LLM_INFERRED)
        return answer
    }

    private fun voiceAvailability(): OrionHealthStatus {
        if (voiceIngress == null) return OrionHealthStatus.UNAVAILABLE
        val permission = app.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        return if (permission && network.orion.voice.service.OrionVoiceModel.availableForVoice(app))
            OrionHealthStatus.HEALTHY else OrionHealthStatus.UNAVAILABLE
    }

    internal fun scheduleForegroundReminder(commitment: network.orion.app.voice.OrionAmbientCommitment): String =
        reminderDelivery?.automaticReminder?.submit(commitment) ?: network.orion.app.reminderdelivery.OrionForegroundReminder.UNAVAILABLE

    internal fun scheduleRequestedReminder(command: network.orion.core.commands.reminders.CreateReminder): String =
        reminderDelivery?.automaticReminder?.submitRequested(command) ?: network.orion.app.reminderdelivery.OrionForegroundReminder.UNAVAILABLE

    internal fun createFromDialogue(draft: OrionWrittenDraft.Creation, id: UUID): String =
        admitDialogueCreation(draft, id, expiresAt = null).message

    private fun admitDialogueCreation(draft: OrionWrittenDraft.Creation, id: UUID, expiresAt: Long?): OrionVoiceDialogueHandoff =
        when (draft) {
            is OrionWrittenDraft.Task -> {
                val kernel = taskKernel
                val result = kernel?.submitFromDialogue(CreateTask(id, draft.title, id, id), expiresAt)
                val message = taskDialogueReply(draft.title, result)
                if (kernel != null && expiresAt != null && result == TaskOperationOutcome.QUEUED)
                    OrionVoiceDialogueHandoff(message) { taskDialogueReply(draft.title, kernel.finishDialogue(id)) }
                else OrionVoiceDialogueHandoff(message)
            }
            is OrionWrittenDraft.Timer -> {
                val kernel = timerKernel
                val result = kernel?.submitFromDialogue(CreateTimer(id, draft.title, draft.seconds * 1000, id, id), expiresAt)
                val message = timerDialogueReply(draft.title, result)
                if (kernel != null && expiresAt != null && result == TimerOperationOutcome.QUEUED)
                    OrionVoiceDialogueHandoff(message) { timerDialogueReply(draft.title, kernel.finishDialogue(id)) }
                else OrionVoiceDialogueHandoff(message)
            }
        }

    private fun taskDialogueReply(title: String, result: TaskOperationOutcome?): String = when (result) {
        TaskOperationOutcome.APPLIED -> "Tarefa “$title” criada."
        TaskOperationOutcome.QUEUED -> "Pedido recebido. A tarefa aguarda processamento."
        else -> "Não consegui criar a tarefa."
    }

    private fun timerDialogueReply(title: String, result: TimerOperationOutcome?): String = when (result) {
        TimerOperationOutcome.APPLIED -> "Timer “$title” iniciado."
        TimerOperationOutcome.QUEUED -> "Pedido recebido. O timer aguarda processamento."
        else -> "Não consegui iniciar o timer."
    }

    internal fun noteForegroundInteraction() {
        lastForegroundInteraction = clock.wallNow()
    }

    internal suspend fun setAppearance(change: (OrionAppearance) -> OrionAppearance): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val config = preferences ?: return@withLock false
            try {
                mutableAppearance.value = config.updateAppearance(change)
                true
            } catch (_: java.io.IOException) {
                false
            }
        }
    }

    internal suspend fun setSentinelEnabled(enabled: Boolean): Boolean =
        updateSentinelPreference { it.setEnabled(enabled) }

    internal suspend fun setPersonalizationEnabled(enabled: Boolean): Boolean =
        updateSentinelPreference { it.setPersonalized(enabled) }

    private suspend fun updateSentinelPreference(update: (OrionSentinelRuntime) -> Boolean): Boolean = withContext(Dispatchers.IO) {
        recover()
        mutex.withLock {
            val runtime = sentinel ?: return@withLock false
            try {
                update(runtime).also { refreshSentinelPreferences(runtime) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw interrupted
            } catch (_: Exception) {
                mutableHealth.publishSubsystemObservations(clock, mapOf(OrionSubsystem.SENTINEL to OrionHealthStatus.DEGRADED))
                false
            }
        }
    }

    private fun refreshSentinelPreferences(runtime: OrionSentinelRuntime) {
        mutableSentinelEnabled.value = runtime.enabled()
        mutablePersonalizationEnabled.value = runtime.personalized()
    }

    internal suspend fun receiveSentinelFeedback(id: UUID, kind: OrionProactivityFeedbackKind): Boolean =
        withContext(Dispatchers.IO) {
            recover()
            mutex.withLock { sentinel?.receive(id, kind) == true }
        }

    internal fun noteSentinelOpened(id: UUID) {
        launchCoreMaintenance { receiveSentinelFeedback(id, OrionProactivityFeedbackKind.OPENED) }
    }

    private fun taskOperationFailed() {
        taskStartupBarrier.beginRecovery()
        taskWriteReady = false
        taskStorageReady = false
        taskAdmissions.invalidateAdmissions()
        reminderAdmissions.invalidateAdmissions()
        timerAdmissions.invalidateAdmissions()
        memoryAdmissions.invalidateAdmissions()
        notificationAdmissions.invalidateAdmissions()
        reminderDelivery?.invalidateAdmissions()
        mutableHealth.publishSubsystemObservations(clock, mapOf(OrionSubsystem.ACTION_OUTBOX to OrionHealthStatus.FAILED))
    }

    @Synchronized fun start() {
        if (startupJob?.isActive == true) return
        startupJob = launchCoreMaintenance {
            registerForceStopCompletionListener()
            // Recovery returns before delivery. Due confirmed work cannot wait for
            // a deferrable JobScheduler/WorkManager opportunity after cold startup.
            requestReconciliation()
            provisionPreviewModel()
            if (OrionS21CortexPreview.enabled) cortexRuntime()?.observePreviewExitHistory()
        }
    }

    override suspend fun recover(): CoreReadiness = withContext(Dispatchers.IO) { mutex.withLock {
        if (taskStartupBarrier.isOpen() && taskKernel != null && reminderKernel != null && timerKernel != null &&
            memoryKernel != null && notificationKernel != null && health.value.core.readiness.isStartupBarrierOpen &&
            health.value.subsystems[OrionSubsystem.FIELD_KEYS] == OrionHealthStatus.HEALTHY) return@withLock health.value.core.readiness
        val ticket = taskStartupBarrier.beginRecovery()
        taskWriteReady = false
        taskStorageReady = false
        mutableSentinelEnabled.value = null
        mutablePersonalizationEnabled.value = null
        taskAdmissions.invalidateAdmissions()
        reminderAdmissions.invalidateAdmissions()
        timerAdmissions.invalidateAdmissions()
        memoryAdmissions.invalidateAdmissions()
        notificationAdmissions.invalidateAdmissions()
        reminderDelivery?.invalidateAdmissions()
        val correlation = UUID.randomUUID()
        val states = initial.toMutableMap()
        var stage = OrionSubsystem.DATABASE
        logger.record(correlation, OrionLogComponent.BOOTSTRAP, OrionLogEvent.STARTING, OrionLogSeverity.INFO)
        states[OrionSubsystem.DATABASE] = OrionHealthStatus.RECOVERING
        states[OrionSubsystem.CONFIGURATION] = OrionHealthStatus.RECOVERING
        publish(states)
        try {
            val db = database ?: OrionDatabaseFactory.open(app).also { database = it }
            db.verifyStructure()
            databaseFormatVersion = db.metadata().formatVersion()
            databaseSchemaVersion = db.openHelper.readableDatabase.version
            states[OrionSubsystem.DATABASE] = OrionHealthStatus.HEALTHY
            publish(states)
            stage = OrionSubsystem.CONFIGURATION
            val config = preferences ?: OrionPreferencesStore.open(app).also { preferences = it }
            val snapshot = config.read()
            configurationFormatVersion = snapshot.formatVersion
            mutableAppearance.value = snapshot.appearance
            states[OrionSubsystem.CONFIGURATION] = OrionHealthStatus.HEALTHY
            stage = OrionSubsystem.FIELD_KEYS
            val keys = AndroidKeystoreFieldKeyProvider.open(app)
            val keyState = FirstInstallFieldKeys(keys,
                attempted = { config.read().fieldKeyProvisioningAttempted },
                markAttempted = { config.markFieldKeyProvisioningAttempted() },
                provisionIfStorageEmpty = {
                    var result: FieldKeyLifecycleResult? = null
                    db.runInTransaction {
                        if (!db.records().hasEncryptedRecords() && !OrionPrivatePayloadStore.hasArtifacts(app))
                            result = keys.provisionNewInstallation()
                    }
                    result
                }).initialize()
            states[OrionSubsystem.FIELD_KEYS] = if (keyState == FieldKeyInitialization.READY)
                OrionHealthStatus.HEALTHY else OrionHealthStatus.FAILED
            logger.record(correlation, OrionLogComponent.STORAGE, OrionLogEvent.STORAGE_READY, OrionLogSeverity.INFO)
            val exits = try {
                AndroidApplicationExitMonitor(app).recentExits().also {
                    states[OrionSubsystem.EXIT_MONITOR] = OrionHealthStatus.HEALTHY
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Optional evidence unavailable; inference remains denied in all cases.
                states[OrionSubsystem.EXIT_MONITOR] = OrionHealthStatus.DEGRADED
                emptyList()
            }
            lastExitReason = exits.firstOrNull()?.reason
            lastExitKind = exits.firstOrNull()?.kind?.name
            recentMemoryLimiterObserved = if (states[OrionSubsystem.EXIT_MONITOR] == OrionHealthStatus.HEALTHY)
                exits.any { it.kind == network.orion.core.exitinfo.ProcessExitKind.MEMORY_LIMITER } else null
            sampleForceStop(config)
            voiceIngress?.closeConversation()
            voiceIngress = null
            mutableTranscriptHistory.value = null
            ambientReminderReview.reset()
            if (keyState == FieldKeyInitialization.READY) {
                taskStorageReady = true
                mutableTranscriptHistory.value = OrionTranscriptHistory(db, OrionFieldEncryption(keys), clock,
                    taskStartupBarrier, { health.value.core.readiness }, { app.filesDir.usableSpace })
                val kernel = OrionTaskKernel(db, OrionFieldEncryption(keys), clock, taskStartupBarrier, taskAdmissions,
                    { health.value.core.readiness }, { taskStorageReady })
                taskKernel = kernel // Its ingress remains GATED by the actual barrier.
                voiceIngress = network.orion.app.voice.OrionVoiceIngress(db, OrionFieldEncryption(keys), clock,
                    taskStartupBarrier, { health.value.core.readiness }, { taskStorageReady },
                    { app.getSystemService(android.os.BatteryManager::class.java)
                        ?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 } },
                    db.tasks()::openVoiceTaskCount, kernel::prepareVoiceTask,
                    conversationScope = scope.takeIf { OrionS21CortexPreview.enabled }, answerQuestion = ::answerVoiceQuestion,
                    transcriptPreview = voiceTranscriptPreview,
                    scheduleDialogueReminder = { notice ->
                        reminderDelivery?.automaticReminder?.submitFromVoice(notice)
                            ?: OrionVoiceDialogueHandoff(network.orion.app.reminderdelivery.OrionForegroundReminder.UNAVAILABLE)
                    },
                    createDialogue = ::admitDialogueCreation,
                    dialogueAvailable = { taskAdmissions.hasForegroundChannel() &&
                        presenceEvidence() == OrionPolicyEvidence.SATISFIED })
                reminderKernel = OrionReminderKernel(db, OrionFieldEncryption(keys), clock, taskStartupBarrier,
                    reminderAdmissions, { health.value.core.readiness }, { taskStorageReady })
                timerKernel = OrionTimerKernel(db, OrionFieldEncryption(keys), clock, taskStartupBarrier,
                    timerAdmissions, { health.value.core.readiness }, { taskStorageReady })
                memoryKernel = OrionMemoryKernel(db, OrionFieldEncryption(keys), clock, taskStartupBarrier,
                    memoryAdmissions, { health.value.core.readiness }, { taskStorageReady })
                notificationKernel = OrionNotificationKernel(db, OrionFieldEncryption(keys), clock, taskStartupBarrier,
                    notificationAdmissions, { health.value.core.readiness }, { taskStorageReady }, notificationPoster)
                val sentinelRuntime = OrionSentinelRuntime(app, db, OrionFieldEncryption(keys), clock, taskStartupBarrier,
                    { health.value.core.readiness }, { taskStorageReady }, { health.value.core.status },
                    observeResources = { resourceObserver.observe().also { mutableResourceProfile.value = it.policy.profile } })
                sentinel = sentinelRuntime
                refreshSentinelPreferences(sentinelRuntime)
                states[OrionSubsystem.SENTINEL] = OrionHealthStatus.HEALTHY
                val delivery = OrionReminderDeliveryPipeline(db, OrionFieldEncryption(keys), clock, taskStartupBarrier,
                    { health.value.core.readiness }, { taskStorageReady }, OrionProcessRole.MAIN,
                    { presenceEvidence() == OrionPolicyEvidence.SATISFIED }, reminderPoster,
                    speaker = AndroidOrionReminderSpeaker(app),
                    qualifiedAmbientGrant = ambientGrant,
                    onAuthorized = { id -> launchCoreMaintenance { reconcileAuthorizedReminder(id) } })
                reminderDelivery = delivery
                val scheduler = OrionSchedulingCoordinator(db, OrionFieldEncryption(keys), clock, taskStartupBarrier,
                    { health.value.core.readiness }, { taskStorageReady }, object : OrionReconciliationCursors {
                        override suspend fun read(name: String) = config.maintenanceCursor(name)
                        override suspend fun write(name: String, cursor: String?) = config.saveMaintenanceCursor(name, cursor)
                    }, delivery, reminderAlarms, alarmBackend, core = mutex)
                scheduling = scheduler
                stage = OrionSubsystem.EVENT_OUTBOX
                states[stage] = if (scheduler.publishEvents()) OrionHealthStatus.HEALTHY else OrionHealthStatus.DEGRADED
                stage = OrionSubsystem.ACTION_OUTBOX
                kernel.recoverActions()
                // Preserve bounded pre-drain cleanup without a domain-specific policy or hidden deletions.
                val retention = retentionMaintenance ?: OrionCoreRetentionMaintenance(db, clock)
                    .also { retentionMaintenance = it }
                retention.runBatch()
                states[stage] = OrionHealthStatus.HEALTHY
                stage = OrionSubsystem.REMINDERS
                db.reminderSchedules().invalidateRegistrationObservations()
                // OS registration observations were invalidated, so revisit their whole finite snapshot.
                config.saveMaintenanceCursor("reminders", null)
                config.saveMaintenanceCursor("alarm_cleanup", null)
                // Due paging survives process recreation: resetting it would let an unreadable
                // confirmed prefix starve valid later deliveries across repeated process deaths.
                val snapshotRows = scheduler.count("orion_reminders")
                val maximumBatches = snapshotRows / 200 + 2
                var reconciled = OrionReconciliationResult(false, true)
                var allHealthy = true
                for (batch in 0 until maximumBatches) {
                    reconciled = scheduler.reconcileRegistrations()
                    allHealthy = allHealthy && reconciled.healthy
                    if (reconciled.complete) break
                }
                reconciled = OrionReconciliationResult(reconciled.complete, allHealthy)
                states[stage] = if (reconciled.complete && reconciled.healthy && !reminderAudioDegraded(db))
                    OrionHealthStatus.HEALTHY else OrionHealthStatus.DEGRADED
                stage = OrionSubsystem.SCHEDULER
                check((app as OrionApplication).initializeMainSchedulerIfUnlocked())
                val workers = OrionMaintenanceScheduler(app, OrionMaintenanceWorker::class.java)
                maintenance = workers
                workers.reconcileHeartbeat().result.get(5, TimeUnit.SECONDS)
                heartbeatRegistered = true
                workers.requestReconciliation().result.get(5, TimeUnit.SECONDS)
                states[stage] = if (reconciled.complete && reconciled.healthy) OrionHealthStatus.HEALTHY else OrionHealthStatus.DEGRADED
                stage = OrionSubsystem.NOTIFICATIONS
                try {
                    notificationPoster.initializeChannels()
                    states[OrionSubsystem.NOTIFICATIONS] = notificationHealth()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw interrupted
                } catch (_: Exception) {
                    states[OrionSubsystem.NOTIFICATIONS] = OrionHealthStatus.FAILED
                }
                stage = OrionSubsystem.PERMISSIONS
                taskWriteReady = true
                states[OrionSubsystem.PERMISSIONS] = if (app.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true ||
                    notificationPermissionEvidence() != OrionPolicyEvidence.SATISFIED)
                    OrionHealthStatus.DEGRADED else OrionHealthStatus.HEALTHY
            }
            states[OrionSubsystem.VOICE] = voiceAvailability()
            states[OrionSubsystem.MEMORY_INDEX] = memoryIndexHealth(memoryKernel?.let { OrionMemoryIndexProgress.BUILDING })
            // Optional inference remains disabled; hardware/system qualification is still pending.
            states[OrionSubsystem.RESOURCES] = OrionHealthStatus.DEGRADED
            mutableResourceProfile.value = resourceObserver.observe().policy.profile
            governor = UnavailableResourceGovernor(exits)
            check(!governor.canRunInference())
            taskStartupBarrier.completeRecovery(ticket,
                calculateAndPublishHealth = { publish(states, clock.wallNow()); health.value.core.readiness },
                openIngressAndDrain = {
                    if (taskWriteReady) {
                        sentinel?.let {
                            it.drainPersonalizationRevocation()
                            refreshSentinelPreferences(it)
                        }
                        taskKernel?.ingress?.drain(25)
                        reminderKernel?.ingress?.drain(25)
                        timerKernel?.ingress?.drain(25)
                        memoryKernel?.ingress?.drain(25)
                        // Preparation/receipt only. External notification execution is NEVER a recovery callback.
                        notificationKernel?.ingress?.drain(25)
                        reminderDelivery?.drainUi(25)
                        scheduling?.ingress?.drain(25)
                    }
                    else taskStartupBarrier.abortRecovery(ticket)
                })
            // Serialized outside the barrier's publication callback.
            drainVoiceIngress()
            val event = readyLogEvent(health.value.core.readiness)
            logger.record(correlation, OrionLogComponent.RECOVERY, event,
                if (event == OrionLogEvent.CORE_DEGRADED) OrionLogSeverity.WARN else OrionLogSeverity.INFO)
        } catch (cancelled: CancellationException) {
            taskWriteReady = false
            taskStorageReady = false
            taskStartupBarrier.abortRecovery(ticket)
            throw cancelled
        } catch (interrupted: InterruptedException) {
            taskWriteReady = false
            taskStorageReady = false
            taskStartupBarrier.abortRecovery(ticket)
            Thread.currentThread().interrupt()
            throw interrupted
        } catch (_: Exception) {
            taskWriteReady = false
            taskStorageReady = false
            taskStartupBarrier.abortRecovery(ticket)
            states[stage] = OrionHealthStatus.FAILED
            publish(states)
            logger.record(correlation, OrionLogComponent.RECOVERY,
                failedRecoveryLogEvent(health.value.core.readiness), OrionLogSeverity.ERROR)
        }
        health.value.core.readiness
    } }

    internal fun recordMaintenanceFailure() {
        mutableHealth.publishSubsystemObservations(clock, mapOf(OrionSubsystem.SCHEDULER to OrionHealthStatus.DEGRADED))
    }

    private fun launchCoreMaintenance(block: suspend () -> Unit): Job =
        scope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw CancellationException("Maintenance interrupted").apply { initCause(interrupted) }
            }
            catch (_: Exception) { recordMaintenanceFailure() }
        }

    /** UI lifecycle only nudges Core-owned work; cancelling a screen cannot cancel an authorized delivery. */
    internal fun nudgeUiMaintenance() {
        launchCoreMaintenance { performMaintenance() }
    }

    /** Framework ingress is persisted before a worker may invoke any future alert. */
    internal fun receiveReminderAlarm(id: UUID, generation: Long): Job = launchCoreMaintenance {
        recover()
        val owner = mutex.withLock { scheduling?.also { it.acceptAlarm(id, generation) } }
        // Playback owns a foreground service and a durable lease. Other Core work can proceed while it speaks.
        owner?.deliverAcceptedAlarm(id, generation)
        maintenance?.requestReconciliation()?.result?.get(5, TimeUnit.SECONDS)
    }

    /** Register this committed new authorization synchronously; unique-work KEEP cannot lose its first deadline. */
    private suspend fun reconcileAuthorizedReminder(id: UUID) = withContext(Dispatchers.IO) {
        recover()
        mutex.withLock {
            val registered = scheduling?.reconcileOne(id) == true
            if (!registered) mutableHealth.publishSubsystemObservations(clock,
                mapOf(OrionSubsystem.SCHEDULER to OrionHealthStatus.DEGRADED))
            maintenance?.requestReconciliation()?.result?.get(5, TimeUnit.SECONDS)
            Unit
        }
    }

    internal suspend fun requestReconciliation(rebuildAlarmArtifacts: Boolean = false) = withContext(Dispatchers.IO) {
        recover()
        if (rebuildAlarmArtifacts) mutex.withLock {
            // A system lifecycle/time/capability event can invalidate artifacts
            // while MAIN is already alive. A prior registration is only an observation.
            database?.reminderSchedules()?.invalidateRegistrationObservations()
            preferences?.saveMaintenanceCursor("reminders", null)
            preferences?.saveMaintenanceCursor("alarm_cleanup", null)
        }
        // Framework callbacks are an opportunity to reconcile now, not merely to
        // enqueue a KEEP worker which may already be deferred by Android.
        performMaintenance()
        mutex.withLock { maintenance?.requestReconciliation()?.result?.get(5, TimeUnit.SECONDS); Unit }
    }

    private class MaintenanceBatch(
        val scheduler: OrionSchedulingCoordinator,
        val retentionBatch: RetentionResult,
        val expiredProposals: Int,
        val ingressNeedsContinuation: Boolean,
        val memoryIndexProgress: OrionMemoryIndexProgress?,
        val registrations: OrionReconciliationResult,
    )

    internal suspend fun performMaintenance(origin: OrionMaintenanceOrigin = OrionMaintenanceOrigin.SYSTEM_TRIGGER): Boolean = withContext(Dispatchers.IO) {
        recover()
        maintenancePasses.run(::prepareMaintenance, { it.scheduler.deliverDue() }) { batch, delivered ->
            finishMaintenance(batch, delivered, origin)
        }
    }

    private suspend fun prepareMaintenance(): MaintenanceBatch? {
        if (!taskStartupBarrier.isOpen() || !taskWriteReady) return null
        val scheduler = scheduling ?: return null
        preferences?.let { sampleForceStop(it) }
        taskKernel?.recoverActions()
        val db = database ?: return null
        // Existing facts and eligible retention must progress before expiry adds
        // cancellation facts; a full outbox must not block its own cleanup.
        scheduler.publishEvents()
        val retention = checkNotNull(retentionMaintenance)
        val retentionBatch = retention.runBatch()
        val delivery = reminderDelivery
        val expiredProposals = if (delivery != null)
            network.orion.app.reminderdelivery.OrionReminderDeliveryRetention(db, delivery.actions, clock).expireBatch(EXPIRATION_BATCH_SIZE)
            else 0
        val ingressNeedsContinuation = drainIngressMaintenance(listOfNotNull(
            taskKernel?.ingress?.let { it::drain },
            reminderKernel?.ingress?.let { it::drain },
            timerKernel?.ingress?.let { it::drain },
            memoryKernel?.ingress?.let { it::drain },
            notificationKernel?.ingress?.let { it::drain },
            reminderDelivery?.let { it::drainUi },
        ))
        drainVoiceIngress()
        val memoryIndexProgress = try {
            memoryKernel?.searchIndex?.backfillBatch()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw interrupted
        } catch (_: Exception) {
            OrionMemoryIndexProgress.BLOCKED
        }
        val reconciled = scheduler.reconcileRegistrations()
        return MaintenanceBatch(scheduler, retentionBatch, expiredProposals, ingressNeedsContinuation, memoryIndexProgress, reconciled)
    }

    private suspend fun finishMaintenance(batch: MaintenanceBatch, delivered: OrionReconciliationResult,
        origin: OrionMaintenanceOrigin): Boolean {
        // Recovery can replace the scheduler while the previous generation is speaking.
        if (!taskStartupBarrier.isOpen() || !taskWriteReady || scheduling !== batch.scheduler) return false
        val db = checkNotNull(database)
        val retention = checkNotNull(retentionMaintenance)
        val scheduler = batch.scheduler
        val sentinelStatus = try {
            mutableResourceProfile.value = resourceObserver.observe().policy.profile
            sentinel?.let {
                it.maintain(origin == OrionMaintenanceOrigin.HEARTBEAT, lastForegroundInteraction)
                    .also { _ -> refreshSentinelPreferences(it) }
            } ?: OrionHealthStatus.UNAVAILABLE
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw interrupted
        } catch (_: Exception) {
            OrionHealthStatus.DEGRADED
        }
        val published = scheduler.publishEvents()
        mutableHealth.publishSubsystemObservations(clock, mapOf(
            OrionSubsystem.SENTINEL to sentinelStatus,
            OrionSubsystem.MEMORY_INDEX to memoryIndexHealth(batch.memoryIndexProgress),
            OrionSubsystem.EVENT_OUTBOX to if (published) OrionHealthStatus.HEALTHY else OrionHealthStatus.DEGRADED,
            OrionSubsystem.NOTIFICATIONS to notificationHealth(),
            OrionSubsystem.PERMISSIONS to if (notificationPermissionEvidence() != OrionPolicyEvidence.SATISFIED ||
                app.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true)
                OrionHealthStatus.DEGRADED else OrionHealthStatus.HEALTHY,
            OrionSubsystem.REMINDERS to if (batch.registrations.healthy && delivered.healthy && !reminderAudioDegraded(db))
                OrionHealthStatus.HEALTHY else OrionHealthStatus.DEGRADED,
            OrionSubsystem.SCHEDULER to if (batch.registrations.healthy && batch.registrations.complete && delivered.healthy) OrionHealthStatus.HEALTHY else OrionHealthStatus.DEGRADED))
        // Retry only unfinished internal batches. Denied permission/UNKNOWN remain observable,
        // and await a later capability event/heartbeat instead of creating a tight retry loop.
        val outcome = maintenanceOutcome(batch.retentionBatch, retention.policy.batchSize, batch.expiredProposals, EXPIRATION_BATCH_SIZE,
            batch.ingressNeedsContinuation, batch.registrations, delivered, published, scheduler.hasDueEvents())
        maintenanceNeedsContinuation = outcome.needsContinuation || batch.memoryIndexProgress == OrionMemoryIndexProgress.BUILDING
        val healthy = outcome.healthy
        try {
            Log.i(OrionMaintenanceSnapshot.LOG_TAG, readMaintenanceSnapshot(app, db, clock, origin, healthy, retention.takeReport(),
                maintenanceObservationSequence.incrementAndGet()).toLogLine())
        } catch (_: Exception) {
            // Diagnostics are sampled, optional evidence. Never change authority, retry or recovery due to logging.
            Log.w(OrionMaintenanceSnapshot.LOG_TAG, "SNAPSHOT_UNAVAILABLE")
        }
        return healthy
    }

    private fun reminderAudioDegraded(db: OrionDatabase): Boolean {
        val now = clock.wallNow()
        return db.events().latestReminderAudioOutcome(now.minus(java.time.Duration.ofDays(1)).toEpochMilli(), now.toEpochMilli()) ==
            network.orion.data.database.OrionEventDao.REMINDER_SPEECH_FALLBACK
    }

    internal suspend fun schedulingDiagnostics(): OrionSchedulingDiagnostics? = withContext(Dispatchers.IO) { mutex.withLock {
        val scheduler = scheduling ?: return@withLock null
        val now = clock.wallNow()
        OrionSchedulingDiagnostics(scheduler.count("orion_reminders", "status = 'PENDING'"),
            scheduler.count("orion_reminders", "precision = 'APPROXIMATE' AND status = 'PENDING'"),
            scheduler.count("orion_domain_event_outbox", "status = 'DEAD_LETTER'"), alarmBackend.availability().name,
            heartbeatRegistered, app.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true,
            forceStopSignal, preferences?.read()?.lastForceStopDetectedAtMillis?.let(Instant::ofEpochMilli), lastExitReason, lastExitKind,
            speechFallbacksLastDay = database?.events()?.reminderSpeechFallbacks(now.minus(java.time.Duration.ofDays(1)).toEpochMilli(),
                now.toEpochMilli()) ?: 0)
    } }

    private suspend fun sampleForceStop(config: OrionPreferencesStore) {
        if (Build.VERSION.SDK_INT < 35) forceStopEvidence.markUnsupported()
        else if (forceStopEvidence.observation == network.orion.core.exitinfo.ForceStopStartupObservation.UNAVAILABLE)
            observeForceStop()
        forceStopSignal = forceStopEvidence.observation.name
        if (forceStopEvidence.needsPersistence) {
            config.recordForceStopDetection(clock.wallNow().toEpochMilli())
            forceStopEvidence.markPersisted()
        }
    }

    private fun observeForceStop() {
        if (Build.VERSION.SDK_INT < 35) return
        try {
            val start = app.getSystemService(ActivityManager::class.java)?.getHistoricalProcessStartReasons(8)
                ?.firstOrNull { it.pid == Process.myPid() } ?: return
            forceStopEvidence.observe(start.wasForceStopped(),
                start.startupState == android.app.ApplicationStartInfo.STARTUP_STATE_FIRST_FRAME_DRAWN)
        } catch (_: Exception) { /* Missing/incomplete startup evidence stays explicitly unavailable. */ }
    }

    /** A foreground activity can be a new startup after a prior background process start. */
    internal fun observeForegroundStartup() {
        // Arm before this activity can draw its first frame. An asynchronously
        // queued registration can miss completion on Android 15 implementations.
        // The SDK callback and every durable write still run on Core's IO scope.
        registerForceStopCompletionListener(replaceExisting = true)
    }

    /**
     * The public callback identifies THIS startup even on builds whose historical
     * records report pid=0. Never associate an old wasForceStopped=true by PID guesswork.
     * Completion is asynchronous and automatically removes the listener after one callback.
     */
    @Synchronized private fun registerForceStopCompletionListener(replaceExisting: Boolean = false) {
        if (Build.VERSION.SDK_INT < 35 || forceStopListenerRegistered && !replaceExisting) return
        try {
            val manager = app.getSystemService(ActivityManager::class.java) ?: return
            if (replaceExisting) {
                // Some framework implementations append a consumer to the old
                // transport instead of re-arming it for the foreground startup.
                forceStopCompletionListener?.let { manager.removeApplicationStartInfoCompletionListener(it) }
                forceStopCompletionListener = null
                forceStopListenerRegistered = false
            }
            val listener = java.util.function.Consumer<android.app.ApplicationStartInfo> { start ->
                val observed = start.wasForceStopped()
                launchCoreMaintenance {
                    mutex.withLock {
                        forceStopEvidence.observe(observed, startupComplete = true)
                        preferences?.let { sampleForceStop(it) }
                    }
                }
            }
            manager.addApplicationStartInfoCompletionListener(java.util.concurrent.Executor { task ->
                launchCoreMaintenance { task.run() }
            }, listener)
            forceStopCompletionListener = listener
            forceStopListenerRegistered = true
        } catch (_: Exception) { /* Public optional startup evidence remains unavailable and retryable. */ }
    }

    private fun publish(states: Map<OrionSubsystem, OrionHealthStatus>, lastRecovery: Instant? = null) {
        mutableHealth.value = OrionHealthAggregator.aggregate(states, clock.wallNow(), lastRecovery)
    }

    private fun memoryIndexHealth(progress: OrionMemoryIndexProgress?): OrionHealthStatus = when (progress) {
        OrionMemoryIndexProgress.READY -> OrionHealthStatus.HEALTHY
        OrionMemoryIndexProgress.BUILDING -> OrionHealthStatus.RECOVERING
        OrionMemoryIndexProgress.BLOCKED -> OrionHealthStatus.DEGRADED
        null -> OrionHealthStatus.UNAVAILABLE
    }

    private fun notificationHealth(): OrionHealthStatus {
        val channels = listOf(notificationPoster.availability(), reminderPoster.availability())
        return when {
            channels.any { it == NotificationAvailability.UNAVAILABLE } -> OrionHealthStatus.UNAVAILABLE
            channels.all { it == NotificationAvailability.AVAILABLE } -> OrionHealthStatus.HEALTHY
            else -> OrionHealthStatus.DEGRADED
        }
    }

    /** A permission/settings return refreshes observations, never opens ingress or creates consent. */
    internal fun refreshNotificationHealth() {
        launchCoreMaintenance { mutex.withLock {
            if (notificationKernel == null) return@withLock
            preferences?.let { sampleForceStop(it) }
            val observed = mutableMapOf<OrionSubsystem, OrionHealthStatus>()
            try {
                observed[OrionSubsystem.NOTIFICATIONS] = notificationHealth()
                observed[OrionSubsystem.PERMISSIONS] = if (notificationPermissionEvidence() != OrionPolicyEvidence.SATISFIED ||
                    app.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true)
                    OrionHealthStatus.DEGRADED else OrionHealthStatus.HEALTHY
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw interrupted
            } catch (_: Exception) {
                observed[OrionSubsystem.NOTIFICATIONS] = OrionHealthStatus.UNAVAILABLE
                observed[OrionSubsystem.PERMISSIONS] = OrionHealthStatus.DEGRADED
            }
            mutableHealth.publishSubsystemObservations(clock, observed)
            maintenance?.requestReconciliation()?.result?.get(5, TimeUnit.SECONDS)
        } }
    }
}

private const val EXPIRATION_BATCH_SIZE = 100

private class AndroidApplicationExitMonitor(context: Context) : ApplicationExitMonitor {
    private val manager = context.getSystemService(ActivityManager::class.java)
    private val memoryLimiterReason = dedicatedMemoryLimiterReason()
    override suspend fun recentExits(): List<ProcessExitSignal> =
        manager.getHistoricalProcessExitReasons(null, 0, 8).map {
            network.orion.core.exitinfo.OrionProcessExitClassifier.classify(it.reason, Instant.ofEpochMilli(it.timestamp),
                it.description, memoryLimiterReason)
        }
}

private fun dedicatedMemoryLimiterReason(): Int? = try {
    android.app.ApplicationExitInfo::class.java.getField("REASON_MEMORY_LIMITER").getInt(null).takeIf { it > 16 }
} catch (_: ReflectiveOperationException) { null } catch (_: SecurityException) { null }
