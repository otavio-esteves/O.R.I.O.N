package network.orion.voice.service

import android.annotation.SuppressLint
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.util.Log
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import network.orion.core.ipc.IpcSchemaVersion
import network.orion.core.ipc.OrionVoiceSource
import network.orion.core.ipc.VoiceUtteranceRequest
import network.orion.core.time.AndroidOrionClock
import network.orion.voice.ipc.OrionBoundVoiceCoreClient
import network.orion.voice.ipc.VoiceCoreConnectionState

/** Opt-in development service. Android owns its foreground lifecycle. */
class OrionAmbientCaptureQualificationService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val clock by lazy { AndroidOrionClock(contentResolver) }
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private val power by lazy { getSystemService(PowerManager::class.java) }
    private val presence = OrionAmbientPresence()
    private var started = false
    private var nextDecode: TimeSource.Monotonic.ValueTimeMark? = null
    private val parakeet by lazy { OrionParakeet.verified(this) }
    private var parakeetUnavailable = false
    private var backend: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!OrionAmbientListening.eligible(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (started) return START_STICKY
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "Escuta ambiental",
            NotificationManager.IMPORTANCE_LOW))
        try {
            startForeground(OrionAmbientListening.NOTIFICATION_ID,
                notification(OrionAmbientListeningState.WAITING), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (_: RuntimeException) {
            Log.i(OrionAmbientListening.TAG, "FOREGROUND_DENIED")
            stopSelf()
            return START_NOT_STICKY
        }
        started = true
        scope.launch {
            try {
                listen()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Log.i(OrionAmbientListening.TAG, "CAPTURE_UNAVAILABLE")
            } finally {
                stopSelf()
            }
        }
        return START_STICKY
    }

    private suspend fun listen() = coroutineScope {
        val worker = launch {
            OrionAmbientAudioPriority.interactive.collectLatest { interactive ->
                if (interactive) {
                    publish(OrionAmbientListeningState.INTERACTIVE_VOICE)
                } else {
                    while (OrionAmbientListening.eligible(this@OrionAmbientCaptureQualificationService)) {
                        val question = captureSession() ?: break
                        replyToPresence(question)
                    }
                }
            }
        }
        try {
            while (OrionAmbientListening.eligible(this@OrionAmbientCaptureQualificationService)) delay(1_000)
        } finally {
            OrionAmbientAudioPriority.cancelDecode()
            worker.cancel()
        }
    }

    private data class Segment(
        val pcm: ShortArray,
        val capturedAt: Instant,
        val queuedAt: TimeSource.Monotonic.ValueTimeMark = TimeSource.Monotonic.markNow(),
    )

    private sealed interface DecodeWork {
        data object WarmUp : DecodeWork
        data class Audio(val segment: Segment) : DecodeWork
    }

    private suspend fun captureSession(): TimeMark? = coroutineScope {
        val segments = Channel<Segment>(
            capacity = 3,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
            onUndeliveredElement = { it.pcm.fill(0) },
        )
        val warmups = Channel<Unit>(Channel.CONFLATED)
        val greeting = CompletableDeferred<TimeMark>()
        val voiceActive = AtomicBoolean(false)
        val recording = AtomicReference(OrionAmbientListeningState.WAITING)
        val decoder = launch {
            try {
                var model: File? = null
                while (true) {
                    val work = select<DecodeWork?> {
                        segments.onReceiveCatching { it.getOrNull()?.let { segment -> DecodeWork.Audio(segment) } }
                        warmups.onReceiveCatching { if (it.isSuccess) DecodeWork.WarmUp else null }
                    } ?: break
                    if (work == DecodeWork.WarmUp) {
                        if (!parakeetUnavailable && voiceActive.get() && captureAllowed(recording) && !thermallyRestricted()) {
                            parakeet?.let { transcribeParakeet(it, null, segments, recording, voiceActive, greeting) }
                        }
                        continue
                    }
                    val segment = (work as DecodeWork.Audio).segment
                    try {
                        if (!awaitDecodeSlot(segment, recording)) continue
                        val preferred = if (parakeetUnavailable) null else parakeet
                        if (preferred != null && transcribeParakeet(preferred, segment, segments, recording, voiceActive, greeting)) continue
                        if (model == null) {
                            if (!OrionVoiceModel.present(this@OrionAmbientCaptureQualificationService))
                                OrionVoiceModel.installBundled(this@OrionAmbientCaptureQualificationService)
                            model = OrionVoiceModel.verified(this@OrionAmbientCaptureQualificationService)
                        }
                        if (model == null) {
                            Log.i(OrionAmbientListening.TAG, "MODEL_UNAVAILABLE")
                            nextDecode = TimeSource.Monotonic.markNow() + 15.seconds
                        } else transcribeWhisper(model, segment, recording, greeting)
                    } finally {
                        segment.pcm.fill(0)
                    }
                }
            } catch (_: LinkageError) {
                Log.i(OrionAmbientListening.TAG, "MODEL_UNAVAILABLE")
            } finally {
                segments.cancel()
                warmups.cancel()
            }
        }
        val recorder = async {
            OrionAmbientAudioPriority.ambient.withLock {
                if (!OrionAmbientAudioPriority.interactive.value) measure(segments, warmups, recording, voiceActive)
            }
        }
        try {
            select {
                greeting.onAwait { it }
                recorder.onAwait { null }
            }
        } finally {
            segments.cancel()
            warmups.cancel()
            OrionAmbientAudioPriority.cancelDecode()
            decoder.cancel()
            recorder.cancel()
        }
    }

    private suspend fun replyToPresence(captured: TimeMark) = OrionAmbientAudioPriority.ambient.withLock {
        if (OrionAmbientAudioPriority.interactive.value || !OrionAmbientListening.eligible(this) ||
            !presence.beginReply(captured)) return@withLock
        publish(OrionAmbientListeningState.INTERACTIVE_VOICE)
        val played = try {
            playOrionAmbientPresence(this)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            false
        }
        Log.i(OrionAmbientListening.TAG, if (played) "PRESENCE_REPLIED" else "PRESENCE_AUDIO_UNAVAILABLE")
        if (played) delay(250)
    }

    @SuppressLint("MissingPermission")
    private suspend fun measure(
        segments: Channel<Segment>,
        warmups: Channel<Unit>,
        recording: AtomicReference<OrionAmbientListeningState>,
        voiceActive: AtomicBoolean,
    ) {
        if (!OrionAmbientListening.eligible(this)) return
        val rate = OrionVoiceActivityDetection.sampleRate
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val channels = AudioFormat.CHANNEL_IN_MONO
        val minimum = AudioRecord.getMinBufferSize(rate, channels, encoding)
        check(minimum > 0)
        val recorder = AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(channels).setEncoding(encoding).build())
            .setBufferSizeInBytes(maxOf(minimum, rate / 5)).build()
        val vad = OrionSileroVad.open(this)
        var useVad = vad != null
        Log.i(OrionAmbientListening.TAG, if (useVad) "VAD_SILERO_READY" else "VAD_LEVEL_FALLBACK")
        val frame = ShortArray(if (useVad) OrionSileroVad.frameSamples else OrionVoiceActivityDetection.frameSamples)
        val speech = OrionAmbientSpeechBuffer(frame.size)
        val callback = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
                val config = configs.firstOrNull { it.clientAudioSessionId == recorder.audioSessionId }
                recording.set(captureState(config))
            }
        }
        try {
            check(recorder.state == AudioRecord.STATE_INITIALIZED)
            recorder.registerAudioRecordingCallback(mainExecutor, callback)
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            recording.compareAndSet(OrionAmbientListeningState.WAITING, captureState(recorder.activeRecordingConfiguration))
            var previousState = OrionAmbientListeningState.WAITING
            var frameSize = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                val state = recording.get()
                if (state != previousState) {
                    voiceActive.set(false)
                    speech.clear()
                    if (useVad) vad?.reset()
                    frame.fill(0)
                    frameSize = 0
                    publish(state)
                    previousState = state
                }
                val read = recorder.read(frame, frameSize, frame.size - frameSize, AudioRecord.READ_NON_BLOCKING)
                check(read >= 0)
                frameSize += read
                if (frameSize == frame.size) {
                    if (state == OrionAmbientListeningState.CAPTURING) {
                        val confidence = if (useVad) vad?.confidence(frame) else null
                        if (useVad && confidence == null) {
                            useVad = false
                            speech.clear()
                            Log.i(OrionAmbientListening.TAG, "VAD_LEVEL_FALLBACK")
                        }
                        speech.accept(frame, confidence)?.let { pcm ->
                            if (!segments.trySend(Segment(pcm, clock.wallNow())).isSuccess) pcm.fill(0)
                        }
                        val confirmed = speech.confirmedSpeech
                        if (confirmed && !voiceActive.getAndSet(true)) warmups.trySend(Unit)
                        if (!confirmed) voiceActive.set(false)
                    }
                    frame.fill(0)
                    frameSize = 0
                }
                if (read == 0) delay(20)
            }
        } finally {
            voiceActive.set(false)
            frame.fill(0)
            speech.clear()
            vad?.close()
            recording.set(OrionAmbientListeningState.WAITING)
            try {
                recorder.unregisterAudioRecordingCallback(callback)
                if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
            } finally {
                recorder.release()
            }
            Log.i(OrionAmbientListening.TAG, "CAPTURE_STOPPED")
        }
    }

    private fun captureState(config: AudioRecordingConfiguration?) =
        if (config?.isClientSilenced == false) OrionAmbientListeningState.CAPTURING else OrionAmbientListeningState.SILENCED

    private fun captureAllowed(recording: AtomicReference<OrionAmbientListeningState>): Boolean =
        recording.get() == OrionAmbientListeningState.CAPTURING && !OrionAmbientAudioPriority.interactive.value &&
            OrionAmbientListening.eligible(this)

    private fun canDecode(segment: Segment, recording: AtomicReference<OrionAmbientListeningState>): Boolean =
        segment.queuedAt.elapsedNow() <= 30.seconds && captureAllowed(recording)

    private fun thermallyRestricted() = power.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE

    private suspend fun awaitDecodeSlot(
        segment: Segment,
        recording: AtomicReference<OrionAmbientListeningState>,
    ): Boolean {
        nextDecode?.let { delay(-it.elapsedNow()) }
        while (canDecode(segment, recording)) {
            if (!thermallyRestricted()) return true
            delay(1.seconds)
        }
        return false
    }

    private suspend fun transcribeParakeet(
        model: File,
        first: Segment?,
        segments: Channel<Segment>,
        recording: AtomicReference<OrionAmbientListeningState>,
        voiceActive: AtomicBoolean,
        greeting: CompletableDeferred<TimeMark>,
    ): Boolean {
        if (!captureAllowed(recording) || thermallyRestricted() || (first != null && !canDecode(first, recording))) return true
        if (!OrionParakeet.hasHeadroom(this)) return false
        val reservation = OrionVoiceMemoryEndpoint.acquireHeavy(this) ?: return false
        var recognizer: OrionLocalRecognition? = null
        var next: Segment? = first
        val expires = TimeSource.Monotonic.markNow() + 30.seconds
        return reservation.use {
            try {
                if (first == null) {
                    recognizer = decodeUnderWatchdog { openParakeet(model) } ?: return@use true
                    next = receiveSegment(segments, if (voiceActive.get()) 8.seconds else 2.seconds)
                }
                while (next != null) {
                    val segment = next
                    var reuseForWhisper = false
                    try {
                        if (!canDecode(segment, recording) || thermallyRestricted()) return@use true
                        val text = decodeUnderWatchdog {
                            val engine = recognizer ?: openParakeet(model)?.also { recognizer = it }
                                ?: return@decodeUnderWatchdog null
                            currentCoroutineContext().ensureActive()
                            if (!canDecode(segment, recording) || thermallyRestricted()) return@decodeUnderWatchdog null
                            reportBackend("STT_PARAKEET")
                            try {
                                engine.transcribe(segment.pcm)
                            } catch (_: RuntimeException) {
                                parakeetUnavailable = true
                                Log.i(OrionAmbientListening.TAG, "STT_PARAKEET_UNAVAILABLE")
                                null
                            }
                        }
                        if (parakeetUnavailable) {
                            reuseForWhisper = segment === first
                            return@use !reuseForWhisper
                        }
                        publishTranscript(text, segment, recording, greeting)
                    } finally {
                        if (!reuseForWhisper) segment.pcm.fill(0)
                    }
                    val wait = minOf(-expires.elapsedNow(), if (voiceActive.get()) 8.seconds else 2.seconds)
                    if (greeting.isCompleted || wait <= Duration.ZERO || thermallyRestricted() ||
                        OrionAmbientAudioPriority.interactive.value) break
                    next = receiveSegment(segments, wait)
                }
                true
            } finally {
                recognizer?.close()
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun receiveSegment(segments: Channel<Segment>, wait: Duration): Segment? = select {
        segments.onReceiveCatching { it.getOrNull() }
        onTimeout(wait.inWholeMilliseconds) { null }
    }

    private fun openParakeet(model: File): OrionLocalRecognition? = OrionParakeet.open(model).also {
        if (it == null) {
            parakeetUnavailable = true
            Log.i(OrionAmbientListening.TAG, "STT_PARAKEET_UNAVAILABLE")
        }
    }

    private suspend fun transcribeWhisper(model: File, segment: Segment,
        recording: AtomicReference<OrionAmbientListeningState>, greeting: CompletableDeferred<TimeMark>) {
        if (!canDecode(segment, recording) || thermallyRestricted()) return
        val reservation = OrionVoiceMemoryEndpoint.acquireHeavy(this) ?: return
        val text = reservation.use {
            decodeUnderWatchdog { operation ->
                reportBackend("STT_WHISPER")
                val bytes = OrionWhisper.transcribe(operation, model.absolutePath, segment.pcm, ambient = true)
                try { bytes?.let { runCatching { it.decodeToString(throwOnInvalidSequence = true).trim() }.getOrNull() } }
                finally { bytes?.fill(0) }
            }
        }
        publishTranscript(text, segment, recording, greeting)
    }

    private suspend fun <T> decodeUnderWatchdog(decode: suspend (Long) -> T?): T? {
        val operation = OrionVoiceCapture.nextOperationId()
        if (!OrionAmbientAudioPriority.beginDecode(operation)) return null
        val watchdog = Handler(Looper.getMainLooper())
        val terminate = Runnable {
            if (Application.getProcessName() == "$packageName:voice_session") {
                Log.i(OrionAmbientListening.TAG, "DECODE_TIMEOUT")
                stopSelf()
                Process.killProcess(Process.myPid())
            }
        }
        watchdog.postDelayed(terminate, 25_000)
        val startedAt = TimeSource.Monotonic.markNow()
        try {
            currentCoroutineContext().ensureActive()
            return decode(operation)
        } finally {
            watchdog.removeCallbacks(terminate)
            OrionAmbientAudioPriority.endDecode()
            val rest = (startedAt.elapsedNow() / 4).coerceIn(500.milliseconds, 3.seconds)
            nextDecode = TimeSource.Monotonic.markNow() + rest
        }
    }

    private fun reportBackend(engine: String) {
        if (backend == engine) return
        backend = engine
        Log.i(OrionAmbientListening.TAG, engine)
    }

    private suspend fun publishTranscript(
        text: String?,
        segment: Segment,
        recording: AtomicReference<OrionAmbientListeningState>,
        greeting: CompletableDeferred<TimeMark>,
    ) {
        currentCoroutineContext().ensureActive()
        if (text.isNullOrBlank() || !captureAllowed(recording)) return
        val addressed = presence.matches(text, segment.queuedAt)
        val core = OrionBoundVoiceCoreClient(this)
        try {
            if (core.connect() == VoiceCoreConnectionState.CONNECTED && captureAllowed(recording)) {
                currentCoroutineContext().ensureActive()
                val request = VoiceUtteranceRequest(IpcSchemaVersion(1), UUID.randomUUID(), UUID.randomUUID(),
                    text, true, "pt-BR", segment.capturedAt, OrionVoiceSource.AMBIENT_QUALIFICATION, 0, UUID.randomUUID())
                core.archiveTranscript(request)
                currentCoroutineContext().ensureActive()
                if (!addressed && text.length <= 240 && captureAllowed(recording)) core.submitUtterance(request)
            }
        } finally {
            withContext(NonCancellable) { core.disconnect() }
        }
        currentCoroutineContext().ensureActive()
        if (addressed && captureAllowed(recording)) greeting.complete(segment.queuedAt)
    }

    @SuppressLint("MissingPermission") // The foreground service survives a denied notification permission.
    private suspend fun publish(state: OrionAmbientListeningState) = withContext(Dispatchers.Main.immediate) {
        if (!started) return@withContext
        val event = when (state) {
            OrionAmbientListeningState.CAPTURING -> "CAPTURE_ACTIVE"
            OrionAmbientListeningState.SILENCED -> "CAPTURE_SILENCED"
            else -> "CAPTURE_SUSPENDED_FOR_VOICE"
        }
        Log.i(OrionAmbientListening.TAG, event)
        notifications.notify(OrionAmbientListening.NOTIFICATION_ID, notification(state))
    }

    private fun notification(state: OrionAmbientListeningState): Notification {
        val pause = PendingIntent.getBroadcast(this, OrionAmbientListening.NOTIFICATION_ID,
            Intent(this, OrionAmbientPauseReceiver::class.java).setAction(OrionAmbientListening.PAUSE_ACTION),
            PendingIntent.FLAG_IMMUTABLE)
        val description = when (state) {
            OrionAmbientListeningState.CAPTURING -> "Microfone ativo"
            OrionAmbientListeningState.SILENCED -> "Microfone silenciado pelo Android"
            OrionAmbientListeningState.INTERACTIVE_VOICE -> "Em pausa durante a conversa"
            else -> "Aguardando o microfone"
        }
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("O.R.I.O.N. · escuta ambiental")
            .setContentText(description)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(Notification.Action.Builder(
                Icon.createWithResource(this, android.R.drawable.ic_media_pause), "Pausar", pause,
            ).build())
        builder.extras.putString(OrionAmbientListening.NOTIFICATION_STATE, state.name)
        return builder.build()
    }

    override fun onDestroy() {
        started = false
        scope.cancel()
        OrionAmbientAudioPriority.cancelDecode()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private companion object {
        const val CHANNEL = "orion_ambient_qualification"
    }
}
