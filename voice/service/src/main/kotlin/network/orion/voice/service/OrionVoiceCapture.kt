package network.orion.voice.service

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import java.io.Closeable
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import network.orion.core.ipc.IpcSchemaVersion
import network.orion.core.ipc.OrionVoiceResponseKind
import network.orion.core.ipc.OrionVoiceSource
import network.orion.core.ipc.OrionVoiceTerminalState
import network.orion.core.ipc.VoiceUtteranceRequest
import network.orion.core.time.AndroidOrionClock
import network.orion.voice.ipc.ORION_VOICE_REPLY_TIMEOUT_MILLIS
import network.orion.voice.ipc.OrionBoundVoiceCoreClient
import network.orion.voice.ipc.OrionVoiceAdmission
import network.orion.voice.ipc.VoiceCoreConnectionState

/** One explicit push-to-talk capture in :voice_session, shared by the app and the system overlay. */
internal class OrionVoiceCapture(
    private val context: Context,
    private val scope: CoroutineScope,
    private val id: UUID,
    private val mayCapture: () -> Boolean,
    private val visualMeter: (() -> OrionVisualVoiceMeter?)? = null,
    private val observe: (OrionVoiceSessionState, String?, Boolean) -> Unit,
) {
    private val operation = nextOperationId()
    private val requestId = UUID.randomUUID()
    private val finishRequested = AtomicBoolean()
    private val decoding = AtomicBoolean()
    private val watchdog = Handler(Looper.getMainLooper())
    private var job: Job? = null
    private var terminal = false

    fun start(onComplete: () -> Unit) {
        check(job == null)
        val capture = scope.launch(start = CoroutineStart.LAZY) { run() }
        job = capture
        capture.invokeOnCompletion { watchdog.post { onComplete() } }
        capture.start()
    }

    /** A final answer for the visible energy prompt. No submit, history, transcript preview or Skill. */
    suspend fun recognizePowerAnswer(): Int {
        requireCaptureAuthority()
        job = currentCoroutineContext()[Job]
        return try {
            val text = captureTranscript()?.text ?: return network.orion.voice.ipc.OrionPowerNotice.UNRECOGNIZED
            requireCaptureAuthority()
            network.orion.voice.ipc.OrionPowerNotice.classify(text)
        } finally { job = null }
    }

    fun finishCapture() {
        finishRequested.set(true)
    }

    fun cancel() {
        finishCapture()
        if (decoding.get()) {
            try { OrionWhisper.cancel(operation) } catch (_: LinkageError) { }
        }
        job?.cancel()
    }

    private fun report(state: OrionVoiceSessionState, text: String? = null, confirmation: Boolean = false) {
        if (terminal) return
        terminal = state.terminal
        if (terminal) Log.i("orion_voice_capture", "TURN_${state.name}")
        observe(state, text, confirmation)
    }

    private fun requireCaptureAuthority() {
        if (!mayCapture()) throw CancellationException()
    }

    private suspend fun run() {
        val core = OrionBoundVoiceCoreClient(context)
        if (!captureLock.tryLock()) {
            report(OrionVoiceSessionState.FAILED)
            return
        }
        var ambientSuspension: Closeable? = null
        var processingCue: Job? = null
        val turn = CoroutineScope(currentCoroutineContext())
        try {
            requireCaptureAuthority()
            ambientSuspension = OrionAmbientAudioPriority.beginInteractive()
            requireCaptureAuthority()
            val transcript = captureTranscript {
                processingCue = turn.launch {
                    requireCaptureAuthority()
                    try { playOrionBundledVoiceReply(context, ORION_PROCESSING_REPLY) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: RuntimeException) { /* Transcription continues if playback fails. */ }
                }
            } ?: return
            requireCaptureAuthority()
            report(OrionVoiceSessionState.WAITING_FOR_CORE)
            val request = VoiceUtteranceRequest(IpcSchemaVersion(1), requestId, id, transcript.text, true,
                "pt-BR", transcript.capturedAt, OrionVoiceSource.PUSH_TO_TALK, 0, UUID.randomUUID())
            // Includes the foreground preview's exit cooldown and the full Cortex request deadline.
            val reply = withTimeoutOrNull(ORION_VOICE_REPLY_TIMEOUT_MILLIS) { submitAndWait(core, request) }
                ?: return report(OrionVoiceSessionState.CORE_UNAVAILABLE)
            requireCaptureAuthority()
            if (reply.text != null) {
                processingCue?.join()
                requireCaptureAuthority()
                report(OrionVoiceSessionState.SPEAKING, reply.text, reply.confirmation)
                try { speakOrionVoiceReply(context, reply.text, id.toString()) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: RuntimeException) { /* The visible response is already available. */ }
            }
            report(OrionVoiceSessionState.SUCCEEDED, reply.text, reply.confirmation)
        } catch (cancelled: CancellationException) {
            processingCue?.cancel()
            report(OrionVoiceSessionState.CANCELLED)
            throw cancelled
        } catch (_: Exception) {
            report(OrionVoiceSessionState.FAILED)
        } catch (_: LinkageError) {
            report(OrionVoiceSessionState.MODEL_UNAVAILABLE)
        } finally {
            try {
                withContext(NonCancellable) {
                    processingCue?.join()
                    try {
                        if (core.state == VoiceCoreConnectionState.CONNECTED) core.cancel(requestId)
                    } finally { core.disconnect() }
                }
            } finally {
                ambientSuspension?.close()
                captureLock.unlock()
            }
        }
    }

    private class CapturedTranscript(val text: String, val capturedAt: Instant)

    private suspend fun captureTranscript(onRecordedSpeech: () -> Unit = {}): CapturedTranscript? = coroutineScope {
        var reservation: Closeable? = null
        var recognizer: OrionLocalRecognition? = null
        val preferParakeet = optionalRecognition { OrionParakeet.available(context) } == true
        val shortTurn = if (preferParakeet) CompletableDeferred<Boolean>() else null
        val prepare = async(Dispatchers.IO, start = CoroutineStart.LAZY) {
            recognizer = optionalRecognition {
                if (!preferParakeet || !OrionParakeet.hasHeadroom(context)) return@optionalRecognition null
                val model = OrionParakeet.verified(context) ?: return@optionalRecognition null
                val nameProfile = shortTurn?.await() == true
                reservation = acquireVoiceWork()
                if (reservation == null || !OrionParakeet.hasHeadroom(context)) return@optionalRecognition null
                currentCoroutineContext().ensureActive()
                duringNativeWork { OrionParakeet.open(model, shortTurn = nameProfile) }
            }
        }
        try {
            val maxSamples = if (preferParakeet) OrionVoiceActivityDetection.maxInteractiveSamples
                else OrionVoiceActivityDetection.maxSamples
            if (!recorderLock.tryLock()) {
                report(OrionVoiceSessionState.RESOURCE_BUSY)
                return@coroutineScope null
            }
            val pcm = try {
                OrionVoiceRecorder(context).capture(finishRequested::get, ::requireCaptureAuthority, maxSamples,
                    visualMeter, shortTurn?.let { decision -> { short -> decision.complete(short) } }) {
                    if (preferParakeet) prepare.start()
                    scope.launch { if (job?.isActive == true) report(OrionVoiceSessionState.LISTENING) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SecurityException) {
                report(OrionVoiceSessionState.MICROPHONE_UNAVAILABLE)
                return@coroutineScope null
            } catch (_: IllegalStateException) {
                report(OrionVoiceSessionState.MICROPHONE_UNAVAILABLE)
                return@coroutineScope null
            } finally { recorderLock.unlock() }
            if (pcm == null) {
                Log.i("orion_voice_capture", "CAPTURE_NO_SPEECH")
                report(OrionVoiceSessionState.NO_SPEECH)
                return@coroutineScope null
            }
            val capturedAt = AndroidOrionClock(context.contentResolver).wallNow()
            report(OrionVoiceSessionState.TRANSCRIBING)
            try {
                requireCaptureAuthority()
                onRecordedSpeech()
                if (preferParakeet) prepare.await()
                requireCaptureAuthority()
                var failure = OrionVoiceSessionState.NO_SPEECH
                val text = withContext(Dispatchers.IO) {
                    var firstReading: String? = null
                    val preferred = recognizer
                    if (preferred != null) {
                        val text = try {
                            optionalRecognition { duringNativeWork { preferred.transcribe(pcm) } }
                        } catch (_: OrionUncertainClock) {
                            // Two readings disagree on the clock. End the turn without submitting a guess.
                            return@withContext null
                        }
                        if (!text.isNullOrBlank()) {
                            Log.i("orion_voice_capture", "STT_PARAKEET")
                            if (!needsPresenceReading(text, pcm.size) || shortTurn?.await() == true) return@withContext text
                            firstReading = text
                        }
                        recognizer = null
                        preferred.close()
                    }
                    if (reservation == null) reservation = acquireVoiceWork()
                    if (reservation == null) {
                        failure = OrionVoiceSessionState.RESOURCE_BUSY
                        return@withContext null
                    }
                    if (firstReading != null) return@withContext rereadPresence(firstReading) {
                        if (!OrionParakeet.hasHeadroom(context)) return@rereadPresence null
                        val model = OrionParakeet.verified(context) ?: return@rereadPresence null
                        duringNativeWork { OrionParakeet.open(model, shortTurn = true) }?.use { reader ->
                            duringNativeWork { reader.transcribe(pcm, withNameVocabulary = true) }
                        }
                    }
                    OrionVoiceModel.upgradeBundled(context)
                    val model = OrionVoiceModel.verified(context)
                    if (model == null) {
                        failure = OrionVoiceSessionState.MODEL_UNAVAILABLE
                        return@withContext null
                    }
                    Log.i("orion_voice_capture", "STT_WHISPER")
                    duringNativeWork { transcribeWhisper(model.absolutePath, pcm) }
                }
                if (!text.isNullOrBlank()) return@coroutineScope CapturedTranscript(text, capturedAt)
                if (failure == OrionVoiceSessionState.NO_SPEECH) Log.i("orion_voice_capture", "STT_EMPTY")
                report(failure)
                null
            } finally {
                pcm.fill(0)
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                prepare.cancelAndJoin()
                try { recognizer?.close() } finally { reservation?.close() }
            }
        }
    }

    private suspend fun acquireVoiceWork(): Closeable? {
        OrionVoiceMemoryEndpoint.acquireHeavy(context)?.let { return it }
        val timeout = if (OrionAmbientAudioPriority.decodeInProgress()) 10_000L else 500L
        val deadline = TimeSource.Monotonic.markNow()
        while (deadline.elapsedNow().inWholeMilliseconds < timeout) {
            delay(100)
            requireCaptureAuthority()
            OrionVoiceMemoryEndpoint.acquireHeavy(context)?.let { return it }
        }
        return null
    }

    private inline fun <T> duringNativeWork(work: () -> T): T {
        val limit = Runnable {
            if (decoding.get() && Application.getProcessName() == "${context.packageName}:voice_session") {
                Process.killProcess(Process.myPid())
            }
        }
        decoding.set(true)
        watchdog.postDelayed(limit, 25_000)
        try {
            requireCaptureAuthority()
            return work()
        } finally {
            decoding.set(false)
            watchdog.removeCallbacks(limit)
        }
    }

    private suspend fun transcribeWhisper(path: String, pcm: ShortArray): String? {
        val parts = mutableListOf<String>()
        for (range in OrionVoiceActivityDetection.whisperWindows(pcm)) {
            currentCoroutineContext().ensureActive()
            requireCaptureAuthority()
            val chunk = pcm.copyOfRange(range.first, range.last + 1)
            val bytes = try { OrionWhisper.transcribe(operation, path, chunk) } finally { chunk.fill(0) }
                ?: return null
            val text = try { bytes.decodeToString(throwOnInvalidSequence = true).trim() } finally { bytes.fill(0) }
            if (text.isEmpty()) return null
            parts.add(text)
        }
        return parts.joinToString(" ").takeIf { it.toByteArray(Charsets.UTF_8).size <= 4096 }
    }

    private data class Reply(val text: String?, val confirmation: Boolean)

    private suspend fun submitAndWait(core: OrionBoundVoiceCoreClient, request: VoiceUtteranceRequest): Reply? {
        var submitted = false
        var archiveAttempted = false
        var sequence = -1L
        var text: String? = null
        val admissionStarted = TimeSource.Monotonic.markNow()
        while (currentCoroutineContext().isActive) {
            requireCaptureAuthority()
            if (!submitted && admissionStarted.elapsedNow().inWholeMilliseconds >= 14_000) return null
            if (core.state != VoiceCoreConnectionState.CONNECTED &&
                core.connect() != VoiceCoreConnectionState.CONNECTED) {
                delay(150)
                continue
            }
            if (!submitted) {
                requireCaptureAuthority()
                if (!archiveAttempted) {
                    archiveAttempted = true
                    core.archiveTranscript(request)
                    requireCaptureAuthority()
                }
                when (core.submitUtterance(request)) {
                    OrionVoiceAdmission.ACCEPTED, OrionVoiceAdmission.QUEUED_DURING_RECOVERY,
                    OrionVoiceAdmission.DUPLICATE_REQUEST -> submitted = true
                    OrionVoiceAdmission.CORE_UNAVAILABLE -> {
                        delay(150)
                        continue
                    }
                    else -> return null
                }
            }
            val response = core.status(request.requestId, sequence)
            if (response != null && response.sequence > sequence) {
                sequence = response.sequence
                if (response.kind == OrionVoiceResponseKind.TEXT_DELTA) text = response.textDelta
                response.terminalState?.let { return if (it == OrionVoiceTerminalState.SUCCEEDED)
                    Reply(text, response.requiresConfirmation) else null }
            } else {
                delay(250)
            }
        }
        return null
    }

    companion object {
        private val operationIds = AtomicLong()
        private val captureLock = Mutex()
        private val recorderLock = Mutex()

        fun nextOperationId(): Long = operationIds.incrementAndGet()
    }
}
