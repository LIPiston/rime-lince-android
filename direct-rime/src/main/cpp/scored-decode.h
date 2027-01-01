/* SPDX-License-Identifier: LGPL-2.1-or-later */
#pragma once

#include <cstdint>
#include <string>
#include <vector>

// Builtin binding: weak declarations link the WHOLE_ARCHIVE librime.a directly.
// Its symbols are hidden from .dynsym by -Wl,--exclude-libs,ALL, so dlsym(RTLD_DEFAULT)
// can never find them. External ENG-10 engines are bound from slot.handle in engine-library.cpp.
#if defined(DIRECT_RIME_WEAK_SCORED_DECODE)
#define LINCE_SCORED_DECODE_EXPORT __attribute__((weak))
#if defined(DIRECT_RIME_HAS_LINCE_SCORED_DECODE)
#include <lince_scored_decode.h>
#else
#include "lince_scored_decode_compat.h"
#endif
#undef LINCE_SCORED_DECODE_EXPORT
#else
#if defined(DIRECT_RIME_HAS_LINCE_SCORED_DECODE)
#include <lince_scored_decode.h>
#else
#include "lince_scored_decode_compat.h"
#endif
#endif

namespace direct_rime {

struct ScoredDecodeApi {
    uint32_t (*abi_version)() = nullptr;
    int32_t (*query)(const lince_scored_query_v1*, lince_scored_result_v1*) = nullptr;
    void (*free_result)(lince_scored_result_v1*) = nullptr;
};

// Pure resolver: no allocation, no dlsym for the builtin path, may be null in host tests.
using ScoredDecodeResolver = ScoredDecodeApi (*)();

inline ScoredDecodeApi unavailableScoredDecode() { return {}; }

// Numeric fallback reasons for Engine::CorrectionDiagnostics.scoredFallback.
// Pure numbers; never carries input or candidate text.
enum ScoredFallback : int {
    ScoredFallbackNone = 0,
    ScoredFallbackPayloadInvalid = 1,
    ScoredFallbackPayloadNoLegacy = 2,
    ScoredFallbackPrecondition = 3,
    ScoredFallbackUnsupportedMode = 4,
    ScoredFallbackMissingSymbol = 10,
    ScoredFallbackAbiMismatch = 11,
    ScoredFallbackUnsupported = 12,
    ScoredFallbackInvalidArgument = 13,
    ScoredFallbackPrivacy = 14,
    ScoredFallbackBudget = 15,
    ScoredFallbackInternal = 16,
    ScoredFallbackResultInvalid = 17,
    ScoredFallbackGrammarMismatch = 18,
    ScoredFallbackException = 19,
};

struct ScoredKeyCandidate {
    char ch = 0;
    double cost = 0.0;
    uint32_t flags = 0;
};

struct ScoredKeySpec {
    std::vector<ScoredKeyCandidate> candidates;
};

struct ScoredPayload {
    // Header, params and key table validated. Legacy tail may still be returned when false.
    bool valid = false;
    bool hasLegacy = false;
    std::string legacy;
    std::string raw;
    uint32_t maxSpellings = 0, maxSentences = 0, beamWidth = 0, budgetMs = 0, flags = 0;
    double editDuplicate = 0.0, editDeletion = 0.0, editInsertion = 0.0;
    double editNearbyDeletion = 0.0, editTransposition = 0.0;
    std::vector<ScoredKeySpec> keys;
};

// Parses the LSD1 payload. On any header failure the tail legacy substring is still
// preserved when legacy_bytes is readable, so the caller can atomically fall back.
ScoredPayload parseScoredPayload(const std::string& payload);

// Returns ScoredFallbackNone when the result satisfies every v1 output invariant;
// otherwise ScoredFallbackResultInvalid or ScoredFallbackGrammarMismatch.
int validateScoredResult(const lince_scored_query_v1& query, const lince_scored_result_v1& result);

} // namespace direct_rime
