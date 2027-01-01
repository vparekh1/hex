// Run in a fresh temp directory. No GPU or model download required.
#include "../../app/src/main/cpp/qwen/shader_cache.h"
#include <cassert>
#include <fstream>
hexvk::Stats hexvk::stats;

int main(int argc, char **argv) {
    assert(argc == 2);
    hexvk::stats.dir = argv[1];
    std::vector<uint32_t> shader{0x07230203, 0x10000, 0, 1, 0}, result;
    hexvk::Shader cold("recipe", 6, true);
    assert(!cold.read(result));
    cold.save(shader);
    hexvk::Shader warm("recipe", 6, true);
    assert(warm.read(result) && result == shader);
    assert(!hexvk::Shader("recipe", 6, false).read(result));
    assert(!hexvk::Shader("other", 5, true).read(result));
    const auto path = hexvk::stats.dir + "/" + std::to_string(hexvk::checksum("recipe1", 7)) + ".spv";
    std::ofstream(path, std::ios::binary | std::ios::app).put('x');
    assert(!warm.read(result));
    std::ofstream(path, std::ios::binary | std::ios::trunc).put('x');
    assert(!warm.read(result));
    warm.save(shader);
    assert(cold.read(result));
    assert(hexvk::stats.hits == 2 && hexvk::stats.writes == 2);
    hexvk::Shader live("recipe", 6, true, "fused", 2);
    live.save(shader);
    assert(!live.read(result));
    hexvk::stats.probe = true;
    hexvk::Shader("recipe", 6, true, "fused", 2).save(shader);
    hexvk::stats.probe = false;
    assert(live.read(result));
    assert(!hexvk::Shader("recipe", 6, true, "fused", 3).read(result));
    assert(!hexvk::Shader("recipe", 6, true, "other", 2).read(result));
}
