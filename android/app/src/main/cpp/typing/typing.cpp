// HexTypingLM-38M v1, layout defined in pack-typing.py. One inference at a time.
// The FP16 reference path remains usable on every ARM64 device.
#include <jni.h>
#include <algorithm>
#include <cmath>
#include <memory>
#ifdef __aarch64__
#include <arm_neon.h>
using Half = __fp16;
#else
using Half = _Float16; // Linux host smoke test
#endif

namespace {
constexpr int D = 384, F = 1024, Head = 64, KV = 128, Layers = 12, Window = 32, Vocab = 48128;
constexpr int Rope = Window * Head, Cache = Layers * Window * 2 * KV;
constexpr int Parameters = Vocab * D + Layers * D * (2 + 2 * D + 2 * KV + 3 * F) + D;
static_assert(Parameters == 37365120);

// During prefill share each weight load and conversion across four positions.
// Incremental decoding and the tied output head only need one position.
template<int N, int In, int Out>
void project(const Half *w, const float *x, float *y) {
    for (int r = 0; r < Out; ++r, w += In) {
#ifdef __aarch64__
        float32x4_t sum[N][4] = {};
        for (int i = 0; i < In; i += 16) {
            for (int j = 0; j < 4; ++j) {
                const auto a = vcvt_f32_f16(vld1_f16(w + i + j * 4));
                for (int n = 0; n < N; ++n)
                    sum[n][j] = vfmaq_f32(sum[n][j], a, vld1q_f32(x + n * In + i + j * 4));
            }
        }
        for (int n = 0; n < N; ++n)
            y[n * Out + r] = vaddvq_f32(vaddq_f32(vaddq_f32(sum[n][0], sum[n][1]),
                                                  vaddq_f32(sum[n][2], sum[n][3])));
#else
        for (int n = 0; n < N; ++n) {
            float sum = 0;
            for (int i = 0; i < In; ++i) sum += float(w[i]) * x[n * In + i];
            y[n * Out + r] = sum;
        }
#endif
    }
}

template<int In, int Out>
void linear(const Half *&w, const float *x, float *y, int count) {
    int i = 0;
    for (; i + 4 <= count; i += 4) project<4, In, Out>(w, x + i * In, y + i * Out);
    for (; i < count; ++i) project<1, In, Out>(w, x + i * In, y + i * Out);
    w += In * Out;
}

void norm(const Half *&w, const float *x, float *y, int count) {
    for (int n = 0; n < count; ++n, x += D, y += D) {
        float sum = 0;
        for (int i = 0; i < D; ++i) sum += x[i] * x[i];
        float scale = 1.f / std::sqrt(sum / D + 1.e-5f);
        for (int i = 0; i < D; ++i) y[i] = x[i] * scale * float(w[i]);
    }
    w += D;
}

void rotate(float *x, int width, const Half *c) {
    for (int h = 0; h < width; h += Head) {
        for (int i = 0; i < Head / 2; ++i) {
            int j = h + i, k = j + Head / 2;
            float a = x[j], b = x[k], cos = c[i], sin = c[Rope + i];
            x[j] = a * cos - b * sin;
            x[k] = b * cos + a * sin;
        }
    }
}

void attend(const float *q, const float *keys, const float *values, float *y, int pos) {
    for (int h = 0; h < D / Head; ++h, q += Head, y += Head) {
        int group = (h / 3) * Head;
        float score[Window], peak = -INFINITY, sum = 0;
        for (int t = 0; t <= pos; ++t) {
            float dot = 0;
            const float *k = keys + t * KV + group;
            for (int i = 0; i < Head; ++i) dot += q[i] * k[i];
            score[t] = dot * .125f;
            peak = std::max(peak, score[t]);
        }
        for (int t = 0; t <= pos; ++t) sum += (score[t] = std::exp(score[t] - peak));
        std::fill_n(y, Head, 0.f);
        for (int t = 0; t <= pos; ++t) {
            const float *v = values + t * KV + group;
            float p = score[t] / sum;
            for (int i = 0; i < Head; ++i) y[i] += p * v[i];
        }
    }
}

struct Scratch {
    float x[Window * D], tmp[Window * D], q[Window * D], gate[Window * F], up[Window * F];
    float logits[Vocab];
};
} // namespace

