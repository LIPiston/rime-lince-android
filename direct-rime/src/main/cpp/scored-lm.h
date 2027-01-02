/* SPDX-License-Identifier: LGPL-2.1-or-later */
#ifndef DIRECT_RIME_SCORED_LM_H_
#define DIRECT_RIME_SCORED_LM_H_

#include <array>
#include <cstdint>
#include <memory>
#include <string>
#include <vector>

namespace direct_rime {

// P1D-v4 U1 (zero_broken) constants frozen by build/p1d/v4_general_distill.
constexpr double u1Beta = 0.1;
constexpr double u1LambdaEdit = 0.5;
// Soft wall budget for one U1 scoring attempt inside the 24 ms scored-decode envelope.
constexpr int scoredLmBudgetMs = 20;
// Bound on trie nodes for one query (16 candidates x short texts is far below this).
constexpr size_t scoredLmMaxTrieNodes = 512;

// Numeric-only load status; never contains paths or user text.
enum ScoredLmLoadReason : int {
    ScoredLmLoadOk = 0,
    ScoredLmLoadDisabled = 1,
    ScoredLmLoadMissing = 2,
    ScoredLmLoadMalformed = 3,
    ScoredLmLoadChecksum = 4,
    ScoredLmLoadInvalidWeights = 5,
    ScoredLmLoadTooLarge = 6,
};

enum ScoredLmScoreResult : int {
    ScoredLmScoreOk = 0,
    ScoredLmScoreBudget = 1,
    ScoredLmScoreInvalid = 2,
    ScoredLmScoreNotLoaded = 3,
};

struct ScoredLmCandidate {
    double totalWeight = 0.0;
    double dictionaryWeight = 0.0;
    double grammarWeight = 0.0;
    double spellingCost = 0.0;
};

// Builds U1 totals = c4_anchored(group-mean, beta) + lambda-edited cost for every
// candidate (Phrase grammar==0 keeps dictionary+0 then pays the edit term). Returns
// false when any Sentence LM score or resulting total is not finite / positive.
bool unifiedTotals(const std::vector<ScoredLmCandidate>& candidates,
    const std::vector<double>& lmScores, std::vector<double>& totals);

struct ScoredLmStats {
    int enabled = 0;
    int loaded = 0;
    int loadReason = ScoredLmLoadDisabled;
    int64_t modelBytes = 0;
    int64_t loadUs = 0;
    int64_t rssBeforeKb = 0;
    int64_t rssAfterKb = 0;
    int64_t queries = 0;
    int64_t applied = 0;
    int64_t fallbacks = 0;
    int64_t budgetFallbacks = 0;
    int64_t invalidFallbacks = 0;
    int64_t lastQueryUs = 0;
    int64_t lastInferUs = 0;
    int64_t lastTexts = 0;
    int64_t lastNodes = 0;
};

// Fixed numeric layout shared by host diagnostics and the JNI stats array.
std::array<int64_t, 16> scoredLmStatsArray(const ScoredLmStats& stats);

class ScoredLm {
public:
    ScoredLm();
    ~ScoredLm();
    ScoredLm(const ScoredLm&) = delete;
    ScoredLm& operator=(const ScoredLm&) = delete;

    // Loads the frozen RLU1 weight blob when enabled. Reuses an already loaded
    // identical path; disable clears the weight buffer.
    void configure(bool enabled, const std::string& path);
    bool enabled() const { return enabled_; }
    bool loaded() const { return loaded_; }
    const ScoredLmStats& stats() const { return stats_; }
    ScoredLmStats& mutableStats() { return stats_; }

    // Scores each unique text's character sequence (BOS=2, UNK=1, empty context).
    // Returns a ScoredLmScoreResult code. Never logs or retains the input text.
    int scoreTexts(const std::vector<std::string>& texts, int budgetMs, std::vector<double>& scores);

private:
    struct Impl;
    std::unique_ptr<Impl> impl_;
    std::string loadedPath_;
    bool enabled_ = false;
    bool loaded_ = false;
    ScoredLmStats stats_;
};

} // namespace direct_rime

#endif
