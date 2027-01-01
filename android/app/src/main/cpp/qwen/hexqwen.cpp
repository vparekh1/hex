// CPU and Vulkan builds of Qwen3 run in separate processes. The Kotlin inference worker serializes load, run and release.
// Each request gets an independent context. Never log a transcript or tokens.
#include "copy_decode.h"
#include <jni.h>
#include <llama.h>
#include <ggml-backend.h>
#include <algorithm>
#include <atomic>
#include <chrono>
#include <memory>
#include <string>
#include <vector>

#ifdef HEX_VULKAN
#include "shader_cache.h"
hexvk::Stats hexvk::stats;
#define HEX_STAGE(text) (hexvk::stats.phase = text)
#else
#define HEX_STAGE(text) ((void)0)
#endif

namespace {
using Clock = std::chrono::steady_clock;
llama_model *model = nullptr;
std::atomic<bool> cancelled{false};

bool expired(void *data) {
    return cancelled.load() || Clock::now() >= *static_cast<Clock::time_point *>(data);
}

std::string bytes(JNIEnv *env, jbyteArray input) {
    const auto n = env->GetArrayLength(input);
    std::string text(n, 0);
    env->GetByteArrayRegion(input, 0, n, reinterpret_cast<jbyte *>(text.data()));
    return text;
}

void silent(ggml_log_level, const char *, void *) {}

constexpr int context = 2048;
bool adreno840 = false;
// Bound temporary GPU buffers and limit the number of distinct batch shapes
// seen by the driver. Keep the original CPU and other devices' prompt sizes.
int prompt_batch() { return adreno840 ? 64 : 256; }
using Context = std::unique_ptr<llama_context, decltype(&llama_free)>;
// Only a fixed system prompt may be parked between calls. Move the context
// out before processing any speech, including on cancellation or failure.
Context prepared(nullptr, llama_free);
std::vector<llama_token> prefix;
Clock::time_point deadline; // stable callback address, serialized inference worker

Context create_context() {
    HEX_STAGE("Allocating the GPU context");
    auto settings = llama_context_default_params();
#ifdef HEX_VULKAN
    // Keep the first Android path conservative. llama.cpp applies its Qualcomm
    // AVOID_8BIT_VECTORS workaround automatically based on the Vulkan driver ID.
    settings.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_DISABLED;
#endif
    settings.n_ctx = context;
    settings.n_batch = settings.n_ubatch = prompt_batch();
    settings.n_threads = settings.n_threads_batch = 4;
    settings.abort_callback = expired;
    settings.abort_callback_data = &deadline;
    return Context(llama_init_from_model(model, settings), llama_free);
}

std::vector<llama_token> tokenize(const std::string &text) {
    std::vector<llama_token> ids(context);
    int n = llama_tokenize(llama_model_get_vocab(model), text.data(), int(text.size()),
                           ids.data(), context, false, true);
    if (n <= 0 || n > context - 128) return {};
    ids.resize(n);
    return ids;
}

std::string generate(const std::string &prompt, bool prepare) {
    if (!model || prompt.empty() || expired(&deadline)) return {};
    const auto vocab = llama_model_get_vocab(model);
    auto tokens = tokenize(prompt);
    const int n = int(tokens.size());
    if (!n) return {};
    auto ctx = std::move(prepared);
    int offset = 0;
    if (ctx && prefix.size() <= tokens.size() &&
        std::equal(prefix.begin(), prefix.end(), tokens.begin()) &&
        (prepare || prefix.size() < tokens.size())) {
        offset = int(prefix.size());
    } else {
        ctx.reset();
        ctx = create_context();
    }
    if (!ctx) return {};
    std::unique_ptr<llama_batch_ext, decltype(&llama_batch_ext_free)> work(
        llama_batch_ext_init(ctx.get()), llama_batch_ext_free);
    if (!work) return {};
    auto decode = [&](const llama_token *ids, int count, int position, bool all) {
        if (expired(&deadline)) return false;
        llama_batch_ext_clear(work.get());
        for (int j = 0; j < count; ++j) {
            const int idx = llama_batch_ext_add_token(work.get(), 0, ids[j]);
            const llama_pos pos = position + j;
            if (idx < 0 || !llama_batch_ext_set_pos(work.get(), idx, &pos)) return false;
            if ((all || j == count - 1) && !llama_batch_ext_set_output_logits(work.get(), idx, true)) return false;
        }
        return llama_process(ctx.get(), LLAMA_PROCESS_TYPE_DECODE, work.get()) == 0;
    };
    HEX_STAGE(prepare ? "Processing the instructions" : "Processing the sample");
    const int batch = prompt_batch();
    for (int i = offset; i < n; i += batch) {
        if (!decode(tokens.data() + i, std::min(batch, n - i), i, false)) return {};
        // Avoid queuing several large dispatches while the same GPU drives the display.
        if (adreno840 && i + batch < n) llama_synchronize(ctx.get());
    }
    if (prepare) {
        llama_synchronize(ctx.get());
        if (expired(&deadline)) return {};
        prefix = std::move(tokens);
        prepared = std::move(ctx);
        // One-byte preparation acknowledgement. No user data crosses back.
        return adreno840 ? "2" : "1";
    }
    std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(
        llama_sampler_chain_init(llama_sampler_chain_default_params()), llama_sampler_free);
    if (!sampler) return {};
    llama_sampler_chain_add(sampler.get(), llama_sampler_init_top_k(20));
    llama_sampler_chain_add(sampler.get(), llama_sampler_init_top_p(0.9f, 1));
    llama_sampler_chain_add(sampler.get(), llama_sampler_init_temp(0.2f));
    llama_sampler_chain_add(sampler.get(), llama_sampler_init_dist(42));
    std::vector<llama_token> draft;
    // Short copy checks work on the 840. For real sections, avoid requesting
    // logits for up to 16 tokens and rolling the GPU cache back on each edit.
    // An empty draft uses the ordinary single-token sampler.
    if (adreno840 && offset > 0 && n - offset <= 32) {
        const std::string marker = "<|im_start|>user\n";
        auto begin = prompt.find(marker);
        auto end = prompt.rfind("<|im_end|>");
        if (begin != std::string::npos && end != std::string::npos && end > begin + marker.size()) {
            begin += marker.size();
            draft = tokenize(prompt.substr(begin, end - begin));
        }
    }
    std::string result;
    bool complete = false;
    auto emit = [&](llama_token token) {
        if (expired(&deadline)) return false;
        if (llama_vocab_is_eog(vocab, token)) {
            complete = true;
            return false;
        }
        char piece[512];
        const int length = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, false);
        if (length <= 0) return false;
        result.append(piece, length);
        return result.size() <= 16384;
    };
    HEX_STAGE("Generating the result");
    hex::copy_decode(draft, std::min(1024, context - n),
        [&](int row) { return llama_sampler_sample(sampler.get(), ctx.get(), row); }, emit,
        [&](const llama_token *ids, int count, int used) { return decode(ids, count, n + used, true); },
        [&](int used) { return llama_memory_seq_rm(llama_get_memory(ctx.get()), 0, n + used, -1); });
    return complete ? result : std::string{};
}
}

