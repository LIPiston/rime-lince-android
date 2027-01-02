/* SPDX-License-Identifier: LGPL-2.1-or-later */
// Pure-C++ scorer for the frozen P1D-v4 U1 projected INT8 GRU reranker.
// Reads a compact RLU1 weight blob (see tools/scored-lm/build_model.py); no
// external runtime, no model text or user text in diagnostics.
#include "scored-lm.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <limits>
#include <utility>

#if defined(__aarch64__) && (defined(__GNUC__) || defined(__clang__))
#include <arm_neon.h>
#include <sys/auxv.h>
#define DIRECT_RIME_ARM64_NEON 1
#endif

namespace direct_rime {
namespace {

constexpr uint32_t kHidden = 256;
constexpr uint32_t kLayers = 3;
constexpr uint32_t kVocab = 5483;
constexpr uint32_t kInput = 768;
constexpr uint32_t kUnk = 1;
constexpr uint32_t kCls = 2;
constexpr size_t kHeaderBytes = 64;
constexpr uint64_t kMaxModelBytes = 32ull * 1024 * 1024;
constexpr uint32_t kFormatVersion = 1;

uint32_t readU32(const uint8_t* p) {
    uint32_t value = 0;
    std::memcpy(&value, p, sizeof(value));
    return value;
}
uint64_t readU64(const uint8_t* p) {
    uint64_t value = 0;
    std::memcpy(&value, p, sizeof(value));
    return value;
}
float readF32(const uint8_t* p) {
    float value = 0.0f;
    std::memcpy(&value, p, sizeof(value));
    return value;
}

uint64_t fnv1a64(const uint8_t* data, size_t size) {
    uint64_t value = 1469598103934665603ull;
    for (size_t i = 0; i < size; ++i) {
        value ^= data[i];
        value *= 1099511628211ull;
    }
    return value;
}

int64_t readRssKb() {
    std::ifstream status("/proc/self/status");
    std::string line;
    while (std::getline(status, line)) {
        if (line.rfind("VmRSS:", 0) != 0) continue;
        long kb = 0;
        if (std::sscanf(line.c_str() + 6, "%ld", &kb) == 1) return static_cast<int64_t>(kb);
    }
    return 0;
}

// out[j] = sum_k (q[k] - 128) * wt[j * 256 + k] for j in [0, n).
using GemmFn = void (*)(const uint8_t* q, const int8_t* wt, int n, int32_t* out);

[[maybe_unused]] void gemmScalar(const uint8_t* q, const int8_t* wt, int n, int32_t* out) {
    for (int j = 0; j < n; ++j) {
        const int8_t* w = wt + static_cast<size_t>(j) * kHidden;
        int32_t acc = 0;
        for (int k = 0; k < static_cast<int>(kHidden); k += 4) {
            acc += (static_cast<int32_t>(q[k]) - 128) * static_cast<int32_t>(w[k]);
            acc += (static_cast<int32_t>(q[k + 1]) - 128) * static_cast<int32_t>(w[k + 1]);
            acc += (static_cast<int32_t>(q[k + 2]) - 128) * static_cast<int32_t>(w[k + 2]);
            acc += (static_cast<int32_t>(q[k + 3]) - 128) * static_cast<int32_t>(w[k + 3]);
        }
        out[j] = acc;
    }
}

[[maybe_unused]] int32_t dotScalarTail(const uint8_t* q, const int8_t* w) {
    int32_t acc = 0;
    for (int k = 0; k < static_cast<int>(kHidden); ++k)
        acc += (static_cast<int32_t>(q[k]) - 128) * static_cast<int32_t>(w[k]);
    return acc;
}

#if defined(DIRECT_RIME_ARM64_NEON)
constexpr unsigned long kHwcapAsimddp = 1ul << 20;

__attribute__((target("dotprod")))
void gemmDotprod(const uint8_t* q, const int8_t* wt, int n, int32_t* out) {
    int j = 0;
    for (; j + 4 <= n; j += 4) {
        const int8_t* w0 = wt + static_cast<size_t>(j) * kHidden;
        const int8_t* w1 = w0 + kHidden;
        const int8_t* w2 = w1 + kHidden;
        const int8_t* w3 = w2 + kHidden;
        int32x4_t a0 = vdupq_n_s32(0);
        int32x4_t a1 = a0, a2 = a0, a3 = a0;
        for (int k = 0; k < static_cast<int>(kHidden); k += 16) {
            uint8x16_t qv = vld1q_u8(q + k);
            int8x16_t qs = vreinterpretq_s8_u8(veorq_u8(qv, vdupq_n_u8(0x80)));
            a0 = vdotq_s32(a0, qs, vld1q_s8(w0 + k));
            a1 = vdotq_s32(a1, qs, vld1q_s8(w1 + k));
            a2 = vdotq_s32(a2, qs, vld1q_s8(w2 + k));
            a3 = vdotq_s32(a3, qs, vld1q_s8(w3 + k));
        }
        out[j] = vaddvq_s32(a0);
        out[j + 1] = vaddvq_s32(a1);
        out[j + 2] = vaddvq_s32(a2);
        out[j + 3] = vaddvq_s32(a3);
    }
    for (; j < n; ++j) out[j] = dotScalarTail(q, wt + static_cast<size_t>(j) * kHidden);
}

void gemmNeon(const uint8_t* q, const int8_t* wt, int n, int32_t* out) {
    int j = 0;
    for (; j + 4 <= n; j += 4) {
        const int8_t* w0 = wt + static_cast<size_t>(j) * kHidden;
        const int8_t* w1 = w0 + kHidden;
        const int8_t* w2 = w1 + kHidden;
        const int8_t* w3 = w2 + kHidden;
        int32x4_t a0 = vdupq_n_s32(0);
        int32x4_t a1 = a0, a2 = a0, a3 = a0;
        for (int k = 0; k < static_cast<int>(kHidden); k += 16) {
            int8x16_t qs = vreinterpretq_s8_u8(
                veorq_u8(vld1q_u8(q + k), vdupq_n_u8(0x80)));
            const int8x16_t wv0 = vld1q_s8(w0 + k);
            const int8x16_t wv1 = vld1q_s8(w1 + k);
            const int8x16_t wv2 = vld1q_s8(w2 + k);
            const int8x16_t wv3 = vld1q_s8(w3 + k);
            a0 = vpadalq_s16(a0, vmull_s8(vget_low_s8(qs), vget_low_s8(wv0)));
            a0 = vpadalq_s16(a0, vmull_s8(vget_high_s8(qs), vget_high_s8(wv0)));
            a1 = vpadalq_s16(a1, vmull_s8(vget_low_s8(qs), vget_low_s8(wv1)));
            a1 = vpadalq_s16(a1, vmull_s8(vget_high_s8(qs), vget_high_s8(wv1)));
            a2 = vpadalq_s16(a2, vmull_s8(vget_low_s8(qs), vget_low_s8(wv2)));
            a2 = vpadalq_s16(a2, vmull_s8(vget_high_s8(qs), vget_high_s8(wv2)));
            a3 = vpadalq_s16(a3, vmull_s8(vget_low_s8(qs), vget_low_s8(wv3)));
            a3 = vpadalq_s16(a3, vmull_s8(vget_high_s8(qs), vget_high_s8(wv3)));
        }
        out[j] = vaddvq_s32(a0);
        out[j + 1] = vaddvq_s32(a1);
        out[j + 2] = vaddvq_s32(a2);
        out[j + 3] = vaddvq_s32(a3);
    }
    for (; j < n; ++j) out[j] = dotScalarTail(q, wt + static_cast<size_t>(j) * kHidden);
}

GemmFn selectGemm() {
    static const bool dotprod = (getauxval(AT_HWCAP) & kHwcapAsimddp) != 0;
    return dotprod ? &gemmDotprod : &gemmNeon;
}
#else
GemmFn selectGemm() { return &gemmScalar; }
#endif

void gemmU8S8(const uint8_t* q, const int8_t* wt, int n, int32_t* out) {
    static const GemmFn fn = selectGemm();
    fn(q, wt, n, out);
}

// Matches ORT DynamicQuantizeLinear: scale = (max - min) / 255 in float32,
// zero_point = rint(-min / scale), q = clip(rint(x / scale) + zero_point, 0, 255).
struct Quantized {
    std::vector<uint8_t> q;
    float scale = 1.0f;
    int zp = 0;
};

void quantizeBatch(const float* x, int count, Quantized& out) {
    out.q.resize(static_cast<size_t>(count));
    float mn = x[0], mx = x[0];
    for (int i = 1; i < count; ++i) {
        if (x[i] < mn) mn = x[i];
        if (x[i] > mx) mx = x[i];
    }
    if (mx == mn) {
        if (mx == 0.0f) {
            out.scale = 1.0f;
            out.zp = 0;
            std::memset(out.q.data(), 0, static_cast<size_t>(count));
        } else if (mx > 0.0f) {
            out.scale = mx / 255.0f;
            out.zp = 0;
            std::memset(out.q.data(), 255, static_cast<size_t>(count));
        } else {
            out.scale = -mn / 255.0f;
            out.zp = 255;
            std::memset(out.q.data(), 0, static_cast<size_t>(count));
        }
        return;
    }
    out.scale = (mx - mn) / 255.0f;
    const float inv = 1.0f / out.scale;
    const float zpF = std::nearbyintf(-mn * inv);
    const int zp = static_cast<int>(std::min(255.0f, std::max(0.0f, zpF)));
    out.zp = zp;
    for (int i = 0; i < count; ++i) {
        int qv = static_cast<int>(std::nearbyintf(x[i] * inv)) + zp;
        if (qv < 0) qv = 0;
        else if (qv > 255) qv = 255;
        out.q[static_cast<size_t>(i)] = static_cast<uint8_t>(qv);
    }
}

struct VocabEntry {
    uint32_t codepoint = 0;
    uint32_t id = 0;
};

struct LayerWeights {
    const int8_t* inWt = nullptr;
    const float* inScale = nullptr;
    const float* inBias = nullptr;
    const int32_t* inColsum = nullptr;
    const int8_t* hidWt = nullptr;
    const float* hidScale = nullptr;
    const float* hidBias = nullptr;
    const int32_t* hidColsum = nullptr;
};

} // namespace

struct ScoredLm::Impl {
    std::vector<uint8_t> data;
    uint32_t embZp = 129;
    float embScale = 0.0f;
    const uint8_t* emb = nullptr;
    const int8_t* projWt = nullptr;
    const float* projScale = nullptr;
    const float* projBias = nullptr;
    const int32_t* projColsum = nullptr;
    std::array<LayerWeights, kLayers> layers{};
    const int8_t* headWt = nullptr;
    const float* headScale = nullptr;
    const float* headBias = nullptr;
    const int32_t* headColsum = nullptr;
    std::vector<VocabEntry> vocab;

