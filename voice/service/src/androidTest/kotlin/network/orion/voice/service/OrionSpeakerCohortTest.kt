package network.orion.voice.service

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Qualification-only comparison against one enrollment clip. No microphone or Core ingress. */
@RunWith(AndroidJUnit4::class)
class OrionSpeakerCohortTest {
    @Test fun measureSeparateCohorts() {
        val args = InstrumentationRegistry.getArguments()
        val session = args.getString("orion_speaker_session").orEmpty()
        assumeTrue(session.isNotEmpty())
        require(UUID.fromString(session).toString() == session)
        val thresholds = args.getString("orion_cosine_thresholds").orEmpty().split(',').map(String::toDouble)
        require(thresholds.size in 1..8 && thresholds.distinct().size == thresholds.size)
        require(thresholds.all { it.isFinite() && it in -1.0..1.0 })
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val directory = File(instrumentation.context.noBackupFilesDir, "orion_speaker_$session")
        val seen = HashSet<String>()
        val enrollment = readClip(File(directory, "enrollment.pcm"), seen)
        try {
            val report = JSONObject()
            for (cohort in listOf("holdout", "others", "replay")) {
                val files = checkNotNull(File(directory, cohort).listFiles())
                require(files.size in 1..64 && files.all { it.isFile && it.name.matches(Regex("[0-9]{3}\\.pcm")) })
                val scores = mutableListOf<Double>()
                for (batch in files.sortedBy { it.name }.chunked(8)) {
                    val clips = mutableListOf<ShortArray>()
                    try {
                        batch.forEach { clips += readClip(it, seen) }
                        val measured = checkNotNull(OrionSpeakerQualification.compare(File(directory, "speaker.onnx"), enrollment, clips)) {
                            "Speaker comparison unavailable for the supplied fixtures and build."
                        }
                        check(measured.size == clips.size && measured.all { it.isFinite() && it in -1.0..1.0 })
                        scores.addAll(measured)
                    } finally {
                        clips.forEach { it.fill(0) }
                    }
                }
                report.put(cohort, metrics(scores, thresholds, genuine = cohort == "holdout"))
            }
            instrumentation.sendStatus(0, Bundle().apply { putString("orion_speaker_metrics", report.toString()) })
        } finally {
            enrollment.fill(0)
        }
    }

    @Test fun scoreAtThresholdCountsAsAMatchForEachCohort() {
        val scores = listOf(0.4, 0.5, 0.6)
        val genuine = metrics(scores, listOf(0.5), genuine = true)
        assertEquals(3, genuine.getInt("samples"))
        assertEquals(1, genuine.getJSONArray("thresholds").getJSONObject(0).getInt("false_rejections"))
        val replay = metrics(scores, listOf(0.5), genuine = false)
        assertEquals(2, replay.getJSONArray("thresholds").getJSONObject(0).getInt("false_acceptances"))
    }

    private fun metrics(scores: List<Double>, thresholds: List<Double>, genuine: Boolean): JSONObject {
        val rows = JSONArray()
        for (threshold in thresholds) {
            val matched = scores.count { it >= threshold }
            rows.put(JSONObject().put("cosine", threshold).apply {
                if (genuine) put("false_rejections", scores.size - matched)
                else put("false_acceptances", matched)
            })
        }
        return JSONObject().put("samples", scores.size).put("thresholds", rows)
    }

    private fun readClip(file: File, seen: MutableSet<String>): ShortArray {
        require(file.isFile && file.length() in 32_000L..256_000L && file.length() % 2L == 0L)
        val bytes = file.readBytes()
        try {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val key = android.util.Base64.encodeToString(digest, android.util.Base64.NO_WRAP)
            require(seen.add(key)) { "The same PCM occurs more than once in this run." }
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            return ShortArray(buffer.remaining()).also { buffer.get(it) }
        } finally {
            bytes.fill(0)
        }
    }
}
