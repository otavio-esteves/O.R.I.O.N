#include <jni.h>
#include <android/log.h>
#include <android/api-level.h>
#include <malloc.h>
#include <fcntl.h>
#include <unistd.h>
#include <algorithm>
#include <array>
#include <atomic>
#include <cerrno>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include "whisper.h"

namespace {
using Clock = std::chrono::steady_clock;
constexpr jsize max_samples = 16'000 * 8;
constexpr size_t max_transcript_bytes = 4096;
constexpr jsize vad_model_bytes = 885'098;
constexpr jsize vad_frame_samples = 512;
std::atomic<jlong> cancelled_through{0};
std::mutex model_lock;
std::once_flag whisper_logging;

struct Decode {
    jlong id;
    Clock::time_point deadline;
};

bool should_abort(void *context) {
    const auto &decode = *static_cast<Decode *>(context);
    return cancelled_through.load() >= decode.id || Clock::now() >= decode.deadline;
}

void discard_log(enum ggml_log_level, const char *, void *) {}

void use_private_logging() {
    std::call_once(whisper_logging, [] { whisper_log_set(discard_log, nullptr); });
}

// The pinned decoder stops at the zero-based max_tokens step even without an end-of-text token.
bool hit_token_limit(whisper_context *context, int limit) {
    const int last = whisper_full_n_segments(context) - 1;
    if (last < 0) return false;
    const int count = whisper_full_n_tokens(context, last);
    return count > limit && whisper_full_get_token_id(context, last, count - 1) != whisper_token_eot(context);
}

struct ModelBytes {
    const jbyte *bytes;
    size_t remaining;

    static size_t read(void *opaque, void *output, size_t count) {
        auto &input = *static_cast<ModelBytes *>(opaque);
        const auto copied = std::min(count, input.remaining);
        std::memcpy(output, input.bytes, copied);
        input.bytes += copied;
        input.remaining -= copied;
        return copied;
    }

    static bool eof(void *opaque) {
        return static_cast<ModelBytes *>(opaque)->remaining == 0;
    }

    static void close(void *) {}
};

void filter_synthesis_log(const __android_log_message *message) {
    if (message->tag != nullptr && std::strcmp(message->tag, "sherpa-onnx") == 0) return;
    __android_log_logd_logger(message);
}
}

