/* SPDX-License-Identifier: LGPL-2.1-or-later */
#include "scored-decode.h"

#include <cmath>
#include <cstring>
#include <locale>
#include <sstream>

namespace direct_rime {
namespace {

bool readLine(const std::string& text, size_t& pos, size_t end, std::string& line) {
    if (pos >= end) return false;
    const auto newline = text.find('\n', pos);
    if (newline == std::string::npos || newline >= end) return false;
    line.assign(text, pos, newline - pos);
    pos = newline + 1;
    return true;
}

bool parseUnsigned(const std::string& token, uint32_t& value, uint32_t minimum, uint32_t maximum) {
    if (token.empty() || token.size() > 10) return false;
    uint64_t parsed = 0;
    for (const char c : token) {
        if (c < '0' || c > '9') return false;
        parsed = parsed * 10 + static_cast<uint64_t>(c - '0');
        if (parsed > 0xFFFFFFFFull) return false;
    }
    if (parsed < minimum || parsed > maximum) return false;
    value = static_cast<uint32_t>(parsed);
    return true;
}

bool parseFinite(const std::string& token, double& value, double minimum, double maximum) {
    if (token.empty() || token.size() > 64) return false;
    for (const char c : token) {
        if (!((c >= '0' && c <= '9') || c == '.' || c == '-' || c == '+' || c == 'e' || c == 'E'))
            return false;
    }
    std::istringstream stream(token);
    stream.imbue(std::locale::classic());
    double parsed = 0;
    if (!(stream >> parsed) || stream.peek() != std::char_traits<char>::eof()) return false;
    if (!std::isfinite(parsed) || parsed < minimum || parsed > maximum) return false;
    value = parsed;
    return true;
}

bool splitFields(const std::string& text, char separator, std::vector<std::string>& fields) {
    fields.clear();
    size_t start = 0;
    while (true) {
        const auto position = text.find(separator, start);
        if (position == std::string::npos) {
            fields.push_back(text.substr(start));
            return true;
        }
        fields.push_back(text.substr(start, position - start));
        start = position + 1;
    }
}

bool validChineseUtf8(const char* data, size_t length) {
    if (!data || length == 0) return false;
    size_t index = 0;
    while (index < length) {
        const auto lead = static_cast<unsigned char>(data[index]);
        uint32_t codepoint = 0;
        size_t width = 0;
        if (lead < 0x80) {
            codepoint = lead;
            width = 1;
        } else if ((lead & 0xE0) == 0xC0) {
            codepoint = lead & 0x1Fu;
            width = 2;
            if (codepoint < 0x02) return false;
        } else if ((lead & 0xF0) == 0xE0) {
            codepoint = lead & 0x0Fu;
            width = 3;
        } else if ((lead & 0xF8) == 0xF0) {
            codepoint = lead & 0x07u;
            width = 4;
            if (codepoint > 0x04) return false;
        } else {
            return false;
        }
        if (index + width > length) return false;
        for (size_t k = 1; k < width; ++k) {
            const auto next = static_cast<unsigned char>(data[index + k]);
            if ((next & 0xC0) != 0x80) return false;
            codepoint = (codepoint << 6) | (next & 0x3Fu);
        }
        if ((width == 2 && codepoint < 0x80) || (width == 3 && codepoint < 0x800) ||
            (width == 4 && codepoint < 0x10000) || codepoint > 0x10FFFF) return false;
        if (codepoint >= 0xD800 && codepoint <= 0xDFFF) return false;
        // Same Chinese floor as legacy buildCorrection, expressed on Unicode code points.
        if (codepoint < 0x2E80) return false;
        index += width;
    }
    return true;
}

bool validSpellingBytes(const char* data, size_t length) {
    if (!data || length < 2 || length > LINCE_SCORED_MAX_SPELLING_BYTES) return false;
    for (size_t i = 0; i < length; ++i) {
        const char c = data[i];
        if (!((c >= 'a' && c <= 'z') || c == '\'' || c == ';')) return false;
    }
    return true;
}

} // namespace

ScoredPayload parseScoredPayload(const std::string& payload) {
    ScoredPayload result;
    if (payload.empty()) return result;
    const size_t total = payload.size();
    size_t pos = 0;
    std::string line;
    if (!readLine(payload, pos, total, line)) return result;
    const bool magicOk = line == "LSD1";
    // Locate the legacy tail even when the scored header (including the magic line) is
    // damaged: legacy_bytes is the second line and the tail is always the last N bytes.
    if (!readLine(payload, pos, total, line)) return result;
    constexpr const char* legacyPrefix = "legacy_bytes=";
    if (line.rfind(legacyPrefix, 0) != 0) return result;
    uint32_t legacyBytes = 0;
    if (!parseUnsigned(line.substr(std::strlen(legacyPrefix)), legacyBytes, 0, 4096)) return result;
    if (legacyBytes > total - pos) return result;
    const size_t headerEnd = total - legacyBytes;
    if (legacyBytes > 0) {
        result.hasLegacy = true;
        result.legacy = payload.substr(headerEnd, legacyBytes);
    }
    if (!magicOk) return result;
    size_t header = pos;
    std::string rawLine, paramsLine, keysLine;
    if (!readLine(payload, header, headerEnd, rawLine) || rawLine.rfind("raw=", 0) != 0) return result;
    const std::string raw = rawLine.substr(4);
    if (raw.empty() || raw.size() > LINCE_SCORED_MAX_RAW_LEN) return result;
    for (const char c : raw)
        if (c < 'a' || c > 'z') return result;
    if (!readLine(payload, header, headerEnd, paramsLine) || paramsLine.rfind("params=", 0) != 0)
        return result;
    if (!readLine(payload, header, headerEnd, keysLine) || keysLine.rfind("keys=", 0) != 0)
        return result;
    uint32_t keyCount = 0;
    if (!parseUnsigned(keysLine.substr(5), keyCount, 1, LINCE_SCORED_MAX_KEYS)) return result;
    if (keyCount != raw.size()) return result;

    std::vector<std::string> params;
    splitFields(paramsLine.substr(7), ',', params);
    if (params.size() != 10) return result;
    if (!parseUnsigned(params[0], result.maxSpellings, 1, LINCE_SCORED_MAX_MAX_SPELLINGS) ||
        !parseUnsigned(params[1], result.maxSentences, 1, LINCE_SCORED_MAX_MAX_SENTENCES) ||
        !parseUnsigned(params[2], result.beamWidth, 1, LINCE_SCORED_MAX_BEAM_WIDTH) ||
        !parseUnsigned(params[3], result.budgetMs, 1, LINCE_SCORED_MAX_BUDGET_MS) ||
        !parseUnsigned(params[4], result.flags, 0, LINCE_SCORED_QUERY_KNOWN_FLAGS))
        return result;
    // v1 callers must leave SUPPRESS_GRAMMAR unset.
    if (result.flags & LINCE_SCORED_QUERY_SUPPRESS_GRAMMAR) return result;
    if (!parseFinite(params[5], result.editDuplicate, 0.0, LINCE_SCORED_MAX_COST) ||
        !parseFinite(params[6], result.editDeletion, 0.0, LINCE_SCORED_MAX_COST) ||
        !parseFinite(params[7], result.editInsertion, 0.0, LINCE_SCORED_MAX_COST) ||
        !parseFinite(params[8], result.editNearbyDeletion, 0.0, LINCE_SCORED_MAX_COST) ||
        !parseFinite(params[9], result.editTransposition, 0.0, LINCE_SCORED_MAX_COST))
        return result;

    result.keys.reserve(keyCount);
    size_t totalCandidates = 0;
    std::vector<std::string> fields;
    for (uint32_t index = 0; index < keyCount; ++index) {
        if (!readLine(payload, header, headerEnd, line) || line.rfind("k=", 0) != 0) return result;
        const auto separator = line.find(';', 2);
        if (separator == std::string::npos) return result;
        uint32_t keyIndex = 0;
        if (!parseUnsigned(line.substr(2, separator - 2), keyIndex, 0, LINCE_SCORED_MAX_KEYS - 1) ||
            keyIndex != index) return result;
        splitFields(line.substr(separator + 1), ',', fields);
        if (fields.empty() || fields.size() > LINCE_SCORED_MAX_KEY_CANDIDATES_PER_KEY) return result;
        ScoredKeySpec key;
        int actualCount = 0;
        for (const auto& field : fields) {
            if (field.size() < 5 || field[1] != ':') return result;
            const char ch = field[0];
            if (ch < 'a' || ch > 'z') return result;
            const auto costSeparator = field.find(':', 2);
            if (costSeparator == std::string::npos) return result;
            double cost = 0.0;
            uint32_t flags = 0;
            if (!parseFinite(field.substr(2, costSeparator - 2), cost, 0.0, LINCE_SCORED_MAX_COST) ||
                !parseUnsigned(field.substr(costSeparator + 1), flags, 1,
                               LINCE_KEY_FLAG_KNOWN_MASK))
                return result;
            if (flags & ~LINCE_KEY_FLAG_KNOWN_MASK) return result;
            if (flags & LINCE_KEY_FLAG_ACTUAL) {
                ++actualCount;
                if (ch != raw[index] || cost != 0.0) return result;
            }
            key.candidates.push_back({ch, cost, flags});
            ++totalCandidates;
        }
        if (actualCount != 1 || totalCandidates > LINCE_SCORED_MAX_KEY_CANDIDATES) return result;
        result.keys.push_back(std::move(key));
    }
    if (header != headerEnd) return result;

    result.valid = true;
    result.raw = raw;
    return result;
}

int validateScoredResult(const lince_scored_query_v1& query, const lince_scored_result_v1& result) {
    constexpr int invalid = ScoredFallbackResultInvalid;
    if (result.data_size != static_cast<int32_t>(sizeof(lince_scored_result_v1) - sizeof(int32_t)))
        return invalid;
    if (result.abi_version != LINCE_SCORED_DECODE_ABI_VERSION) return invalid;
    if (result.status != LINCE_SCORED_STATUS_OK) return invalid;
    if (result.flags != 0) return invalid;
    if (query.abi_version != LINCE_SCORED_DECODE_ABI_VERSION ||
        query.data_size != static_cast<int32_t>(sizeof(lince_scored_query_v1) - sizeof(int32_t)))
        return invalid;
    if ((query.flags & ~LINCE_SCORED_QUERY_KNOWN_FLAGS) != 0) return invalid;
    if (query.raw_len == 0 || query.raw_len > LINCE_SCORED_MAX_RAW_LEN || !query.raw) return invalid;
    if (result.candidate_stride != sizeof(lince_scored_candidate_v1)) return invalid;
    if (result.candidate_count > query.max_sentences ||
        result.candidate_count > LINCE_SCORED_MAX_MAX_SENTENCES) return invalid;
    if (result.strings_bytes > LINCE_SCORED_MAX_STRINGS_BYTES) return invalid;
    if (result.budget_exhausted > 1 || result.grammar_active > 1) return invalid;
    const bool modelActive = (query.flags & LINCE_SCORED_QUERY_MODEL_ACTIVE) != 0;
    const bool suppressGrammar = (query.flags & LINCE_SCORED_QUERY_SUPPRESS_GRAMMAR) != 0;
    const uint32_t expectedGrammar = modelActive && !suppressGrammar ? 1u : 0u;
    if (result.grammar_active != expectedGrammar) return ScoredFallbackGrammarMismatch;
    if (result.strings_bytes > 0) {
        if (!result.strings) return invalid;
        for (uint32_t i = 0; i < result.strings_bytes; ++i)
            if (result.strings[i] == '\0') return invalid;
    } else if (result.strings) {
        return invalid;
    }
    if (result.candidate_count == 0) {
        if (result.candidates) return invalid;
        return ScoredFallbackNone;
    }
    if (!result.candidates) return invalid;

    for (uint32_t index = 0; index < result.candidate_count; ++index) {
        const auto& candidate = result.candidates[index];
        if ((candidate.flags & ~LINCE_SCORED_CAND_KNOWN_MASK) != 0) return invalid;
        if (candidate.covered_len != query.raw_len) return invalid;
        const uint64_t spellingEnd = static_cast<uint64_t>(candidate.spelling_off) + candidate.spelling_len;
        const uint64_t textEnd = static_cast<uint64_t>(candidate.text_off) + candidate.text_len;
        if (spellingEnd > result.strings_bytes || textEnd > result.strings_bytes) return invalid;
        if (candidate.spelling_len < 2 || candidate.spelling_len > LINCE_SCORED_MAX_SPELLING_BYTES)
            return invalid;
        if (candidate.text_len < 1 || candidate.text_len > LINCE_SCORED_MAX_TEXT_BYTES) return invalid;
        const char* spelling = result.strings + candidate.spelling_off;
        const char* text = result.strings + candidate.text_off;
        if (!validSpellingBytes(spelling, candidate.spelling_len)) return invalid;
        if (!validChineseUtf8(text, candidate.text_len)) return invalid;

        const auto finiteWeight = [](double value) {
            return std::isfinite(value) && value <= 0.0 &&
                value > LINCE_SCORED_WEIGHT_FLOOR;
        };
        const auto finiteGrammar = [](double value) {
            return std::isfinite(value) && value > LINCE_SCORED_WEIGHT_FLOOR &&
                value <= 100.0;
        };
        if (!finiteWeight(candidate.total_weight) || !finiteWeight(candidate.dictionary_weight) ||
            !finiteGrammar(candidate.grammar_weight))
            return invalid;
        if (!std::isfinite(candidate.spelling_cost) || candidate.spelling_cost < 0.0 ||
            candidate.spelling_cost > LINCE_SCORED_MAX_COST)
            return invalid;
        if (result.grammar_active == 0) {
            if (candidate.grammar_weight != 0.0 ||
                std::fabs(candidate.total_weight - candidate.dictionary_weight) > 1e-6)
                return invalid;
        } else if (std::fabs(candidate.total_weight -
                             (candidate.dictionary_weight + candidate.grammar_weight)) > 1e-6) {
            return invalid;
        }
        // An actual spelling candidate carries no spelling cost.
        if (candidate.spelling_len == query.raw_len &&
            std::memcmp(spelling, query.raw, query.raw_len) == 0 &&
            candidate.spelling_cost != 0.0)
            return invalid;
    }
    return ScoredFallbackNone;
}

} // namespace direct_rime
