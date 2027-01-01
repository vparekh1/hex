#pragma once
#include <algorithm>
#include <vector>

namespace hex {
// The input is a draft, never an answer. Only tokens selected by the sampler
// reach emit. After a correction, look a few words ahead for a point to resume.
template<class Token, class Sample, class Emit, class Decode, class Trim>
bool copy_decode(const std::vector<Token> &source, int limit, Sample sample, Emit emit,
                 Decode decode, Trim trim) {
    int cursor = 0, used = 0, width = 16;
    const int size = int(source.size());
    Token next = sample(-1);
    while (used < limit) {
        if (!emit(next)) return true; // EOG (or caller rejected the result)
        const int end = std::min(size, cursor + 8);
        int start = cursor;
        while (start < end && source[start] != next) ++start;
        const bool match = start < end;
        const int count = match ? std::min({width, size - start, limit - used}) : 1;
        if (!decode(match ? source.data() + start : &next, count, used)) return false;
        ++used;
        if (match) cursor = start + 1;
        for (int row = 0; row < count; ++row) {
            if (used == limit) return false;
            next = sample(row);
            if (row + 1 == count) {
                if (count == width) width = std::min(16, width * 2);
                break;
            }
            if (next != source[cursor]) {
                // Back off when a rewrite diverges early (common in Rambler).
                if (row < count / 2) width = std::max(2, width / 2);
                if (!trim(used)) return false;
                break;
            }
            if (!emit(next)) return true;
            ++cursor;
            ++used;
        }
    }
    return false;
}
}
