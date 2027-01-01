#pragma once
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <limits>
#ifdef __aarch64__
#include <arm_neon.h>
#endif

namespace hex {
// S1-mini always chooses the maximum logit. Avoid constructing a temporary
// token/probability record for every vocabulary entry on each verification row.
inline int greedy(const float *values, int n) {
    if (!values || n <= 0) return -1;
    int best = 0, i = 0;
#ifdef __aarch64__
    // Preserve the first index on ties, including ties between vector lanes.
    float32x4_t scores = vdupq_n_f32(-std::numeric_limits<float>::infinity());
    uint32x4_t ids = vdupq_n_u32(UINT32_MAX);
    uint32x4_t idx = {0, 1, 2, 3};
    for (; i + 4 <= n; i += 4) {
        const auto row = vld1q_f32(values + i);
        const auto take = vcgtq_f32(row, scores);
        ids = vbslq_u32(take, idx, ids);
        scores = vbslq_f32(take, row, scores);
        idx = vaddq_u32(idx, vdupq_n_u32(4));
    }
    const auto winners = vceqq_f32(scores, vdupq_n_f32(vmaxvq_f32(scores)));
    const auto id = vminvq_u32(vbslq_u32(winners, ids, vdupq_n_u32(UINT32_MAX)));
    if (id < uint32_t(n)) best = int(id);
#endif
    for (; i < n; ++i) if (values[i] > values[best]) best = i;
    return std::isfinite(values[best]) ? best : -1;
}
}
