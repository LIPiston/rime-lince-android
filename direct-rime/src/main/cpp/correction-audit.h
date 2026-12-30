#pragma once
#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstdint>
#include <locale>
#include <sstream>
#include <string>
#include <vector>

namespace direct_rime {

// One audit is a diagnostic snapshot, never an input path. Scans stay bounded so a
// malformed or unexpectedly large menu cannot stall the single native owner.
constexpr int correctionCoverageRealLimit = 32;
constexpr int correctionCoverageScanLimit = 256;
constexpr size_t correctionCoverageTextLimit = 4096;
constexpr size_t correctionCoverageCommentLimit = 128;

inline bool correctionSpelling(const std::string& value) {
    return value.size() >= 2 && value.size() <= 25 &&
        std::all_of(value.begin(), value.end(), [](char c) {
            return (c >= 'a' && c <= 'z') || c == '\'' || c == ';';
        });
}

inline bool correctionSchemaSupported(const std::string& schema) {
    return schema == "lince" || schema == "double_pinyin" ||
        schema == "double_pinyin_flypy" || schema == "double_pinyin_shoudao";
}

enum class CoverageKind {
    Complete, Prefix, Missing, MissingMetadata, InvalidMetadata, Duplicate,
    TruncatedUnknown, Timeout, Stale, AvailableUnknown
};

inline const char* coverageKindName(CoverageKind kind) {
    switch (kind) {
        case CoverageKind::Complete: return "complete";
        case CoverageKind::Prefix: return "prefix";
        case CoverageKind::Missing: return "missing";
        case CoverageKind::MissingMetadata: return "missing-metadata";
        case CoverageKind::InvalidMetadata: return "invalid-metadata";
        case CoverageKind::Duplicate: return "duplicate";
        case CoverageKind::TruncatedUnknown: return "truncated-unknown";
        case CoverageKind::Timeout: return "timeout";
        case CoverageKind::Stale: return "stale";
        case CoverageKind::AvailableUnknown: return "unavailable";
    }
    return "unavailable";
}

struct CoverageCandidate {
    int index = -1;
    std::string text, comment;
};

struct CoverageMetadata {
    enum class State { Absent, Invalid, Valid };
    State state = State::Absent;
    int start = -1, end = -1;
    double weight = 0;
    std::string kind;
    int outputChars = -1;
};

inline bool correctionStrictInt(const std::string& token, int& value) {
    if (token.empty()) return false;
    long long parsed = 0;
    for (const char c : token) {
        if (c < '0' || c > '9') return false;
        parsed = parsed * 10 + (c - '0');
        if (parsed > 1000000000LL) return false;
    }
    value = static_cast<int>(parsed);
    return true;
}

inline bool correctionStrictWeight(const std::string& token, double& value) {
    if (token.empty()) return false;
    for (const char c : token) {
        if (!((c >= '0' && c <= '9') || c == '.' || c == '-' || c == '+' ||
              c == 'e' || c == 'E')) return false;
    }
    std::istringstream stream(token);
    stream.imbue(std::locale::classic());
    double parsed = 0;
    if (!(stream >> parsed) || stream.peek() != std::char_traits<char>::eof()) return false;
    value = parsed;
    return true;
}

// LC1/LC2 start/end are UTF-8 byte offsets into the raw Rime input; inputLength is
// the byte length of that input (not code points or UTF-16 units). Audit inputs are
// lowercase ASCII letters plus apostrophe (') and semicolon (;), so byte, code point
// and UTF-16 lengths coincide for the spelling itself, but the contract stays
// byte-based like Lua's UTF-8. LC1 keeps kind empty and outputChars at -1.
inline CoverageMetadata parseCoverageMetadata(const std::string& comment, size_t inputLength) {
    CoverageMetadata result;
    const bool lc1 = comment.rfind("LC1:", 0) == 0;
    const bool lc2 = comment.rfind("LC2:", 0) == 0;
    if (!lc1 && !lc2) return result;
    if (comment.size() > correctionCoverageCommentLimit) {
        result.state = CoverageMetadata::State::Invalid;
        return result;
    }
    if (lc1) {
        std::istringstream metadata(comment.substr(4));
        metadata.imbue(std::locale::classic());
        int start = -1, end = -1;
        double weight = 0;
        char separator = 0;
        if (!(metadata >> start >> separator) || separator != ':' ||
            !(metadata >> end >> separator) || separator != ':' ||
            !(metadata >> weight) || metadata.peek() != std::char_traits<char>::eof() ||
            start != 0 || end <= 0 || end > static_cast<int>(inputLength) ||
            !std::isfinite(weight) || weight > 0 || weight <= -10000) {
            result.state = CoverageMetadata::State::Invalid;
            return result;
        }
        result.state = CoverageMetadata::State::Valid;
        result.start = start;
        result.end = end;
        result.weight = weight;
        return result;
    }
    const std::string rest = comment.substr(4);
    std::vector<std::string> fields;
    size_t begin = 0;
    while (true) {
        const size_t colon = rest.find(':', begin);
        if (colon == std::string::npos) {
            fields.push_back(rest.substr(begin));
            break;
        }
        fields.push_back(rest.substr(begin, colon - begin));
        begin = colon + 1;
        if (fields.size() > 5) {
            result.state = CoverageMetadata::State::Invalid;
            return result;
        }
    }
    if (fields.size() != 5) {
        result.state = CoverageMetadata::State::Invalid;
        return result;
    }
    int start = -1, end = -1, outputChars = -1;
    double weight = 0;
    if (!correctionStrictInt(fields[0], start) ||
        !correctionStrictInt(fields[1], end) ||
        !correctionStrictWeight(fields[2], weight) ||
        !correctionStrictInt(fields[4], outputChars)) {
        result.state = CoverageMetadata::State::Invalid;
        return result;
    }
    const std::string& kind = fields[3];
    if (kind.empty() || kind.size() > 24 ||
        !std::all_of(kind.begin(), kind.end(), [](char c) { return c >= 'a' && c <= 'z'; }) ||
        start != 0 || end <= 0 || end > static_cast<int>(inputLength) ||
        !std::isfinite(weight) || weight > 0 || weight <= -10000 ||
        outputChars < 0 || outputChars > 4096) {
        result.state = CoverageMetadata::State::Invalid;
        return result;
    }
    result.state = CoverageMetadata::State::Valid;
    result.start = start;
    result.end = end;
    result.weight = weight;
    result.kind = kind;
    result.outputChars = outputChars;
    return result;
}

struct CoverageClassification {
    CoverageKind kind = CoverageKind::Missing;
    int probeIndex = -1;
    CoverageMetadata metadata;
    const char* reason = "not-in-probe";
};

// UTF-8 code point and UTF-16 code unit counts for audit identity headers.
size_t correctionUtf8Codepoints(const std::string& value);
size_t correctionUtf16Units(const std::string& value);

// Positional correspondence: candidate identity comes from element-wise menu
// alignment at the same native index under matching input, schema and options.
// A unique equal text elsewhere in the menu is never accepted as proof of the
// same interpretation, and any menu divergence leaves every row unproven.
inline bool coveragePrefixAligned(
    const std::vector<CoverageCandidate>& real,
    const std::vector<CoverageCandidate>& other) {
    const size_t common = std::min(real.size(), other.size());
    for (size_t i = 0; i < common; ++i) {
        if (real[i].index != other[i].index || real[i].text != other[i].text)
            return false;
    }
    return true;
}

inline CoverageClassification classifyCoverage(
    size_t realIndex, const std::vector<CoverageCandidate>& real,
    const std::vector<CoverageCandidate>& probe, size_t inputLength,
    bool probeTruncated, bool probeOptionsProven, bool probePrefixAligned) {
    CoverageClassification result;
    if (realIndex >= real.size()) {
        result.kind = CoverageKind::AvailableUnknown;
        result.reason = "real-index-out-of-range";
        return result;
    }
    if (probeTruncated) {
        // A truncated probe scan cannot prove uniqueness or absence.
        result.kind = CoverageKind::TruncatedUnknown;
        result.reason = "probe-truncated";
        return result;
    }
    if (!probeOptionsProven) {
        result.kind = CoverageKind::AvailableUnknown;
        result.reason = "probe-options";
        return result;
    }
    if (!probePrefixAligned) {
        result.kind = CoverageKind::AvailableUnknown;
        result.reason = "probe-correspondence";
        return result;
    }
    const auto& text = real[realIndex].text;
    if (realIndex >= probe.size()) {
        // The probe scan completed without truncation, so the candidate at this
        // native index is absent from the private menu.
        result.kind = CoverageKind::Missing;
        result.reason = "not-in-probe";
        return result;
    }
    const auto realMatches = std::count_if(real.begin(), real.end(),
        [&](const CoverageCandidate& item) { return item.text == text; });
    const auto probeMatches = std::count_if(probe.begin(), probe.end(),
        [&](const CoverageCandidate& item) { return item.text == text; });
    if (realMatches > 1 && probeMatches > 1) {
        result.kind = CoverageKind::Duplicate; result.reason = "duplicate-real+probe"; return result;
    }
    if (realMatches > 1) {
        result.kind = CoverageKind::Duplicate; result.reason = "duplicate-real"; return result;
    }
    if (probeMatches > 1) {
        result.kind = CoverageKind::Duplicate; result.reason = "duplicate-probe"; return result;
    }
    const auto& candidate = probe[realIndex];
    result.probeIndex = candidate.index;
    result.metadata = parseCoverageMetadata(candidate.comment, inputLength);
    switch (result.metadata.state) {
        case CoverageMetadata::State::Absent:
            result.kind = CoverageKind::MissingMetadata; result.reason = "no-lc1"; break;
        case CoverageMetadata::State::Invalid:
            result.kind = CoverageKind::InvalidMetadata; result.reason = "invalid-lc1"; break;
        case CoverageMetadata::State::Valid:
            if (result.metadata.end == static_cast<int>(inputLength)) {
                result.kind = CoverageKind::Complete; result.reason = "complete";
            } else {
                result.kind = CoverageKind::Prefix; result.reason = "prefix";
            }
            break;
    }
    return result;
}

}  // namespace direct_rime
