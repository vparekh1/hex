// g++ -std=c++17 -O2 smoke/copy_decode.cpp -o /tmp/copy-test && /tmp/copy-test
#include "../../app/src/main/cpp/s1/copy_decode.h"
#include <cassert>
#include <numeric>
#include <random>
#include "../../app/src/main/cpp/s1/performance.h"

using Tokens = std::vector<int>;

// Simulate a causal model. Every sampled row must see exactly the reference
// history, even when a speculative block has to be rolled back.
int check(Tokens draft, Tokens reference, int limit = 1024, bool failTrim = false) {
    Tokens kv, result;
    int passes = 0, position = 0;
    auto sample = [&](int row) {
        int end = position + row + 1;
        assert(end == int(result.size()) && end <= int(kv.size()));
        assert(std::equal(result.begin(), result.end(), kv.begin()));
        return end == int(reference.size()) ? -1 : reference.at(end);
    };
    auto emit = [&](int token) {
        if (token < 0) return false;
        result.push_back(token);
        return true;
    };
    auto decode = [&](const int *tokens, int count, int used) {
        assert(used == int(kv.size()) && count <= 16 && used + count <= limit);
        position = used;
        kv.insert(kv.end(), tokens, tokens + count);
        ++passes;
        return true;
    };
    bool ok = hex::copy_decode(draft, limit, sample, emit, decode, [&](int used) {
        kv.resize(used);
        return !failTrim;
    });
    assert(ok == (!failTrim && int(reference.size()) < limit));
    if (ok) assert(result == reference);
    return passes;
}

int main() {
    std::mt19937 rng(1234);
    std::vector<float> logits;
    assert(hex::greedy(nullptr, 0) == -1);
    for (int n = 1; n <= 4096; ++n) {
        logits.push_back(float(rng() % 13));
        // Includes ties in different lanes and incomplete vectors.
        assert(hex::greedy(logits.data(), n) ==
               std::max_element(logits.begin(), logits.end()) - logits.begin());
    }
    Tokens input(64);
    std::iota(input.begin(), input.end(), 1);
    assert(check({}, input) == 64);
    assert(check(input, input) == 4);
    check(input, {});
    check(input, input, 63);
    check(input, input, 64);
    check(input, {1, 44}, 100, true);
    for (int i = 0; i < 64; ++i) {
        Tokens changed = input;
        changed[i] = 90;
        check(input, changed);
        changed.erase(changed.begin() + i);
        check(input, changed);
        check(changed, input);
        check(input, Tokens(input.begin(), input.begin() + i));
    }
}
