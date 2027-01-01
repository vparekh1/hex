#pragma once
#include <cstdint>
#include <pthread.h>
#ifdef __aarch64__
#include <sys/auxv.h>
#include <asm/hwcap.h>
#if defined(__clang__)
#define FML_TARGET __attribute__((target("fp16fml")))
#else
#define FML_TARGET __attribute__((target("arch=armv8.2-a+fp16fml")))
#endif
#else
#define FML_TARGET
#ifdef __AVX2__
#include <immintrin.h>
#endif
#endif

namespace {
bool hasFastMath() {
#ifdef __aarch64__
    constexpr auto features = HWCAP_ASIMDHP | HWCAP_ASIMDFHM;
    return (getauxval(AT_HWCAP) & features) == features;
#else
    return true; // Host parity tests.
#endif
}

// Helpers sleep at the barrier between calls and exit with the owning worker.
// Drop the stack-backed callback as soon as every lane has finished.
class Team {
    struct Lane {
        Team *team;
        int index;
        pthread_t thread;
    };
    Lane lanes[3];
    int size = 1;
    pthread_mutex_t start = PTHREAD_MUTEX_INITIALIZER;
    pthread_barrier_t barrier;
    void *work = nullptr;
    void (*apply)(void *, int, int) = nullptr;

    static void *loop(void *arg) {
        auto &lane = *static_cast<Lane *>(arg);
        Team &t = *lane.team;
        pthread_mutex_lock(&t.start);
        pthread_mutex_unlock(&t.start);
        if (t.size == 1) return nullptr;
        for (;;) {
            pthread_barrier_wait(&t.barrier);
            if (!t.apply) return nullptr;
            t.apply(t.work, lane.index, t.size);
            pthread_barrier_wait(&t.barrier);
        }
    }

public:
    Team() {
        pthread_mutex_lock(&start);
        for (auto &lane : lanes) {
            lane.team = this;
            lane.index = size;
            if (pthread_create(&lane.thread, nullptr, loop, &lane)) break;
            ++size;
        }
        const int created = size - 1;
        if (created && pthread_barrier_init(&barrier, nullptr, size)) size = 1;
        pthread_mutex_unlock(&start);
        if (size == 1) for (int i = 0; i < created; ++i) pthread_join(lanes[i].thread, nullptr);
    }
    ~Team() {
        if (size > 1) {
            apply = nullptr;
            pthread_barrier_wait(&barrier);
            for (int i = 0; i < size - 1; ++i) pthread_join(lanes[i].thread, nullptr);
            pthread_barrier_destroy(&barrier);
        }
        pthread_mutex_destroy(&start);
    }
    Team(const Team &) = delete;
    Team &operator=(const Team &) = delete;

    template<class Fn> void run(Fn fn) {
        if (size == 1) { fn(0, 1); return; }
        work = &fn;
        apply = [](void *ctx, int i, int n) { (*static_cast<Fn *>(ctx))(i, n); };
        pthread_barrier_wait(&barrier);
        fn(0, size);
        pthread_barrier_wait(&barrier);
        work = nullptr;
        apply = nullptr;
    }
};

// SM8850 widening FP16 multiply-add. Never sum in FP16. Each 16-wide
// group feeds four independent FP32 accumulators, matching the reference.
template<int N, int In, int Out>
FML_TARGET void dotRows(const Half *w, const Half *x, float *y, int first, int last) {
    for (int r = first; r < last; ++r) {
#ifdef __aarch64__
        float32x4_t sum[N][4] = {};
        for (int i = 0; i < In; i += 16) {
            const auto a = vld1q_f16(w + r * In + i);
            const auto b = vld1q_f16(w + r * In + i + 8);
            for (int n = 0; n < N; ++n) {
                const auto u = vld1q_f16(x + n * In + i);
                const auto v = vld1q_f16(x + n * In + i + 8);
                sum[n][0] = vfmlalq_low_f16(sum[n][0], a, u);
                sum[n][1] = vfmlalq_high_f16(sum[n][1], a, u);
                sum[n][2] = vfmlalq_low_f16(sum[n][2], b, v);
                sum[n][3] = vfmlalq_high_f16(sum[n][3], b, v);
            }
        }
        for (int n = 0; n < N; ++n)
            y[n * Out + r] = vaddvq_f32(vaddq_f32(vaddq_f32(sum[n][0], sum[n][1]),
                                                  vaddq_f32(sum[n][2], sum[n][3])));
#else
        // Linux JVM tests use the same input rounding, with host SIMD when available.
        for (int n = 0; n < N; ++n) {
            float dot = 0;
#if defined(__AVX2__) && defined(__F16C__) && defined(__FMA__)
            __m256 sum = _mm256_setzero_ps();
            for (int i = 0; i < In; i += 8) {
                auto a = _mm_loadu_si128(reinterpret_cast<const __m128i *>(w + r * In + i));
                auto b = _mm_loadu_si128(reinterpret_cast<const __m128i *>(x + n * In + i));
                sum = _mm256_fmadd_ps(_mm256_cvtph_ps(a), _mm256_cvtph_ps(b), sum);
            }
            float partial[8];
            _mm256_storeu_ps(partial, sum);
            for (float d : partial) dot += d;
#else
            for (int i = 0; i < In; ++i) dot += float(w[r * In + i]) * float(x[n * In + i]);
#endif
            y[n * Out + r] = dot;
        }
#endif
    }
}

template<int In, int Out>
void multiply(const Half *w, const Half *x, float *y, int count, int lane, int size) {
    int first = Out * lane / size, last = Out * (lane + 1) / size;
    int i = 0;
    for (; i + 4 <= count; i += 4) dotRows<4,In,Out>(w, x + i * In, y + i * Out, first, last);
    for (; i < count; ++i) dotRows<1,In,Out>(w, x + i * In, y + i * Out, first, last);
}
} // namespace