    int load(const std::string& path) {
        std::error_code ec;
        if (!std::filesystem::is_regular_file(path, ec) || ec) return ScoredLmLoadMissing;
        const auto bytes = std::filesystem::file_size(path, ec);
        if (ec) return ScoredLmLoadMissing;
        if (bytes == 0 || bytes > kMaxModelBytes) return ScoredLmLoadTooLarge;
        if (bytes < kHeaderBytes) return ScoredLmLoadMalformed;
        std::ifstream stream(path, std::ios::binary);
        if (!stream) return ScoredLmLoadMissing;
        data.resize(static_cast<size_t>(bytes));
        stream.read(reinterpret_cast<char*>(data.data()), static_cast<std::streamsize>(data.size()));
        if (!stream || static_cast<size_t>(stream.gcount()) != data.size()) {
            data.clear();
            return ScoredLmLoadMissing;
        }
        const uint8_t* h = data.data();
        if (std::memcmp(h, "RLU1", 4) != 0 || readU32(h + 4) != kFormatVersion ||
            readU32(h + 8) != kHidden || readU32(h + 12) != kLayers ||
            readU32(h + 16) != kVocab || readU32(h + 20) != kInput ||
            readU64(h + 40) != data.size() || readU32(h + 24) > 255) {
            data.clear();
            return ScoredLmLoadMalformed;
        }
        embZp = readU32(h + 24);
        embScale = readF32(h + 56);
        const uint32_t vocabEntries = readU32(h + 28);
        if (embZp > 255 || !std::isfinite(embScale) || embScale <= 0.0f ||
            vocabEntries == 0 || vocabEntries >= kVocab) {
            data.clear();
            return ScoredLmLoadInvalidWeights;
        }
        if (fnv1a64(data.data() + kHeaderBytes, data.size() - kHeaderBytes) != readU64(h + 48)) {
            data.clear();
            return ScoredLmLoadChecksum;
        }
        size_t cursor = kHeaderBytes;
        const auto take = [&](size_t size, const uint8_t*& ptr) -> bool {
            if (size > data.size() - cursor) return false;
            ptr = data.data() + cursor;
            cursor += size;
            return true;
        };
        const uint8_t* ptr = nullptr;
        if (!take(static_cast<size_t>(kVocab) * kHidden, ptr)) return ScoredLmLoadMalformed;
        emb = ptr;
        const uint8_t* cpPtr = nullptr;
        const uint8_t* idPtr = nullptr;
        if (!take(static_cast<size_t>(vocabEntries) * 4, cpPtr) ||
            !take(static_cast<size_t>(vocabEntries) * 4, idPtr))
            return ScoredLmLoadMalformed;
        vocab.resize(vocabEntries);
        for (uint32_t i = 0; i < vocabEntries; ++i) {
            vocab[i].codepoint = readU32(cpPtr + static_cast<size_t>(i) * 4);
            vocab[i].id = readU32(idPtr + static_cast<size_t>(i) * 4);
            if (vocab[i].id >= kVocab || (i > 0 && vocab[i].codepoint <= vocab[i - 1].codepoint))
                return ScoredLmLoadInvalidWeights;
        }
        const auto takeWeight = [&](uint32_t outputs, const int8_t*& wt, const float*& scale,
                                    const float*& bias, const int32_t*& colsum) -> bool {
            const uint8_t* w = nullptr;
            const uint8_t* s = nullptr;
            const uint8_t* b = nullptr;
            const uint8_t* c = nullptr;
            if (!take(static_cast<size_t>(outputs) * kHidden, w) ||
                !take(static_cast<size_t>(outputs) * 4, s) ||
                !take(static_cast<size_t>(outputs) * 4, b) ||
                !take(static_cast<size_t>(outputs) * 4, c))
                return false;
            wt = reinterpret_cast<const int8_t*>(w);
            scale = reinterpret_cast<const float*>(s);
            bias = reinterpret_cast<const float*>(b);
            colsum = reinterpret_cast<const int32_t*>(c);
            return true;
        };
        if (!takeWeight(kInput, projWt, projScale, projBias, projColsum)) return ScoredLmLoadMalformed;
        for (uint32_t l = 0; l < kLayers; ++l) {
            auto& layer = layers[l];
            if (l > 0 && !takeWeight(kInput, layer.inWt, layer.inScale, layer.inBias, layer.inColsum))
                return ScoredLmLoadMalformed;
            if (!takeWeight(kInput, layer.hidWt, layer.hidScale, layer.hidBias, layer.hidColsum))
                return ScoredLmLoadMalformed;
        }
        if (!takeWeight(kVocab, headWt, headScale, headBias, headColsum)) return ScoredLmLoadMalformed;
        if (cursor != data.size()) return ScoredLmLoadMalformed;
        // Validate numeric tables.
        auto validWeight = [](const float* scale, const float* bias, uint32_t count) {
            for (uint32_t i = 0; i < count; ++i) {
                if (!std::isfinite(scale[i]) || scale[i] <= 0.0f || !std::isfinite(bias[i]))
                    return false;
            }
            return true;
        };
        if (!validWeight(projScale, projBias, kInput)) return ScoredLmLoadInvalidWeights;
        for (const auto& layer : layers) {
            if (layer.inWt && !validWeight(layer.inScale, layer.inBias, kInput))
                return ScoredLmLoadInvalidWeights;
            if (!validWeight(layer.hidScale, layer.hidBias, kInput))
                return ScoredLmLoadInvalidWeights;
        }
        if (!validWeight(headScale, headBias, kVocab)) return ScoredLmLoadInvalidWeights;
        // Pointers into data remain valid until Impl is replaced; vector move keeps the buffer.
        return ScoredLmLoadOk;
    }
};

ScoredLm::ScoredLm() = default;
ScoredLm::~ScoredLm() = default;

std::array<int64_t, 16> scoredLmStatsArray(const ScoredLmStats& s) {
    return {s.enabled, s.loaded, s.loadReason, s.modelBytes, s.loadUs, s.rssBeforeKb,
            s.rssAfterKb, s.queries, s.applied, s.fallbacks, s.budgetFallbacks,
            s.invalidFallbacks, s.lastQueryUs, s.lastInferUs, s.lastTexts, s.lastNodes};
}

void ScoredLm::configure(bool enabled, const std::string& path) {
    const int64_t rssBefore = readRssKb();
    enabled_ = enabled;
    stats_.enabled = enabled ? 1 : 0;
    stats_.rssBeforeKb = rssBefore;
    stats_.loadUs = 0;
    if (!enabled) {
        impl_.reset();
        loaded_ = false;
        loadedPath_.clear();
        stats_.loaded = 0;
        stats_.loadReason = ScoredLmLoadDisabled;
        stats_.modelBytes = 0;
        stats_.rssAfterKb = readRssKb();
        return;
    }
    if (loaded_ && impl_ && path == loadedPath_) {
        stats_.loaded = 1;
        stats_.loadReason = ScoredLmLoadOk;
        stats_.modelBytes = static_cast<int64_t>(impl_->data.size());
        stats_.rssAfterKb = rssBefore;
        return;
    }
    impl_.reset();
    loaded_ = false;
    loadedPath_.clear();
    stats_.loaded = 0;
    if (path.empty()) {
        stats_.loadReason = ScoredLmLoadMissing;
        stats_.modelBytes = 0;
        stats_.rssAfterKb = readRssKb();
        return;
    }
    const auto started = std::chrono::steady_clock::now();
    auto loaded = std::make_unique<Impl>();
    const int reason = loaded->load(path);
    stats_.loadReason = reason;
    if (reason == ScoredLmLoadOk) {
        impl_ = std::move(loaded);
        loaded_ = true;
        loadedPath_ = path;
        stats_.loaded = 1;
        stats_.modelBytes = static_cast<int64_t>(impl_->data.size());
    }
    stats_.loadUs = std::chrono::duration_cast<std::chrono::microseconds>(
        std::chrono::steady_clock::now() - started).count();
    stats_.rssAfterKb = readRssKb();
}

bool unifiedTotals(const std::vector<ScoredLmCandidate>& candidates,
                   const std::vector<double>& lmScores, std::vector<double>& totals) {
    const size_t n = candidates.size();
    if (lmScores.size() != n) return false;
    totals.assign(n, 0.0);
    for (size_t i = 0; i < n; ++i) {
        const auto& c = candidates[i];
        if (!std::isfinite(c.totalWeight) || !std::isfinite(c.dictionaryWeight) ||
            !std::isfinite(c.grammarWeight) || !std::isfinite(c.spellingCost))
            return false;
    }
    std::vector<size_t> sentence;
    sentence.reserve(n);
    double scoreSum = 0.0;
    for (size_t i = 0; i < n; ++i) {
        if (candidates[i].grammarWeight != 0.0) {
            if (!std::isfinite(lmScores[i])) return false;
            sentence.push_back(i);
            scoreSum += lmScores[i];
        }
    }
    std::vector<double> anchored(n, 0.0);
    for (size_t i = 0; i < n; ++i) anchored[i] = candidates[i].grammarWeight;
    if (!sentence.empty()) {
        const double mean = scoreSum / static_cast<double>(sentence.size());
        std::vector<double> delta(sentence.size(), 0.0);
        double deltaSum = 0.0;
        for (size_t k = 0; k < sentence.size(); ++k) {
            delta[k] = u1Beta * (lmScores[sentence[k]] - mean);
            deltaSum += delta[k];
        }
        delta.back() -= deltaSum;
        double scale = 1.0;
        for (size_t k = 0; k < sentence.size(); ++k) {
            const size_t i = sentence[k];
            const double d = delta[k];
            const double grammar = candidates[i].grammarWeight;
            const double dictionary = candidates[i].dictionaryWeight;
            if (d > 0.0) {
                scale = std::min(scale, std::max(0.0, (-dictionary - grammar) / d));
                scale = std::min(scale, std::max(0.0, (100.0 - grammar) / d));
            } else if (d < 0.0) {
                scale = std::min(scale, std::max(0.0, (-9999.0 - dictionary - grammar) / d));
            }
        }
        if (scale < 1.0) scale *= 1.0 - 1e-12;
        for (size_t k = 0; k < sentence.size(); ++k)
            anchored[sentence[k]] = candidates[sentence[k]].grammarWeight + delta[k] * scale;
    }
    for (size_t i = 0; i < n; ++i) {
        double t = candidates[i].dictionaryWeight + anchored[i];
        if (!std::isfinite(t) || t <= -10000.0 || anchored[i] > 100.0) t = candidates[i].totalWeight;
        if (t > 0.0) t = 0.0;
        t -= u1LambdaEdit * candidates[i].spellingCost;
        if (!std::isfinite(t) || t > 0.0) return false;
        totals[i] = t;
    }
    return true;
}

namespace {

struct TrieNode {
    int parent = -1;
    int token = 0;
    double score = 0.0;
    std::array<float, kLayers * kHidden> hidden{};
    std::vector<std::pair<int, int>> children;
};

bool decodeUtf8(const std::string& text, std::vector<uint32_t>& codepoints) {
    codepoints.clear();
    size_t i = 0;
    while (i < text.size()) {
        const uint8_t lead = static_cast<uint8_t>(text[i]);
        uint32_t cp = 0;
        size_t width = 0;
        if (lead < 0x80) { cp = lead; width = 1; }
        else if ((lead & 0xE0) == 0xC0) { cp = lead & 0x1Fu; width = 2; }
        else if ((lead & 0xF0) == 0xE0) { cp = lead & 0x0Fu; width = 3; }
        else if ((lead & 0xF8) == 0xF0) { cp = lead & 0x07u; width = 4; }
        else return false;
        if (i + width > text.size()) return false;
        for (size_t k = 1; k < width; ++k) {
            const uint8_t next = static_cast<uint8_t>(text[i + k]);
            if ((next & 0xC0) != 0x80) return false;
            cp = (cp << 6) | (next & 0x3Fu);
        }
        if ((width == 2 && cp < 0x80) || (width == 3 && cp < 0x800) ||
            (width == 4 && cp < 0x10000) || cp > 0x10FFFF ||
            (cp >= 0xD800 && cp <= 0xDFFF))
            return false;
        codepoints.push_back(cp);
        i += width;
    }
    return !codepoints.empty();
}

} // namespace

int ScoredLm::scoreTexts(const std::vector<std::string>& texts, int budgetMs, std::vector<double>& scores) {
    scores.clear();
    stats_.lastTexts = static_cast<int64_t>(texts.size());
    stats_.lastNodes = 0;
    const auto started = std::chrono::steady_clock::now();
    const auto finish = [&](int code) {
        stats_.lastInferUs = std::chrono::duration_cast<std::chrono::microseconds>(
            std::chrono::steady_clock::now() - started).count();
        return code;
    };
    if (!loaded_ || !impl_) return finish(ScoredLmScoreNotLoaded);
    if (texts.empty()) return finish(ScoredLmScoreOk);
    if (budgetMs <= 0) return finish(ScoredLmScoreBudget);
    const auto deadline = started + std::chrono::milliseconds(budgetMs);
    const auto expired = [&]() { return std::chrono::steady_clock::now() >= deadline; };
    const Impl& model = *impl_;

    auto lookupToken = [&](uint32_t cp) -> int {
        const auto it = std::lower_bound(model.vocab.begin(), model.vocab.end(), cp,
            [](const VocabEntry& entry, uint32_t value) { return entry.codepoint < value; });
        if (it != model.vocab.end() && it->codepoint == cp) return static_cast<int>(it->id);
        return static_cast<int>(kUnk);
    };

    std::vector<std::vector<int>> sequences(texts.size());
    std::vector<int> allTokens;
    allTokens.push_back(static_cast<int>(kCls));
    for (size_t i = 0; i < texts.size(); ++i) {
        std::vector<uint32_t> codepoints;
        if (!decodeUtf8(texts[i], codepoints)) return finish(ScoredLmScoreInvalid);
        auto& seq = sequences[i];
        seq.reserve(codepoints.size());
        for (const uint32_t cp : codepoints) {
            const int token = lookupToken(cp);
            seq.push_back(token);
            allTokens.push_back(token);
        }
    }
    std::sort(allTokens.begin(), allTokens.end());
    allTokens.erase(std::unique(allTokens.begin(), allTokens.end()), allTokens.end());

    std::vector<TrieNode> nodes;
    nodes.reserve(64);
    nodes.emplace_back(); // root, BOS state computed from zero parent
    std::vector<int> leaves;
    leaves.reserve(texts.size());
    for (const auto& seq : sequences) {
        int current = 0;
        for (const int token : seq) {
            const auto& children = nodes[current].children;
            auto it = std::lower_bound(children.begin(), children.end(), token,
                [](const std::pair<int, int>& entry, int value) { return entry.first < value; });
            if (it == children.end() || it->first != token) {
                if (nodes.size() >= scoredLmMaxTrieNodes) return finish(ScoredLmScoreInvalid);
                const int created = static_cast<int>(nodes.size());
                nodes.emplace_back();
                nodes[created].parent = current;
                nodes[created].token = token;
                auto& parentChildren = nodes[current].children;
                auto pos = std::lower_bound(parentChildren.begin(), parentChildren.end(), token,
                    [](const std::pair<int, int>& entry, int value) { return entry.first < value; });
                parentChildren.insert(pos, {token, created});
                current = created;
            } else {
                current = it->second;
            }
        }
        leaves.push_back(current);
    }
    stats_.lastNodes = static_cast<int64_t>(nodes.size());
    if (expired()) return finish(ScoredLmScoreBudget);

    // Unique-token input projection (batch independent; int32 dot exact).
    const size_t uniqueCount = allTokens.size();
    std::vector<float> projections(uniqueCount * kInput);
    std::vector<int32_t> accInt(std::max<size_t>(kInput, kVocab));
    for (size_t u = 0; u < uniqueCount; ++u) {
        if (expired()) return finish(ScoredLmScoreBudget);
        const uint8_t* embedding = model.emb + static_cast<size_t>(allTokens[u]) * kHidden;
        gemmU8S8(embedding, model.projWt, static_cast<int>(kInput), accInt.data());
        float* dst = projections.data() + u * kInput;
        const int offset = 128 - static_cast<int>(model.embZp);
        for (uint32_t j = 0; j < kInput; ++j) {
            const int32_t acc = accInt[j] + offset * model.projColsum[j];
            const float value = static_cast<float>(acc) * (model.embScale * model.projScale[j]) + model.projBias[j];
            if (!std::isfinite(value)) return finish(ScoredLmScoreInvalid);
            dst[j] = value;
        }
    }
    const auto projectionRow = [&](int token) -> const float* {
        const auto it = std::lower_bound(allTokens.begin(), allTokens.end(), token);
        const size_t index = static_cast<size_t>(it - allTokens.begin());
        return projections.data() + index * kInput;
    };

    Quantized quantInput, quantHidden, quantHead;
    std::vector<float> gatesIn, gatesHid, parentLayer, prevLayer;
    std::vector<float> levelHidden, logits(kVocab);

    // Core transition for a batch of child nodes from their parent hidden states.
    // outs[i] receives the new hidden state; parents[i] < 0 means a zero parent state.
    const auto coreStep = [&](const std::vector<int>& outs, const std::vector<int>& parents,
                              const std::vector<int>& tokens, int b) -> int {
        gatesIn.resize(static_cast<size_t>(b) * kInput);
        gatesHid.resize(static_cast<size_t>(b) * kInput);
        parentLayer.resize(static_cast<size_t>(b) * kHidden);
        prevLayer.resize(static_cast<size_t>(b) * kHidden);
        for (uint32_t layer = 0; layer < kLayers; ++layer) {
            if (expired()) return ScoredLmScoreBudget;
            for (int i = 0; i < b; ++i) {
                float* dst = parentLayer.data() + static_cast<size_t>(i) * kHidden;
                if (parents[i] < 0) std::memset(dst, 0, kHidden * sizeof(float));
                else std::memcpy(dst, nodes[static_cast<size_t>(parents[i])].hidden.data() + layer * kHidden,
                                 kHidden * sizeof(float));
            }
            quantizeBatch(parentLayer.data(), b * static_cast<int>(kHidden), quantHidden);
            const auto& weights = model.layers[layer];
            for (int i = 0; i < b; ++i) {
                gemmU8S8(quantHidden.q.data() + static_cast<size_t>(i) * kHidden, weights.hidWt,
                         static_cast<int>(kInput), accInt.data());
                const int offset = 128 - quantHidden.zp;
                float* dst = gatesHid.data() + static_cast<size_t>(i) * kInput;
                for (uint32_t j = 0; j < kInput; ++j) {
                    const int32_t acc = accInt[j] + offset * weights.hidColsum[j];
                    const float value = static_cast<float>(acc) *
                        (quantHidden.scale * weights.hidScale[j]) + weights.hidBias[j];
                    if (!std::isfinite(value)) return ScoredLmScoreInvalid;
                    dst[j] = value;
                }
            }
            if (layer == 0) {
                for (int i = 0; i < b; ++i)
                    std::memcpy(gatesIn.data() + static_cast<size_t>(i) * kInput,
                                projectionRow(tokens[i]), kInput * sizeof(float));
            } else {
                quantizeBatch(prevLayer.data(), b * static_cast<int>(kHidden), quantInput);
                for (int i = 0; i < b; ++i) {
                    gemmU8S8(quantInput.q.data() + static_cast<size_t>(i) * kHidden, weights.inWt,
                             static_cast<int>(kInput), accInt.data());
                    const int offset = 128 - quantInput.zp;
                    float* dst = gatesIn.data() + static_cast<size_t>(i) * kInput;
                    for (uint32_t j = 0; j < kInput; ++j) {
                        const int32_t acc = accInt[j] + offset * weights.inColsum[j];
                        const float value = static_cast<float>(acc) *
                            (quantInput.scale * weights.inScale[j]) + weights.inBias[j];
                        if (!std::isfinite(value)) return ScoredLmScoreInvalid;
                        dst[j] = value;
                    }
                }
            }
            for (int i = 0; i < b; ++i) {
                const float* input = gatesIn.data() + static_cast<size_t>(i) * kInput;
                const float* hidden = gatesHid.data() + static_cast<size_t>(i) * kInput;
                const float* previous = parentLayer.data() + static_cast<size_t>(i) * kHidden;
                float* outHidden = nodes[static_cast<size_t>(outs[i])].hidden.data() + layer * kHidden;
                float* prev = prevLayer.data() + static_cast<size_t>(i) * kHidden;
                for (uint32_t j = 0; j < kHidden; ++j) {
                    const float r = 1.0f / (1.0f + std::exp(-(input[j] + hidden[j])));
                    const float z = 1.0f / (1.0f + std::exp(-(input[kHidden + j] + hidden[kHidden + j])));
                    const float n = std::tanh(input[2 * kHidden + j] + r * hidden[2 * kHidden + j]);
                    const float value = (1.0f - z) * n + z * previous[j];
                    if (!std::isfinite(value)) return ScoredLmScoreInvalid;
                    outHidden[j] = value;
                    prev[j] = value;
                }
            }
        }
        return ScoredLmScoreOk;
    };

    // Root BOS state from a zero parent.
    {
        const std::vector<int> rootOut{0};
        const std::vector<int> rootParent{-1};
        const std::vector<int> rootToken{static_cast<int>(kCls)};
        const int rc = coreStep(rootOut, rootParent, rootToken, 1);
        if (rc != ScoredLmScoreOk) return finish(rc);
    }

    std::vector<int> level{0};
    while (!level.empty()) {
        if (expired()) return finish(ScoredLmScoreBudget);
        const int b = static_cast<int>(level.size());
        levelHidden.resize(static_cast<size_t>(b) * kHidden);
        for (int i = 0; i < b; ++i) {
            std::memcpy(levelHidden.data() + static_cast<size_t>(i) * kHidden,
                        nodes[static_cast<size_t>(level[i])].hidden.data() + 2 * kHidden,
                        kHidden * sizeof(float));
        }
        quantizeBatch(levelHidden.data(), b * static_cast<int>(kHidden), quantHead);
        std::vector<int> nextLevel;
        for (int i = 0; i < b; ++i) {
            if (expired()) return finish(ScoredLmScoreBudget);
            const int nodeIndex = level[i];
            auto& node = nodes[static_cast<size_t>(nodeIndex)];
            gemmU8S8(quantHead.q.data() + static_cast<size_t>(i) * kHidden, model.headWt,
                     static_cast<int>(kVocab), accInt.data());
            const int offset = 128 - quantHead.zp;
            float mx = -std::numeric_limits<float>::infinity();
            for (uint32_t j = 0; j < kVocab; ++j) {
                const int32_t acc = accInt[j] + offset * model.headColsum[j];
                const float value = static_cast<float>(acc) *
                    (quantHead.scale * model.headScale[j]) + model.headBias[j];
                if (!std::isfinite(value)) return finish(ScoredLmScoreInvalid);
                logits[j] = value;
                if (value > mx) mx = value;
            }
            double sum = 0.0;
            for (uint32_t j = 0; j < kVocab; ++j)
                sum += static_cast<double>(std::exp(logits[j] - mx));
            if (!std::isfinite(mx) || !std::isfinite(sum) || sum <= 0.0)
                return finish(ScoredLmScoreInvalid);
            const float lse = static_cast<float>(static_cast<double>(mx) + std::log(sum));
            if (!std::isfinite(lse)) return finish(ScoredLmScoreInvalid);
            for (const auto& child : node.children) {
                if (child.first < 0 || static_cast<uint32_t>(child.first) >= kVocab)
                    return finish(ScoredLmScoreInvalid);
                const float lp = logits[static_cast<size_t>(child.first)] - lse;
                if (!std::isfinite(lp)) return finish(ScoredLmScoreInvalid);
                nodes[static_cast<size_t>(child.second)].score = node.score + static_cast<double>(lp);
            }
            if (!node.children.empty()) nextLevel.push_back(nodeIndex);
        }
        if (nextLevel.empty()) break;
        // nextLevel holds parents of the next depth; convert to children that still have children.
        std::vector<int> active;
        for (const int parentIndex : nextLevel) {
            for (const auto& child : nodes[static_cast<size_t>(parentIndex)].children) {
                if (!nodes[static_cast<size_t>(child.second)].children.empty())
                    active.push_back(child.second);
            }
        }
        if (active.empty()) break;
        std::vector<int> parents;
        std::vector<int> tokens;
        parents.reserve(active.size());
        tokens.reserve(active.size());
        for (const int index : active) {
            parents.push_back(nodes[static_cast<size_t>(index)].parent);
            tokens.push_back(nodes[static_cast<size_t>(index)].token);
        }
        const int rc = coreStep(active, parents, tokens, static_cast<int>(active.size()));
        if (rc != ScoredLmScoreOk) return finish(rc);
        level = std::move(active);
    }

    scores.resize(leaves.size());
    for (size_t i = 0; i < leaves.size(); ++i) {
        const double value = nodes[static_cast<size_t>(leaves[i])].score;
        if (!std::isfinite(value)) return finish(ScoredLmScoreInvalid);
        scores[i] = value;
    }
    return finish(ScoredLmScoreOk);
}

} // namespace direct_rime