extern "C" JNIEXPORT jboolean JNICALL
Java_network_orion_voice_service_OrionWhisper_releaseUnusedPages(JNIEnv *, jobject) {
    if (android_get_device_api_level() >= 34 && mallopt(M_PURGE_ALL, 0) != 0) return JNI_TRUE;
    return mallopt(M_PURGE, 0) != 0 ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_network_orion_voice_service_OrionTtsNative_beginPrivateSynthesis(JNIEnv *, jobject) {
    // Sherpa may report an unphonemizable input through both logcat and stderr.
    __android_log_set_logger(filter_synthesis_log);
    fflush(stderr);
    const int saved = dup(STDERR_FILENO);
    if (saved < 0 && errno != EBADF) return -1;
    const int discarded = open("/dev/null", O_WRONLY | O_CLOEXEC);
    if (discarded < 0) {
        if (saved >= 0) close(saved);
        return -1;
    }
    if (discarded != STDERR_FILENO) {
        const int redirected = dup2(discarded, STDERR_FILENO);
        close(discarded);
        if (redirected < 0) {
            if (saved >= 0) close(saved);
            return -1;
        }
    }
    return saved < 0 ? -2 : saved;
}

extern "C" JNIEXPORT void JNICALL
Java_network_orion_voice_service_OrionTtsNative_endPrivateSynthesis(JNIEnv *, jobject, jint saved) {
    fflush(stderr);
    if (saved == -2) close(STDERR_FILENO);
    else if (saved >= 0) {
        dup2(saved, STDERR_FILENO);
        close(saved);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_network_orion_voice_service_OrionWhisper_cancel(JNIEnv *, jobject, jlong id) {
    jlong previous = cancelled_through.load();
    while (previous < id && !cancelled_through.compare_exchange_weak(previous, id)) {}
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_network_orion_voice_service_OrionWhisper_transcribe(
        JNIEnv *env, jobject, jlong id, jstring model_path, jshortArray pcm, jboolean ambient) {
    try {
        std::lock_guard<std::mutex> guard(model_lock);
        Decode decode{id, Clock::now() + std::chrono::seconds(21)};
        if (id <= 0 || model_path == nullptr || pcm == nullptr || should_abort(&decode)) return nullptr;
        const auto length = env->GetArrayLength(pcm);
        if (length <= 0 || length > max_samples) return nullptr;
        std::vector<jshort> raw(length);
        env->GetShortArrayRegion(pcm, 0, length, raw.data());
        if (env->ExceptionCheck()) return nullptr;
        std::vector<float> waveform;
        waveform.reserve(length);
        for (const auto sample : raw) waveform.push_back(sample / 32768.0f);

        use_private_logging();
        const char *path = env->GetStringUTFChars(model_path, nullptr);
        if (path == nullptr) return nullptr;
        auto model_parameters = whisper_context_default_params();
        model_parameters.use_gpu = false;
        auto *model = whisper_init_from_file_with_params(path, model_parameters);
        env->ReleaseStringUTFChars(model_path, path);
        std::unique_ptr<whisper_context, decltype(&whisper_free)> context(model, &whisper_free);
        if (!context || should_abort(&decode)) return nullptr;

        const bool small_model = whisper_model_n_audio_layer(context.get()) == 12;
        const bool ambient_small = ambient == JNI_TRUE && small_model;
        auto parameters = whisper_full_default_params(
                ambient_small ? WHISPER_SAMPLING_BEAM_SEARCH : WHISPER_SAMPLING_GREEDY);
        parameters.n_threads = ambient_small ? 4 : 2;
        // Whisper Small needs less encoder work when the context follows the captured audio.
        // One encoder position covers 320 PCM samples.
        const int greedy_audio_ctx = small_model ? std::max(320, static_cast<int>(length / 320) + 120) : 768;
        parameters.audio_ctx = greedy_audio_ctx;
        parameters.max_tokens = 64;
        if (ambient_small) {
            double sum_squares = 0;
            for (const float sample : waveform) sum_squares += sample * sample;
            const double rms = std::sqrt(sum_squares / length);
            const double gain = std::clamp(0.04 / std::max(rms, 0.0001), 1.0, 8.0);
            for (float &sample : waveform) {
                sample = std::clamp(static_cast<float>(sample * gain), -1.0f, 1.0f);
            }
            parameters.audio_ctx = std::max(128, (length + 319) / 320 + 64);
            parameters.beam_search.beam_size = 3;
            parameters.max_tokens = 128;
        } else if (small_model) {
            parameters.initial_prompt = "Orion";
        }
        parameters.temperature_inc = 0.0f;
        parameters.language = "pt";
        parameters.no_context = true;
        parameters.no_timestamps = true;
        parameters.print_progress = false;
        parameters.print_realtime = false;
        parameters.print_timestamps = false;
        parameters.abort_callback = should_abort;
        parameters.abort_callback_user_data = &decode;
        if (whisper_full(context.get(), parameters, waveform.data(), length) != 0 || should_abort(&decode)) return nullptr;

        if (ambient_small && hit_token_limit(context.get(), parameters.max_tokens)) {
            // A capped beam can repeat a whole sentence until the token limit. Re-read the same
            // samples once using greedy search, sharing the model, cancellation and original deadline.
            parameters.strategy = WHISPER_SAMPLING_GREEDY;
            parameters.greedy.best_of = 1;
            parameters.audio_ctx = greedy_audio_ctx;
            if (whisper_full(context.get(), parameters, waveform.data(), length) != 0 || should_abort(&decode) ||
                hit_token_limit(context.get(), parameters.max_tokens)) return nullptr;
        }

        std::string text;
        for (int segment = 0; segment < whisper_full_n_segments(context.get()); ++segment) {
            const char *part = whisper_full_get_segment_text(context.get(), segment);
            if (part == nullptr) return nullptr;
            text += part;
            if (text.size() > max_transcript_bytes) return nullptr;
        }
        if (text.empty()) return nullptr;
        auto output = env->NewByteArray(static_cast<jsize>(text.size()));
        if (output != nullptr) env->SetByteArrayRegion(output, 0, static_cast<jsize>(text.size()),
                                                      reinterpret_cast<const jbyte *>(text.data()));
        return output;
    } catch (...) {
        return nullptr;
    }
}

extern "C" JNIEXPORT jlong JNICALL
Java_network_orion_voice_service_OrionSileroVadNative_create(JNIEnv *env, jobject, jbyteArray model) {
    if (model == nullptr || env->GetArrayLength(model) != vad_model_bytes) return 0;
    jbyte *bytes = env->GetByteArrayElements(model, nullptr);
    if (bytes == nullptr) return 0;
    whisper_vad_context *vad = nullptr;
    try {
        use_private_logging();
        ModelBytes input{bytes, vad_model_bytes};
        whisper_model_loader loader{&input, ModelBytes::read, ModelBytes::eof, ModelBytes::close};
        auto parameters = whisper_vad_default_context_params();
        parameters.n_threads = 1;
        parameters.use_gpu = false;
        vad = whisper_vad_init_with_params(&loader, parameters);
    } catch (...) {
        // The caller can degrade to the built-in capture detector.
    }
    env->ReleaseByteArrayElements(model, bytes, JNI_ABORT);
    return reinterpret_cast<jlong>(vad);
}

extern "C" JNIEXPORT jfloat JNICALL
Java_network_orion_voice_service_OrionSileroVadNative_evaluate(JNIEnv *env, jobject, jlong handle, jshortArray pcm) {
    auto *vad = reinterpret_cast<whisper_vad_context *>(handle);
    if (vad == nullptr || pcm == nullptr || env->GetArrayLength(pcm) != vad_frame_samples) return -1.0f;
    try {
        std::array<jshort, vad_frame_samples> raw;
        env->GetShortArrayRegion(pcm, 0, raw.size(), raw.data());
        if (env->ExceptionCheck()) return -1.0f;
        std::array<float, vad_frame_samples> samples;
        std::transform(raw.begin(), raw.end(), samples.begin(), [](jshort sample) { return sample / 32768.0f; });
        if (!whisper_vad_detect_speech_no_reset(vad, samples.data(), samples.size()) ||
                whisper_vad_n_probs(vad) != 1) return -1.0f;
        return whisper_vad_probs(vad)[0];
    } catch (...) {
        return -1.0f;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_network_orion_voice_service_OrionSileroVadNative_reset(JNIEnv *, jobject, jlong handle) {
    if (handle != 0) whisper_vad_reset_state(reinterpret_cast<whisper_vad_context *>(handle));
}

extern "C" JNIEXPORT void JNICALL
Java_network_orion_voice_service_OrionSileroVadNative_release(JNIEnv *, jobject, jlong handle) {
    if (handle != 0) whisper_vad_free(reinterpret_cast<whisper_vad_context *>(handle));
}
