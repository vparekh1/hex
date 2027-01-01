#pragma once
#include <ggml-cpu.h>
#include <algorithm>
#include <cstdio>
#include <memory>
#include <vector>
#ifdef __ANDROID__
#include <sched.h>
#endif

namespace hex {
// Only the single CPU inference worker uses this pool. Park helpers while
// recording and never retain a restricted mask on the caller.
struct CpuPool {
    int threads = 4;
    std::unique_ptr<ggml_threadpool, decltype(&ggml_threadpool_free)> pool{nullptr, ggml_threadpool_free};
#ifdef __ANDROID__
    cpu_set_t preferred{};
    bool affinity = false;
#endif

    void setup(int requested) {
        threads = std::clamp(requested, 2, 6);
#ifdef __ANDROID__
        cpu_set_t allowed;
        affinity = false;
        if (sched_getaffinity(0, sizeof(allowed), &allowed) == 0) {
            std::vector<std::pair<int, int>> cores;
            for (int i = 0; i < CPU_SETSIZE; ++i) {
                if (!CPU_ISSET(i, &allowed)) continue;
                char path[128];
                std::snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", i);
                int speed = 0;
                if (auto file = std::fopen(path, "r")) {
                    if (std::fscanf(file, "%d", &speed) != 1) speed = 0;
                    std::fclose(file);
                }
                cores.emplace_back(speed, i);
            }
            if (!cores.empty()) threads = std::min(threads, int(cores.size()));
            std::sort(cores.rbegin(), cores.rend());
            if (int(cores.size()) > threads && cores.back().first > 0 &&
                cores.front().first > cores.back().first) {
                CPU_ZERO(&preferred);
                for (int i = 0; i < threads; ++i) CPU_SET(cores[i].second, &preferred);
                affinity = true;
            }
        }
#endif
    }
    struct Scope {
        CpuPool &owner;
#ifdef __ANDROID__
        cpu_set_t saved{};
        bool changed = false;
#endif
        explicit Scope(CpuPool &cpu) : owner(cpu) {
#ifdef __ANDROID__
            if (cpu.affinity && sched_getaffinity(0, sizeof(saved), &saved) == 0) {
                cpu_set_t selected;
                CPU_AND(&selected, &saved, &cpu.preferred);
                if (CPU_COUNT(&selected) >= cpu.threads)
                    changed = sched_setaffinity(0, sizeof(selected), &selected) == 0;
            }
#endif
            // Helpers inherit this worker's permitted CPU set.
            if (!cpu.pool) {
                auto params = ggml_threadpool_params_default(cpu.threads);
                params.poll = 10;
                cpu.pool.reset(ggml_threadpool_new(&params));
            }
        }
        ~Scope() {
            if (owner.pool) ggml_threadpool_pause(owner.pool.get());
#ifdef __ANDROID__
            if (changed) sched_setaffinity(0, sizeof(saved), &saved);
#endif
        }
    };
};
}