extern "C" JNIEXPORT jboolean JNICALL
Java_ly_anoma_hex_speech_QwenNative_load(JNIEnv *env, jobject, jbyteArray path) {
    try {
        if (model) return true;
        HEX_STAGE("Initializing the Vulkan driver");
        static const bool initialized = [] {
            llama_log_set(silent, nullptr);
            llama_backend_init();
            return true;
        }();
        (void)initialized;
        auto params = llama_model_default_params();
#ifdef HEX_VULKAN
        // Never let an unsupported device pass the on-device GPU test via CPU-only inference.
        auto gpu = ggml_backend_dev_by_name("Vulkan0");
        if (!gpu) {
            hexvk::stats.error = "No compatible Vulkan compute device was found";
            return false;
        }
        static ggml_backend_dev_t devices[] = { gpu, nullptr };
        const std::string device = ggml_backend_dev_description(gpu);
        adreno840 = device.find("Adreno") != std::string::npos && device.find("840") != std::string::npos;
        hexvk::stats.adreno840 = adreno840;
        params.devices = devices;
        params.split_mode = LLAMA_SPLIT_MODE_NONE;
        params.n_gpu_layers = -1;
#else
        params.n_gpu_layers = 0;
#endif
        params.load_mode = LLAMA_LOAD_MODE_MMAP;
        HEX_STAGE("Loading Qwen into GPU memory");
        model = llama_model_load_from_file(bytes(env, path).c_str(), params);
#ifdef HEX_VULKAN
        if (!model) hexvk::stats.error = "Could not load Qwen into GPU memory";
#endif
        return model != nullptr;
    } catch (...) { return false; }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_ly_anoma_hex_speech_QwenNative_run(JNIEnv *env, jobject, jbyteArray prompt, jint millis, jboolean prepare) {
    try {
        HEX_STAGE("Tokenizing the input");
        cancelled.store(false);
        deadline = Clock::now() + std::chrono::milliseconds(millis);
        const auto result = generate(bytes(env, prompt), prepare);
        if (result.empty()) return nullptr;
        auto out = env->NewByteArray(jsize(result.size()));
        if (out) env->SetByteArrayRegion(out, 0, jsize(result.size()), reinterpret_cast<const jbyte *>(result.data()));
        return out;
    } catch (...) { return nullptr; }
}

extern "C" JNIEXPORT void JNICALL
Java_ly_anoma_hex_speech_QwenNative_abort(JNIEnv *, jobject) { cancelled.store(true); }

extern "C" JNIEXPORT void JNICALL
Java_ly_anoma_hex_speech_QwenNative_release(JNIEnv *, jobject) {
    prepared.reset();
    prefix.clear();
    if (model) llama_model_free(model);
    model = nullptr;
}

#ifdef HEX_VULKAN
extern "C" JNIEXPORT void JNICALL
Java_ly_anoma_hex_speech_QwenNative_configureVulkan(JNIEnv *env, jobject, jbyteArray path, jboolean probe) {
    // Runs on the serialized inference thread, before backend initialization.
    auto &s = hexvk::stats;
    if (s.dir.empty() && !model) s.dir = bytes(env, path);
    s.probe = probe;
    s.error = nullptr;
    s.pipelineError("", 0);
    s.retries = 0;
    s.q4kMatmul = false;
    s.compiled = s.hits = s.writes = 0;
    s.phase = "Starting Vulkan";
}

// Only fixed labels and aggregate counts cross IPC. Never return driver log lines.
extern "C" JNIEXPORT jstring JNICALL
Java_ly_anoma_hex_speech_QwenNative_vulkanStatus(JNIEnv *env, jobject) {
    auto &s = hexvk::stats;
    const char *error = s.error.load();
    std::string phase = error ? error : s.busy ? "Compiling shaders" : s.phase.load();
    const auto failure = s.pipelineFailure();
    if (!failure.empty()) phase = failure;
    if (s.retries) phase += ". Compatibility retries " + std::to_string(s.retries.load());
    if (s.q4kMatmul) phase += ". Adreno 840 Q4_K matmul";
    phase += ". Shaders compiled " + std::to_string(s.compiled.load()) +
             ", reused " + std::to_string(s.hits.load()) + ", saved " + std::to_string(s.writes.load());
    return env->NewStringUTF(phase.c_str());
}
#endif
