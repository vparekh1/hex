#pragma once
#include <atomic>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <vector>
#include <unistd.h>

// Persist only static recipes and variants from the fixed verification prompts.
// The Android code-cache directory is private and evictable.
namespace hexvk {
struct Stats {
    std::string dir;
    std::atomic<unsigned> hits{0}, compiled{0}, writes{0}, busy{0};
    std::atomic<bool> probe{false}, adreno840{false}, q4kMatmul{false};
    std::atomic<unsigned> retries{0};
    std::mutex lock;
    std::string failure;

    void pipelineError(const std::string &name, int code) {
        std::lock_guard<std::mutex> guard(lock);
        if (code == 0) { failure.clear(); return; }
        if (!failure.empty()) return;
        // Backend-generated kernel names only. No device logs or model input.
        std::string label = name.substr(0, 96);
        for (auto &c : label) if (c < 32 || c > 126) c = '_';
        failure = "Vulkan pipeline " + label + " failed (VkResult " + std::to_string(code) + ")";
    }

    std::string pipelineFailure() {
        std::lock_guard<std::mutex> guard(lock);
        return failure;
    }
    std::atomic<const char *> phase{"Starting Vulkan"};
    std::atomic<const char *> error{nullptr};
};
extern Stats stats;

inline uint64_t checksum(const void *bytes, size_t size, uint64_t hash = 14695981039346656037ULL) {
    auto p = static_cast<const uint8_t *>(bytes);
    while (size--) hash = (hash ^ *p++) * 1099511628211ULL;
    return hash;
}

class Shader {
    std::string key, file;
    bool writable = false;
    static constexpr size_t limit = 512 * 1024; // words
    struct Header { uint64_t keyBytes, count, sum; };
    using File = std::unique_ptr<FILE, int (*)(FILE *)>;

public:
    Shader(const char *recipe, size_t size, bool optimize, const std::string &epilogue = {}, size_t slots = 0) {
        if (stats.dir.empty() || size > 65536 || epilogue.size() > 65536) return;
        key.assign(recipe, size);
        key += optimize ? '1' : '0';
        if (epilogue.empty() && slots == 0) {
            writable = true;
        } else {
            // Fused GLSL can depend on tensor dimensions. Real dictation may
            // reuse a matching variant but must never create a new entry.
            writable = stats.probe.load();
            key += ":" + std::to_string(size) + ":" + std::to_string(slots) + ":" + epilogue;
            key += ':';
        }
        file = stats.dir + "/" + std::to_string(checksum(key.data(), key.size())) + ".spv";
    }

    bool read(std::vector<uint32_t> &out) const {
        if (file.empty()) return false;
        File f(fopen(file.c_str(), "rb"), fclose);
        Header h{};
        if (!f || fread(&h, sizeof(h), 1, f.get()) != 1 || h.keyBytes != key.size() ||
            h.count < 5 || h.count > limit) return false;
        std::string stored(key.size(), 0);
        if (fread(&stored[0], 1, stored.size(), f.get()) != stored.size() || stored != key) return false;
        std::vector<uint32_t> words(h.count);
        if (fread(words.data(), sizeof(uint32_t), words.size(), f.get()) != words.size() ||
            fgetc(f.get()) != EOF || words.front() != 0x07230203 ||
            h.sum != checksum(words.data(), words.size() * sizeof(uint32_t))) return false;
        out.swap(words);
        ++stats.hits;
        return true;
    }

    void save(const std::vector<uint32_t> &words) const {
        if (!writable || file.empty() || words.size() < 5 || words.size() > limit || words.front() != 0x07230203) return;
        std::string tmp = file + ".XXXXXX";
        int fd = mkstemp(&tmp[0]);
        if (fd == -1) return;
        File f(fdopen(fd, "wb"), fclose);
        if (!f) { close(fd); unlink(tmp.c_str()); return; }
        Header h{key.size(), words.size(), checksum(words.data(), words.size() * sizeof(uint32_t))};
        bool ok = fwrite(&h, sizeof(h), 1, f.get()) == 1 &&
                  fwrite(key.data(), 1, key.size(), f.get()) == key.size() &&
                  fwrite(words.data(), sizeof(uint32_t), words.size(), f.get()) == words.size();
        if (fclose(f.release()) == 0 && ok && rename(tmp.c_str(), file.c_str()) == 0) ++stats.writes;
        else unlink(tmp.c_str());
    }
};

struct Compiling {
    Compiling() { ++stats.busy; }
    ~Compiling() { --stats.busy; }
};
} // namespace hexvk
