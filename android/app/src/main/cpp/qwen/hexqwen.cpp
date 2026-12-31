// CPU and Vulkan builds of Qwen3 run in separate processes. The Kotlin inference worker serializes load, run and release.
// Each request gets an independent context. Never log a transcript or tokens.
#include <jni.h>
#include <llama.h>
#include <ggml-backend.h>
#include <algorithm>
#include <atomic>
#include <chrono>
#include <memory>
#include <string>
#include <vector>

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

std::string generate(const std::string &prompt, Clock::time_point deadline) {
    if (!model || prompt.empty() || expired(&deadline)) return {};
    const auto vocab = llama_model_get_vocab(model);
    constexpr int context = 2048, batch = 256;
    std::vector<llama_token> tokens(context);
    int n = llama_tokenize(vocab, prompt.data(), int(prompt.size()), tokens.data(), context, false, true);
    if (n <= 0 || n > context - 128) return {};
    auto settings = llama_context_default_params();
#ifdef HEX_VULKAN
    // Keep the first Android path conservative. llama.cpp applies its Qualcomm
    // AVOID_8BIT_VECTORS workaround automatically based on the Vulkan driver ID.
    settings.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_DISABLED;
#endif
    settings.n_ctx = context;
    settings.n_batch = settings.n_ubatch = batch;
    settings.n_threads = settings.n_threads_batch = 4;
    settings.abort_callback = expired;
    settings.abort_callback_data = &deadline;
    std::unique_ptr<llama_context, decltype(&llama_free)> ctx(llama_init_from_model(model, settings), llama_free);
    if (!ctx) return {};
    std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(
        llama_sampler_chain_init(llama_sampler_chain_default_params()), llama_sampler_free);
    if (!sampler) return {};
    llama_sampler_chain_add(sampler.get(), llama_sampler_init_top_k(20));
    llama_sampler_chain_add(sampler.get(), llama_sampler_init_top_p(0.9f, 1));
    llama_sampler_chain_add(sampler.get(), llama_sampler_init_temp(0.2f));
    llama_sampler_chain_add(sampler.get(), llama_sampler_init_dist(42));
    std::unique_ptr<llama_batch_ext, decltype(&llama_batch_ext_free)> work(
        llama_batch_ext_init(ctx.get()), llama_batch_ext_free);
    if (!work) return {};
    auto decode = [&](const llama_token *ids, int count, int position) {
        if (expired(&deadline)) return false;
        llama_batch_ext_clear(work.get());
        for (int j = 0; j < count; ++j) {
            const int idx = llama_batch_ext_add_token(work.get(), 0, ids[j]);
            const llama_pos pos = position + j;
            if (idx < 0 || !llama_batch_ext_set_pos(work.get(), idx, &pos)) return false;
        }
        return llama_batch_ext_set_output_logits(work.get(), count - 1, true) &&
            llama_process(ctx.get(), LLAMA_PROCESS_TYPE_DECODE, work.get()) == 0;
    };
    for (int i = 0; i < n; i += batch) {
        if (!decode(tokens.data() + i, std::min(batch, n - i), i)) return {};
    }
    std::string result;
    for (int i = 0; i < std::min(1024, context - n); ++i) {
        if (expired(&deadline)) return {};
        auto token = llama_sampler_sample(sampler.get(), ctx.get(), -1);
        if (llama_vocab_is_eog(vocab, token)) return result;
        char piece[512];
        const int length = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, false);
        if (length <= 0) return {};
        result.append(piece, length);
        if (result.size() > 16384 || !decode(&token, 1, n + i)) return {};
    }
    return {}; // Never paste a partial response.
}
}

extern "C" JNIEXPORT jboolean JNICALL
Java_ly_anoma_hex_speech_QwenNative_load(JNIEnv *env, jobject, jbyteArray path) {
    try {
        if (model) return true;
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
        if (!gpu) return false;
        static ggml_backend_dev_t devices[] = { gpu, nullptr };
        params.devices = devices;
        params.split_mode = LLAMA_SPLIT_MODE_NONE;
        params.n_gpu_layers = -1;
#else
        params.n_gpu_layers = 0;
#endif
        params.load_mode = LLAMA_LOAD_MODE_MMAP;
        model = llama_model_load_from_file(bytes(env, path).c_str(), params);
        return model != nullptr;
    } catch (...) { return false; }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_ly_anoma_hex_speech_QwenNative_run(JNIEnv *env, jobject, jbyteArray prompt, jint millis) {
    try {
        cancelled.store(false);
        const auto result = generate(bytes(env, prompt), Clock::now() + std::chrono::milliseconds(millis));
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
    if (model) llama_model_free(model);
    model = nullptr;
}