#include "elite.h"

namespace {
constexpr auto WeightBytes = (Parameters + 2 * Rope) * sizeof(Half);

// Four synchronization points per layer. Q/K/V share one FP16 input,
// as do the gate and up projections. Attention, SiLU and RMSNorm stay FP32.
bool fastForward(const Half *rope, const Half *embedding, float *cache,
                 int prefix, int count, Scratch &scratch) {
    thread_local Team team;
    const Half *w = embedding + Vocab * D;
    Half rows[Window * F];
    auto *x = scratch.x, *tmp = scratch.tmp, *q = scratch.q;
    auto *gate = scratch.gate, *up = scratch.up;
    for (int layer = 0; layer < Layers; ++layer) {
        float *keys = cache + layer * 2 * Window * KV;
        float *values = keys + Window * KV;
        // The final block needs K/V for the entire prefix, but only its
        // last query contributes to the output. Skip earlier FFNs too.
        const int skip = layer == Layers - 1 ? count - 1 : 0;
        const int active = count - skip;
        auto *residual = x + skip * D;
        norm(w, x, tmp, count);
        std::copy_n(tmp, count * D, rows);
        team.run([&](int lane, int size) {
            multiply<D,D>(w, rows + skip * D, q, active, lane, size);
            multiply<D,KV>(w + D * D, rows, keys + prefix * KV, count, lane, size);
            multiply<D,KV>(w + (D + KV) * D, rows, values + prefix * KV, count, lane, size);
        });
        w += (D + 2 * KV) * D;
        for (int pos = prefix; pos < prefix + count; ++pos)
            rotate(keys + pos * KV, KV, rope + pos * Head);
        for (int n = 0; n < active; ++n) {
            const int pos = prefix + skip + n;
            rotate(q + n * D, D, rope + pos * Head);
            attend(q + n * D, keys, values, tmp + n * D, pos);
            std::copy_n(tmp + n * D, D, rows + n * D);
        }
        team.run([&](int lane, int size) {
            multiply<D,D>(w, rows, q, active, lane, size);
        });
        w += D * D;
        for (int i = 0; i < active * D; ++i) residual[i] += q[i];
        norm(w, residual, tmp, active);
        std::copy_n(tmp, active * D, rows);
        team.run([&](int lane, int size) {
            multiply<D,F>(w, rows, gate, active, lane, size);
            multiply<D,F>(w + F * D, rows, up, active, lane, size);
            for (int n = 0; n < active; ++n) {
                for (int i = n * F + lane * F / size; i < n * F + (lane + 1) * F / size; ++i)
                    up[i] *= gate[i] / (1.f + std::exp(-gate[i]));
            }
        });
        w += 2 * D * F;
        std::copy_n(up, active * F, rows);
        team.run([&](int lane, int size) {
            multiply<F,D>(w, rows, tmp, active, lane, size);
        });
        w += D * F;
        for (int i = 0; i < active * D; ++i) residual[i] += tmp[i];
    }
    norm(w, x + (count - 1) * D, tmp, 1);
    std::copy_n(tmp, D, rows);
    // Normalize disjoint vocabulary slices while they are still hot.
    double sums[4] = {};
    float peaks[4] = {-INFINITY, -INFINITY, -INFINITY, -INFINITY};
    team.run([&](int lane, int size) {
        multiply<D,Vocab>(embedding, rows, scratch.logits, 1, lane, size);
        auto *first = scratch.logits + Vocab * lane / size;
        auto *last = scratch.logits + Vocab * (lane + 1) / size;
        float peak = *std::max_element(first, last);
        double sum = 0;
        for (auto *l = first; l < last; ++l) sum += std::exp(*l - peak);
        peaks[lane] = peak;
        sums[lane] = sum;
    });
    const float peak = *std::max_element(peaks, peaks + 4);
    double sum = 0;
    for (int i = 0; i < 4; ++i) sum += sums[i] * std::exp(peaks[i] - peak);
    if (!std::isfinite(sum) || sum <= 0) return false;
    const float normalizer = peak + std::log(sum);
    for (float &l : scratch.logits) l -= normalizer;
    return true;
}
} // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_ly_anoma_hex_typing_TypingNetwork_score(JNIEnv *env, jobject, jobject weights, jobject state,
                                            jintArray tokens, jint prefix, jfloatArray output, jboolean fast) {
    if (!weights || !state || !tokens || !output ||
        env->GetDirectBufferCapacity(weights) != WeightBytes ||
        env->GetDirectBufferCapacity(state) != Cache * sizeof(float) ||
        env->GetArrayLength(output) != Vocab) return JNI_FALSE;
    const auto *rope = static_cast<const Half *>(env->GetDirectBufferAddress(weights));
    auto *cache = static_cast<float *>(env->GetDirectBufferAddress(state));
    const int length = env->GetArrayLength(tokens);
    if (!rope || !cache || prefix < 0 || length > Window || prefix >= length) return JNI_FALSE;
    jint ids[Window];
    env->GetIntArrayRegion(tokens, 0, length, ids);
    if (env->ExceptionCheck()) return JNI_FALSE;
    const int count = length - prefix;
    const Half *embedding = rope + 2 * Rope;
    const Half *w = embedding + Vocab * D;
    std::unique_ptr<Scratch> scratch(new (std::nothrow) Scratch);
    if (!scratch) return JNI_FALSE;
    auto &[x, tmp, q, gate, up, logits] = *scratch;
    for (int n = 0; n < count; ++n) {
        int id = ids[prefix + n];
        if (id < 0 || id >= Vocab) return JNI_FALSE;
        std::copy_n(embedding + id * D, D, x + n * D);
    }
    if (fast) {
        if (!hasFastMath()) return JNI_FALSE;
        if (!fastForward(rope, embedding, cache, prefix, count, *scratch)) return JNI_FALSE;
    } else {
        for (int layer = 0; layer < Layers; ++layer) {
            float *keys = cache + layer * 2 * Window * KV;
            float *values = keys + Window * KV;
            norm(w, x, tmp, count);
            linear<D,D>(w, tmp, q, count);
            linear<D,KV>(w, tmp, keys + prefix * KV, count);
            linear<D,KV>(w, tmp, values + prefix * KV, count);
            for (int n = 0; n < count; ++n) {
                int pos = prefix + n;
                rotate(q + n * D, D, rope + pos * Head);
                rotate(keys + pos * KV, KV, rope + pos * Head);
                attend(q + n * D, keys, values, tmp + n * D, pos);
            }
            linear<D,D>(w, tmp, q, count);
            for (int i = 0; i < count * D; ++i) x[i] += q[i];
            norm(w, x, tmp, count);
            linear<D,F>(w, tmp, gate, count);
            linear<D,F>(w, tmp, up, count);
            for (int i = 0; i < count * F; ++i) up[i] *= gate[i] / (1.f + std::exp(-gate[i]));
            linear<F,D>(w, up, tmp, count);
            for (int i = 0; i < count * D; ++i) x[i] += tmp[i];
        }
        norm(w, x + (count - 1) * D, tmp, 1);
        project<1,D,Vocab>(embedding, tmp, logits);
        float peak = *std::max_element(logits, logits + Vocab);
        double sum = 0;
        for (float l : logits) sum += std::exp(l - peak);
        if (!std::isfinite(sum) || sum <= 0) return JNI_FALSE;
        float normalizer = peak + std::log(sum);
        for (float &l : logits) l -= normalizer;
    }
    env->SetFloatArrayRegion(output, 0, Vocab, logits);
    return !env->ExceptionCheck();
}
